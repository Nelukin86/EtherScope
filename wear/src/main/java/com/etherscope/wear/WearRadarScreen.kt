package com.etherscope.wear

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import com.etherscope.core.EcosystemType
import com.etherscope.core.ElevationTier
import com.etherscope.core.ObserverPose
import com.etherscope.core.TargetStatus
import com.etherscope.core.TargetUiItem
import com.etherscope.core.WallObstacleType
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private data class WatchBlipHitTarget(
    val id: String,
    val x: Float,
    val y: Float
)

private enum class PolarOrbTone {
    NEUTRAL_M3,
    SECONDARY_M3,
    TERTIARY_MINT_M3
}

/**
 * Screen 1 — Unified Material 3 Full-Bezel Watchface Radar (`360°` & `MW2 Sonar 120°`):
 * - Mechanical ratchet `RotaryStepController` (`56.dp` threshold + `200 ms` cooldown + `350 ms` pause reset);
 * - 4-segment right-bezel curved scale indicator (`#26323D` / `#7DD3FC` + live accumulation fill);
 * - Smooth `45°` continuous gradient sweep sector & smartphone-synced band colors;
 * - M3 tonal polar controls (`#1E242B` / `#124B68` / `#0E3F33`) with flat Material vector icons (zero emojis).
 */
