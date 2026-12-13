package com.etherscope.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.etherscope.core.BodyShadowCalibrator
import com.etherscope.core.EcosystemType
import com.etherscope.core.ObserverPose
import com.etherscope.core.SimulationEngine
import com.etherscope.core.SpatialEngine
import com.etherscope.core.TargetState
import com.etherscope.core.TargetStatus
import com.etherscope.core.TargetUiItem
import com.etherscope.wear.sensors.WearBleScanner
import com.etherscope.wear.sensors.WearImuTracker
import com.etherscope.wear.sensors.WearPinpointerSensors
import com.etherscope.wear.sensors.WearPinpointerState
import com.etherscope.wear.sensors.WearWifiScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import kotlin.math.PI

enum class WatchScreenTab {
    RADAR,
    TARGETS,
    PINPOINTER,
    SETTINGS
}

@Immutable
data class StandaloneWatchUiState(
    val hasRfPermissions: Boolean = false,
    val activeTab: WatchScreenTab = WatchScreenTab.RADAR,
    val languageMode: WatchLanguageMode = WatchLanguageMode.SYSTEM,
    val isSimulationMode: Boolean = false,
    val isHeartbeatMode: Boolean = false,
    val scaleM: Float = 15f,
    val bandFilter: WatchBandFilter = WatchBandFilter.ALL,
    val isBaselineActive: Boolean = false,
    val baselineSuppressedCount: Int = 0,
    val lockedTargetId: String? = null,
    val inspectedTargetId: String? = null,
    val targets: List<TargetUiItem> = emptyList(),
    val inspectedDetail: TargetState? = null,
    val bodyShadowSnapshot: BodyShadowCalibrator.CalibrationSnapshot? = null,
    val observerPose: ObserverPose = ObserverPose(),
    val packetsPerSec: Int = 0,
    val forceWifiAwake: Boolean = false,
    val isWifiScanThrottled: Boolean = true,
    val isWifiRadioActive: Boolean = false,
    val isSonarSpeakerEnabled: Boolean = false,
    val isAnchor2RxEnabled: Boolean = false
)

/**
 * 100% Standalone Wear OS RF Radar, Protocol Classifier, 3D/PDR Localizer & Pinpointer coordinator.
 * Operates completely independently of any smartphone using `:core`'s [SpatialEngine] (`particleCount = 200`),
 * [WearBleScanner], [WearWifiScanner], [WearImuTracker], and [WearPinpointerSensors].
 */
class WearRadarEngine(context: Context) {

    companion object {
        private const val PREFS_NAME = "etherscope_wear_standalone_prefs"
        private const val KEY_LANG = "lang_mode"
        private const val KEY_SCALE = "scale_m"
        private const val KEY_HEARTBEAT = "heartbeat_120"
        private const val KEY_FORCE_WIFI = "force_wifi_awake"
        private const val KEY_SONAR_AUDIO = "sonar_speaker"

        fun requiredStartupPermissions(): Array<String> {
            val list = ArrayList<String>(6)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                list.add(Manifest.permission.BLUETOOTH_SCAN)
                list.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            list.add(Manifest.permission.ACCESS_FINE_LOCATION)
            list.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            list.add(Manifest.permission.ACTIVITY_RECOGNITION)
            return list.toTypedArray()
        }

        fun hasAnyRfPermission(context: Context): Boolean =
            WearBleScanner.hasBlePermission(context) || WearWifiScanner.hasWifiScanPermissions(context)
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rfIngestionScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default.limitedParallelism(1)
    )

    val spatialEngine = SpatialEngine(particleCount = SpatialEngine.WATCH_PARTICLES_PER_TARGET)
    private val simulationEngine = SimulationEngine(spatialEngine)

    val imuTracker = WearImuTracker(
        context = appContext,
        spatialEngine = spatialEngine,
        ingestionScope = rfIngestionScope
    )

    val bleScanner = WearBleScanner(
        context = appContext,
        spatialEngine = spatialEngine,
        ingestionScope = rfIngestionScope,
        onRawRssiForCalibration = ::recordCalibrationSample
    )

    val wifiScanner = WearWifiScanner(
        context = appContext,
        spatialEngine = spatialEngine,
        scope = mainScope,
        ingestionScope = rfIngestionScope,
        onRawRssiForCalibration = ::recordCalibrationSample
    )

