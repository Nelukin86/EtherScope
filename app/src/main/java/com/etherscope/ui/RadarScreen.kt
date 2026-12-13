@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.etherscope.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.etherscope.R
import com.etherscope.core.AnchorNodeState
import com.etherscope.core.ElevationTier
import com.etherscope.core.TargetStatus
import com.etherscope.core.TargetUiItem
import com.etherscope.core.WallObstacleType
import com.etherscope.sensors.PermissionHelper
import java.util.Locale

@Composable
fun EtherScopeRootScreen(
    state: RadarUiState,
    viewModel: RadarViewModel
) {
    val context = LocalContext.current
    val localView = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isFullRadar = state.isRadarFullscreen &&
        state.displayMode == DisplayMode.RADAR &&
        (state.hasPermissions || state.simulationMode)

    BackHandler(enabled = isFullRadar) {
        viewModel.setRadarFullscreen(false)
    }

    DisposableEffect(localView, isFullRadar) {
        if (isFullRadar) {
            localView.keepScreenOn = true
        }
        onDispose {}
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshWifiThrottleState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.onPermissionsResult()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = if (isFullRadar) WindowInsets(0, 0, 0, 0) else WindowInsets.systemBars,
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            AnimatedVisibility(
                visible = (state.hasPermissions || state.simulationMode) && !isFullRadar,
                enter = fadeIn(tween(220)) + expandVertically(tween(240)),
                exit = fadeOut(tween(170)) + shrinkVertically(tween(220))
            ) {
                EtherScopeTopBar(
                    simulationMode = state.simulationMode,
                    isHeartbeatMode = state.isHeartbeatMode,
                    isBaselineActive = state.isBaselineFilterActive,
                    onLongPressTitle = viewModel::toggleHeartbeatModeFromEasterEgg,
                    onToggleBaseline = viewModel::toggleBaselineFilter,
                    onToggleSimulation = { viewModel.setSimulationMode(!state.simulationMode) },
                    onResetCoordinates = viewModel::resetCoordinates,
                    onOpenSettings = { viewModel.setShowSettingsDialog(true) }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (isFullRadar) PaddingValues(0.dp) else innerPadding)
        ) {
            if (!state.hasPermissions && !state.simulationMode) {
                PermissionsOnboardingScreen(
                    onRequestPermissions = {
                        permissionLauncher.launch(PermissionHelper.allRequestedPermissions().toTypedArray())
                    },
                    onEnterSimulationMode = {
                        viewModel.setSimulationMode(true)
                    }
                )
            } else {
                val outerRadarHorizPad by animateDpAsState(
                    targetValue = if (isFullRadar) 0.dp else 16.dp,
                    animationSpec = tween(durationMillis = 250),
                    label = "outerRadarHorizPad"
                )
                val outerRadarBottomPad by animateDpAsState(
                    targetValue = if (isFullRadar) 0.dp else 10.dp,
                    animationSpec = tween(durationMillis = 250),
                    label = "outerRadarBottomPad"
                )

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(if (isFullRadar) 0.dp else 8.dp)
                ) {
                    // Upper non-fullscreen chrome (Telemetry, Alerts, Mode Selector, Band Chips, Sim Controls)
                    AnimatedVisibility(
                        visible = !isFullRadar,
                        enter = fadeIn(tween(220)) + expandVertically(tween(240)),
                        exit = fadeOut(tween(170)) + shrinkVertically(tween(220))
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // 1. Tonal Telemetry Summary Cards
                            TelemetrySummaryRow(
                                activeTargetsCount = state.filteredTargets.size,
                                packetsPerSec = state.packetsPerSec,
                                stepCount = state.observerPose.stepCount,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )

                            // 1b. Suspicious Tracker Warning Banner (AirTag / SmartTag / Tile < 5m for > 2 min)
                            val trackers = state.suspiciousTrackers
                            if (trackers.isNotEmpty()) {
                                val primaryTracker = trackers.first()
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { viewModel.selectTarget(primaryTracker.id) },
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.WarningAmber,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(
                                                R.string.tracker_alert_banner,
                                                primaryTracker.displayName
                                            ),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            // 1c. Clean Air / Baseline Filter Active Strip
                            if (state.isBaselineFilterActive) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Shield,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(
                                                    R.string.baseline_banner_active,
                                                    state.hiddenBaselineCount
                                                ),
                                                style = MaterialTheme.typography.labelMedium.tabular(),
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        TextButton(
                                            onClick = viewModel::toggleBaselineFilter,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.baseline_reset_action),
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        }
                                    }
                                }
                            }

                            // 2. 5-Mode Material 3 Selector: Radar / AR Cam / Pinpointer / List / Spectrum
                            ModeSelectorRow(
                                activeMode = state.displayMode,
                                listCount = state.filteredTargets.size,
                                onSelectMode = viewModel::setDisplayMode
                            )

                            // 3. Band Filter Chips + 2-RX Anchor Chip (shown in Radar, AR, and List modes)
                            if (state.displayMode != DisplayMode.SPECTRUM && state.displayMode != DisplayMode.PINPOINTER) {
                                BandFilterLazyRow(
                                    state = state,
                                    onSelectFilter = viewModel::setBandFilter,
                                    onOpenAnchorWatch = { viewModel.setShowAnchorDialog(true) }
                                )
                            }

                            // 4. Simulation Desk Controls Card
                            if (state.simulationMode &&
                                state.displayMode != DisplayMode.SPECTRUM &&
                                state.displayMode != DisplayMode.PINPOINTER
                            ) {
                                SimulationControlsCard(
                                    poseX = state.observerPose.x,
                                    poseY = state.observerPose.y,
                                    poseZ = state.observerPose.z,
                                    compassDegInt = state.simCompassDegInt,
                                    onStepClick = viewModel::simulateStep,
                                    onRotateClick = { viewModel.simulateRotateClockwise(15f) },
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }

                    // 5. Main Content Area: Radar / AR / Pinpointer / Searchable List / Wi-Fi Spectrum
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        when (state.displayMode) {
                            DisplayMode.RADAR -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = outerRadarHorizPad)
                                        .padding(bottom = outerRadarBottomPad),
                                    verticalArrangement = Arrangement.spacedBy(if (isFullRadar) 0.dp else 10.dp)
                                ) {
                                    RadarViewportSection(
                                        targets = state.filteredTargets,
                                        observerPose = state.observerPose,
                                        headingRadProvider = viewModel.headingRadProvider,
                                        compassDegProvider = viewModel.compassDegProvider,
                                        inspectedParticles = state.inspectedParticles,
                                        maxRangeM = state.radarMaxRangeM,
                                        isHeadUp = state.isHeadUp,
                                        isHeartbeatMode = state.isHeartbeatMode,
                                        isSonarAudioMuted = state.isSonarAudioMuted,
                                        selectedTargetId = state.selectedTargetId,
                                        geigerTargetId = state.geigerTargetId,
                                        anchorState = state.anchorState,
                                        isFullscreen = isFullRadar,
                                        activeTargetsCount = state.filteredTargets.size,
                                        packetsPerSec = state.packetsPerSec,
                                        stepCount = state.observerPose.stepCount,
                                        isBaselineActive = state.isBaselineFilterActive,
                                        bandFilter = state.bandFilter,
                                        countForBandFilter = { f -> state.countForFilter(f) },
                                        onSelectMaxRange = viewModel::setRadarMaxRange,
                                        onToggleHeadUp = viewModel::setHeadUpMode,
                                        onToggleSonarMute = viewModel::toggleSonarAudioMute,
                                        onToggleFullscreen = viewModel::toggleRadarFullscreen,
                                        onToggleHeartbeatMode = viewModel::toggleHeartbeatModeFromEasterEgg,
                                        onToggleBaseline = viewModel::toggleBaselineFilter,
                                        onSelectBandFilter = viewModel::setBandFilter,
                                        onSonarSweepStart = viewModel::onSonarSweepStarted,
                                        onSonarTargetHit = viewModel::onSonarTargetHit,
                                        onSelectTarget = viewModel::selectTarget,
                                        modifier = Modifier.weight(1f)
                                    )

                                    AnimatedVisibility(
                                        visible = !isFullRadar && state.previewTargets.isNotEmpty(),
                                        enter = fadeIn(tween(220)) + expandVertically(tween(240)),
                                        exit = fadeOut(tween(160)) + shrinkVertically(tween(200))
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            state.previewTargets.forEach { target ->
                                                TargetDeviceCard(
                                                    target = target,
                                                    isSelected = target.id == state.selectedTargetId,
                                                    isLocked = target.id == state.geigerTargetId,
                                                    onClick = { viewModel.selectTarget(target.id) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            DisplayMode.AR -> {
                                ArViewfinderSection(
                                    targets = state.filteredTargets,
                                    poseProvider = viewModel.livePoseProvider,
                                    simulationMode = state.simulationMode,
                                    selectedTargetId = state.selectedTargetId,
                                    geigerTargetId = state.geigerTargetId,
                                    onStartArTracking = viewModel::startArTracking,
                                    onStopArTracking = viewModel::stopArTracking,
                                    onSelectTarget = viewModel::selectTarget,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = 10.dp)
                                )
                            }

                            DisplayMode.PINPOINTER -> {
                                PinpointerSection(
                                    focusedTarget = state.pinpointerTarget,
                                    magneticState = state.magneticState,
                                    acousticState = state.acousticState,
                                    onStartMagnetic = viewModel::startMagneticPinpointer,
                                    onStopPinpointer = viewModel::stopPinpointerSensors,
                                    onCalibrateMagneticTare = viewModel::calibrateMagneticTare,
                                    onSetAcousticEnabled = viewModel::setAcousticTdoaEnabled,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            DisplayMode.TABLE -> {
                                TargetDeviceListSection(
                                    targets = state.listTargets,
                                    hasAnyDiscovered = state.allTargets.isNotEmpty(),
                                    searchQuery = state.searchQuery,
                                    sortMode = state.listSortMode,
                                    onlyInScale = state.onlyInScale,
                                    selectedTargetId = state.selectedTargetId,
                                    geigerTargetId = state.geigerTargetId,
                                    onSearchQueryChange = viewModel::setSearchQuery,
                                    onSelectSortMode = viewModel::setListSortMode,
                                    onToggleOnlyInScale = viewModel::setOnlyInScale,
                                    onQuickExportJson = { viewModel.exportSnapshot(context, ExportFormat.JSON) },
                                    onSelectTarget = viewModel::selectTarget
                                )
                            }

                            DisplayMode.SPECTRUM -> {
                                WifiSpectrumAnalyzerSection(
                                    allTargets = state.allTargets
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Isolated heavy detail StateFlow — collected ONLY here so main list/radar never sees rawBytes/rssiHistory!
    val selectedDetail by viewModel.selectedTargetDetail.collectAsState()
    selectedDetail?.let { detail ->
        val selected = detail.target
        TargetDetailBottomSheet(
            target = selected,
            isGeigerLocked = detail.isGeigerLocked,
            geigerPulseHz = detail.geigerPulseHz,
            bodyShadowSnapshot = detail.bodyShadowSnapshot,
            observerHeadingRadProvider = viewModel.headingRadProvider,
            onToggleGeiger = { viewModel.toggleGeigerMode(selected.id) },
            onStartBodyShadow = { viewModel.startBodyShadowCalibration(selected.id) },
            onApplyBodyShadow = viewModel::applyAndFinishBodyShadowCalibration,
            onCancelBodyShadow = viewModel::stopBodyShadowCalibration,
            onOpenPinpointer = { viewModel.openPinpointerForTarget(selected.id) },
            onDismiss = { viewModel.selectTarget(null) }
        )
    }

    if (state.showAnchorDialog) {
        AnchorWatchDialog(
            anchorState = state.anchorState,
            onDropAnchor = viewModel::dropAnchorHere,
            onClearAnchor = viewModel::clearAnchor,
            onSetUdpBroadcast = viewModel::setUdpAnchorBroadcasterEnabled,
            onDismiss = { viewModel.setShowAnchorDialog(false) }
        )
    }

    if (state.showSettingsDialog) {
        SettingsDialog(
            appLanguage = state.appLanguage,
            useDynamicColor = state.useDynamicColor,
            isHeartbeatMode = state.isHeartbeatMode,
            pathLossN = state.pathLossN,
            simulationMode = state.simulationMode,
            wifiThrottleState = state.wifiThrottleState,
            isRttSupported = state.isRttSupported,
            onSelectLanguage = viewModel::setAppLanguage,
            onToggleDynamicColor = viewModel::setUseDynamicColor,
            onToggleHeartbeatMode = { viewModel.setHeartbeatMode(it) },
            onPathLossChange = viewModel::setPathLossExponent,
            onToggleSimulation = viewModel::setSimulationMode,
            onToggleWifiUnthrottled = viewModel::setWifiUnthrottledMode,
            onOpenShizukuManager = viewModel::openShizukuManager,
            onExportSnapshot = { fmt -> viewModel.exportSnapshot(context, fmt) },
            onDismiss = { viewModel.setShowSettingsDialog(false) }
        )
    }
}

@Composable
private fun EtherScopeTopBar(
    simulationMode: Boolean,
    isHeartbeatMode: Boolean,
    isBaselineActive: Boolean,
    onLongPressTitle: () -> Unit,
    onToggleBaseline: () -> Unit,
    onToggleSimulation: () -> Unit,
    onResetCoordinates: () -> Unit,
    onOpenSettings: () -> Unit
) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface
        ),
        title = {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .combinedClickable(
                        onClick = {},
                        onLongClick = onLongPressTitle
                    )
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Radar,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = if (isHeartbeatMode) Color(0xFF38BDF8) else MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            lineHeight = 22.sp
                        ),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    when {
                        isHeartbeatMode && simulationMode -> Text(
                            text = stringResource(R.string.subtitle_sonar_sim),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF7DD3FC),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        isHeartbeatMode -> Text(
                            text = stringResource(R.string.subtitle_sonar),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF7DD3FC),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        simulationMode -> Text(
                            text = stringResource(R.string.subtitle_sim_active),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        actions = {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                Row(
                    modifier = Modifier.padding(end = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconToggleButton(
                        checked = isBaselineActive,
                        onCheckedChange = { onToggleBaseline() },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = stringResource(R.string.cd_baseline_filter),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    FilledTonalIconToggleButton(
                        checked = simulationMode,
                        onCheckedChange = { onToggleSimulation() },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Science,
                            contentDescription = stringResource(R.string.cd_simulation_mode),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onResetCoordinates,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = stringResource(R.string.cd_reset_origin),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.cd_settings),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun TelemetrySummaryRow(
    activeTargetsCount: Int,
    packetsPerSec: Int,
    stepCount: Int,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TelemetryStatCard(
            label = stringResource(R.string.telemetry_sources),
            value = "$activeTargetsCount",
            accent = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        TelemetryStatCard(
            label = stringResource(R.string.telemetry_air_rate),
            value = "$packetsPerSec",
            accent = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.weight(1f)
        )
        TelemetryStatCard(
            label = stringResource(R.string.telemetry_pdr_steps),
            value = "$stepCount",
            accent = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun TelemetryStatCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.tabular(),
                color = accent,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun BandFilterLazyRow(
    state: RadarUiState,
    onSelectFilter: (BandFilter) -> Unit,
    onOpenAnchorWatch: () -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(BandFilter.entries) { filter ->
            val isSelected = state.bandFilter == filter
            val count = state.countForFilter(filter)
            val isWifiTurboBadgeVisible = !state.wifiThrottleState.isSystemThrottleEnabled &&
                (filter == BandFilter.WIFI_24 || filter == BandFilter.WIFI_5_6)

            FilterChip(
                selected = isSelected,
                onClick = { onSelectFilter(filter) },
                leadingIcon = if (isSelected) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    null
                },
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = filter.localizedTitle(),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (isWifiTurboBadgeVisible) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = stringResource(R.string.wifi_badge_turbo),
                                tint = RadarBandColors.SignalGood,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Surface(
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = "$count",
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp)
            )
        }

        item {
            FilterChip(
                selected = state.anchorState.isPlaced,
                onClick = onOpenAnchorWatch,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Watch,
                        contentDescription = stringResource(R.string.cd_anchor_watch),
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.chip_2rx_anchor),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}

@Composable
private fun ModeSelectorRow(
    activeMode: DisplayMode,
    listCount: Int,
    onSelectMode: (DisplayMode) -> Unit
) {
    val entries = listOf(
        Triple(DisplayMode.RADAR, Icons.Rounded.Radar, stringResource(R.string.mode_radar)),
        Triple(DisplayMode.AR, Icons.Rounded.ViewInAr, stringResource(R.string.mode_ar)),
        Triple(DisplayMode.PINPOINTER, Icons.Rounded.TrackChanges, stringResource(R.string.mode_pinpointer)),
        Triple(
            DisplayMode.TABLE,
            Icons.AutoMirrored.Rounded.FormatListBulleted,
            stringResource(R.string.mode_list_count, listCount)
        ),
        Triple(DisplayMode.SPECTRUM, Icons.Rounded.Equalizer, stringResource(R.string.mode_spectrum))
    )

    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(entries) { (mode, icon, label) ->
            val selected = activeMode == mode
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelectMode(mode) },
                color = if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    }
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun AnchorWatchDialog(
    anchorState: AnchorNodeState,
    onDropAnchor: () -> Unit,
    onClearAnchor: () -> Unit,
    onSetUdpBroadcast: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Watch,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = stringResource(R.string.anchor_dialog_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.anchor_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (anchorState.isPlaced) {
                                stringResource(
                                    R.string.anchor_status_active,
                                    anchorState.x,
                                    anchorState.y,
                                    anchorState.z
                                )
                            } else {
                                stringResource(R.string.anchor_status_idle)
                            },
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            color = if (anchorState.isPlaced) {
                                RadarBandColors.SignalGood
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        Text(
                            text = stringResource(
                                R.string.anchor_watch_connected_format,
                                anchorState.connectedWatchNodes,
                                anchorState.peerPacketsReceived
                            ),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onDropAnchor,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.anchor_btn_drop),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (anchorState.isPlaced) {
                        OutlinedButton(
                            onClick = onClearAnchor,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.anchor_btn_clear),
                                maxLines = 1
                            )
                        }
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = stringResource(R.string.anchor_udp_sender_title),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = stringResource(R.string.anchor_udp_sender_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = anchorState.udpBroadcastEnabled,
                            onCheckedChange = onSetUdpBroadcast
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_done))
            }
        }
    )
}

@Composable
private fun SimulationControlsCard(
    poseX: Float,
    poseY: Float,
    poseZ: Float,
    compassDegInt: Int,
    onStepClick: () -> Unit,
    onRotateClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = stringResource(
                        R.string.sim_pose_format,
                        poseX,
                        poseY,
                        poseZ,
                        compassDegInt
                    ),
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.sim_hint_targets),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onStepClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.DirectionsWalk,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.sim_btn_step),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }

                FilledTonalButton(
                    onClick = onRotateClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.RotateRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.sim_btn_rotate_15),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun TargetDeviceListSection(
    targets: List<TargetUiItem>,
    hasAnyDiscovered: Boolean,
    searchQuery: String,
    sortMode: ListSortMode,
    onlyInScale: Boolean,
    selectedTargetId: String?,
    geigerTargetId: String?,
    onSearchQueryChange: (String) -> Unit,
    onSelectSortMode: (ListSortMode) -> Unit,
    onToggleOnlyInScale: (Boolean) -> Unit,
    onQuickExportJson: () -> Unit,
    onSelectTarget: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Search bar + Quick Export button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                placeholder = {
                    Text(
                        text = stringResource(R.string.list_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else {
                    null
                }
            )

            FilledTonalIconButton(
                onClick = onQuickExportJson,
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = stringResource(R.string.settings_export_title)
                )
            }
        }

        // Sort & In-Scale Filter Chips
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item {
                val selected = sortMode == ListSortMode.DISTANCE
                FilterChip(
                    selected = selected,
                    onClick = { onSelectSortMode(ListSortMode.DISTANCE) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    label = {
                        Text(
                            text = stringResource(R.string.list_sort_distance),
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    shape = RoundedCornerShape(12.dp)
                )
            }

            item {
                val selected = sortMode == ListSortMode.SIGNAL_DBM
                FilterChip(
                    selected = selected,
                    onClick = { onSelectSortMode(ListSortMode.SIGNAL_DBM) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    label = {
                        Text(
                            text = stringResource(R.string.list_sort_signal),
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    shape = RoundedCornerShape(12.dp)
                )
            }

            item {
                FilterChip(
                    selected = onlyInScale,
                    onClick = { onToggleOnlyInScale(!onlyInScale) },
                    leadingIcon = if (onlyInScale) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    label = {
                        Text(
                            text = stringResource(R.string.list_filter_in_scale),
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    shape = RoundedCornerShape(12.dp)
                )
            }
        }

        if (targets.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = if (hasAnyDiscovered) {
                            stringResource(R.string.list_empty_filtered)
                        } else {
                            stringResource(R.string.list_empty_scanning)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = targets,
                    key = { it.id },
                    contentType = { it.band }
                ) { target ->
                    TargetDeviceCard(
                        target = target,
                        isSelected = target.id == selectedTargetId,
                        isLocked = target.id == geigerTargetId,
                        onClick = { onSelectTarget(target.id) }
                    )
                }
            }
        }
    }
}

@Composable
fun TargetDeviceCard(
    target: TargetUiItem,
    isSelected: Boolean,
    isLocked: Boolean,
    onClick: () -> Unit
) {
    val bandColor = RadarBandColors.colorForBand(target.band, isLocked = false)
    val icon = RadarBandColors.iconForDevice(target.ecosystem, target.band)
    val isCoasting = target.status == TargetStatus.COASTING
    val contentAlpha = if (isCoasting) 0.65f else 1.0f

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .alpha(contentAlpha),
        color = if (isSelected || isLocked) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = RoundedCornerShape(18.dp),
        border = when {
            target.isSuspiciousTracker -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.error)
            isLocked || isSelected -> BorderStroke(
                width = 1.5.dp,
                color = if (isLocked) RadarBandColors.LockedWhite else MaterialTheme.colorScheme.primary
            )
            else -> null
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.size(44.dp)) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = CircleShape,
                    color = bandColor.copy(alpha = 0.15f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = bandColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(11.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape)
                        .padding(2.dp)
                        .background(bandColor, CircleShape)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val tierPrefix = when (target.elevationTier) {
                    ElevationTier.CEILING_HIGH -> "▲ "
                    ElevationTier.FLOOR_LOW -> "▼ "
                    ElevationTier.DESK_MID -> ""
                }
                Text(
                    text = "$tierPrefix${localizeDisplayName(target.displayName)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = "${target.ecosystem.localizedBadge()} · ${localizeVendorName(target.vendorName)}",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val hasBadges = target.isSuspiciousTracker ||
                    target.wallObstacle != null ||
                    isCoasting ||
                    target.macRotated ||
                    target.is80211mcResponder ||
                    target.rttDistanceM != null

                if (hasBadges) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (target.isSuspiciousTracker) {
                            val mins = (target.closeProximitySec / 60).coerceAtLeast(2)
                            MicroStatusBadge(
                                text = stringResource(R.string.tracker_badge_warning, mins),
                                container = MaterialTheme.colorScheme.errorContainer,
                                content = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        target.wallObstacle?.let { wall ->
                            val (bg, fg) = when (wall) {
                                WallObstacleType.LOS ->
                                    RadarBandColors.SignalGood.copy(alpha = 0.20f) to RadarBandColors.SignalGood
                                WallObstacleType.PARTITION_DOOR ->
                                    MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                                WallObstacleType.ONE_SOLID_WALL ->
                                    MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                                WallObstacleType.MULTI_CONCRETE_WALLS ->
                                    MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                            }
                            MicroStatusBadge(
                                text = wall.localizedLabel(),
                                container = bg,
                                content = fg
                            )
                        }
                        if (isCoasting) {
                            MicroStatusBadge(
                                text = stringResource(R.string.badge_coasting_age, target.ageSec),
                                container = MaterialTheme.colorScheme.surfaceContainerHighest,
                                content = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (target.macRotated) {
                            MicroStatusBadge(
                                text = stringResource(R.string.badge_mac_rotated),
                                container = MaterialTheme.colorScheme.tertiaryContainer,
                                content = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        if (target.is80211mcResponder || target.rttDistanceM != null) {
                            MicroStatusBadge(
                                text = stringResource(R.string.badge_rtt),
                                container = MaterialTheme.colorScheme.primaryContainer,
                                content = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Surface(
                    color = if (isLocked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = stringResource(
                            R.string.distance_with_std_format,
                            target.distanceM,
                            target.confidenceRadiusM
                        ),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = if (isLocked) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    SignalBarsIndicator(
                        rssiDbm = target.filteredRssiDbm,
                        activeColor = bandColor
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.0f", target.filteredRssiDbm)} dBm",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun MicroStatusBadge(
    text: String,
    container: Color,
    content: Color
) {
    Surface(
        color = container,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = content,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun SignalBarsIndicator(
    rssiDbm: Float,
    activeColor: Color
) {
    val activeBars = when {
        rssiDbm >= -58f -> 4
        rssiDbm >= -70f -> 3
        rssiDbm >= -82f -> 2
        else -> 1
    }
    val inactiveColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.height(12.dp)
    ) {
        for (bar in 1..4) {
            val barHeight = (3 + bar * 2.2f).dp
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(barHeight)
                    .background(
                        color = if (bar <= activeBars) activeColor else inactiveColor,
                        shape = RoundedCornerShape(1.5.dp)
                    )
            )
        }
    }
}

@Composable
private fun PermissionsOnboardingScreen(
    onRequestPermissions: () -> Unit,
    onEnterSimulationMode: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            modifier = Modifier.size(72.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Radar,
                    contentDescription = null,
                    modifier = Modifier.size(38.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.onboarding_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(24.dp))

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(24.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.onboarding_perm_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.onboarding_perm_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onRequestPermissions,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Text(
                text = stringResource(R.string.onboarding_grant_btn),
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedButton(
            onClick = onEnterSimulationMode,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Science,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.onboarding_sim_btn))
        }
    }
}