@Composable
fun WearRadarScreen(
    uiState: StandaloneWatchUiState,
    headingRadProvider: () -> Float,
    rotaryProgressProvider: () -> Float,
    onUpdateRotaryThresholdPx: (Float) -> Unit,
    onRotaryDelta: (Float, Long) -> Unit,
    onCycleScaleTap: () -> Unit,
    onToggleHeartbeatMode: () -> Unit,
    onCycleBandFilter: () -> Unit,
    onToggleCleanAir: () -> Unit,
    onSelectTab: (WatchScreenTab) -> Unit,
    onBlipTapped: (String) -> Unit,
    onPlaySweepAudio: () -> Unit,
    onPlayTargetPingAudio: (distanceM: Float, maxRangeM: Float, bearingDeg: Float) -> Unit
) {
    val density = LocalDensity.current
    LaunchedEffect(density) {
        onUpdateRotaryThresholdPx(with(density) { 56.dp.toPx() })
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Throwable) {}
    }

    var lastInteractionMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var lastRotaryMs by remember { mutableLongStateOf(0L) }
    var isHudDimmed by remember { mutableStateOf(false) }
    var showRotaryScaleArc by remember { mutableStateOf(false) }

    LaunchedEffect(lastInteractionMs, lastRotaryMs) {
        isHudDimmed = false
        showRotaryScaleArc = (lastRotaryMs > 0L && SystemClock.elapsedRealtime() - lastRotaryMs < 1_900L)
        if (showRotaryScaleArc) {
            delay(1_900L)
            showRotaryScaleArc = false
            delay(2_100L)
        } else {
            delay(4_000L)
        }
        if (SystemClock.elapsedRealtime() - lastInteractionMs >= 3_950L) {
            isHudDimmed = true
        }
    }

    val hudAlpha by animateFloatAsState(
        targetValue = if (isHudDimmed) 0.45f else 1.0f,
        animationSpec = tween(durationMillis = 360),
        label = "watch_hud_alpha"
    )
    val rotaryGaugeAlpha by animateFloatAsState(
        targetValue = if (showRotaryScaleArc) 1.0f else 0f,
        animationSpec = tween(durationMillis = 260),
        label = "watch_rotary_arc_alpha"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "watchface_radar_sweep")
    val sweepProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (uiState.isHeartbeatMode) 2_100 else 3_200,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep_progress"
    )

    val prevSweepRef = remember { mutableFloatStateOf(0f) }
    val pingedInSweep = remember { HashSet<String>() }
    LaunchedEffect(sweepProgress, uiState.isHeartbeatMode, uiState.isSonarSpeakerEnabled) {
        if (!uiState.isHeartbeatMode || !uiState.isSonarSpeakerEnabled) {
            prevSweepRef.floatValue = sweepProgress
            pingedInSweep.clear()
            return@LaunchedEffect
        }
        if (sweepProgress < prevSweepRef.floatValue) {
            pingedInSweep.clear()
            onPlaySweepAudio()
        }
        prevSweepRef.floatValue = sweepProgress

        val waveRangeM = sweepProgress * uiState.scaleM
        val heading = headingRadProvider()
        for (item in uiState.targets) {
            if (item.id in pingedInSweep || item.distanceM > uiState.scaleM * 1.12f) continue
            val relRad = projectWatchRelativeBearingRad(item.estX, item.estY, uiState.observerPose, heading)
            val relDeg = Math.toDegrees(relRad.toDouble()).toFloat()
            if (abs(relDeg) <= 60f && waveRangeM >= item.distanceM) {
                pingedInSweep.add(item.id)
                onPlayTargetPingAudio(item.distanceM, uiState.scaleM, relDeg)
            }
        }
    }

    val hitBoxes = remember { mutableStateListOf<WatchBlipHitTarget>() }
    val currentTargets by rememberUpdatedState(uiState.targets)
    val currentScale by rememberUpdatedState(uiState.scaleM)
    val currentHeartbeat by rememberUpdatedState(uiState.isHeartbeatMode)
    val currentLockedId by rememberUpdatedState(uiState.lockedTargetId)
    val currentPose by rememberUpdatedState(uiState.observerPose)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.pressed }) {
                            lastInteractionMs = SystemClock.elapsedRealtime()
                        }
                    }
                }
            }
            .onRotaryScrollEvent { event ->
                val nowElapsed = SystemClock.elapsedRealtime()
                lastInteractionMs = nowElapsed
                lastRotaryMs = nowElapsed
                val uptime = if (event.uptimeMillis > 0L) event.uptimeMillis else SystemClock.uptimeMillis()
                onRotaryDelta(event.verticalScrollPixels, uptime)
                true
            }
            .focusRequester(focusRequester)
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        lastInteractionMs = SystemClock.elapsedRealtime()
                        onToggleHeartbeatMode()
                    },
                    onTap = { tapOffset ->
                        lastInteractionMs = SystemClock.elapsedRealtime()
                        var bestId: String? = null
                        var bestDist = 22.dp.toPx()
                        for (hb in hitBoxes) {
                            val d = hypot(tapOffset.x - hb.x, tapOffset.y - hb.y)
                            if (d <= bestDist) {
                                bestDist = d
                                bestId = hb.id
                            }
                        }
                        if (bestId != null) {
                            onBlipTapped(bestId!!)
                        }
                    }
                )
            }
    ) {
        // 1. 100% Full-Bezel 60 FPS Radar, M3 Dock Track & 4-Segment Rotary Indicator
        Canvas(modifier = Modifier.fillMaxSize()) {
            val wristHeadingRad = headingRadProvider()
            val rotaryProgress = rotaryProgressProvider()
            hitBoxes.clear()

            if (currentHeartbeat) {
                drawFullBezelMw2Sonar120(
                    targets = currentTargets,
                    observerPose = currentPose,
                    scaleM = currentScale,
                    lockedTargetId = currentLockedId,
                    wristHeadingRad = wristHeadingRad,
                    sweepProgress = sweepProgress,
                    outHitBoxes = hitBoxes
                )
            } else {
                drawFullBezelCircularRadar360(
                    targets = currentTargets,
                    observerPose = currentPose,
                    scaleM = currentScale,
                    lockedTargetId = currentLockedId,
                    wristHeadingRad = wristHeadingRad,
                    sweepProgress = sweepProgress,
                    outHitBoxes = hitBoxes
                )
            }

            // M3 Curved Dock Track (`Color(0xFF14191F).copy(alpha = 0.88f)`)
            val screenR = size.minDimension * 0.5f
            val btnR = (PolarWatchLayout.BUTTON_DIAMETER_DP * 0.5f).dp.toPx()
            val edgeMarginPx = PolarWatchLayout.EDGE_MARGIN_DP.dp.toPx()
            val orbitR = PolarWatchLayout.computeOrbitRadiusPx(screenR, btnR, edgeMarginPx)
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f

            drawArc(
                color = M3SurfaceContainer.copy(alpha = 0.88f * hudAlpha),
                startAngle = PolarWatchLayout.DOCK_ARC_START_DEG,
                sweepAngle = PolarWatchLayout.DOCK_ARC_SWEEP_DEG,
                useCenter = false,
                topLeft = Offset(cx - orbitR, cy - orbitR),
                size = Size(orbitR * 2f, orbitR * 2f),
                style = Stroke(width = 30.dp.toPx(), cap = StrokeCap.Round)
            )
            drawArc(
                color = M3OutlineVariant.copy(alpha = 0.48f * hudAlpha),
                startAngle = PolarWatchLayout.DOCK_ARC_START_DEG,
                sweepAngle = PolarWatchLayout.DOCK_ARC_SWEEP_DEG,
                useCenter = false,
                topLeft = Offset(cx - orbitR, cy - orbitR),
                size = Size(orbitR * 2f, orbitR * 2f),
                style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round)
            )

            // 4-Segment Wear Material 3 Curved Scale Indicator along right bezel (`2m`, `5m`, `15m`, `30m`)
            if (rotaryGaugeAlpha > 0.02f) {
                drawFourSegmentRotaryScaleArc(
                    scaleM = currentScale,
                    accumulatedProgress = rotaryProgress,
                    alpha = rotaryGaugeAlpha
                )
            }
        }

        // 2. Curved 12-o'clock 24h Telemetry (`11:00 • 360° • 28`)
        val clockStr = rememberWatchClockString()
        val modeStr = if (uiState.isHeartbeatMode) {
            stringResource(R.string.wear_mode_mw2)
        } else {
            stringResource(R.string.wear_mode_360)
        }
        val lockedTarget = uiState.targets.firstOrNull { it.id == uiState.lockedTargetId }
        val curvedTelemetryText = buildString {
            append(clockStr)
            append(" • ")
            if (uiState.isSimulationMode) {
                append(stringResource(R.string.wear_sim_badge))
                append(' ')
            }
            if (lockedTarget != null) {
                append(String.format(Locale.US, "⌖%.1fm", lockedTarget.distanceM))
            } else {
                append(modeStr)
            }
            append(" • ")
            append(uiState.targets.size)
        }
        WatchCurvedTopTelemetry(
            text = curvedTelemetryText,
            color = if (lockedTarget != null) BandWifi24Amber else M3OnSurface
        )

        // 3. M3 Tonal Polar Bezel Controls (0% rainbow borders on inactive buttons, 0% emojis!)
        PolarHudOverlayLayout(
            modifier = Modifier.alpha(hudAlpha)
        ) {
            // --- Upper-Left Arc: 228° (Scale) & 204° (Clean Air Vector Shield) ---
            M3PolarOrbButton(
                slot = PolarHudSlot.SCALE_CYCLE,
                tone = PolarOrbTone.NEUTRAL_M3,
                onClick = {
                    val now = SystemClock.elapsedRealtime()
                    lastInteractionMs = now
                    lastRotaryMs = now
                    onCycleScaleTap()
                }
            ) { contentTint ->
                Text(
                    text = "${uiState.scaleM.roundToInt()}m",
                    color = contentTint,
                    style = TextStyle(
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum"
                    ),
                    maxLines = 1
                )
            }

            M3PolarOrbButton(
                slot = PolarHudSlot.CLEAN_AIR_BASELINE,
                tone = if (uiState.isBaselineActive) PolarOrbTone.TERTIARY_MINT_M3 else PolarOrbTone.NEUTRAL_M3,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onToggleCleanAir()
                }
            ) { contentTint ->
                if (uiState.isBaselineActive && uiState.baselineSuppressedCount > 0) {
                    Text(
                        text = "-${uiState.baselineSuppressedCount}",
                        color = contentTint,
                        style = TextStyle(
                            fontSize = 8.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFeatureSettings = "tnum"
                        ),
                        maxLines = 1
                    )
                } else {
                    WatchVectorIcon(
                        glyph = WatchVectorGlyph.SHIELD,
                        tint = contentTint,
                        size = 13.dp
                    )
                }
            }

            // --- Upper-Right Arc: 312° (Band Filter + Color Dot) & 336° (Vector Radar/Sonar Mode Icon) ---
            val (filterText, filterDotColor) = when (uiState.bandFilter) {
                WatchBandFilter.ALL -> stringResource(R.string.wear_filter_all) to RadarPrimaryTeal
                WatchBandFilter.WIFI_24 -> stringResource(R.string.wear_filter_24) to BandWifi24Amber
                WatchBandFilter.WIFI_5 -> stringResource(R.string.wear_filter_5g) to BandWifi56Purple
                WatchBandFilter.BLE -> stringResource(R.string.wear_filter_ble) to BandBleSky
                WatchBandFilter.DRONE -> stringResource(R.string.wear_filter_drone) to BandDroneCoral
            }
            M3PolarOrbButton(
                slot = PolarHudSlot.BAND_FILTER,
                tone = if (uiState.bandFilter != WatchBandFilter.ALL) PolarOrbTone.SECONDARY_M3 else PolarOrbTone.NEUTRAL_M3,
                indicatorDotColor = filterDotColor,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onCycleBandFilter()
                }
            ) { contentTint ->
                Text(
                    text = filterText,
                    color = contentTint,
                    fontSize = if (filterText.length >= 4) 7.2.sp else 8.2.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }

            M3PolarOrbButton(
                slot = PolarHudSlot.VIEW_MODE_TOGGLE,
                tone = if (uiState.isHeartbeatMode) PolarOrbTone.TERTIARY_MINT_M3 else PolarOrbTone.NEUTRAL_M3,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onToggleHeartbeatMode()
                }
            ) { contentTint ->
                WatchVectorIcon(
                    glyph = if (uiState.isHeartbeatMode) WatchVectorGlyph.SONAR_120 else WatchVectorGlyph.RADAR_360,
                    tint = contentTint,
                    size = 13.5.dp
                )
            }

            // --- Lower Curved Navigation Dock: 126° (Radar), 102° (List), 78° (Probe), 54° (Settings) ---
            M3PolarOrbButton(
                slot = PolarHudSlot.NAV_RADAR,
                tone = PolarOrbTone.SECONDARY_M3,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onSelectTab(WatchScreenTab.RADAR)
                }
            ) { contentTint ->
                WatchVectorIcon(
                    glyph = WatchVectorGlyph.NAV_RADAR,
                    tint = contentTint,
                    size = 13.dp
                )
            }

            M3PolarOrbButton(
                slot = PolarHudSlot.NAV_TARGETS,
                tone = PolarOrbTone.NEUTRAL_M3,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onSelectTab(WatchScreenTab.TARGETS)
                }
            ) { contentTint ->
                if (uiState.targets.isNotEmpty() && uiState.targets.size < 100) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        WatchVectorIcon(
                            glyph = WatchVectorGlyph.NAV_LIST,
                            tint = contentTint,
                            size = 9.dp
                        )
                        Spacer(modifier = Modifier.width(1.5.dp))
                        Text(
                            text = "${uiState.targets.size}",
                            color = contentTint,
                            style = TextStyle(
                                fontSize = 7.8.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            maxLines = 1
                        )
                    }
                } else {
                    WatchVectorIcon(
                        glyph = WatchVectorGlyph.NAV_LIST,
                        tint = contentTint,
                        size = 13.dp
                    )
                }
            }

            M3PolarOrbButton(
                slot = PolarHudSlot.NAV_PINPOINTER,
                tone = PolarOrbTone.NEUTRAL_M3,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onSelectTab(WatchScreenTab.PINPOINTER)
                }
            ) { contentTint ->
                WatchVectorIcon(
                    glyph = WatchVectorGlyph.NAV_PINPOINTER,
                    tint = contentTint,
                    size = 13.dp
                )
            }

            M3PolarOrbButton(
                slot = PolarHudSlot.NAV_SETTINGS,
                tone = PolarOrbTone.NEUTRAL_M3,
                onClick = {
                    lastInteractionMs = SystemClock.elapsedRealtime()
                    onSelectTab(WatchScreenTab.SETTINGS)
                }
            ) { contentTint ->
                WatchVectorIcon(
                    glyph = WatchVectorGlyph.NAV_SETTINGS,
                    tint = contentTint,
                    size = 13.dp
                )
            }
        }
    }
}