    val pinpointerSensors = WearPinpointerSensors(
        context = appContext,
        scope = mainScope
    )

    val pinpointerState: StateFlow<WearPinpointerState> = pinpointerSensors.state
    val anchorRuntimeStats: StateFlow<AnchorRuntimeStats> = AnchorService.runtimeStats

    /** Read strictly inside `Canvas` `DrawScope` at 60 FPS with zero widget recomposition! */
    val headingRadProvider: () -> Float = imuTracker.headingProvider

    private val rotaryStepController = RotaryStepController(
        stepThresholdPx = (56f * appContext.resources.displayMetrics.density).coerceAtLeast(80f)
    )
    private val rotaryProgressState = androidx.compose.runtime.mutableFloatStateOf(0f)
    val rotaryProgressProvider: () -> Float = { rotaryProgressState.floatValue }

    private val _uiState = MutableStateFlow(
        StandaloneWatchUiState(
            hasRfPermissions = hasAnyRfPermission(appContext),
            languageMode = WatchLanguageMode.fromCode(prefs.getString(KEY_LANG, "system")),
            isHeartbeatMode = prefs.getBoolean(KEY_HEARTBEAT, false),
            scaleM = prefs.getFloat(KEY_SCALE, 15f).coerceIn(2f, 30f),
            forceWifiAwake = prefs.getBoolean(KEY_FORCE_WIFI, false),
            isSonarSpeakerEnabled = prefs.getBoolean(KEY_SONAR_AUDIO, false),
            isWifiScanThrottled = wifiScanner.isSystemScanThrottleEnabled
        )
    )
    val uiState: StateFlow<StandaloneWatchUiState> = _uiState.asStateFlow()

    @Volatile
    private var baselineIds: Set<String> = emptySet()

    @Volatile
    private var activeCalibrator: BodyShadowCalibrator? = null

    private var foregroundActive = false
    private var snapshotLoopJob: Job? = null
    private var simLoopJob: Job? = null

    init {
        wifiScanner.setForceWifiAwake(_uiState.value.forceWifiAwake)
        pinpointerSensors.sonarAudio.isEnabled = _uiState.value.isSonarSpeakerEnabled
    }

    fun refreshPermissions() {
        val granted = hasAnyRfPermission(appContext)
        _uiState.update { it.copy(hasRfPermissions = granted) }
        if (foregroundActive && granted && !_uiState.value.isSimulationMode) {
            bleScanner.start()
            wifiScanner.start()
        }
    }

    fun onForegroundStart() {
        foregroundActive = true
        val granted = hasAnyRfPermission(appContext)
        _uiState.update {
            it.copy(
                hasRfPermissions = granted,
                isWifiScanThrottled = wifiScanner.isSystemScanThrottleEnabled
            )
        }

        imuTracker.start()
        if (_uiState.value.isSimulationMode) {
            startSimulationLoop()
        } else if (granted) {
            bleScanner.start()
            wifiScanner.start()
        }
        startSnapshotLoop()
    }

    fun onForegroundStop() {
        foregroundActive = false
        snapshotLoopJob?.cancel()
        snapshotLoopJob = null
        simLoopJob?.cancel()
        simLoopJob = null

        imuTracker.stop()
        bleScanner.stop()
        wifiScanner.stop() // Mandatory unregisterNetworkCallback for Wear OS Wi-Fi!
        pinpointerSensors.stopPinpointerProbe()
        pinpointerSensors.updateRfGeigerLock(false, -100f)
    }

    fun selectTab(tab: WatchScreenTab) {
        if (tab != WatchScreenTab.PINPOINTER) {
            pinpointerSensors.stopPinpointerProbe()
        }
        pinpointerSensors.vibrateRotaryTick()
        _uiState.update { it.copy(activeTab = tab, inspectedTargetId = null, inspectedDetail = null) }
    }

    fun stepTab(delta: Int) {
        val tabs = WatchScreenTab.entries
        val cur = tabs.indexOf(_uiState.value.activeTab).coerceAtLeast(0)
        val next = (cur + delta).coerceIn(0, tabs.lastIndex)
        if (next != cur) {
            selectTab(tabs[next])
        }
    }

    fun updateRotaryThresholdPx(thresholdPx: Float) {
        rotaryStepController.updateThresholdPx(thresholdPx)
    }

