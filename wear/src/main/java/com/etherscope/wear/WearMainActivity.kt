package com.etherscope.wear

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.wear.compose.material.MaterialTheme
import com.etherscope.wear.sensors.WearPinpointerSensors
import com.etherscope.wear.sensors.WearPinpointerState
import kotlin.math.abs

class WearMainActivity : ComponentActivity() {

    private lateinit var engine: WearRadarEngine

    private val startupPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        engine.refreshPermissions()
    }

    // Strictly On-Demand RECORD_AUDIO launcher — invoked ONLY when enabling US/Piezo Mic on Screen 3
    private val onDemandMicPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            engine.pinpointerSensors.setUltrasonicMicEnabled(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        engine = WearRadarEngine(applicationContext)

        setContent {
            val uiState by engine.uiState.collectAsState()
            val pinpointerState by engine.pinpointerState.collectAsState()
            val anchorStats by engine.anchorRuntimeStats.collectAsState()

            ProvideWearLocale(languageMode = uiState.languageMode) {
                MaterialTheme {
                    WearWatchfaceRoot(
                        uiState = uiState,
                        pinpointerState = pinpointerState,
                        anchorStats = anchorStats,
                        engine = engine,
                        onRequestRfPermissions = {
                            startupPermissionsLauncher.launch(WearRadarEngine.requiredStartupPermissions())
                        },
                        onRequestMicAndEnable = {
                            if (WearPinpointerSensors.hasRecordAudioPermission(this@WearMainActivity)) {
                                engine.pinpointerSensors.setUltrasonicMicEnabled(true)
                            } else {
                                onDemandMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        engine.onForegroundStart()
    }

    override fun onStop() {
        engine.onForegroundStop()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            engine.release()
        }
        super.onDestroy()
    }
}

@Composable
private fun WearWatchfaceRoot(
    uiState: StandaloneWatchUiState,
    pinpointerState: WearPinpointerState,
    anchorStats: AnchorRuntimeStats,
    engine: WearRadarEngine,
    onRequestRfPermissions: () -> Unit,
    onRequestMicAndEnable: () -> Unit
) {
    // 1. Round Startup Permissions Screen
    if (!uiState.hasRfPermissions && !uiState.isSimulationMode) {
        WearPermissionOnboardingScreen(
            languageMode = uiState.languageMode,
            onRequestPermissions = onRequestRfPermissions,
            onEnterSimulationMode = { engine.setSimulationMode(true) },
            onCycleLanguage = { engine.cycleLanguageMode() }
        )
        return
    }

    // 2. Full-Bezel Radial Geiger Target Inspector
    val inspectedId = uiState.inspectedTargetId
    val inspectedItem = if (inspectedId != null) {
        uiState.targets.firstOrNull { it.id == inspectedId }
    } else {
        null
    }
    if (inspectedItem != null) {
        WearTargetDetail(
            item = inspectedItem,
            detail = uiState.inspectedDetail,
            observerPose = uiState.observerPose,
            headingRadProvider = engine.headingRadProvider,
            isGeigerLocked = (uiState.lockedTargetId == inspectedItem.id),
            bodyShadowSnapshot = uiState.bodyShadowSnapshot,
            onBack = { engine.closeTargetInspector() },
            onToggleGeigerLock = { engine.toggleGeigerLock(inspectedItem.id) },
            onStartBodyShadow = { engine.startBodyShadowCalibration(inspectedItem.id) },
            onStopBodyShadow = { apply -> engine.stopBodyShadowCalibration(apply) }
        )
        return
    }

    // Back gesture from Secondary Screens (List / Probe / Settings) returns to Full-Screen Radar
    BackHandler(enabled = uiState.activeTab != WatchScreenTab.RADAR) {
        engine.selectTab(WatchScreenTab.RADAR)
    }

    // Horizontal swipe on Secondary Screens (disabled on Radar so target taps have 100% precision)
    val secondarySwipeModifier = if (uiState.activeTab != WatchScreenTab.RADAR) {
        Modifier.pointerInput(uiState.activeTab) {
            var startX = 0f
            var accumDx = 0f
            detectHorizontalDragGestures(
                onDragStart = { offset ->
                    startX = offset.x
                    accumDx = 0f
                },
                onDragEnd = {
                    val isEdgeBackSwipe = startX < size.width * 0.16f && accumDx > 0f
                    if (!isEdgeBackSwipe && abs(accumDx) > size.width * 0.24f) {
                        if (accumDx < 0f) engine.stepTab(+1) else engine.stepTab(-1)
                    }
                },
                onHorizontalDrag = { _, dragAmount ->
                    accumDx += dragAmount
                }
            )
        }
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .then(secondarySwipeModifier)
    ) {
        when (uiState.activeTab) {
            WatchScreenTab.RADAR -> WearRadarScreen(
                uiState = uiState,
                headingRadProvider = engine.headingRadProvider,
                rotaryProgressProvider = engine.rotaryProgressProvider,
                onUpdateRotaryThresholdPx = engine::updateRotaryThresholdPx,
                onRotaryDelta = engine::onRotaryCrownDelta,
                onCycleScaleTap = engine::cycleScaleTap,
                onToggleHeartbeatMode = engine::toggleHeartbeatSonarMode,
                onCycleBandFilter = engine::cycleBandFilter,
                onToggleCleanAir = engine::toggleCleanAirBaseline,
                onSelectTab = engine::selectTab,
                onBlipTapped = engine::onRadarBlipTapped,
                onPlaySweepAudio = { engine.pinpointerSensors.sonarAudio.playSweepPulse() },
                onPlayTargetPingAudio = { dist, maxR, deg ->
                    engine.pinpointerSensors.sonarAudio.playTargetPing(dist, maxR, deg)
                }
            )

            WatchScreenTab.TARGETS -> WearListScreen(
                targets = uiState.targets,
                lockedTargetId = uiState.lockedTargetId,
                onSelectTarget = { id -> engine.openTargetInspector(id, alsoLockGeiger = true) },
                onReturnToRadar = { engine.selectTab(WatchScreenTab.RADAR) }
            )

            WatchScreenTab.PINPOINTER -> WearPinpointerScreen(
                pinpointerSensors = engine.pinpointerSensors,
                state = pinpointerState,
                onRequestMicPermissionAndEnable = onRequestMicAndEnable,
                onReturnToRadar = { engine.selectTab(WatchScreenTab.RADAR) }
            )

            WatchScreenTab.SETTINGS -> WearSettingsScreen(
                uiState = uiState,
                anchorStats = anchorStats,
                onToggleForceWifi = engine::setForceWifiAwake,
                onCycleLanguage = engine::cycleLanguageMode,
                onToggleSimulation = engine::setSimulationMode,
                onSimStep = engine::simulateWristStep,
                onSimTurn15 = engine::simulateWristYawPlus15Deg,
                onToggleSonarAudio = engine::setSonarSpeakerEnabled,
                onToggleAnchor2Rx = engine::setAnchor2RxEnabled,
                onRequestPermissions = onRequestRfPermissions,
                onClearRadarMemory = engine::clearRadarMemory,
                onReturnToRadar = { engine.selectTab(WatchScreenTab.RADAR) }
            )
        }
    }
}