@Composable
private fun M3PolarOrbButton(
    slot: PolarHudSlot,
    tone: PolarOrbTone,
    indicatorDotColor: Color? = null,
    onClick: () -> Unit,
    content: @Composable (contentTint: Color) -> Unit
) {
    val (bgColor, borderColor, contentTint) = when (tone) {
        PolarOrbTone.NEUTRAL_M3 -> Triple(M3SurfaceContainerHigh, M3OutlineVariant, M3OnSurfaceVariant)
        PolarOrbTone.SECONDARY_M3 -> Triple(M3SecondaryContainer, M3SecondaryBorder, M3OnSecondaryContainer)
        PolarOrbTone.TERTIARY_MINT_M3 -> Triple(M3TertiaryContainer, M3MintAccent, M3MintAccent)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .layoutId(slot)
            .size(26.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = CircleShape)
            .clickable(onClick = onClick)
    ) {
        if (indicatorDotColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = 2.5.dp)
                    .size(3.5.dp)
                    .clip(CircleShape)
                    .background(indicatorDotColor)
            )
        }
        content(contentTint)
    }
}

internal fun projectWatchRelativeBearingRad(
    itemX: Float,
    itemY: Float,
    observerPose: ObserverPose,
    wristHeadingRad: Float
): Float {
    val dx = itemX - observerPose.x
    val dy = itemY - observerPose.y
    val fwd = dx * cos(wristHeadingRad) + dy * sin(wristHeadingRad)
    val right = dx * sin(wristHeadingRad) - dy * cos(wristHeadingRad)
    return atan2(right, fwd)
}