    fun onRotaryCrownDelta(scrollPixels: Float, eventUptimeMs: Long = android.os.SystemClock.uptimeMillis()) {
        if (scrollPixels == 0f) return
        val current = _uiState.value.scaleM
        val outcome = rotaryStepController.onRotaryScroll(
            currentScaleM = current,
            verticalScrollPixels = scrollPixels,
            nowUptimeMs = eventUptimeMs
        )
        rotaryProgressState.floatValue = outcome.progressToNextStep
        if (outcome.didStep) {
            pinpointerSensors.vibrateRotaryTick()
            prefs.edit().putFloat(KEY_SCALE, outcome.newScaleM).apply()
            _uiState.update { it.copy(scaleM = outcome.newScaleM) }
        }
    }

    fun cycleScaleTap() {
        rotaryStepController.reset()
        rotaryProgressState.floatValue = 0f
        val next = WatchScaleStepper.cycleNextScale(_uiState.value.scaleM)
        pinpointerSensors.vibrateRotaryTick()
        prefs.edit().putFloat(KEY_SCALE, next).apply()
        _uiState.update { it.copy(scaleM = next) }
    }

    fun toggleHeartbeatSonarMode() {
        val next = !_uiState.value.isHeartbeatMode
        pinpointerSensors.vibrateCrispClick(160)
        prefs.edit().putBoolean(KEY_HEARTBEAT, next).apply()
        _uiState.update { it.copy(isHeartbeatMode = next) }
    }

    fun cycleBandFilter() {
        val next = _uiState.value.bandFilter.next()
        pinpointerSensors.vibrateRotaryTick()
        _uiState.update { it.copy(bandFilter = next) }
    }

    fun toggleCleanAirBaseline() {
        pinpointerSensors.vibrateCrispClick(150)
        rfIngestionScope.launch {
            if (_uiState.value.isBaselineActive) {
                baselineIds = emptySet()
                _uiState.update { it.copy(isBaselineActive = false, baselineSuppressedCount = 0) }
            } else {
                val now = System.currentTimeMillis()
                val currentAll = spatialEngine.snapshotUiItems(now)
                val snap = currentAll.mapTo(HashSet()) { it.id }
                baselineIds = snap
                _uiState.update {
                    it.copy(
                        isBaselineActive = snap.isNotEmpty(),
                        baselineSuppressedCount = snap.size
                    )
                }
            }
        }
    }

    fun onRadarBlipTapped(targetId: String) {
        pinpointerSensors.vibrateCrispClick(190)
        _uiState.update {
            it.copy(
                lockedTargetId = targetId,
                inspectedTargetId = targetId
            )
        }
    }

    fun openTargetInspector(targetId: String, alsoLockGeiger: Boolean = true) {
        pinpointerSensors.vibrateRotaryTick()
        _uiState.update { prev ->
            prev.copy(
                lockedTargetId = if (alsoLockGeiger) targetId else prev.lockedTargetId,
                inspectedTargetId = targetId
            )
        }
    }

    fun closeTargetInspector() {
        activeCalibrator = null
        _uiState.update {
            it.copy(
                inspectedTargetId = null,
                inspectedDetail = null,
                bodyShadowSnapshot = null
            )
        }
    }

    fun toggleGeigerLock(targetId: String) {
        pinpointerSensors.vibrateCrispClick(170)
        _uiState.update { prev ->
            val nextLock = if (prev.lockedTargetId == targetId) null else targetId
            if (nextLock == null) {
                pinpointerSensors.updateRfGeigerLock(false, -100f)
            }
            prev.copy(lockedTargetId = nextLock)
        }
    }

    fun startBodyShadowCalibration(targetId: String) {
        pinpointerSensors.vibrateCrispClick(180)
        val cal = BodyShadowCalibrator(targetId)
        activeCalibrator = cal
        _uiState.update { it.copy(bodyShadowSnapshot = cal.snapshot()) }
    }

    fun stopBodyShadowCalibration(applyIfSolved: Boolean) {
        val cal = activeCalibrator
        activeCalibrator = null
        if (applyIfSolved && cal != null) {
            val solved = cal.solve()
            if (solved != null) {
                pinpointerSensors.vibrateCrispClick(230)
                rfIngestionScope.launch {
                    spatialEngine.applyBodyShadowResult(solved)
                }
            }
        }
        _uiState.update { it.copy(bodyShadowSnapshot = null) }
    }

