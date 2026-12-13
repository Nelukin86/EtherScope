package com.etherscope.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.etherscope.core.AnchorNodeState
import com.etherscope.core.BodyShadowCalibrator
import com.etherscope.core.ObserverPose
import com.etherscope.core.PackedPoints2D
import com.etherscope.core.RadioBand
import com.etherscope.core.SimulationEngine
import com.etherscope.core.SpatialEngine
import com.etherscope.core.TargetState
import com.etherscope.core.TargetUiItem
import com.etherscope.core.WearSyncCodec
import com.etherscope.sensors.AcousticTdoaEngine
import com.etherscope.sensors.AcousticUiState
import com.etherscope.sensors.AnchorLinkManager
import com.etherscope.sensors.BleScannerManager
import com.etherscope.sensors.GeigerHapticController
import com.etherscope.sensors.ImuTracker
import com.etherscope.sensors.MagneticPinpointer
import com.etherscope.sensors.MagneticProbeState
import com.etherscope.sensors.PermissionHelper
import com.etherscope.sensors.PhoneWatchSyncInput
import com.etherscope.sensors.ShizukuPrivilegeManager
import com.etherscope.sensors.SonarAudioEngine
import com.etherscope.sensors.VioPoseTracker
import com.etherscope.sensors.WifiAwareRangingManager
import com.etherscope.sensors.WifiScannerManager
import com.etherscope.sensors.WifiThrottleState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class BandFilter(val title: String) {
    ALL("ALL"),
    BLE("BLE"),
    WIFI_24("Wi-Fi 2.4"),
    WIFI_5_6("Wi-Fi 5/6");

    fun matches(band: RadioBand): Boolean = when (this) {
        ALL -> true
        BLE -> band == RadioBand.BLE
        WIFI_24 -> band == RadioBand.WIFI_24
        WIFI_5_6 -> band == RadioBand.WIFI_5 || band == RadioBand.WIFI_6
    }
}

enum class DisplayMode {
    RADAR,
    AR,
    PINPOINTER,
    TABLE,
    SPECTRUM
}

enum class ListSortMode {
    DISTANCE,
    SIGNAL_DBM
}

/**
 * Heavy inspection payload emitted ONLY when a target is actively opened in `TargetDetailBottomSheet`.
 */
@Immutable
data class TargetDetailUiState(
    val target: TargetState,
    val isGeigerLocked: Boolean,
    val geigerPulseHz: Float,
    val bodyShadowSnapshot: BodyShadowCalibrator.CalibrationSnapshot?
)

@Immutable
data class RadarUiState(
    val hasPermissions: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val useDynamicColor: Boolean = true,
    val isHeartbeatMode: Boolean = false,
    val isSonarAudioMuted: Boolean = false,
    val simulationMode: Boolean = false,
    val isBaselineFilterActive: Boolean = false,
    val hiddenBaselineCount: Int = 0,
    val bandFilter: BandFilter = BandFilter.ALL,
    val displayMode: DisplayMode = DisplayMode.RADAR,
    val isRadarFullscreen: Boolean = false,
    val searchQuery: String = "",
    val listSortMode: ListSortMode = ListSortMode.DISTANCE,
    val onlyInScale: Boolean = false,
    val radarMaxRangeM: Float = 30f,
    val isHeadUp: Boolean = true,
    val observerPose: ObserverPose = ObserverPose(),
    val simCompassDegInt: Int = 0,
    val packetsPerSec: Int = 0,
    val pathLossN: Float = SpatialEngine.DEFAULT_PATH_LOSS_N,
    val allTargets: List<TargetUiItem> = emptyList(),
    val filteredTargets: List<TargetUiItem> = emptyList(),
    val listTargets: List<TargetUiItem> = emptyList(),
    val previewTargets: List<TargetUiItem> = emptyList(),
    val suspiciousTrackers: List<TargetUiItem> = emptyList(),
    val inspectedParticles: PackedPoints2D = PackedPoints2D.Empty,
    val selectedTargetId: String? = null,
    val geigerTargetId: String? = null,
    val pinpointerTargetId: String? = null,
    val anchorState: AnchorNodeState = AnchorNodeState(),
    val magneticState: MagneticProbeState = MagneticProbeState(),
    val acousticState: AcousticUiState = AcousticUiState(),
    val showSettingsDialog: Boolean = false,
    val showAnchorDialog: Boolean = false,
    val wifiThrottleState: WifiThrottleState = WifiThrottleState(),
    val isRttSupported: Boolean = false,
    val isBluetoothEnabled: Boolean = true
) {
    val pinpointerTarget: TargetUiItem?
        get() = allTargets.firstOrNull { it.id == (pinpointerTargetId ?: geigerTargetId) }

    fun countForFilter(filter: BandFilter, visiblePool: List<TargetUiItem> = baselineVisiblePool): Int =
        if (filter == BandFilter.ALL) visiblePool.size else visiblePool.count { filter.matches(it.band) }

    private val baselineVisiblePool: List<TargetUiItem>
        get() = if (!isBaselineFilterActive) allTargets else filteredTargets
}