private fun DrawScope.drawFullBezelCircularRadar360(
    targets: List<TargetUiItem>,
    observerPose: ObserverPose,
    scaleM: Float,
    lockedTargetId: String?,
    wristHeadingRad: Float,
    sweepProgress: Float,
    outHitBoxes: MutableList<WatchBlipHitTarget>
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val mainRadius = size.minDimension * 0.44f

    val gridColor = M3OutlineVariant.copy(alpha = 0.42f)
    val ringDistances = WatchScaleStepper.referenceRingDistances(scaleM)
    for (idx in ringDistances.indices) {
        val ringDist = ringDistances[idx]
        val isOuter = (idx == ringDistances.lastIndex)
        val rFrac = WatchScaleStepper.computeRadialFraction(ringDist, scaleM)
        drawCircle(
            color = if (isOuter) RadarPrimaryTeal.copy(alpha = 0.36f) else gridColor,
            radius = mainRadius * rFrac,
            center = center,
            style = Stroke(width = if (isOuter) 1.3.dp.toPx() else 0.9.dp.toPx())
        )
    }

    drawLine(gridColor, Offset(cx - mainRadius, cy), Offset(cx + mainRadius, cy), strokeWidth = 0.8.dp.toPx())
    drawLine(gridColor, Offset(cx, cy - mainRadius), Offset(cx, cy + mainRadius), strokeWidth = 0.8.dp.toPx())

    // Fixed 12-o'clock forward tick mark
    drawLine(
        color = RadarPrimaryTeal.copy(alpha = 0.85f),
        start = Offset(cx, cy - mainRadius - 2.dp.toPx()),
        end = Offset(cx, cy - mainRadius + 4.dp.toPx()),
        strokeWidth = 1.6.dp.toPx(),
        cap = StrokeCap.Round
    )

    // Smooth continuous 45° gradient sweep sector + 1 crisp leading spoke (identical to smartphone!)
    val sweepAngleDeg = sweepProgress * 360f
    rotate(degrees = sweepAngleDeg - 90f, pivot = center) {
        val arcTopLeft = Offset(cx - mainRadius, cy - mainRadius)
        val arcSize = Size(mainRadius * 2f, mainRadius * 2f)
        val sliceCount = 18
        val sliceSpanDeg = 45f / sliceCount.toFloat()
        for (s in 0 until sliceCount) {
            val frac = (s + 1).toFloat() / sliceCount.toFloat()
            val sliceAlpha = 0.19f * frac * frac
            val startDeg = -45f + s * sliceSpanDeg
            drawArc(
                color = RadarPrimaryTeal.copy(alpha = sliceAlpha),
                startAngle = startDeg,
                sweepAngle = sliceSpanDeg + 0.38f,
                useCenter = true,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Fill
            )
        }
        drawLine(
            color = RadarPrimaryTeal.copy(alpha = 0.68f),
            start = center,
            end = Offset(cx + mainRadius, cy),
            strokeWidth = 1.3.dp.toPx(),
            cap = StrokeCap.Round
        )
    }

    val clipLimitM = scaleM * 1.12f
    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f)

    for (t in targets) {
        val relBearing = projectWatchRelativeBearingRad(t.estX, t.estY, observerPose, wristHeadingRad)
        val isLocked = (t.id == lockedTargetId)

        if (t.distanceM > clipLimitM) {
            if (isLocked) {
                val rimX = cx + mainRadius * sin(relBearing)
                val rimY = cy - mainRadius * cos(relBearing)
                drawWatchRimChevron(rimX, rimY, relBearing, BandWifi24Amber)
            }
            continue
        }

        val rNorm = WatchScaleStepper.computeRadialFraction(t.distanceM, scaleM).coerceIn(0.05f, 1.03f)
        val rPx = rNorm * mainRadius
        val bx = cx + rPx * sin(relBearing)
        val by = cy - rPx * cos(relBearing)
        outHitBoxes.add(WatchBlipHitTarget(t.id, bx, by))

        if (t.ecosystem == EcosystemType.OPEN_DRONE_ID && t.pilotLocalX != null && t.pilotLocalY != null) {
            val pdx = t.pilotLocalX!! - observerPose.x
            val pdy = t.pilotLocalY!! - observerPose.y
            val pDist = hypot(pdx, pdy)
            val pRel = projectWatchRelativeBearingRad(t.pilotLocalX!!, t.pilotLocalY!!, observerPose, wristHeadingRad)
            val pR = WatchScaleStepper.computeRadialFraction(pDist, scaleM).coerceIn(0.06f, 1.0f) * mainRadius
            val px = cx + pR * sin(pRel)
            val py = cy - pR * cos(pRel)
            drawLine(
                color = BandWifi24Amber.copy(alpha = 0.72f),
                start = Offset(bx, by),
                end = Offset(px, py),
                strokeWidth = 1.1.dp.toPx(),
                pathEffect = dashEffect
            )
            drawCircle(color = BandWifi24Amber, radius = 2.4.dp.toPx(), center = Offset(px, py))
        }

        drawCrispWatchBlip(x = bx, y = by, item = t, isLocked = isLocked)
    }

    // Center 12-o'clock observer chevron (`M3MintAccent`)
    val userPath = Path().apply {
        moveTo(cx, cy - 4.5.dp.toPx())
        lineTo(cx + 3.4.dp.toPx(), cy + 3.4.dp.toPx())
        lineTo(cx, cy + 1.2.dp.toPx())
        lineTo(cx - 3.4.dp.toPx(), cy + 3.4.dp.toPx())
        close()
    }
    drawPath(userPath, color = M3MintAccent)
}