    fun setSimulationMode(enabled: Boolean) {
        if (_uiState.value.isSimulationMode == enabled) return
        pinpointerSensors.vibrateCrispClick(160)
        activeCalibrator = null
        baselineIds = emptySet()

        if (enabled) {
            bleScanner.stop()
            wifiScanner.stop()
            rfIngestionScope.launch {
                spatialEngine.clearAll()
                simulationEngine.reset()
            }
            _uiState.update {
                it.copy(
                    isSimulationMode = true,
                    isBaselineActive = false,
                    baselineSuppressedCount = 0,
                    lockedTargetId = null,
                    inspectedTargetId = null,
                    inspectedDetail = null,
                    bodyShadowSnapshot = null
                )
            }
            if (foregroundActive) {
                startSimulationLoop()
                if (snapshotLoopJob?.isActive != true) startSnapshotLoop()
            }
        } else {
            simLoopJob?.cancel()
            simLoopJob = null
            rfIngestionScope.launch {
                spatialEngine.clearAll()
                simulationEngine.reset()
            }
            val granted = hasAnyRfPermission(appContext)
            _uiState.update {
                it.copy(
                    isSimulationMode = false,
                    hasRfPermissions = granted,
                    isBaselineActive = false,
                    baselineSuppressedCount = 0,
                    lockedTargetId = null,
                    inspectedTargetId = null,
                    inspectedDetail = null,
                    bodyShadowSnapshot = null
                )
            }
            if (foregroundActive && granted) {
                bleScanner.start()
                wifiScanner.start()
            }
        }
    }

    fun simulateWristStep() {
        pinpointerSensors.vibrateRotaryTick()
        val heading = headingRadProvider()
        rfIngestionScope.launch {
            spatialEngine.onStep(headingRad = heading, stepLengthM = WearImuTracker.WATCH_STEP_LENGTH_M)
        }
    }

    fun simulateWristYawPlus15Deg() {
        pinpointerSensors.vibrateRotaryTick()
        val next = headingRadProvider() + (15.0 * PI / 180.0).toFloat()
        imuTracker.setManualHeadingRad(next)
    }

    fun setForceWifiAwake(enabled: Boolean) {
        pinpointerSensors.vibrateRotaryTick()
        prefs.edit().putBoolean(KEY_FORCE_WIFI, enabled).apply()
        wifiScanner.setForceWifiAwake(enabled)
        _uiState.update {
            it.copy(
                forceWifiAwake = enabled,
                isWifiScanThrottled = wifiScanner.isSystemScanThrottleEnabled,
                isWifiRadioActive = wifiScanner.isWifiRadioActive
            )
        }
    }

    fun cycleLanguageMode() {
        val next = _uiState.value.languageMode.next()
        pinpointerSensors.vibrateRotaryTick()
        prefs.edit().putString(KEY_LANG, next.code).apply()
        _uiState.update { it.copy(languageMode = next) }
    }

    fun setSonarSpeakerEnabled(enabled: Boolean) {
        pinpointerSensors.vibrateRotaryTick()
        prefs.edit().putBoolean(KEY_SONAR_AUDIO, enabled).apply()
        pinpointerSensors.sonarAudio.isEnabled = enabled
        _uiState.update { it.copy(isSonarSpeakerEnabled = enabled) }
    }

    fun setAnchor2RxEnabled(enabled: Boolean) {
        pinpointerSensors.vibrateCrispClick(180)
        if (enabled) {
            AnchorService.startFromForeground(appContext, _uiState.value.languageMode)
        } else {
            AnchorService.stop(appContext)
        }
        _uiState.update { it.copy(isAnchor2RxEnabled = enabled) }
    }

    fun clearRadarMemory() {
        pinpointerSensors.vibrateCrispClick(180)
        baselineIds = emptySet()
        activeCalibrator = null
        rfIngestionScope.launch {
            spatialEngine.clearAll()
        }
        _uiState.update {
            it.copy(
                targets = emptyList(),
                lockedTargetId = null,
                inspectedTargetId = null,
                inspectedDetail = null,
                isBaselineActive = false,
                baselineSuppressedCount = 0,
                bodyShadowSnapshot = null
            )
        }
    }

    fun release() {
        onForegroundStop()
        AnchorService.stop(appContext)
        pinpointerSensors.releaseAll()
        mainScope.cancel()
        rfIngestionScope.cancel()
    }