@OptIn(ExperimentalCoroutinesApi::class)
class RadarViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "etherscope_prefs"
        private const val KEY_LANGUAGE = "app_language"
        private const val KEY_DYNAMIC_COLOR = "use_dynamic_color"
        private const val KEY_HEARTBEAT_MODE = "is_heartbeat_mode"
        private const val LIST_REFRESH_INTERVAL_MS = 400L // 2.5 Hz LazyColumn throttle
        private const val RADAR_BATCH_INTERVAL_MS = 85L   // ~12 Hz lightweight radar snapshot
    }

    private data class BaselineAnchor(
        val estX: Float,
        val estY: Float,
        val filteredRssiDbm: Float
    )

    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val spatialEngine = SpatialEngine(particleCount = 300)
    private val simulationEngine = SimulationEngine(spatialEngine)

    // Dedicated single-threaded RF ingestion dispatcher — zero Mutex contention with UI thread
    private val rfIngestionDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val rfIngestionScope = CoroutineScope(SupervisorJob() + rfIngestionDispatcher)

    // Draw-phase-only IMU heading & compass state (zero Compose widget recompositions on 60 Hz rotation!)
    private val liveHeadingRadState = mutableFloatStateOf(0f)
    private val liveCompassDegState = mutableFloatStateOf(0f)
    private val simStepTick = mutableIntStateOf(0)

    val headingRadProvider: () -> Float = { liveHeadingRadState.floatValue }
    val compassDegProvider: () -> Float = { liveCompassDegState.floatValue }
    val livePoseProvider: () -> ObserverPose = { spatialEngine.getObserverPose() }

    private var activeBodyCalibrator: BodyShadowCalibrator? = null
    private var baselineAnchors: Map<String, BaselineAnchor> = emptyMap()
    private var lastListRecomputeMs: Long = 0L

    private val bleScanner = BleScannerManager(
        context = appContext,
        spatialEngine = spatialEngine,
        ingestionScope = rfIngestionScope,
        onRawRssiForCalibration = ::feedBodyShadowIfMatching
    )

    private val wifiScanner = WifiScannerManager(
        context = appContext,
        spatialEngine = spatialEngine,
        scope = viewModelScope,
        ingestionScope = rfIngestionScope,
        onRawRssiForCalibration = ::feedBodyShadowIfMatching
    )

    private val wifiAwareScanner = WifiAwareRangingManager(
        context = appContext,
        spatialEngine = spatialEngine
    )

    private val geigerHaptics = GeigerHapticController(
        context = appContext,
        scope = viewModelScope
    )

    private val sonarAudio = SonarAudioEngine(context = appContext)

    private val shizukuManager = ShizukuPrivilegeManager(
        context = appContext,
        externalScope = viewModelScope
    )

    private val vioPoseTracker = VioPoseTracker(
        context = appContext,
        spatialEngine = spatialEngine
    )

    private val magneticPinpointer = MagneticPinpointer(
        context = appContext,
        onAnomalyPulse = { _ -> geigerHaptics.emitSubtleSonarTick() }
    )

    private val acousticTdoaEngine = AcousticTdoaEngine(
        context = appContext,
        scope = viewModelScope
    )

    private val anchorLinkManager = AnchorLinkManager(
        context = appContext,
        spatialEngine = spatialEngine,
        scope = viewModelScope
    )

    private val imuTracker = ImuTracker(
        context = appContext,
        onHeadingUpdated = { cartesianHeadingRad, clockwiseDeg ->
            if (!_uiState.value.simulationMode) {
                spatialEngine.updateHeading(cartesianHeadingRad)
                liveHeadingRadState.floatValue = cartesianHeadingRad
                liveCompassDegState.floatValue = clockwiseDeg
            }
        },
        onStepDetected = { cartesianHeadingRad ->
            if (!_uiState.value.simulationMode) {
                rfIngestionScope.launch {
                    spatialEngine.onStep(cartesianHeadingRad)
                }
            }
        }
    )

    private val _uiState = MutableStateFlow(
        RadarUiState(
            hasPermissions = PermissionHelper.hasRequiredRfPermissions(appContext),
            appLanguage = AppLanguage.fromCode(prefs.getString(KEY_LANGUAGE, AppLanguage.SYSTEM.code)),
            useDynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, true),
            isHeartbeatMode = prefs.getBoolean(KEY_HEARTBEAT_MODE, false),
            wifiThrottleState = shizukuManager.state.value,
            isRttSupported = wifiScanner.isRttHardwareSupported,
            isBluetoothEnabled = bleScanner.isBluetoothEnabled
        )
    )
    val uiState: StateFlow<RadarUiState> = _uiState.asStateFlow()

    private val _selectedTargetDetail = MutableStateFlow<TargetDetailUiState?>(null)
    val selectedTargetDetail: StateFlow<TargetDetailUiState?> = _selectedTargetDetail.asStateFlow()

    private var uiBatchLoopJob: Job? = null
    private var simLoopJob: Job? = null
    @Volatile
    private var simPacketAccumulator = 0

    init {
        viewModelScope.launch {
            shizukuManager.state.collect { throttleState ->
                _uiState.update { it.copy(wifiThrottleState = throttleState) }
            }
        }
        viewModelScope.launch {
            magneticPinpointer.state.collect { mag ->
                if (_uiState.value.displayMode == DisplayMode.PINPOINTER) {
                    _uiState.update { it.copy(magneticState = mag) }
                }
            }
        }
        viewModelScope.launch {
            acousticTdoaEngine.state.collect { ac ->
                if (_uiState.value.displayMode == DisplayMode.PINPOINTER) {
                    _uiState.update { it.copy(acousticState = ac) }
                }
            }
        }
        anchorLinkManager.start(
            syncInputProvider = {
                val cur = _uiState.value
                val resolvedLang = when (cur.appLanguage) {
                    AppLanguage.RU -> "ru"
                    AppLanguage.EN -> "en"
                    AppLanguage.SYSTEM -> {
                        if (java.util.Locale.getDefault().language.lowercase().startsWith("ru")) "ru" else "en"
                    }
                }
                PhoneWatchSyncInput(
                    pose = spatialEngine.getObserverPose(),
                    filteredTargets = cur.filteredTargets,
                    isHeartbeatMode = cur.isHeartbeatMode,
                    scaleM = cur.radarMaxRangeM,
                    languageCode = resolvedLang,
                    isBaselineActive = cur.isBaselineFilterActive,
                    lockedTargetId = cur.geigerTargetId,
                    isAnchorPlaced = cur.anchorState.isPlaced
                )
            },
            onWatchCommand = ::handleWatchCommand
        )

        startBatchLoop()
        if (_uiState.value.hasPermissions) {
            startHardwareSensors()
        }
    }

    fun onPermissionsResult() {
        shizukuManager.refreshState()
        val granted = PermissionHelper.hasRequiredRfPermissions(appContext)
        _uiState.update {
            it.copy(
                hasPermissions = granted,
                isBluetoothEnabled = bleScanner.isBluetoothEnabled
            )
        }
        if (granted && !_uiState.value.simulationMode) {
            startHardwareSensors()
        }
    }

    fun refreshWifiThrottleState() {
        shizukuManager.refreshState()
    }

    fun setWifiUnthrottledMode(unthrottled: Boolean) {
        shizukuManager.setUnthrottledMode(unthrottled) {
            if (unthrottled && !_uiState.value.simulationMode) {
                wifiScanner.triggerImmediateScan()
            }
        }
    }

    fun openShizukuManager() {
        shizukuManager.openShizukuManager()
    }

    // --- 3D AR & Pinpointer Controls (Strict Lifecycle Gating) ---

    fun startArTracking() {
        if (!_uiState.value.simulationMode && _uiState.value.displayMode == DisplayMode.AR) {
            vioPoseTracker.start(useCameraXPreview = true)
        }
    }

    fun stopArTracking() {
        vioPoseTracker.stop()
    }

    fun startMagneticPinpointer() {
        if (_uiState.value.displayMode == DisplayMode.PINPOINTER) {
            magneticPinpointer.start(autoTareOnEntry = true)
        }
    }

    fun calibrateMagneticTare() {
        magneticPinpointer.calibrateTare()
    }

    fun setAcousticTdoaEnabled(enabled: Boolean) {
        if (enabled && _uiState.value.displayMode == DisplayMode.PINPOINTER) {
            acousticTdoaEngine.start()
        } else {
            acousticTdoaEngine.stop()
        }
    }

    fun stopPinpointerSensors() {
        magneticPinpointer.stop()
        acousticTdoaEngine.stop()
    }

    private fun enforceSensorGatingForMode(mode: DisplayMode) {
        if (mode != DisplayMode.AR) {
            vioPoseTracker.stop()
        }
        if (mode != DisplayMode.PINPOINTER) {
            stopPinpointerSensors()
        }
    }

    fun openPinpointerForTarget(targetId: String) {
        enforceSensorGatingForMode(DisplayMode.PINPOINTER)
        _selectedTargetDetail.value = null
        _uiState.update {
            it.copy(
                pinpointerTargetId = targetId,
                selectedTargetId = null,
                isRadarFullscreen = false,
                displayMode = DisplayMode.PINPOINTER
            )
        }
    }

    // --- Cooperative 2-RX Anchor Controls ---

    fun setShowAnchorDialog(show: Boolean) {
        _uiState.update { it.copy(showAnchorDialog = show) }
    }

    fun dropAnchorHere() {
        val anchor = spatialEngine.dropAnchorAtObserver()
        if (_uiState.value.simulationMode) {
            triggerSimulationBurst()
        }
        _uiState.update {
            it.copy(
                anchorState = anchor.copy(
                    connectedWatchNodes = anchorLinkManager.connectedWatchCount,
                    udpBroadcastEnabled = anchorLinkManager.isUdpBroadcasterEnabled
                )
            )
        }
        anchorLinkManager.requestImmediateWatchSync()
    }

    fun clearAnchor() {
        val anchor = spatialEngine.clearAnchor()
        _uiState.update {
            it.copy(
                anchorState = anchor.copy(
                    connectedWatchNodes = anchorLinkManager.connectedWatchCount,
                    udpBroadcastEnabled = anchorLinkManager.isUdpBroadcasterEnabled
                )
            )
        }
        anchorLinkManager.requestImmediateWatchSync()
    }

    fun setUdpAnchorBroadcasterEnabled(enabled: Boolean) {
        anchorLinkManager.setUdpBroadcasterEnabled(enabled)
        _uiState.update {
            it.copy(anchorState = it.anchorState.copy(udpBroadcastEnabled = enabled))
        }
    }

    fun setAppLanguage(language: AppLanguage) {
        prefs.edit().putString(KEY_LANGUAGE, language.code).apply()
        _uiState.update { it.copy(appLanguage = language) }
        anchorLinkManager.requestImmediateWatchSync()
    }

    fun setUseDynamicColor(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
        _uiState.update { it.copy(useDynamicColor = enabled) }
    }

    fun setRadarMaxRange(rangeM: Float) {
        val clamped = rangeM.coerceIn(2f, 30f)
        _uiState.update { prev ->
            val updated = prev.copy(radarMaxRangeM = clamped)
            updated.copy(
                listTargets = computeListTargets(updated),
                previewTargets = updated.filteredTargets.take(2)
            )
        }
        anchorLinkManager.requestImmediateWatchSync()
    }

    private fun handleWatchCommand(cmd: WearSyncCodec.WatchCommand) {
        when (cmd.type) {
            WearSyncCodec.WatchCommandType.LOCK_TARGET -> {
                val tid = cmd.targetId?.trim()
                if (tid.isNullOrEmpty()) {
                    stopGeigerMode()
                } else {
                    toggleGeigerMode(tid)
                }
            }

            WearSyncCodec.WatchCommandType.SET_SCALE -> {
                cmd.scaleM?.let { setRadarMaxRange(it) }
            }

            WearSyncCodec.WatchCommandType.TOGGLE_SONAR -> {
                val targetSonar = cmd.sonarEnabled ?: !_uiState.value.isHeartbeatMode
                setHeartbeatMode(enabled = targetSonar, withHapticConfirm = true)
            }

            WearSyncCodec.WatchCommandType.DROP_ANCHOR_HERE -> {
                geigerHaptics.emitModeToggleConfirm()
                dropAnchorHere()
            }

            WearSyncCodec.WatchCommandType.PING_SYNC -> {
                // Handled by AnchorLinkManager immediate state broadcast
            }
        }
    }

    fun setHeadUpMode(headUp: Boolean) {
        _uiState.update { it.copy(isHeadUp = headUp) }
    }

    fun setHeartbeatMode(enabled: Boolean, withHapticConfirm: Boolean = false) {
        if (withHapticConfirm) {
            geigerHaptics.emitModeToggleConfirm()
        }
        prefs.edit().putBoolean(KEY_HEARTBEAT_MODE, enabled).apply()
        val nextMode = if (enabled) DisplayMode.RADAR else _uiState.value.displayMode
        enforceSensorGatingForMode(nextMode)
        _uiState.update {
            it.copy(
                isHeartbeatMode = enabled,
                displayMode = nextMode,
                isHeadUp = if (enabled) true else it.isHeadUp
            )
        }
        anchorLinkManager.requestImmediateWatchSync()
    }

    fun toggleHeartbeatModeFromEasterEgg() {
        setHeartbeatMode(enabled = !_uiState.value.isHeartbeatMode, withHapticConfirm = true)
    }

    fun toggleSonarAudioMute() {
        val nextMuted = !_uiState.value.isSonarAudioMuted
        sonarAudio.isMuted = nextMuted
        _uiState.update { it.copy(isSonarAudioMuted = nextMuted) }
    }

    fun onSonarSweepStarted() {
        if (_uiState.value.isHeartbeatMode && !_uiState.value.isSonarAudioMuted) {
            sonarAudio.playSweepPulse()
        }
    }

    fun onSonarTargetHit(
        distanceM: Float,
        maxRangeM: Float,
        bearingDeg: Float,
        isNearestTarget: Boolean
    ) {
        if (!_uiState.value.isHeartbeatMode) return
        if (!_uiState.value.isSonarAudioMuted) {
            sonarAudio.playTargetPing(distanceM, maxRangeM, bearingDeg)
        }
        if (isNearestTarget) {
            geigerHaptics.emitSubtleSonarTick()
        }
    }

    fun toggleBaselineFilter() {
        val cur = _uiState.value
        if (!cur.isBaselineFilterActive) {
            val map = HashMap<String, BaselineAnchor>(cur.allTargets.size)
            for (t in cur.allTargets) {
                map[t.id] = BaselineAnchor(t.estX, t.estY, t.filteredRssiDbm)
            }
            baselineAnchors = map
            _uiState.update { prev ->
                recomputeTargetLists(prev.copy(isBaselineFilterActive = true), forceListUpdate = true)
            }
        } else {
            baselineAnchors = emptyMap()
            _uiState.update { prev ->
                recomputeTargetLists(
                    prev.copy(isBaselineFilterActive = false, hiddenBaselineCount = 0),
                    forceListUpdate = true
                )
            }
        }
        anchorLinkManager.requestImmediateWatchSync()
    }

    fun setSearchQuery(query: String) {
        _uiState.update { prev ->
            val updated = prev.copy(searchQuery = query)
            updated.copy(listTargets = computeListTargets(updated))
        }
    }

    fun setListSortMode(mode: ListSortMode) {
        _uiState.update { prev ->
            val updated = prev.copy(listSortMode = mode)
            updated.copy(listTargets = computeListTargets(updated))
        }
    }

    fun setOnlyInScale(enabled: Boolean) {
        _uiState.update { prev ->
            val updated = prev.copy(onlyInScale = enabled)
            updated.copy(listTargets = computeListTargets(updated))
        }
    }

    fun exportSnapshot(context: Context, format: ExportFormat) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val fullTargets = spatialEngine.snapshotTargets(System.currentTimeMillis())
                val stateSnap = _uiState.value
                val compass = liveCompassDegState.floatValue
                launch(Dispatchers.Main) {
                    try {
                        AirspaceExporter.shareSnapshot(context, format, stateSnap, fullTargets, compass)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun setSimulationMode(enabled: Boolean) {
        if (_uiState.value.simulationMode == enabled) return

        stopGeigerMode()
        stopBodyShadowCalibration()
        vioPoseTracker.stop()
        spatialEngine.clearAll()
        simulationEngine.reset()
        baselineAnchors = emptyMap()
        liveHeadingRadState.floatValue = 0f
        liveCompassDegState.floatValue = 0f
        _selectedTargetDetail.value = null

        if (enabled) {
            stopHardwareSensors()
            _uiState.update {
                it.copy(
                    simulationMode = true,
                    isBaselineFilterActive = false,
                    hiddenBaselineCount = 0,
                    selectedTargetId = null,
                    simCompassDegInt = 0,
                    observerPose = coarsePose(spatialEngine.getObserverPose()),
                    anchorState = spatialEngine.getAnchorState(),
                    inspectedParticles = PackedPoints2D.Empty
                )
            }
            startSimulationLoop()
        } else {
            simLoopJob?.cancel()
            simLoopJob = null
            _uiState.update {
                it.copy(
                    simulationMode = false,
                    isBaselineFilterActive = false,
                    hiddenBaselineCount = 0,
                    selectedTargetId = null,
                    simCompassDegInt = 0,
                    observerPose = coarsePose(spatialEngine.getObserverPose()),
                    anchorState = spatialEngine.getAnchorState(),
                    inspectedParticles = PackedPoints2D.Empty
                )
            }
            if (PermissionHelper.hasRequiredRfPermissions(appContext)) {
                startHardwareSensors()
            }
        }
    }

    fun simulateStep() {
        if (!_uiState.value.simulationMode) return
        rfIngestionScope.launch {
            val pose = spatialEngine.getObserverPose()
            spatialEngine.onStep(pose.headingRad, SpatialEngine.DEFAULT_STEP_LENGTH_M)
            triggerSimulationBurstInternal()
            simStepTick.intValue++
        }
    }

    fun simulateRotateClockwise(deltaDegrees: Float = 15f) {
        if (!_uiState.value.simulationMode) return
        val currentPose = spatialEngine.getObserverPose()
        val deltaRad = Math.toRadians(deltaDegrees.toDouble()).toFloat()
        val newCartesianHeading = currentPose.headingRad - deltaRad
        spatialEngine.updateHeading(newCartesianHeading)
        liveHeadingRadState.floatValue = newCartesianHeading

        val rawNewCompass = (liveCompassDegState.floatValue + deltaDegrees) % 360f
        val normCompass = if (rawNewCompass < 0f) rawNewCompass + 360f else rawNewCompass
        liveCompassDegState.floatValue = normCompass
        _uiState.update { it.copy(simCompassDegInt = normCompass.roundToInt()) }
        triggerSimulationBurst()
    }

    private fun triggerSimulationBurst() {
        rfIngestionScope.launch {
            triggerSimulationBurstInternal()
        }
    }

    private fun triggerSimulationBurstInternal() {
        val nowMs = System.currentTimeMillis()
        val bodyCal = activeBodyCalibrator
        val pkts = simulationEngine.tick(nowMs, bodyShadowActive = bodyCal != null)
        simPacketAccumulator += pkts
        if (bodyCal != null) {
            val target = spatialEngine.getTarget(bodyCal.targetId, nowMs)
            if (target != null) {
                val pose = spatialEngine.getObserverPose()
                val snap = bodyCal.addSample(pose.headingRad, target.rawRssiDbm.toFloat())
                val latestRes = snap.latestResult
                if (snap.isFullCircle && latestRes != null) {
                    spatialEngine.applyBodyShadowResult(latestRes)
                }
                refreshSelectedDetail(nowMs, overrideBodySnap = snap)
            }
        }
    }

    fun setBandFilter(filter: BandFilter) {
        _uiState.update { prev ->
            recomputeTargetLists(prev.copy(bandFilter = filter), forceListUpdate = true)
        }
    }

    fun setDisplayMode(mode: DisplayMode) {
        enforceSensorGatingForMode(mode)
        _uiState.update { prev ->
            val updated = prev.copy(
                displayMode = mode,
                isRadarFullscreen = if (mode == DisplayMode.RADAR) prev.isRadarFullscreen else false
            )
            if (mode == DisplayMode.TABLE) {
                updated.copy(listTargets = computeListTargets(updated))
            } else {
                updated
            }
        }
    }

    fun setRadarFullscreen(fullscreen: Boolean) {
        if (fullscreen) {
            enforceSensorGatingForMode(DisplayMode.RADAR)
        }
        _uiState.update {
            it.copy(
                isRadarFullscreen = fullscreen,
                displayMode = if (fullscreen) DisplayMode.RADAR else it.displayMode
            )
        }
    }

    fun toggleRadarFullscreen() {
        val next = !_uiState.value.isRadarFullscreen
        geigerHaptics.emitSubtleSonarTick()
        setRadarFullscreen(next)
    }

    fun selectTarget(targetId: String?) {
        if (targetId == null || targetId != _uiState.value.selectedTargetId) {
            if (activeBodyCalibrator?.targetId != targetId) {
                stopBodyShadowCalibration()
            }
        }
        val nowMs = System.currentTimeMillis()
        val inspectId = _uiState.value.geigerTargetId ?: targetId
        val packed = spatialEngine.exportPackedParticles(inspectId)
        _uiState.update { prev ->
            recomputeTargetLists(
                prev.copy(
                    selectedTargetId = targetId,
                    inspectedParticles = packed
                ),
                forceListUpdate = true
            )
        }
        if (targetId == null) {
            _selectedTargetDetail.value = null
        } else {
            refreshSelectedDetail(nowMs, explicitTargetId = targetId)
        }
    }

    fun toggleGeigerMode(targetId: String) {
        if (_uiState.value.geigerTargetId == targetId) {
            stopGeigerMode()
        } else {
            val nowMs = System.currentTimeMillis()
            val target = spatialEngine.getTarget(targetId, nowMs) ?: return
            geigerHaptics.start(target.distanceM, target.relativeBearingRad)
            val packed = spatialEngine.exportPackedParticles(targetId)
            _uiState.update { prev ->
                recomputeTargetLists(
                    prev.copy(
                        geigerTargetId = targetId,
                        selectedTargetId = targetId,
                        inspectedParticles = packed
                    ),
                    forceListUpdate = true
                )
            }
            refreshSelectedDetail(nowMs, explicitTargetId = targetId)
            anchorLinkManager.requestImmediateWatchSync()
        }
    }

    fun stopGeigerMode() {
        geigerHaptics.stop()
        val selId = _uiState.value.selectedTargetId
        val packed = spatialEngine.exportPackedParticles(selId)
        _uiState.update { prev ->
            recomputeTargetLists(
                prev.copy(geigerTargetId = null, inspectedParticles = packed),
                forceListUpdate = true
            )
        }
        refreshSelectedDetail(System.currentTimeMillis())
        anchorLinkManager.requestImmediateWatchSync()
    }

    fun startBodyShadowCalibration(targetId: String) {
        val cal = BodyShadowCalibrator(targetId)
        activeBodyCalibrator = cal
        refreshSelectedDetail(System.currentTimeMillis(), overrideBodySnap = cal.snapshot())
        if (_uiState.value.simulationMode) {
            triggerSimulationBurst()
        }
    }

    fun applyAndFinishBodyShadowCalibration() {
        val cal = activeBodyCalibrator ?: return
        val solved = cal.solve()
        if (solved != null) {
            spatialEngine.applyBodyShadowResult(solved)
        }
        activeBodyCalibrator = null
        refreshSelectedDetail(System.currentTimeMillis(), overrideBodySnap = null)
    }

    fun stopBodyShadowCalibration() {
        activeBodyCalibrator = null
        if (_selectedTargetDetail.value != null) {
            refreshSelectedDetail(System.currentTimeMillis(), overrideBodySnap = null)
        }
    }

    fun resetCoordinates() {
        val oldPose = spatialEngine.getObserverPose()
        val dx = -oldPose.x
        val dy = -oldPose.y
        spatialEngine.resetCoordinates()
        imuTracker.recalibrateForwardHeading()
        liveHeadingRadState.floatValue = spatialEngine.getObserverPose().headingRad
        if (baselineAnchors.isNotEmpty()) {
            baselineAnchors = baselineAnchors.mapValues { (_, b) ->
                b.copy(estX = b.estX + dx, estY = b.estY + dy)
            }
        }
        _uiState.update {
            it.copy(
                observerPose = coarsePose(spatialEngine.getObserverPose()),
                anchorState = spatialEngine.getAnchorState(
                    connectedWatchNodes = anchorLinkManager.connectedWatchCount,
                    udpBroadcastEnabled = anchorLinkManager.isUdpBroadcasterEnabled
                )
            )
        }
    }

    fun setPathLossExponent(n: Float) {
        spatialEngine.setPathLossExponent(n)
        _uiState.update { it.copy(pathLossN = spatialEngine.pathLossN) }
    }

    fun setShowSettingsDialog(show: Boolean) {
        if (show) {
            shizukuManager.refreshState()
        }
        _uiState.update { it.copy(showSettingsDialog = show) }
    }

    private fun feedBodyShadowIfMatching(targetId: String, rssiDbm: Int) {
        val cal = activeBodyCalibrator ?: return
        if (cal.targetId != targetId) return
        val heading = spatialEngine.getObserverPose().headingRad
        val snap = cal.addSample(heading, rssiDbm.toFloat())
        val latestRes = snap.latestResult
        if (snap.isFullCircle && latestRes != null) {
            spatialEngine.applyBodyShadowResult(latestRes)
        }
        refreshSelectedDetail(System.currentTimeMillis(), overrideBodySnap = snap)
    }

    private fun refreshSelectedDetail(
        nowMs: Long,
        explicitTargetId: String? = _uiState.value.selectedTargetId,
        overrideBodySnap: BodyShadowCalibrator.CalibrationSnapshot? = activeBodyCalibrator?.snapshot()
    ) {
        val selId = explicitTargetId
        if (selId == null) {
            if (_selectedTargetDetail.value != null) {
                _selectedTargetDetail.value = null
            }
            return
        }
        val fullTarget = spatialEngine.getTarget(selId, nowMs)
        if (fullTarget == null) {
            _selectedTargetDetail.value = null
            return
        }
        val lockedId = _uiState.value.geigerTargetId
        val isLocked = lockedId == selId
        val pulseHz = if (isLocked) geigerHaptics.currentRateHz else 0f
        _selectedTargetDetail.value = TargetDetailUiState(
            target = fullTarget,
            isGeigerLocked = isLocked,
            geigerPulseHz = pulseHz,
            bodyShadowSnapshot = overrideBodySnap?.takeIf { it.targetId == selId }
        )
    }

    private fun coarsePose(p: ObserverPose): ObserverPose = ObserverPose(
        x = (p.x * 50f).roundToInt() / 50f,
        y = (p.y * 50f).roundToInt() / 50f,
        z = (p.z * 50f).roundToInt() / 50f,
        yawRad = 0f,
        pitchRad = 0f,
        rollRad = 0f,
        stepCount = p.stepCount
    )

    private fun startHardwareSensors() {
        bleScanner.start()
        wifiScanner.start()
        wifiAwareScanner.start()
        imuTracker.start()
    }

    private fun stopHardwareSensors() {
        bleScanner.stop()
        wifiScanner.stop()
        wifiAwareScanner.stop()
        imuTracker.stop()
    }

    private fun startSimulationLoop() {
        simLoopJob?.cancel()
        simLoopJob = rfIngestionScope.launch {
            while (isActive && _uiState.value.simulationMode) {
                val nowMs = System.currentTimeMillis()
                val pkts = simulationEngine.tick(nowMs, bodyShadowActive = activeBodyCalibrator != null)
                simPacketAccumulator += pkts
                delay(250L)
            }
        }
    }

    private fun startBatchLoop() {
        uiBatchLoopJob?.cancel()
        uiBatchLoopJob = viewModelScope.launch(Dispatchers.Default) {
            var rollingPacketsInWindow = 0
            var displayedPktPerSec = 0
            var lastRateCalcMs = System.currentTimeMillis()

            while (isActive) {
                val nowMs = System.currentTimeMillis()
                val simDrained = simPacketAccumulator
                simPacketAccumulator = 0
                rollingPacketsInWindow += bleScanner.drainPacketCount() +
                    wifiScanner.drainPacketCount() +
                    simDrained

                val curState = _uiState.value
                val curInspectId = curState.geigerTargetId ?: curState.selectedTargetId
                val elapsedRateMs = nowMs - lastRateCalcMs
                if (elapsedRateMs >= 1_000L) {
                    displayedPktPerSec = ((rollingPacketsInWindow * 1000L) / elapsedRateMs).toInt()
                    rollingPacketsInWindow = 0
                    lastRateCalcMs = nowMs
                    spatialEngine.pruneStaleTargets(nowMs = nowMs, lockedTargetId = curInspectId)
                }

                val uiItems = spatialEngine.snapshotUiItems(nowMs)
                val rawPose = spatialEngine.getObserverPose()
                val uiPose = coarsePose(rawPose)
                val liveAnchor = spatialEngine.getAnchorState(
                    nowMs = nowMs,
                    connectedWatchNodes = anchorLinkManager.connectedWatchCount,
                    udpBroadcastEnabled = anchorLinkManager.isUdpBroadcasterEnabled
                )
                val packedParticles = if (curInspectId != null) {
                    spatialEngine.exportPackedParticles(curInspectId)
                } else {
                    PackedPoints2D.Empty
                }

                val lockedId = curState.geigerTargetId
                if (lockedId != null) {
                    val lockedItem = uiItems.firstOrNull { it.id == lockedId }
                    if (lockedItem != null) {
                        geigerHaptics.updateTargetKinematics(
                            distanceM = lockedItem.distanceM,
                            relativeBearingRad = lockedItem.relativeBearingRad
                        )
                    }
                }

                // Refresh heavy detail StateFlow ONLY when ModalBottomSheet is open
                if (curState.selectedTargetId != null) {
                    refreshSelectedDetail(nowMs, explicitTargetId = curState.selectedTargetId)
                } else if (_selectedTargetDetail.value != null) {
                    _selectedTargetDetail.value = null
                }

                // Throttle LazyColumn & preview cards to 2.5 Hz (400 ms) to eliminate scroll jank
                val shouldRefreshList = (nowMs - lastListRecomputeMs) >= LIST_REFRESH_INTERVAL_MS
                if (shouldRefreshList) {
                    lastListRecomputeMs = nowMs
                }

                val trackers = uiItems.filter { it.isSuspiciousTracker }
                val btEnabled = if (curState.simulationMode) true else bleScanner.isBluetoothEnabled

                _uiState.update { prev ->
                    recomputeTargetLists(
                        prev.copy(
                            observerPose = uiPose,
                            anchorState = liveAnchor,
                            packetsPerSec = displayedPktPerSec,
                            allTargets = uiItems,
                            suspiciousTrackers = trackers,
                            inspectedParticles = packedParticles,
                            isBluetoothEnabled = btEnabled
                        ),
                        forceListUpdate = shouldRefreshList
                    )
                }

                delay(RADAR_BATCH_INTERVAL_MS)
            }
        }
    }

    private fun recomputeTargetLists(
        state: RadarUiState,
        forceListUpdate: Boolean
    ): RadarUiState {
        var suppressedCount = 0
        val afterBaseline = if (!state.isBaselineFilterActive || baselineAnchors.isEmpty()) {
            state.allTargets
        } else {
            state.allTargets.filter { t ->
                val anchor = baselineAnchors[t.id]
                if (anchor == null || t.id == state.geigerTargetId || t.id == state.selectedTargetId) {
                    true
                } else {
                    val movedDist = hypot(t.estX - anchor.estX, t.estY - anchor.estY)
                    val rssiDelta = abs(t.filteredRssiDbm - anchor.filteredRssiDbm)
                    val isMoving = movedDist >= 2.2f && rssiDelta >= 6.5f
                    if (!isMoving) suppressedCount++
                    isMoving
                }
            }
        }

        val filtered = afterBaseline
            .asSequence()
            .filter { state.bandFilter.matches(it.band) }
            .sortedBy { it.distanceM }
            .toList()

        val withFiltered = state.copy(
            hiddenBaselineCount = suppressedCount,
            filteredTargets = filtered
        )

        return if (forceListUpdate || (withFiltered.listTargets.isEmpty() && filtered.isNotEmpty())) {
            withFiltered.copy(
                listTargets = computeListTargets(withFiltered),
                previewTargets = filtered.take(2)
            )
        } else {
            withFiltered
        }
    }

    private fun computeListTargets(state: RadarUiState): List<TargetUiItem> {
        val q = state.searchQuery.trim().lowercase()
        val maxAllowedDist = state.radarMaxRangeM * 1.12f

        var seq = state.filteredTargets.asSequence()
        if (state.onlyInScale) {
            seq = seq.filter { it.distanceM <= maxAllowedDist }
        }
        if (q.isNotEmpty()) {
            seq = seq.filter { t ->
                t.displayName.lowercase().contains(q) ||
                    t.currentAddress.lowercase().contains(q) ||
                    t.vendorName.lowercase().contains(q) ||
                    t.ecosystem.badgeLabel.lowercase().contains(q)
            }
        }

        return when (state.listSortMode) {
            ListSortMode.DISTANCE -> seq.sortedBy { it.distanceM }.toList()
            ListSortMode.SIGNAL_DBM -> seq.sortedByDescending { it.filteredRssiDbm }.toList()
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopGeigerMode()
        stopHardwareSensors()
        vioPoseTracker.stop()
        stopPinpointerSensors()
        anchorLinkManager.stop()
        sonarAudio.release()
        shizukuManager.close()
        rfIngestionScope.cancel()
    }
}