private fun DrawScope.drawFullBezelMw2Sonar120(
    targets: List<TargetUiItem>,
    observerPose: ObserverPose,
    scaleM: Float,
    lockedTargetId: String?,
    wristHeadingRad: Float,
    sweepProgress: Float,
    outHitBoxes: MutableList<WatchBlipHitTarget>
) {
    val safeMarginPx = 11.dp.toPx()
    val topReservePx = 17.dp.toPx()
    val bottomDockReservePx = 38.dp.toPx()

    val fit = SonarCircleFitGeometry.compute(
        canvasWidthPx = size.width,
        canvasHeightPx = size.height,
        safeBezelMarginPx = safeMarginPx,
        topHudReservePx = topReservePx,
        bottomHudReservePx = bottomDockReservePx
    )
    val ox = fit.originX
    val oy = fit.originY
    val rMax = fit.sectorRadius
    val origin = Offset(ox, oy)
    val halfConeRad = (60.0 * PI / 180.0).toFloat()

    val gridColor = RotarySegmentActive.copy(alpha = 0.22f)
    val ringDistances = WatchScaleStepper.referenceRingDistances(scaleM)
    for (idx in ringDistances.indices) {
        val ringDist = ringDistances[idx]
        val isOuter = (idx == ringDistances.lastIndex)
        val r = WatchScaleStepper.computeRadialFraction(ringDist, scaleM) * rMax
        drawArc(
            color = if (isOuter) RotarySegmentActive.copy(alpha = 0.65f) else gridColor,
            startAngle = -150f,
            sweepAngle = 120f,
            useCenter = false,
            topLeft = Offset(ox - r, oy - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = if (isOuter) 1.4.dp.toPx() else 0.9.dp.toPx())
        )
    }

    for (deg in intArrayOf(-60, -30, 0, 30, 60)) {
        val rad = Math.toRadians(deg.toDouble()).toFloat()
        val ex = ox + rMax * sin(rad)
        val ey = oy - rMax * cos(rad)
        val edge = abs(deg) == 60
        drawLine(
            color = if (edge) RotarySegmentActive.copy(alpha = 0.68f) else gridColor,
            start = origin,
            end = Offset(ex, ey),
            strokeWidth = if (edge) 1.3.dp.toPx() else 0.9.dp.toPx()
        )
    }

    val waveR = (sweepProgress * rMax).coerceAtLeast(4f)
    drawArc(
        color = RotarySegmentActive.copy(alpha = (0.95f - sweepProgress * 0.65f).coerceIn(0.2f, 0.95f)),
        startAngle = -150f,
        sweepAngle = 120f,
        useCenter = false,
        topLeft = Offset(ox - waveR, oy - waveR),
        size = Size(waveR * 2f, waveR * 2f),
        style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
    )

    val clipLimitM = scaleM * 1.12f
    for (t in targets) {
        val relBearing = projectWatchRelativeBearingRad(t.estX, t.estY, observerPose, wristHeadingRad)
        val isLocked = (t.id == lockedTargetId)

        if (abs(relBearing) > halfConeRad) {
            if (isLocked) {
                val clamped = relBearing.coerceIn(-halfConeRad, halfConeRad)
                val rx = ox + (rMax * 0.92f) * sin(clamped)
                val ry = oy - (rMax * 0.92f) * cos(clamped)
                drawWatchRimChevron(rx, ry, clamped, BandWifi24Amber)
            }
            continue
        }

        if (t.distanceM > clipLimitM) {
            if (isLocked) {
                val rx = ox + rMax * sin(relBearing)
                val ry = oy - rMax * cos(relBearing)
                drawWatchRimChevron(rx, ry, relBearing, BandWifi24Amber)
            }
            continue
        }

        val rNorm = WatchScaleStepper.computeRadialFraction(t.distanceM, scaleM).coerceIn(0.06f, 1.02f)
        val rPx = rNorm * rMax
        val bx = ox + rPx * sin(relBearing)
        val by = oy - rPx * cos(relBearing)
        outHitBoxes.add(WatchBlipHitTarget(t.id, bx, by))

        drawCrispWatchBlip(x = bx, y = by, item = t, isLocked = isLocked)
    }
}