    private fun startSimulationLoop() {
        if (simLoopJob?.isActive == true) return
        simLoopJob = rfIngestionScope.launch {
            while (isActive && _uiState.value.isSimulationMode) {
                val nowMs = System.currentTimeMillis()
                val shadowActive = activeCalibrator != null
                simulationEngine.tick(nowMs = nowMs, bodyShadowActive = shadowActive)

                val cal = activeCalibrator
                if (cal != null) {
                    val t = spatialEngine.getTarget(cal.targetId, nowMs)
                    if (t != null) {
                        recordCalibrationSample(cal.targetId, t.rawRssiDbm)
                    }
                }
                delay(420L)
            }
        }
    }

    private fun startSnapshotLoop() {
        if (snapshotLoopJob?.isActive == true) return
        snapshotLoopJob = mainScope.launch {
            var lastRateMs = System.currentTimeMillis()
            var pps = 0
            while (isActive && foregroundActive) {
                val nowMs = System.currentTimeMillis()
                val elapsed = nowMs - lastRateMs
                if (elapsed >= 1_000L) {
                    val count = bleScanner.drainPacketCount() + wifiScanner.drainPacketCount()
                    pps = if (_uiState.value.isSimulationMode) 16 else ((count * 1000L) / elapsed).toInt()
                    lastRateMs = nowMs
                }

                val stateSnap = _uiState.value
                val lockedId = stateSnap.lockedTargetId
                val inspectedId = stateSnap.inspectedTargetId

                spatialEngine.pruneStaleTargets(nowMs = nowMs, lockedTargetId = lockedId)
                val allItems = spatialEngine.snapshotUiItems(nowMs)
                val pose = spatialEngine.getObserverPose()
                val detail = if (inspectedId != null) spatialEngine.getTarget(inspectedId, nowMs) else null

                val suppressedSet = baselineIds
                var suppressedHit = 0
                val filtered = ArrayList<TargetUiItem>(allItems.size)
                for (item in allItems) {
                    if (stateSnap.isBaselineActive && item.id in suppressedSet && item.id != lockedId) {
                        suppressedHit++
                        continue
                    }
                    if (!stateSnap.bandFilter.matches(item) && item.id != lockedId) {
                        continue
                    }
                    filtered.add(item)
                }

                filtered.sortWith(
                    compareBy<TargetUiItem> { t ->
                        when {
                            t.id == lockedId -> 0
                            t.ecosystem == EcosystemType.OPEN_DRONE_ID || t.isSuspiciousTracker -> 1
                            t.status == TargetStatus.ACTIVE -> 2
                            else -> 3
                        }
                    }.thenBy { it.distanceM }
                )

                val lockedTarget = if (lockedId != null) {
                    allItems.firstOrNull { it.id == lockedId }
                } else {
                    null
                }
                if (lockedTarget != null && stateSnap.activeTab != WatchScreenTab.PINPOINTER) {
                    pinpointerSensors.updateRfGeigerLock(true, lockedTarget.filteredRssiDbm)
                } else {
                    pinpointerSensors.updateRfGeigerLock(false, -100f)
                }

                _uiState.update { prev ->
                    prev.copy(
                        targets = filtered,
                        inspectedDetail = detail,
                        observerPose = pose,
                        packetsPerSec = pps,
                        baselineSuppressedCount = if (prev.isBaselineActive) maxOf(suppressedHit, suppressedSet.size) else 0,
                        isWifiScanThrottled = wifiScanner.isSystemScanThrottleEnabled,
                        isWifiRadioActive = wifiScanner.isWifiRadioActive
                    )
                }

                delay(250L)
            }
        }
    }

    private fun recordCalibrationSample(targetId: String, rssiDbm: Int) {
        val cal = activeCalibrator ?: return
        if (cal.targetId != targetId) return
        val heading = headingRadProvider()
        val snap = cal.addSample(observerHeadingRad = heading, rssiDbm = rssiDbm.toFloat())
        if (snap.isFullCircle && snap.latestResult != null) {
            activeCalibrator = null
            pinpointerSensors.vibrateCrispClick(240)
            spatialEngine.applyBodyShadowResult(snap.latestResult!!)
            _uiState.update { it.copy(bodyShadowSnapshot = null) }
        } else {
            _uiState.update { it.copy(bodyShadowSnapshot = snap) }
        }
    }
}