/**
 * Crisp non-clumping watch blip synced with smartphone band colors:
 * - `BLE` -> `#38BDF8`, `2.4 GHz` -> `#FBBF24`, `5/6 GHz` -> `#A855F7`, `UAV` -> `#F87171`;
 * - Core `2.8.dp`, halo `5.2.dp` (`alpha = 0.22f`);
 * - Double highlight ring ONLY on `lockedTargetId`.
 */
private fun DrawScope.drawCrispWatchBlip(
    x: Float,
    y: Float,
    item: TargetUiItem,
    isLocked: Boolean
) {
    val statusAlpha = if (item.status == TargetStatus.ACTIVE) 1.0f else 0.46f
    val baseColor = targetBandColor(item)
    val center = Offset(x, y)
    val coreRadius = 2.8.dp.toPx()
    val haloRadius = 5.2.dp.toPx()

    drawCircle(
        color = baseColor.copy(alpha = 0.22f * statusAlpha),
        radius = haloRadius,
        center = center
    )

    drawCircle(
        color = if (isLocked) Color.White else baseColor.copy(alpha = statusAlpha),
        radius = coreRadius,
        center = center
    )

    if (item.wallObstacle == WallObstacleType.ONE_SOLID_WALL ||
        item.wallObstacle == WallObstacleType.MULTI_CONCRETE_WALLS
    ) {
        drawCircle(
            color = BandWifi24Amber.copy(alpha = 0.78f * statusAlpha),
            radius = coreRadius + 1.4.dp.toPx(),
            center = center,
            style = Stroke(width = 0.9.dp.toPx())
        )
    }

    val tickOff = coreRadius + 1.8.dp.toPx()
    when (item.elevationTier) {
        ElevationTier.CEILING_HIGH -> {
            val p = Path().apply {
                moveTo(x, y - tickOff - 2.dp.toPx())
                lineTo(x + 1.8.dp.toPx(), y - tickOff)
                lineTo(x - 1.8.dp.toPx(), y - tickOff)
                close()
            }
            drawPath(p, color = Color.White.copy(alpha = 0.85f * statusAlpha))
        }
        ElevationTier.FLOOR_LOW -> {
            val p = Path().apply {
                moveTo(x, y + tickOff + 2.dp.toPx())
                lineTo(x + 1.8.dp.toPx(), y + tickOff)
                lineTo(x - 1.8.dp.toPx(), y + tickOff)
                close()
            }
            drawPath(p, color = BandBleSky.copy(alpha = 0.85f * statusAlpha))
        }
        ElevationTier.DESK_MID -> Unit
    }

    if (isLocked) {
        drawCircle(
            color = RotarySegmentActive,
            radius = coreRadius + 2.8.dp.toPx(),
            center = center,
            style = Stroke(width = 1.3.dp.toPx())
        )
        drawCircle(
            color = RotarySegmentActive.copy(alpha = 0.55f),
            radius = coreRadius + 5.2.dp.toPx(),
            center = center,
            style = Stroke(width = 0.9.dp.toPx())
        )
    }
}

/**
 * 4-segment Wear Material 3 curved scale indicator (`2m`, `5m`, `15m`, `30m`) along the right bezel:
 * - 4 distinct short arcs separated by `4°` gaps;
 * - Inactive steps: `#26323D`; active step: `#7DD3FC` with thicker stroke;
 * - Neighboring step displays smooth `accumulatorPx / stepThresholdPx` pre-fill up to the next click.
 */
private fun DrawScope.drawFourSegmentRotaryScaleArc(
    scaleM: Float,
    accumulatedProgress: Float,
    alpha: Float
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val arcR = (size.minDimension * 0.5f) - 3.2.dp.toPx()
    val topLeft = Offset(cx - arcR, cy - arcR)
    val arcSize = Size(arcR * 2f, arcR * 2f)

    val selectedIdx = WatchScaleStepper.indexOfScale(scaleM)
    val nextPreviewIdx = when {
        accumulatedProgress > 0.04f && selectedIdx < 3 -> selectedIdx + 1
        accumulatedProgress < -0.04f && selectedIdx > 0 -> selectedIdx - 1
        else -> -1
    }

    // 4 segments of 8° sweep with 4° gaps (`-6°..+38°`, right beside Pixel Watch crown, clear of polar buttons)
    val baseAngleDeg = -6f
    val segSweepDeg = 8f
    val gapDeg = 4f
    val inactiveWidth = 2.6.dp.toPx()
    val activeWidth = 4.2.dp.toPx()

    for (seg in 0 until 4) {
        val segStart = baseAngleDeg + seg * (segSweepDeg + gapDeg)
        val isSelected = (seg == selectedIdx)

        drawArc(
            color = if (isSelected) {
                RotarySegmentActive.copy(alpha = alpha)
            } else {
                RotaryTrackInactive.copy(alpha = alpha * 0.92f)
            },
            startAngle = segStart,
            sweepAngle = segSweepDeg,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(
                width = if (isSelected) activeWidth else inactiveWidth,
                cap = StrokeCap.Round
            )
        )

        if (seg == nextPreviewIdx) {
            val fillFrac = abs(accumulatedProgress).coerceIn(0f, 1f)
            val previewStart = if (accumulatedProgress > 0f) {
                segStart
            } else {
                segStart + segSweepDeg * (1f - fillFrac)
            }
            drawArc(
                color = RotarySegmentActive.copy(alpha = alpha * 0.68f),
                startAngle = previewStart,
                sweepAngle = segSweepDeg * fillFrac,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

internal fun DrawScope.drawWatchRimChevron(
    x: Float,
    y: Float,
    bearingRad: Float,
    color: Color
) {
    val ux = sin(bearingRad)
    val uy = -cos(bearingRad)
    val px = -uy
    val py = ux
    val tipLen = 4.5.dp.toPx()
    val wing = 3.6.dp.toPx()

    val p = Path().apply {
        moveTo(x + ux * tipLen, y + uy * tipLen)
        lineTo(x - ux * tipLen + px * wing, y - uy * tipLen + py * wing)
        lineTo(x - ux * (tipLen * 0.32f), y - uy * (tipLen * 0.32f))
        lineTo(x - ux * tipLen - px * wing, y - uy * tipLen - py * wing)
        close()
    }
    drawPath(p, color = color)
}
