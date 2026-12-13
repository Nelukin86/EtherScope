package com.etherscope.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.etherscope.R
import com.etherscope.core.AnchorNodeState
import com.etherscope.core.EcosystemType
import com.etherscope.core.ElevationTier
import com.etherscope.core.ObserverPose
import com.etherscope.core.PackedPoints2D
import com.etherscope.core.RadarLabelPlacer
import com.etherscope.core.TargetStatus
import com.etherscope.core.TargetUiItem
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private class RenderedBlip(
    var targetId: String = "",
    var x: Float = 0f,
    var y: Float = 0f,
    var hitRadiusPx: Float = 42f
)

private class SmoothedCoord(var x: Float, var y: Float, var seenFrame: Long = 0L)

private class LabelMeta(var text: String = "", var alpha: Float = 1f)

private const val MAX_RADAR_LABELS = 12
private const val SIN_60_DEG = 0.8660254f
private const val SIN_16_DEG = 0.27563736f
private const val COS_16_DEG = 0.9612617f

// MW2 Heartbeat Sensor Arctic Palette
private val SonarArcticBg = Color(0xFF05131B)
private val SonarMillimeterGrid = Color(0xFF0D2B38)
private val SonarMillimeterMajor = Color(0xFF133D4F)
private val SonarIceBlue = Color(0xFF38BDF8)
private val SonarLightIce = Color(0xFF7DD3FC)
private val SonarWaveCyan = Color(0xFF00B4D8)
private val SonarContactCore = Color(0xFFE0F7FA)
private val SonarContactGlow = Color(0xFF00E5FF)

private val CardinalDegrees = floatArrayOf(0f, 90f, 180f, 270f)
private val CardinalStrings = arrayOf("0°", "90°", "180°", "270°")
private val Rings2p5M = floatArrayOf(0.5f, 1f, 2f)
private val Rings6M = floatArrayOf(1f, 2f, 5f)
private val Rings16M = floatArrayOf(2f, 5f, 10f, 15f)
private val Rings30M = floatArrayOf(2f, 5f, 15f, 30f)

private fun formatTenthsMeters(distanceM: Float, unitM: String): String {
    val tenths = (distanceM * 10f).roundToInt().coerceAtLeast(0)
    val whole = tenths / 10
    val frac = tenths % 10
    return "$whole.$frac$unitM"
}

private fun measureCachedText(
    paint: Paint,
    cache: LruCache<String, Float>,
    text: String
): Float {
    val cached = cache.get(text)
    if (cached != null) return cached
    val w = paint.measureText(text)
    cache.put(text, w)
    return w
}

/**
 * Combined two-finger Pinch-to-Zoom (`2m..30m`) + conflict-free single-tap target hit-testing
 * + double-tap on empty radar grid space to toggle Immersive Full-Screen HUD.
 */
private fun Modifier.radarPinchAndTapGesture(
    currentMaxRangeM: Float,
    renderedBlips: List<RenderedBlip>,
    renderedBlipCountProvider: () -> Int,
    onZoomRange: (Float) -> Unit,
    onSelectTarget: (String?) -> Unit,
    onDoubleTapEmpty: () -> Unit
): Modifier = composed {
    val latestMaxRange by rememberUpdatedState(currentMaxRangeM)
    val latestOnZoom by rememberUpdatedState(onZoomRange)
    val latestOnSelect by rememberUpdatedState(onSelectTarget)
    val latestOnDoubleTapEmpty by rememberUpdatedState(onDoubleTapEmpty)
    val latestBlipCount by rememberUpdatedState(renderedBlipCountProvider)

    pointerInput(Unit) {
        var lastEmptyTapMs = 0L
        var lastEmptyTapPos = Offset.Zero

        awaitEachGesture {
            val firstDown = awaitFirstDown(requireUnconsumed = false)
            val startPos = firstDown.position
            var maxPointers = 1
            var movedBeyondSlop = false
            var dynamicRange = latestMaxRange
            val slopPx = viewConfiguration.touchSlop
            val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis.coerceIn(180L, 380L)
            val doubleTapRadiusPx = max(slopPx * 3.5f, 48.dp.toPx())

            do {
                val event = awaitPointerEvent()
                val activeCount = event.changes.count { it.pressed }
                if (activeCount > maxPointers) {
                    maxPointers = activeCount
                }

                if (activeCount >= 2) {
                    lastEmptyTapMs = 0L
                    val zoom = event.calculateZoom()
                    if (zoom.isFinite() && zoom > 0.01f && abs(zoom - 1f) > 0.004f) {
                        dynamicRange = (dynamicRange / zoom).coerceIn(2f, 30f)
                        latestOnZoom(dynamicRange)
                        event.changes.forEach { it.consume() }
                    }
                } else if (activeCount == 1 && maxPointers == 1) {
                    val curPos = event.changes.firstOrNull()?.position ?: startPos
                    if (hypot(curPos.x - startPos.x, curPos.y - startPos.y) > slopPx) {
                        movedBeyondSlop = true
                    }
                }
            } while (event.changes.any { it.pressed })

            if (maxPointers == 1 && !movedBeyondSlop) {
                val count = minOf(renderedBlips.size, latestBlipCount())
                var bestBlip: RenderedBlip? = null
                var bestDist = Float.MAX_VALUE
                for (i in 0 until count) {
                    val b = renderedBlips[i]
                    val d = hypot(b.x - startPos.x, b.y - startPos.y)
                    if (d <= b.hitRadiusPx && d < bestDist) {
                        bestDist = d
                        bestBlip = b
                    }
                }

                if (bestBlip != null) {
                    lastEmptyTapMs = 0L
                    latestOnSelect(bestBlip.targetId)
                } else {
                    val nowMs = SystemClock.uptimeMillis()
                    val dt = nowMs - lastEmptyTapMs
                    val distPrev = hypot(startPos.x - lastEmptyTapPos.x, startPos.y - lastEmptyTapPos.y)
                    if (dt in 35L..doubleTapTimeoutMs && distPrev <= doubleTapRadiusPx) {
                        lastEmptyTapMs = 0L
                        latestOnDoubleTapEmpty()
                    } else {
                        lastEmptyTapMs = nowMs
                        lastEmptyTapPos = startPos
                        latestOnSelect(null)
                    }
                }
            }
        }
    }
}

@Composable
fun RadarViewportSection(
    targets: List<TargetUiItem>,
    observerPose: ObserverPose,
    headingRadProvider: () -> Float,
    compassDegProvider: () -> Float,
    inspectedParticles: PackedPoints2D = PackedPoints2D.Empty,
    maxRangeM: Float,
    isHeadUp: Boolean,
    isHeartbeatMode: Boolean,
    isSonarAudioMuted: Boolean,
    selectedTargetId: String?,
    geigerTargetId: String?,
    anchorState: AnchorNodeState = AnchorNodeState(),
    isFullscreen: Boolean = false,
    activeTargetsCount: Int = targets.size,
    packetsPerSec: Int = 0,
    stepCount: Int = observerPose.stepCount,
    isBaselineActive: Boolean = false,
    bandFilter: BandFilter = BandFilter.ALL,
    countForBandFilter: (BandFilter) -> Int = { targets.size },
    onSelectMaxRange: (Float) -> Unit,
    onToggleHeadUp: (Boolean) -> Unit,
    onToggleSonarMute: () -> Unit,
    onToggleFullscreen: () -> Unit = {},
    onToggleHeartbeatMode: () -> Unit = {},
    onToggleBaseline: () -> Unit = {},
    onSelectBandFilter: (BandFilter) -> Unit = {},
    onSonarSweepStart: () -> Unit,
    onSonarTargetHit: (distanceM: Float, maxRangeM: Float, bearingDeg: Float, isNearest: Boolean) -> Unit,
    onSelectTarget: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val containerBg = if (isHeartbeatMode) {
        SonarArcticBg
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val containerBorder = if (isHeartbeatMode) {
        SonarIceBlue.copy(alpha = 0.42f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    }

    val inRangeCount = remember(targets, maxRangeM, isFullscreen, isHeartbeatMode) {
        val mult = if (isFullscreen && !isHeartbeatMode) 1.52f else 1.12f
        targets.count { it.distanceM <= maxRangeM * mult }
    }
    val formattedScale = remember(maxRangeM) {
        if (abs(maxRangeM - maxRangeM.toInt().toFloat()) < 0.15f) {
            "${maxRangeM.toInt()}"
        } else {
            String.format(Locale.US, "%.1f", maxRangeM)
        }
    }

    val animatedCorner by animateDpAsState(
        targetValue = if (isFullscreen) 0.dp else 24.dp,
        animationSpec = tween(durationMillis = 250),
        label = "radarCorner"
    )
    val canvasSidePad by animateDpAsState(
        targetValue = if (isFullscreen) 0.dp else 12.dp,
        animationSpec = tween(durationMillis = 250),
        label = "canvasSidePad"
    )
    val canvasTopPad by animateDpAsState(
        targetValue = if (isFullscreen) 0.dp else 44.dp,
        animationSpec = tween(durationMillis = 250),
        label = "canvasTopPad"
    )
    val canvasBotPad by animateDpAsState(
        targetValue = if (isFullscreen) 0.dp else 44.dp,
        animationSpec = tween(durationMillis = 250),
        label = "canvasBotPad"
    )

    // Exact measured Y bounds of floating Fullscreen HUD panels (for pixel-accurate 120° MW2 Sonar safe area)
    var rootTopInWindowPx by remember { mutableFloatStateOf(0f) }
    var topHudBottomLocalPx by remember { mutableFloatStateOf(0f) }
    var bottomHudTopLocalPx by remember { mutableFloatStateOf(0f) }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                rootTopInWindowPx = coords.boundsInRoot().top
            },
        color = containerBg,
        shape = RoundedCornerShape(animatedCorner),
        border = if (isFullscreen) null else BorderStroke(1.dp, containerBorder)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 1. Persistent Radar / Sonar Canvas (never unmounted across Card <-> Full-screen!)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = canvasSidePad,
                        end = canvasSidePad,
                        top = canvasTopPad,
                        bottom = canvasBotPad
                    )
            ) {
                if (isHeartbeatMode) {
                    HeartbeatSonar120Canvas(
                        targets = targets,
                        observerPose = observerPose,
                        headingRadProvider = headingRadProvider,
                        maxRangeM = maxRangeM,
                        isFullscreen = isFullscreen,
                        topHudBottomPxProvider = { topHudBottomLocalPx },
                        bottomHudTopPxProvider = { bottomHudTopLocalPx },
                        selectedTargetId = selectedTargetId,
                        geigerTargetId = geigerTargetId,
                        onZoomRange = onSelectMaxRange,
                        onSonarSweepStart = onSonarSweepStart,
                        onSonarTargetHit = onSonarTargetHit,
                        onSelectTarget = onSelectTarget,
                        onDoubleTapEmpty = onToggleFullscreen
                    )
                } else {
                    TacticalRadarCanvas(
                        targets = targets,
                        observerPose = observerPose,
                        headingRadProvider = headingRadProvider,
                        compassDegProvider = compassDegProvider,
                        inspectedParticles = inspectedParticles,
                        maxRangeM = maxRangeM,
                        isHeadUp = isHeadUp,
                        isFullscreen = isFullscreen,
                        selectedTargetId = selectedTargetId,
                        geigerTargetId = geigerTargetId,
                        anchorState = anchorState,
                        onZoomRange = onSelectMaxRange,
                        onSelectTarget = onSelectTarget,
                        onDoubleTapEmpty = onToggleFullscreen
                    )
                }

                if (anchorState.isPlaced && !isFullscreen) {
                    AnchorActivePill(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 6.dp, start = 4.dp)
                    )
                }

                // Card-mode Fullscreen entry button in bottom-right corner of the radar field itself
                AnimatedVisibility(
                    visible = !isFullscreen,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                ) {
                    FilledTonalIconButton(
                        onClick = onToggleFullscreen,
                        modifier = Modifier.size(36.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (isHeartbeatMode) {
                                SonarMillimeterMajor.copy(alpha = 0.78f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.74f)
                            },
                            contentColor = if (isHeartbeatMode) {
                                SonarContactCore
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fullscreen,
                            contentDescription = stringResource(R.string.cd_radar_fullscreen),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // 2. Normal Card-Mode Top Header
            AnimatedVisibility(
                visible = !isFullscreen,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadarScalePillsRow(
                        maxRangeM = maxRangeM,
                        isHeartbeatMode = isHeartbeatMode,
                        onSelectMaxRange = onSelectMaxRange
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isHeartbeatMode) {
                            SonarMutePillButton(
                                isSonarAudioMuted = isSonarAudioMuted,
                                onToggleSonarMute = onToggleSonarMute
                            )
                        }
                        RadarCoursePillButton(
                            isHeadUp = isHeadUp,
                            isHeartbeatMode = isHeartbeatMode,
                            onToggleHeadUp = onToggleHeadUp
                        )
                    }
                }
            }

            // 3. Normal Card-Mode Bottom Footer
            AnimatedVisibility(
                visible = !isFullscreen,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.radar_in_range_summary,
                            formattedScale,
                            inRangeCount,
                            targets.size
                        ),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (isHeartbeatMode) {
                            SonarLightIce.copy(alpha = 0.78f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        softWrap = false
                    )

                    if (isHeartbeatMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadarLegendItem(
                                stringResource(R.string.legend_sonar_sector),
                                SonarIceBlue,
                                textColor = SonarLightIce.copy(alpha = 0.85f)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            RadarLegendItem(
                                stringResource(R.string.legend_contact_ping),
                                SonarContactCore,
                                textColor = SonarLightIce.copy(alpha = 0.85f)
                            )
                            if (geigerTargetId != null) {
                                Spacer(modifier = Modifier.width(16.dp))
                                RadarLegendItem(
                                    stringResource(R.string.legend_locked),
                                    SonarContactGlow,
                                    textColor = SonarLightIce.copy(alpha = 0.85f)
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadarLegendItem("BLE", RadarBandColors.BleSky)
                            Spacer(modifier = Modifier.width(16.dp))
                            RadarLegendItem("2.4 GHz", RadarBandColors.Wifi24Amber)
                            Spacer(modifier = Modifier.width(16.dp))
                            RadarLegendItem("5/6 GHz", RadarBandColors.Wifi56Violet)
                            if (geigerTargetId != null) {
                                Spacer(modifier = Modifier.width(16.dp))
                                RadarLegendItem(
                                    stringResource(R.string.legend_geiger_lock),
                                    RadarBandColors.LockedWhite
                                )
                            }
                        }
                    }
                }
            }

            // 4. Full-Screen Floating Tactical HUD: Top Compact Capsule
            AnimatedVisibility(
                visible = isFullscreen,
                enter = fadeIn(tween(240)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(top = 10.dp, start = 12.dp, end = 12.dp)
                    .onGloballyPositioned { coords ->
                        topHudBottomLocalPx = (coords.boundsInRoot().bottom - rootTopInWindowPx).coerceAtLeast(0f)
                    }
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = if (isHeartbeatMode) {
                            SonarArcticBg.copy(alpha = 0.82f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.76f)
                        },
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isHeartbeatMode) {
                                SonarIceBlue.copy(alpha = 0.50f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.hud_telemetry_format,
                                    activeTargetsCount,
                                    packetsPerSec,
                                    stepCount
                                ),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = if (isHeartbeatMode) {
                                    SonarContactCore
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                softWrap = false
                            )

                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(onClick = onToggleHeartbeatMode),
                                color = if (isHeartbeatMode) {
                                    SonarIceBlue.copy(alpha = 0.28f)
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.88f)
                                },
                                shape = RoundedCornerShape(50),
                                border = if (isHeartbeatMode) {
                                    BorderStroke(1.dp, SonarIceBlue.copy(alpha = 0.7f))
                                } else null
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Radar,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isHeartbeatMode) {
                                            SonarContactCore
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        }
                                    )
                                    Text(
                                        text = if (isHeartbeatMode) {
                                            stringResource(R.string.hud_mode_120)
                                        } else {
                                            stringResource(R.string.hud_mode_360)
                                        },
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = if (isHeartbeatMode) {
                                            SonarContactCore
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }

                            if (isHeartbeatMode) {
                                SonarMutePillButton(
                                    isSonarAudioMuted = isSonarAudioMuted,
                                    onToggleSonarMute = onToggleSonarMute
                                )
                            }

                            Surface(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(onClick = onToggleBaseline),
                                color = when {
                                    isBaselineActive && isHeartbeatMode -> SonarIceBlue.copy(alpha = 0.35f)
                                    isBaselineActive -> MaterialTheme.colorScheme.primaryContainer
                                    isHeartbeatMode -> SonarMillimeterGrid.copy(alpha = 0.85f)
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.75f)
                                },
                                shape = CircleShape
                            ) {
                                Box(
                                    modifier = Modifier.size(28.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shield,
                                        contentDescription = stringResource(R.string.cd_baseline_filter),
                                        modifier = Modifier.size(15.dp),
                                        tint = when {
                                            isBaselineActive && isHeartbeatMode -> SonarContactCore
                                            isBaselineActive -> MaterialTheme.colorScheme.onPrimaryContainer
                                            isHeartbeatMode -> SonarLightIce.copy(alpha = 0.78f)
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (anchorState.isPlaced) {
                        AnchorActivePill()
                    }
                }
            }

            // 5. Full-Screen Floating Tactical HUD: Bottom Compact Panel
            AnimatedVisibility(
                visible = isFullscreen,
                enter = fadeIn(tween(240)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 20.dp, start = 12.dp, end = 12.dp)
                    .onGloballyPositioned { coords ->
                        bottomHudTopLocalPx = (coords.boundsInRoot().top - rootTopInWindowPx).coerceAtLeast(0f)
                    }
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isHeartbeatMode) {
                        SonarArcticBg.copy(alpha = 0.82f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.76f)
                    },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isHeartbeatMode) {
                            SonarIceBlue.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadarScalePillsRow(
                                maxRangeM = maxRangeM,
                                isHeartbeatMode = isHeartbeatMode,
                                onSelectMaxRange = onSelectMaxRange
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadarCoursePillButton(
                                    isHeadUp = isHeadUp,
                                    isHeartbeatMode = isHeartbeatMode,
                                    onToggleHeadUp = onToggleHeadUp
                                )

                                FilledTonalIconButton(
                                    onClick = onToggleFullscreen,
                                    modifier = Modifier.size(36.dp),
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = if (isHeartbeatMode) {
                                            SonarIceBlue.copy(alpha = 0.24f)
                                        } else {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        },
                                        contentColor = if (isHeartbeatMode) {
                                            SonarContactCore
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        }
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FullscreenExit,
                                        contentDescription = stringResource(R.string.cd_radar_exit_fullscreen),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BandFilter.entries.forEach { filter ->
                                val selected = bandFilter == filter
                                val cnt = countForBandFilter(filter)
                                val shortLabel = when (filter) {
                                    BandFilter.ALL -> stringResource(R.string.filter_all)
                                    BandFilter.BLE -> "BLE"
                                    BandFilter.WIFI_24 -> stringResource(R.string.hud_band_24_short)
                                    BandFilter.WIFI_5_6 -> stringResource(R.string.hud_band_56_short)
                                }
                                val chipBg = when {
                                    isHeartbeatMode && selected -> SonarIceBlue.copy(alpha = 0.28f)
                                    isHeartbeatMode -> SonarMillimeterGrid.copy(alpha = 0.78f)
                                    selected -> MaterialTheme.colorScheme.primaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
                                }
                                val chipFg = when {
                                    isHeartbeatMode && selected -> SonarContactCore
                                    isHeartbeatMode -> SonarLightIce.copy(alpha = 0.78f)
                                    selected -> MaterialTheme.colorScheme.onPrimaryContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }

                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(50))
                                        .clickable { onSelectBandFilter(filter) },
                                    color = chipBg,
                                    shape = RoundedCornerShape(50),
                                    border = if (isHeartbeatMode && selected) {
                                        BorderStroke(1.dp, SonarIceBlue.copy(alpha = 0.65f))
                                    } else null
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 6.dp, vertical = 5.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "$shortLabel $cnt",
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = chipFg,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadarScalePillsRow(
    maxRangeM: Float,
    isHeartbeatMode: Boolean,
    onSelectMaxRange: (Float) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val scales = listOf(2f, 5f, 15f, 30f)
        scales.forEach { scaleM ->
            val selected = abs(maxRangeM - scaleM) < 0.35f
            val pillBg = when {
                isHeartbeatMode && selected -> SonarIceBlue.copy(alpha = 0.26f)
                isHeartbeatMode -> SonarMillimeterGrid.copy(alpha = 0.85f)
                selected -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)
            }
            val pillText = when {
                isHeartbeatMode && selected -> SonarContactCore
                isHeartbeatMode -> SonarLightIce.copy(alpha = 0.78f)
                selected -> MaterialTheme.colorScheme.onSecondaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onSelectMaxRange(scaleM) },
                color = pillBg,
                shape = RoundedCornerShape(50),
                border = if (isHeartbeatMode && selected) {
                    BorderStroke(1.dp, SonarIceBlue.copy(alpha = 0.7f))
                } else {
                    null
                }
            ) {
                Text(
                    text = stringResource(R.string.scale_meters_int, scaleM.toInt()),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = pillText,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun SonarMutePillButton(
    isSonarAudioMuted: Boolean,
    onToggleSonarMute: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onToggleSonarMute),
        color = if (isSonarAudioMuted) {
            SonarMillimeterGrid
        } else {
            SonarIceBlue.copy(alpha = 0.24f)
        },
        shape = RoundedCornerShape(50),
        border = BorderStroke(
            1.dp,
            if (isSonarAudioMuted) SonarMillimeterMajor else SonarIceBlue.copy(alpha = 0.65f)
        )
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isSonarAudioMuted) {
                    Icons.AutoMirrored.Rounded.VolumeOff
                } else {
                    Icons.AutoMirrored.Rounded.VolumeUp
                },
                contentDescription = if (isSonarAudioMuted) {
                    stringResource(R.string.cd_unmute_sonar)
                } else {
                    stringResource(R.string.cd_mute_sonar)
                },
                modifier = Modifier.size(16.dp),
                tint = if (isSonarAudioMuted) {
                    SonarLightIce.copy(alpha = 0.55f)
                } else {
                    SonarContactCore
                }
            )
        }
    }
}

@Composable
private fun RadarCoursePillButton(
    isHeadUp: Boolean,
    isHeartbeatMode: Boolean,
    onToggleHeadUp: (Boolean) -> Unit
) {
    if (isHeartbeatMode) {
        Surface(
            color = SonarIceBlue.copy(alpha = 0.20f),
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, SonarIceBlue.copy(alpha = 0.55f))
        ) {
            Text(
                text = stringResource(R.string.radar_head_up_120),
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = SonarContactCore,
                maxLines = 1,
                softWrap = false
            )
        }
    } else {
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable { onToggleHeadUp(!isHeadUp) },
            color = if (isHeadUp) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            shape = RoundedCornerShape(50)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!isHeadUp) {
                    Icon(
                        imageVector = Icons.Rounded.Explore,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = if (isHeadUp) {
                        stringResource(R.string.radar_head_up)
                    } else {
                        stringResource(R.string.radar_north_up)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isHeadUp) {
                        MaterialTheme.colorScheme.onPrimaryContainer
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

@Composable
private fun AnchorActivePill(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = RadarBandColors.SignalGood.copy(alpha = 0.16f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, RadarBandColors.SignalGood.copy(alpha = 0.60f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(RadarBandColors.SignalGood, CircleShape)
            )
            Text(
                text = stringResource(R.string.radar_badge_2rx),
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = RadarBandColors.SignalGood,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun RadarLegendItem(
    label: String,
    color: Color,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color, CircleShape)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor
        )
    }
}

@Composable
private fun HeartbeatSonar120Canvas(
    targets: List<TargetUiItem>,
    observerPose: ObserverPose,
    headingRadProvider: () -> Float,
    maxRangeM: Float,
    isFullscreen: Boolean,
    topHudBottomPxProvider: () -> Float,
    bottomHudTopPxProvider: () -> Float,
    selectedTargetId: String?,
    geigerTargetId: String?,
    onZoomRange: (Float) -> Unit,
    onSonarSweepStart: () -> Unit,
    onSonarTargetHit: (distanceM: Float, maxRangeM: Float, bearingDeg: Float, isNearest: Boolean) -> Unit,
    onSelectTarget: (String?) -> Unit,
    onDoubleTapEmpty: () -> Unit
) {
    val unitM = stringResource(R.string.unit_meters_short)
    val unitS = stringResource(R.string.unit_seconds_short)
    val halfMeterLabel = stringResource(R.string.scale_half_meter)

    val animatedMaxRangeM by animateFloatAsState(
        targetValue = maxRangeM,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "sonarMaxRange"
    )

    val latestTargets by rememberUpdatedState(targets)
    val latestPose by rememberUpdatedState(observerPose)
    val latestHeadingProvider by rememberUpdatedState(headingRadProvider)
    val latestMaxRange by rememberUpdatedState(animatedMaxRangeM)
    val latestRawMaxRange by rememberUpdatedState(maxRangeM)
    val latestOnSweepStart by rememberUpdatedState(onSonarSweepStart)
    val latestOnTargetHit by rememberUpdatedState(onSonarTargetHit)

    val smoothedPositions = remember { HashMap<String, SmoothedCoord>(128) }
    val lastHitTimestampMs = remember { HashMap<String, Long>(128) }
    val hitInCurrentCycle = remember { HashSet<String>(128) }

    var waveProgress by remember { mutableFloatStateOf(0f) }
    var isWaveActive by remember { mutableStateOf(true) }
    var nowFrameMs by remember { mutableLongStateOf(0L) }
    var sweepSeq by remember { mutableLongStateOf(1L) }

    LaunchedEffect(Unit) {
        var startOriginMs = -1L
        var prevFrameNanos = 0L
        var lastCycleIndex = -1L
        val cyclePeriodMs = 2200L
        val activeSweepMs = 1550L

        while (true) {
            withFrameNanos { frameNanos ->
                val dtSec = if (prevFrameNanos == 0L) {
                    0.016f
                } else {
                    ((frameNanos - prevFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.10f)
                }
                prevFrameNanos = frameNanos
                val lerpAlpha = (1f - exp(-dtSec / 0.25f)).coerceIn(0.02f, 1f)

                val currentMs = frameNanos / 1_000_000L
                if (startOriginMs < 0L) startOriginMs = currentMs
                nowFrameMs = currentMs
                val frameTag = ++sweepSeq

                val elapsedTotal = (currentMs - startOriginMs).coerceAtLeast(0L)
                val cycleIdx = elapsedTotal / cyclePeriodMs
                val inCycleMs = elapsedTotal % cyclePeriodMs

                if (cycleIdx != lastCycleIndex) {
                    lastCycleIndex = cycleIdx
                    hitInCurrentCycle.clear()
                    latestOnSweepStart()
                }

                if (inCycleMs <= activeSweepMs) {
                    isWaveActive = true
                    waveProgress = (inCycleMs.toFloat() / activeSweepMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    isWaveActive = false
                    waveProgress = 1.0f
                }

                val curTargets = latestTargets
                val pose = latestPose
                val headingRad = latestHeadingProvider()
                val cosH = cos(headingRad)
                val sinH = sin(headingRad)
                val effMaxM = latestMaxRange.coerceAtLeast(1.5f)

                var nearestInConeId: String? = null
                var nearestInConeDist = Float.MAX_VALUE

                for (i in 0 until curTargets.size) {
                    val t = curTargets[i]
                    var sm = smoothedPositions[t.id]
                    if (sm == null) {
                        sm = SmoothedCoord(t.estX, t.estY, frameTag)
                        smoothedPositions[t.id] = sm
                    } else {
                        sm.x += (t.estX - sm.x) * lerpAlpha
                        sm.y += (t.estY - sm.y) * lerpAlpha
                        sm.seenFrame = frameTag
                    }

                    if (t.distanceM <= effMaxM * 1.12f) {
                        val dx = sm.x - pose.x
                        val dy = sm.y - pose.y
                        val dist = hypot(dx, dy)
                        val fwd = dx * cosH + dy * sinH
                        val right = dx * sinH - dy * cosH
                        val bearingDeg = Math.toDegrees(atan2(right, fwd).toDouble()).toFloat()

                        if (abs(bearingDeg) <= 60f && dist < nearestInConeDist) {
                            nearestInConeDist = dist
                            nearestInConeId = t.id
                        }
                    }
                }

                if (isWaveActive) {
                    for (i in 0 until curTargets.size) {
                        val t = curTargets[i]
                        if (t.distanceM > effMaxM * 1.12f) continue
                        if (t.id in hitInCurrentCycle) continue
                        val sm = smoothedPositions[t.id] ?: continue
                        val dx = sm.x - pose.x
                        val dy = sm.y - pose.y
                        val dist = hypot(dx, dy)
                        val fwd = dx * cosH + dy * sinH
                        val right = dx * sinH - dy * cosH
                        val bearingDeg = Math.toDegrees(atan2(right, fwd).toDouble()).toFloat()

                        if (abs(bearingDeg) <= 60f) {
                            val normR = (dist / effMaxM).coerceIn(0f, 1f).pow(0.68f)
                            if (waveProgress >= normR) {
                                hitInCurrentCycle.add(t.id)
                                lastHitTimestampMs[t.id] = currentMs
                                latestOnTargetHit(
                                    dist,
                                    effMaxM,
                                    bearingDeg,
                                    t.id == nearestInConeId
                                )
                            }
                        }
                    }
                }

                if (smoothedPositions.size > curTargets.size + 24) {
                    val it = smoothedPositions.entries.iterator()
                    while (it.hasNext()) {
                        val e = it.next()
                        if (e.value.seenFrame != frameTag) {
                            lastHitTimestampMs.remove(e.key)
                            it.remove()
                        }
                    }
                }
            }
        }
    }

    // Pre-allocated zero-GC DrawScope buffers
    val renderedBlips = remember { ArrayList<RenderedBlip>(128) }
    var renderedBlipCount by remember { mutableStateOf(0) }
    val labelCandidates = remember { ArrayList<RadarLabelPlacer.LabelCandidate>(MAX_RADAR_LABELS + 2) }
    val placedLabelsBuf = remember { ArrayList<RadarLabelPlacer.PlacedLabel>(MAX_RADAR_LABELS) }
    val scratchCandidatesBuf = remember { ArrayList<RadarLabelPlacer.LabelCandidate>(MAX_RADAR_LABELS + 2) }
    val labelMetaMap = remember { HashMap<String, LabelMeta>(32) }
    val prevLabeledIds = remember { HashSet<String>(32) }
    val textWidthCache = remember { LruCache<String, Float>(256) }

    val wedgePath = remember { Path() }
    val reusableChevronPath = remember { Path() }
    val boresightDash = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }
    val coastingDash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f) }

    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SonarLightIce.copy(alpha = 0.78f).toArgb()
            textSize = 23f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val degPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SonarLightIce.copy(alpha = 0.85f).toArgb()
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }
    val contactTextPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 23f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .radarPinchAndTapGesture(
                currentMaxRangeM = latestRawMaxRange,
                renderedBlips = renderedBlips,
                renderedBlipCountProvider = { renderedBlipCount },
                onZoomRange = onZoomRange,
                onSelectTarget = onSelectTarget,
                onDoubleTapEmpty = onDoubleTapEmpty
            )
    ) {
        val frameClockMs = nowFrameMs
        val headingRad = headingRadProvider()
        val cosH = cos(headingRad)
        val sinH = sin(headingRad)

        val w = size.width
        val h = size.height
        val originX = w * 0.5f

        // Exact dual-constraint safe-area geometry for 120° MW2 Sonar in Full-Screen & Card modes
        val sidePaddingPx = 28.dp.toPx()
        val originY: Float
        val wedgeRadiusPx: Float
        var safeFrameTop = 0f
        var safeFrameBottom = h

        if (isFullscreen) {
            val rawTopHud = topHudBottomPxProvider()
            val rawBotHud = bottomHudTopPxProvider()
            val effTopHud = if (rawTopHud > 10f) rawTopHud else 64.dp.toPx()
            val effBotHud = if (rawBotHud > effTopHud + 80f) rawBotHud else (h - 118.dp.toPx())

            val safeTop = effTopHud + 28.dp.toPx()
            val safeBottom = effBotHud - 20.dp.toPx()
            safeFrameTop = (effTopHud + 10.dp.toPx()).coerceAtMost(h * 0.35f)
            safeFrameBottom = (effBotHud - 8.dp.toPx()).coerceAtLeast(h * 0.65f)

            val maxRadiusByHeight = (safeBottom - safeTop).coerceAtLeast(100f)
            val maxRadiusByWidth = ((w * 0.5f - sidePaddingPx) / SIN_60_DEG).coerceAtLeast(100f)
            wedgeRadiusPx = min(maxRadiusByHeight, maxRadiusByWidth)
            originY = (safeTop + safeBottom + wedgeRadiusPx) * 0.5f
        } else {
            originY = h * 0.88f
            val maxByHeight = originY - 34f
            val maxByWidth = (w * 0.5f - sidePaddingPx) / SIN_60_DEG
            wedgeRadiusPx = min(maxByHeight, maxByWidth)
        }

        if (wedgeRadiusPx <= 20f) return@Canvas
        val origin = Offset(originX, originY)

        val effectiveMaxM = animatedMaxRangeM.coerceAtLeast(1.5f)
        fun metersToWedgePx(meters: Float): Float {
            val clamped = meters.coerceIn(0f, effectiveMaxM * 1.12f)
            return (clamped / effectiveMaxM).pow(0.68f) * wedgeRadiusPx
        }

        // 1. Fullscreen / Card rectangular millimeter grid + subtle CRT scanlines
        val minorStep = 22.dp.toPx()
        var gx = minorStep
        var idxX = 1
        while (gx < w) {
            val isMajor = idxX % 4 == 0
            drawLine(
                color = if (isMajor) SonarMillimeterMajor.copy(alpha = 0.65f)
                else SonarMillimeterGrid.copy(alpha = 0.55f),
                start = Offset(gx, 0f),
                end = Offset(gx, h),
                strokeWidth = 1f
            )
            gx += minorStep
            idxX++
        }
        var gy = minorStep
        var idxY = 1
        while (gy < h) {
            val isMajor = idxY % 4 == 0
            drawLine(
                color = if (isMajor) SonarMillimeterMajor.copy(alpha = 0.65f)
                else SonarMillimeterGrid.copy(alpha = 0.55f),
                start = Offset(0f, gy),
                end = Offset(w, gy),
                strokeWidth = 1f
            )
            gy += minorStep
            idxY++
        }

        val scanStep = 4.dp.toPx()
        var syLine = 0f
        while (syLine < h) {
            drawLine(
                color = Color.Black.copy(alpha = 0.16f),
                start = Offset(0f, syLine),
                end = Offset(w, syLine),
                strokeWidth = 1f
            )
            syLine += scanStep
        }

        // Tactical viewfinder corner brackets framing the safe instrument zone in Full-Screen mode
        if (isFullscreen && safeFrameBottom > safeFrameTop + 80f) {
            val bLeft = 16.dp.toPx()
            val bRight = w - 16.dp.toPx()
            val arm = 18.dp.toPx()
            val bracketColor = SonarIceBlue.copy(alpha = 0.48f)
            val sw = 2.0f

            // Top-Left
            drawLine(bracketColor, Offset(bLeft, safeFrameTop), Offset(bLeft + arm, safeFrameTop), sw)
            drawLine(bracketColor, Offset(bLeft, safeFrameTop), Offset(bLeft, safeFrameTop + arm), sw)
            // Top-Right
            drawLine(bracketColor, Offset(bRight, safeFrameTop), Offset(bRight - arm, safeFrameTop), sw)
            drawLine(bracketColor, Offset(bRight, safeFrameTop), Offset(bRight, safeFrameTop + arm), sw)
            // Bottom-Left
            drawLine(bracketColor, Offset(bLeft, safeFrameBottom), Offset(bLeft + arm, safeFrameBottom), sw)
            drawLine(bracketColor, Offset(bLeft, safeFrameBottom), Offset(bLeft, safeFrameBottom - arm), sw)
            // Bottom-Right
            drawLine(bracketColor, Offset(bRight, safeFrameBottom), Offset(bRight - arm, safeFrameBottom), sw)
            drawLine(bracketColor, Offset(bRight, safeFrameBottom), Offset(bRight, safeFrameBottom - arm), sw)
        }

        wedgePath.reset()
        wedgePath.moveTo(originX, originY)
        wedgePath.arcTo(
            rect = Rect(
                left = originX - wedgeRadiusPx,
                top = originY - wedgeRadiusPx,
                right = originX + wedgeRadiusPx,
                bottom = originY + wedgeRadiusPx
            ),
            startAngleDegrees = -150f,
            sweepAngleDegrees = 120f,
            forceMoveTo = false
        )
        wedgePath.close()

        drawPath(
            path = wedgePath,
            color = SonarIceBlue.copy(alpha = 0.06f)
        )

        // 2. Outgoing 120-degree Sonar Wave
        if (isWaveActive && waveProgress > 0.01f) {
            val frontR = (waveProgress * wedgeRadiusPx).coerceAtLeast(4f)
            val trailStartFrac = (waveProgress - 0.12f).coerceAtLeast(0f)

            clipPath(wedgePath) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.Transparent,
                        (trailStartFrac / waveProgress).coerceIn(0f, 0.92f) to Color.Transparent,
                        0.96f to SonarWaveCyan.copy(alpha = 0.30f),
                        1.0f to SonarLightIce.copy(alpha = 0.58f),
                        center = origin,
                        radius = frontR
                    ),
                    radius = frontR,
                    center = origin
                )
            }

            drawArc(
                color = SonarLightIce.copy(alpha = 0.90f),
                startAngle = -150f,
                sweepAngle = 120f,
                useCenter = false,
                topLeft = Offset(originX - frontR, originY - frontR),
                size = Size(frontR * 2f, frontR * 2f),
                style = Stroke(width = 2.8f, cap = StrokeCap.Round)
            )
        }

        // 3. Concentric range arcs + 15-degree ticks
        val candidateRings = when {
            effectiveMaxM <= 2.5f -> Rings2p5M
            effectiveMaxM <= 6f -> Rings6M
            effectiveMaxM <= 16f -> Rings16M
            else -> Rings30M
        }
        val lastRingVal = candidateRings[candidateRings.size - 1]
        for (rIdx in candidateRings.indices) {
            val ringM = candidateRings[rIdx]
            if (ringM > effectiveMaxM * 1.05f) continue
            val rPx = metersToWedgePx(ringM)
            val isOuter = abs(ringM - lastRingVal) < 0.1f
            drawArc(
                color = if (isOuter) SonarIceBlue.copy(alpha = 0.78f)
                else SonarIceBlue.copy(alpha = 0.30f),
                startAngle = -150f,
                sweepAngle = 120f,
                useCenter = false,
                topLeft = Offset(originX - rPx, originY - rPx),
                size = Size(rPx * 2f, rPx * 2f),
                style = Stroke(width = if (isOuter) 2.2f else 1.2f)
            )
            val ringLabel = if (ringM < 1f) halfMeterLabel else "${ringM.toInt()}$unitM"
            drawContext.canvas.nativeCanvas.drawText(
                ringLabel,
                originX + 10.dp.toPx(),
                originY - rPx + 20f,
                labelPaint
            )
        }

        var deg = -60
        while (deg <= 60) {
            val rad = Math.toRadians(deg.toDouble()).toFloat()
            val sinA = sin(rad)
            val cosA = cos(rad)
            val outerPt = Offset(originX + wedgeRadiusPx * sinA, originY - wedgeRadiusPx * cosA)

            if (deg == -60 || deg == 60) {
                drawLine(
                    color = SonarIceBlue.copy(alpha = 0.78f),
                    start = origin,
                    end = outerPt,
                    strokeWidth = 2.2f,
                    cap = StrokeCap.Round
                )
            } else if (deg == 0) {
                drawLine(
                    color = SonarLightIce.copy(alpha = 0.55f),
                    start = origin,
                    end = outerPt,
                    strokeWidth = 1.6f,
                    pathEffect = boresightDash
                )
            } else if (deg % 30 == 0) {
                val innerPt = Offset(originX + wedgeRadiusPx * 0.16f * sinA, originY - wedgeRadiusPx * 0.16f * cosA)
                drawLine(
                    color = SonarIceBlue.copy(alpha = 0.22f),
                    start = innerPt,
                    end = outerPt,
                    strokeWidth = 1.1f
                )
            }

            val tickLen = if (deg % 30 == 0) 11f else 6f
            val tickInner = Offset(
                originX + (wedgeRadiusPx - tickLen) * sinA,
                originY - (wedgeRadiusPx - tickLen) * cosA
            )
            drawLine(
                color = SonarLightIce.copy(alpha = 0.82f),
                start = tickInner,
                end = outerPt,
                strokeWidth = if (deg % 30 == 0) 2.0f else 1.3f
            )

            if (deg % 30 == 0) {
                val lblR = wedgeRadiusPx + 16f
                val lx = (originX + lblR * sinA).coerceIn(22f, w - 22f)
                val ly = originY - lblR * cosA + 5f
                val txt = if (deg > 0) "+$deg°" else "$deg°"
                drawContext.canvas.nativeCanvas.drawText(txt, lx, ly, degPaint)
            }
            deg += 15
        }

        // 4. Contacts strictly inside scale + Off-Bore Chevron (zero-allocation pool + max 12 labels)
        var hitCount = 0
        labelCandidates.clear()
        val trackedLockId = geigerTargetId ?: selectedTargetId

        for (i in 0 until targets.size) {
            val target = targets[i]
            val sm = smoothedPositions[target.id]
            val wx = sm?.x ?: target.estX
            val wy = sm?.y ?: target.estY
            val dx = wx - observerPose.x
            val dy = wy - observerPose.y
            val distFromUser = hypot(dx, dy)
            val fwd = dx * cosH + dy * sinH
            val right = dx * sinH - dy * cosH
            val relRad = atan2(right, fwd)
            val relDeg = Math.toDegrees(relRad.toDouble()).toFloat()

            val inScale = target.distanceM <= effectiveMaxM * 1.12f
            val isInsideCone = abs(relDeg) <= 60f && inScale

            if (isInsideCone) {
                val rPx = min(wedgeRadiusPx, metersToWedgePx(distFromUser))
                val blipPos = Offset(
                    x = originX + rPx * sin(relRad),
                    y = originY - rPx * cos(relRad)
                )

                val statusMul = if (target.status == TargetStatus.COASTING) 0.45f else 1.0f
                val hitTs = lastHitTimestampMs[target.id]
                val ageMs = if (hitTs != null) (frameClockMs - hitTs).coerceAtLeast(0L) else 9_999L
                val decayLinear = (1.0f - ageMs.toFloat() / 2150f).coerceIn(0f, 1f)
                val phosphorAlpha = ((0.12f + 0.88f * decayLinear * decayLinear) * statusMul).coerceIn(0.10f, 1.0f)

                if (!target.isAzimuthConverged && rPx > 14f) {
                    val startArcDeg = (-90f + relDeg - 22f).coerceAtLeast(-150f)
                    val endArcDeg = (-90f + relDeg + 22f).coerceAtMost(-30f)
                    if (endArcDeg > startArcDeg) {
                        drawArc(
                            color = SonarIceBlue.copy(alpha = 0.28f * statusMul),
                            startAngle = startArcDeg,
                            sweepAngle = endArcDeg - startArcDeg,
                            useCenter = false,
                            topLeft = Offset(originX - rPx, originY - rPx),
                            size = Size(rPx * 2f, rPx * 2f),
                            style = Stroke(width = 1.6f)
                        )
                    }
                }

                if (ageMs in 0L..250L) {
                    val rippleFrac = ageMs.toFloat() / 250f
                    drawCircle(
                        color = SonarContactGlow.copy(alpha = (1f - rippleFrac) * 0.88f * statusMul),
                        radius = 8f + 28f * rippleFrac,
                        center = blipPos,
                        style = Stroke(width = 2.4f)
                    )
                }

                val glowRadius = 14f + 8f * decayLinear
                drawCircle(
                    color = SonarContactGlow.copy(alpha = 0.22f * phosphorAlpha),
                    radius = glowRadius,
                    center = blipPos
                )

                if (target.status == TargetStatus.COASTING) {
                    drawCircle(
                        color = SonarLightIce.copy(alpha = 0.45f),
                        radius = 11f,
                        center = blipPos,
                        style = Stroke(width = 1.6f, pathEffect = coastingDash)
                    )
                }

                val isLocked = target.id == geigerTargetId
                val isSelected = target.id == selectedTargetId
                if (isLocked || isSelected) {
                    drawCircle(
                        color = SonarContactCore.copy(alpha = max(0.55f, phosphorAlpha)),
                        radius = 14f,
                        center = blipPos,
                        style = Stroke(width = 2.0f)
                    )
                }

                drawCircle(
                    color = SonarContactCore.copy(alpha = phosphorAlpha),
                    radius = 5.8f + 2.0f * decayLinear,
                    center = blipPos
                )

                val canAcceptLabel = (phosphorAlpha >= 0.30f || target.id == trackedLockId) &&
                    (isLocked || isSelected || labelCandidates.size < MAX_RADAR_LABELS)
                if (canAcceptLabel) {
                    val distText = formatTenthsMeters(target.distanceM, unitM)
                    val ageSuffix = if (target.status == TargetStatus.COASTING) " · ${target.ageSec}$unitS" else ""
                    val callout = "${target.displayName.take(12)} $distText$ageSuffix"
                    val meta = labelMetaMap.getOrPut(target.id) { LabelMeta() }
                    meta.text = callout
                    meta.alpha = max(0.45f * statusMul, phosphorAlpha)

                    val textW = measureCachedText(contactTextPaint, textWidthCache, callout) + 10f
                    labelCandidates.add(
                        RadarLabelPlacer.LabelCandidate(
                            id = target.id,
                            markerX = blipPos.x,
                            markerY = blipPos.y,
                            markerRadiusPx = 8f,
                            textWidthPx = textW,
                            textHeightPx = 26f,
                            distanceM = target.distanceM,
                            isLocked = isLocked,
                            isSelected = isSelected,
                            wasLabeledPrevFrame = target.id in prevLabeledIds
                        )
                    )
                }

                val slot = if (hitCount < renderedBlips.size) {
                    renderedBlips[hitCount]
                } else {
                    RenderedBlip().also { renderedBlips.add(it) }
                }
                slot.targetId = target.id
                slot.x = blipPos.x
                slot.y = blipPos.y
                slot.hitRadiusPx = 42f
                hitCount++
            } else if (target.id == trackedLockId) {
                if (abs(relDeg) > 60f) {
                    val isLeft = relDeg < 0f
                    val pulse = 0.45f + 0.55f * abs(sin((frameClockMs % 900L).toFloat() / 900f * Math.PI.toFloat()))
                    val boundaryDeg = if (isLeft) -60.0 else 60.0
                    val bRad = Math.toRadians(boundaryDeg).toFloat()
                    val midR = wedgeRadiusPx * 0.56f
                    val anchorX = (originX + midR * sin(bRad) + (if (isLeft) -16f else 16f))
                        .coerceIn(22f, w - 22f)
                    val anchorY = originY - midR * cos(bRad)
                    val dirSign = if (isLeft) -1f else 1f

                    for (offsetIdx in 0..1) {
                        val shiftX = dirSign * offsetIdx * 10f
                        reusableChevronPath.reset()
                        reusableChevronPath.moveTo(anchorX + shiftX - dirSign * 8f, anchorY - 11f)
                        reusableChevronPath.lineTo(anchorX + shiftX + dirSign * 4f, anchorY)
                        reusableChevronPath.lineTo(anchorX + shiftX - dirSign * 8f, anchorY + 11f)
                        drawPath(
                            path = reusableChevronPath,
                            color = SonarContactGlow.copy(alpha = pulse),
                            style = Stroke(width = 3.0f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                } else if (!inScale) {
                    val rimX = originX + (wedgeRadiusPx + 6f) * sin(relRad)
                    val rimY = originY - (wedgeRadiusPx + 6f) * cos(relRad)
                    rotate(degrees = relDeg, pivot = Offset(rimX, rimY)) {
                        reusableChevronPath.reset()
                        reusableChevronPath.moveTo(rimX - 9f, rimY + 6f)
                        reusableChevronPath.lineTo(rimX, rimY - 5f)
                        reusableChevronPath.lineTo(rimX + 9f, rimY + 6f)
                        drawPath(
                            path = reusableChevronPath,
                            color = SonarContactGlow,
                            style = Stroke(width = 3.0f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                }
            }
        }

        RadarLabelPlacer.placeLabelsInto(
            candidates = labelCandidates,
            viewportWidth = w,
            viewportHeight = if (isFullscreen) safeFrameBottom.coerceAtLeast(160f) else h,
            maxLabels = if (isFullscreen) MAX_RADAR_LABELS else 8,
            outPlaced = placedLabelsBuf,
            scratchSorted = scratchCandidatesBuf
        )
        prevLabeledIds.clear()
        for (pIdx in 0 until placedLabelsBuf.size) {
            val pl = placedLabelsBuf[pIdx]
            prevLabeledIds.add(pl.id)
            val meta = labelMetaMap[pl.id] ?: continue
            if (isFullscreen && pl.bounds.top < safeFrameTop) continue
            contactTextPaint.color = SonarContactCore.copy(alpha = meta.alpha).toArgb()
            drawContext.canvas.nativeCanvas.drawText(meta.text, pl.drawX, pl.baselineY, contactTextPaint)
        }

        renderedBlipCount = hitCount

        drawCircle(
            color = SonarContactGlow.copy(alpha = 0.30f),
            radius = 12f,
            center = origin
        )
        drawCircle(
            color = SonarContactCore,
            radius = 5.5f,
            center = origin
        )
    }
}

@Composable
fun TacticalRadarCanvas(
    targets: List<TargetUiItem>,
    observerPose: ObserverPose,
    headingRadProvider: () -> Float,
    compassDegProvider: () -> Float,
    inspectedParticles: PackedPoints2D = PackedPoints2D.Empty,
    maxRangeM: Float,
    isHeadUp: Boolean,
    isFullscreen: Boolean = false,
    selectedTargetId: String?,
    geigerTargetId: String?,
    anchorState: AnchorNodeState = AnchorNodeState(),
    onZoomRange: (Float) -> Unit,
    onSelectTarget: (String?) -> Unit,
    onDoubleTapEmpty: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val unitM = stringResource(R.string.unit_meters_short)
    val unitS = stringResource(R.string.unit_seconds_short)
    val halfMeterLabel = stringResource(R.string.scale_half_meter)
    val anchorMarkerLabel = stringResource(R.string.radar_marker_anchor)
    val droneMarkerLabel = stringResource(R.string.drone_label_tag)
    val pilotMarkerLabel = stringResource(R.string.pilot_label_tag)

    val primaryAccent = MaterialTheme.colorScheme.primary
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridRingColor = MaterialTheme.colorScheme.outlineVariant
    val labelBackdropColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.84f)

    val animatedMaxRangeM by animateFloatAsState(
        targetValue = maxRangeM,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "radarMaxRange"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "radarSweep")
    val sweepAngleDeg by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweepAngle"
    )
    val pulsePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "lockPulse"
    )

    val latestRawMaxRange by rememberUpdatedState(maxRangeM)

    // Pre-allocated zero-GC DrawScope structures
    val smoothedPositions = remember { HashMap<String, SmoothedCoord>(128) }
    val renderedBlips = remember { ArrayList<RenderedBlip>(128) }
    var renderedBlipCount by remember { mutableStateOf(0) }
    val labelCandidates = remember { ArrayList<RadarLabelPlacer.LabelCandidate>(MAX_RADAR_LABELS + 2) }
    val placedLabelsBuf = remember { ArrayList<RadarLabelPlacer.PlacedLabel>(MAX_RADAR_LABELS) }
    val scratchCandidatesBuf = remember { ArrayList<RadarLabelPlacer.LabelCandidate>(MAX_RADAR_LABELS + 2) }
    val labelMetaMap = remember { HashMap<String, LabelMeta>(32) }
    val prevLabeledIds = remember { HashSet<String>(32) }
    val textWidthCache = remember { LruCache<String, Float>(256) }

    var prevDrawNanos by remember { mutableLongStateOf(0L) }
    var drawFrameSeq by remember { mutableLongStateOf(1L) }

    val reusablePath = remember { Path() }
    val dashedHaloEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 9f), 0f) }
    val coastingDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f) }
    val uncertaintyArcDash = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f) }
    val tetherDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(9f, 7f), 0f) }

    val markerTagPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 20f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val ringLabelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
    }
    val degreePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }
    val calloutPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 23f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

    ringLabelPaint.color = onSurfaceVariantColor.copy(alpha = 0.78f).toArgb()
    degreePaint.color = onSurfaceVariantColor.copy(alpha = 0.88f).toArgb()

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .radarPinchAndTapGesture(
                currentMaxRangeM = latestRawMaxRange,
                renderedBlips = renderedBlips,
                renderedBlipCountProvider = { renderedBlipCount },
                onZoomRange = onZoomRange,
                onSelectTarget = onSelectTarget,
                onDoubleTapEmpty = onDoubleTapEmpty
            )
    ) {
        // Read high-frequency IMU heading & compass strictly inside DrawScope (0 widget recompositions!)
        val headingRad = headingRadProvider()
        val compassDeg = compassDegProvider()
        val cosH = cos(headingRad)
        val sinH = sin(headingRad)
        val gridRotDeg = if (isHeadUp) -compassDeg else 0f

        val nowNanos = System.nanoTime()
        val dtSec = if (prevDrawNanos == 0L) {
            0.016f
        } else {
            ((nowNanos - prevDrawNanos) / 1_000_000_000f).coerceIn(0.001f, 0.10f)
        }
        prevDrawNanos = nowNanos
        val lerpAlpha = (1f - exp(-dtSec / 0.22f)).coerceIn(0.03f, 1f)
        val frameTag = ++drawFrameSeq

        val centerX = size.width * 0.5f
        val centerY = if (isFullscreen) size.height * 0.48f else size.height * 0.5f
        val center = Offset(centerX, centerY)

        // Leave +26.dp side breathing room so external +14.dp cardinal degree pills (90° / 270°) fit cleanly
        val maxRadiusPx = if (isFullscreen) {
            (size.width * 0.5f - 28.dp.toPx()).coerceAtLeast(24f)
        } else {
            (min(size.width, size.height) * 0.41f).coerceAtLeast(24f)
        }
        if (maxRadiusPx <= 12f) return@Canvas

        val effectiveMaxM = animatedMaxRangeM.coerceAtLeast(1.5f)
        val maxRangeMult = if (isFullscreen) 1.52f else 1.12f
        val outerR125Px = 1.25f.pow(0.68f) * maxRadiusPx
        val outerR150Px = 1.50f.pow(0.68f) * maxRadiusPx
        val maxPlotRadiusPx = if (isFullscreen) outerR150Px else maxRadiusPx * 1.04f

        fun metersToRadiusPx(meters: Float): Float {
            val clamped = meters.coerceIn(0f, effectiveMaxM * maxRangeMult)
            return (clamped / effectiveMaxM).pow(0.68f) * maxRadiusPx
        }

        fun screenAngleForWorld(wx: Float, wy: Float): Float {
            val dx = wx - observerPose.x
            val dy = wy - observerPose.y
            return if (isHeadUp) {
                val forwardProj = dx * cosH + dy * sinH
                val rightProj = dx * sinH - dy * cosH
                atan2(rightProj, forwardProj)
            } else {
                atan2(-dy, dx)
            }
        }

        fun worldToScreenOffset(wx: Float, wy: Float): Offset {
            val distM = hypot(wx - observerPose.x, wy - observerPose.y)
            val relAngle = screenAngleForWorld(wx, wy)
            val rPx = min(maxPlotRadiusPx, metersToRadiusPx(distM))
            return Offset(
                x = (centerX + rPx * sin(relAngle)).coerceIn(14f, size.width - 14f),
                y = (centerY - rPx * cos(relAngle)).coerceIn(14f, size.height - 14f)
            )
        }

        drawCircle(
            color = primaryAccent.copy(alpha = 0.035f),
            radius = maxRadiusPx,
            center = center
        )

        rotate(degrees = gridRotDeg, pivot = center) {
            var deg = 0
            while (deg < 360) {
                val rad = Math.toRadians(deg.toDouble()).toFloat()
                val isCardinal = deg % 90 == 0
                val innerR = maxRadiusPx * 0.12f
                val spokeOuterR = if (isFullscreen) outerR150Px * 1.04f else maxRadiusPx
                val start = Offset(centerX + innerR * sin(rad), centerY - innerR * cos(rad))
                val end = Offset(centerX + spokeOuterR * sin(rad), centerY - spokeOuterR * cos(rad))
                drawLine(
                    color = if (isCardinal) gridRingColor.copy(alpha = 0.42f)
                    else gridRingColor.copy(alpha = 0.18f),
                    start = start,
                    end = end,
                    strokeWidth = if (isCardinal) 1.5f else 1.0f
                )
                deg += 30
            }
        }

        // Concentric range rings with labels shifted along the +16° ray (+11.dp right of 0° spoke)
        val candidateRings = when {
            effectiveMaxM <= 2.5f -> Rings2p5M
            effectiveMaxM <= 6f -> Rings6M
            effectiveMaxM <= 16f -> Rings16M
            else -> Rings30M
        }
        val lastRingVal = candidateRings[candidateRings.size - 1]
        val minRightShiftPx = 11.dp.toPx()

        for (rIdx in candidateRings.indices) {
            val ringM = candidateRings[rIdx]
            if (ringM > effectiveMaxM * 1.05f) continue
            val rPx = metersToRadiusPx(ringM)
            val isOuter = abs(ringM - lastRingVal) < 0.1f
            drawCircle(
                color = if (isOuter) primaryAccent.copy(alpha = 0.36f)
                else gridRingColor.copy(alpha = 0.30f),
                radius = rPx,
                center = center,
                style = Stroke(width = if (isOuter) 1.8f else 1.1f)
            )
            val ringText = if (ringM < 1f) halfMeterLabel else "${ringM.toInt()} $unitM"
            val labelX = max(centerX + minRightShiftPx, centerX + rPx * SIN_16_DEG + 4.dp.toPx())
            val labelY = centerY - rPx * COS_16_DEG + 18f
            drawContext.canvas.nativeCanvas.drawText(ringText, labelX, labelY, ringLabelPaint)
        }

        // Full-Screen Portrait Extension: Outer 1.25x & 1.50x concentric range arcs with soft edge fade
        if (isFullscreen) {
            for (extIdx in 0..1) {
                val mult = if (extIdx == 0) 1.25f else 1.50f
                val alphaRing = if (extIdx == 0) 0.20f else 0.12f
                val extMeters = effectiveMaxM * mult
                val rExt = if (extIdx == 0) outerR125Px else outerR150Px

                drawCircle(
                    color = primaryAccent.copy(alpha = alphaRing),
                    radius = rExt,
                    center = center,
                    style = Stroke(width = 1.2f, pathEffect = uncertaintyArcDash)
                )

                val extText = if (abs(extMeters - extMeters.toInt()) < 0.15f) {
                    "${extMeters.toInt()} $unitM"
                } else {
                    formatTenthsMeters(extMeters, " $unitM")
                }
                val topX = max(centerX + minRightShiftPx, centerX + rExt * SIN_16_DEG + 4.dp.toPx())
                val topY = centerY - rExt * COS_16_DEG + 18f
                if (topY > 78.dp.toPx()) {
                    ringLabelPaint.color = onSurfaceVariantColor.copy(alpha = alphaRing * 2.8f).toArgb()
                    drawContext.canvas.nativeCanvas.drawText(extText, topX, topY, ringLabelPaint)
                }
                val botY = centerY + rExt * COS_16_DEG - 8f
                if (botY < size.height - 135.dp.toPx()) {
                    ringLabelPaint.color = onSurfaceVariantColor.copy(alpha = alphaRing * 2.8f).toArgb()
                    drawContext.canvas.nativeCanvas.drawText(extText, topX, botY, ringLabelPaint)
                }
            }
            ringLabelPaint.color = onSurfaceVariantColor.copy(alpha = 0.78f).toArgb()
        }

        // External cardinal degree pills (`0°`, `90°`, `180°`, `270°`) at `mainRadius + 14.dp` with clean pill backdrop
        val cardinalOffsetPx = maxRadiusPx + 14.dp.toPx()
        val pillCorner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        for (cIdx in CardinalDegrees.indices) {
            val worldDeg = CardinalDegrees[cIdx]
            val label = CardinalStrings[cIdx]
            val screenDeg = worldDeg + gridRotDeg
            val rad = Math.toRadians(screenDeg.toDouble()).toFloat()
            val lx = (centerX + cardinalOffsetPx * sin(rad)).coerceIn(22f, size.width - 22f)
            val ly = (centerY - cardinalOffsetPx * cos(rad)).coerceIn(20f, size.height - 20f)
            val textW = measureCachedText(degreePaint, textWidthCache, label)
            val pillW = textW + 12f
            val pillH = 26f

            drawRoundRect(
                color = labelBackdropColor,
                topLeft = Offset(lx - pillW * 0.5f, ly - pillH * 0.5f),
                size = Size(pillW, pillH),
                cornerRadius = pillCorner
            )
            drawContext.canvas.nativeCanvas.drawText(label, lx, ly + 8f, degreePaint)
        }

        // Fixed 12-o'clock forward tick mark
        drawLine(
            color = primaryAccent.copy(alpha = 0.85f),
            start = Offset(centerX, centerY - maxRadiusPx - 5f),
            end = Offset(centerX, centerY - maxRadiusPx + 8f),
            strokeWidth = 3.0f,
            cap = StrokeCap.Round
        )

        // Clean 45° Trailing Sweep Sector (Fill-only quadratic fade, ZERO parasitic second radial seam!)
        // + Strictly ONE crisp leading-edge radial line!
        rotate(degrees = sweepAngleDeg - 90f, pivot = center) {
            val arcTopLeft = Offset(centerX - maxRadiusPx, centerY - maxRadiusPx)
            val arcSize = Size(maxRadiusPx * 2f, maxRadiusPx * 2f)
            val sliceCount = 15
            val sliceSpanDeg = 45f / sliceCount.toFloat()
            for (s in 0 until sliceCount) {
                val frac = (s + 1).toFloat() / sliceCount.toFloat()
                val sliceAlpha = 0.19f * frac * frac
                val startDeg = -45f + s * sliceSpanDeg
                drawArc(
                    color = primaryAccent.copy(alpha = sliceAlpha),
                    startAngle = startDeg,
                    sweepAngle = sliceSpanDeg + 0.35f,
                    useCenter = true,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Fill
                )
            }
            drawLine(
                color = primaryAccent.copy(alpha = 0.62f),
                start = center,
                end = Offset(centerX + maxRadiusPx, centerY),
                strokeWidth = 1.8f,
                cap = StrokeCap.Round
            )
        }

        // Single-target flat FloatArray particle cloud (zero Pair allocations)
        val activeInspectId = geigerTargetId ?: selectedTargetId
        if (activeInspectId != null && inspectedParticles.count > 0) {
            val inspectTarget = targets.firstOrNull { it.id == activeInspectId }
            if (inspectTarget != null && inspectTarget.distanceM <= effectiveMaxM * maxRangeMult) {
                val particleColor = RadarBandColors.colorForBand(
                    inspectTarget.band,
                    inspectTarget.id == geigerTargetId
                ).copy(alpha = 0.34f)
                val xy = inspectedParticles.xy
                for (pIdx in 0 until inspectedParticles.count) {
                    val px = xy[pIdx * 2]
                    val py = xy[pIdx * 2 + 1]
                    if (hypot(px - observerPose.x, py - observerPose.y) <= effectiveMaxM * maxRangeMult) {
                        drawCircle(
                            color = particleColor,
                            radius = 2.4f,
                            center = worldToScreenOffset(px, py)
                        )
                    }
                }
            }
        }

        // Cooperative 2-RX Stationary Anchor Marker + Baseline Link
        if (anchorState.isPlaced) {
            val anchorScreen = worldToScreenOffset(anchorState.x, anchorState.y)
            drawLine(
                color = RadarBandColors.SignalGood.copy(alpha = 0.34f),
                start = center,
                end = anchorScreen,
                strokeWidth = 1.6f,
                pathEffect = tetherDashEffect
            )
            val diamondR = 9.5f
            reusablePath.reset()
            reusablePath.moveTo(anchorScreen.x, anchorScreen.y - diamondR)
            reusablePath.lineTo(anchorScreen.x + diamondR, anchorScreen.y)
            reusablePath.lineTo(anchorScreen.x, anchorScreen.y + diamondR)
            reusablePath.lineTo(anchorScreen.x - diamondR, anchorScreen.y)
            reusablePath.close()

            drawCircle(
                color = RadarBandColors.SignalGood.copy(alpha = 0.20f),
                radius = 15f,
                center = anchorScreen
            )
            drawPath(path = reusablePath, color = RadarBandColors.SignalGood)
            markerTagPaint.color = RadarBandColors.SignalGood.toArgb()
            drawContext.canvas.nativeCanvas.drawText(
                anchorMarkerLabel,
                anchorScreen.x + 12f,
                anchorScreen.y + 6f,
                markerTagPaint
            )
        }

        // Single-pass coordinate interpolation + zero-allocation blip rendering + max-12 priority labels
        var hitCount = 0
        var inScaleSeenCount = 0
        labelCandidates.clear()
        val labelTopSafePx = if (isFullscreen) 64.dp.toPx() else 14f
        val labelBotSafePx = if (isFullscreen) size.height - 120.dp.toPx() else size.height - 14f

        for (i in 0 until targets.size) {
            val target = targets[i]
            var sm = smoothedPositions[target.id]
            if (sm == null) {
                sm = SmoothedCoord(target.estX, target.estY, frameTag)
                smoothedPositions[target.id] = sm
            } else {
                sm.x += (target.estX - sm.x) * lerpAlpha
                sm.y += (target.estY - sm.y) * lerpAlpha
                sm.seenFrame = frameTag
            }

            if (target.distanceM > effectiveMaxM * maxRangeMult) continue

            val isLocked = target.id == geigerTargetId
            val isSelected = target.id == selectedTargetId
            val isTop3 = inScaleSeenCount < 3
            inScaleSeenCount++

            val isCoasting = target.status == TargetStatus.COASTING
            val statusAlpha = if (isCoasting) 0.45f else 1.0f
            val baseColor = RadarBandColors.colorForBand(target.band, isLocked)

            val wx = sm.x
            val wy = sm.y
            val relAngleRad = screenAngleForWorld(wx, wy)
            val distFromUser = hypot(wx - observerPose.x, wy - observerPose.y)
            val rPx = min(maxPlotRadiusPx, metersToRadiusPx(distFromUser))
            val blipPos = Offset(
                x = (centerX + rPx * sin(relAngleRad)).coerceIn(14f, size.width - 14f),
                y = (centerY - rPx * cos(relAngleRad)).coerceIn(labelTopSafePx, labelBotSafePx)
            )

            if (!target.isAzimuthConverged && rPx > 14f && inScaleSeenCount <= 16) {
                val centerArcDeg = Math.toDegrees(relAngleRad.toDouble()).toFloat() - 90f
                drawArc(
                    color = baseColor.copy(alpha = 0.26f * statusAlpha),
                    startAngle = centerArcDeg - 38f,
                    sweepAngle = 76f,
                    useCenter = false,
                    topLeft = Offset(centerX - rPx, centerY - rPx),
                    size = Size(rPx * 2f, rPx * 2f),
                    style = Stroke(width = 1.5f, pathEffect = uncertaintyArcDash)
                )
            }

            if (isSelected || isLocked || (isTop3 && target.isAzimuthConverged)) {
                val outerR = metersToRadiusPx(distFromUser + target.confidenceRadiusM)
                val innerR = metersToRadiusPx(max(0f, distFromUser - target.confidenceRadiusM))
                val haloRadiusPx = ((outerR - innerR) * 0.5f).coerceIn(14f, maxRadiusPx * 0.42f)

                if (isSelected || isLocked) {
                    drawCircle(
                        color = baseColor.copy(alpha = 0.14f * statusAlpha),
                        radius = haloRadiusPx,
                        center = blipPos
                    )
                    drawCircle(
                        color = baseColor.copy(alpha = 0.65f * statusAlpha),
                        radius = haloRadiusPx,
                        center = blipPos,
                        style = Stroke(width = 2.0f, pathEffect = dashedHaloEffect)
                    )
                } else {
                    drawCircle(
                        color = baseColor.copy(alpha = 0.08f * statusAlpha),
                        radius = haloRadiusPx,
                        center = blipPos,
                        style = Stroke(width = 1.2f)
                    )
                }
            }

            if (isLocked) {
                val pulseRadius = 15f + 14f * pulsePhase
                drawCircle(
                    color = RadarBandColors.LockedWhite.copy(alpha = (0.80f - 0.55f * pulsePhase) * statusAlpha),
                    radius = pulseRadius,
                    center = blipPos,
                    style = Stroke(width = 2.6f)
                )
                drawLine(
                    color = RadarBandColors.LockedWhite.copy(alpha = 0.35f * statusAlpha),
                    start = center,
                    end = blipPos,
                    strokeWidth = 1.5f
                )
            } else if (isSelected) {
                drawCircle(
                    color = primaryAccent.copy(alpha = statusAlpha),
                    radius = 14f,
                    center = blipPos,
                    style = Stroke(width = 2.2f)
                )
            }

            if (isCoasting) {
                drawCircle(
                    color = baseColor.copy(alpha = 0.55f),
                    radius = 11.5f,
                    center = blipPos,
                    style = Stroke(width = 1.7f, pathEffect = coastingDashEffect)
                )
            }

            val glowR = if (isSelected || isLocked) 16f else 11.5f
            drawCircle(
                color = baseColor.copy(alpha = 0.18f * statusAlpha),
                radius = glowR,
                center = blipPos
            )

            val dotR = if (isLocked || isSelected) 7.5f else 5.8f
            if (target.ecosystem == EcosystemType.OPEN_DRONE_ID) {
                val pX = target.pilotLocalX
                val pY = target.pilotLocalY
                if (pX != null && pY != null) {
                    val pilotScreen = worldToScreenOffset(pX, pY)
                    drawLine(
                        color = RadarBandColors.Wifi24Amber.copy(alpha = 0.72f * statusAlpha),
                        start = blipPos,
                        end = pilotScreen,
                        strokeWidth = 2.0f,
                        pathEffect = tetherDashEffect
                    )
                    drawCircle(
                        color = RadarBandColors.Wifi24Amber.copy(alpha = 0.22f * statusAlpha),
                        radius = 12f,
                        center = pilotScreen
                    )
                    drawRect(
                        color = RadarBandColors.Wifi24Amber.copy(alpha = statusAlpha),
                        topLeft = Offset(pilotScreen.x - 5.5f, pilotScreen.y - 5.5f),
                        size = Size(11f, 11f)
                    )
                    markerTagPaint.color = RadarBandColors.Wifi24Amber.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(
                        pilotMarkerLabel,
                        pilotScreen.x + 9f,
                        pilotScreen.y + 6f,
                        markerTagPaint
                    )
                }

                val uavR = dotR + 3.5f
                reusablePath.reset()
                reusablePath.moveTo(blipPos.x, blipPos.y - uavR)
                reusablePath.lineTo(blipPos.x + uavR, blipPos.y)
                reusablePath.lineTo(blipPos.x, blipPos.y + uavR)
                reusablePath.lineTo(blipPos.x - uavR, blipPos.y)
                reusablePath.close()
                drawPath(path = reusablePath, color = baseColor.copy(alpha = statusAlpha))
                for (armSignX in -1..1 step 2) {
                    for (armSignY in -1..1 step 2) {
                        drawCircle(
                            color = baseColor.copy(alpha = 0.85f * statusAlpha),
                            radius = 3.2f,
                            center = Offset(blipPos.x + armSignX * 8.5f, blipPos.y + armSignY * 8.5f),
                            style = Stroke(width = 1.5f)
                        )
                    }
                }
            } else {
                drawCircle(
                    color = baseColor.copy(alpha = statusAlpha),
                    radius = dotR,
                    center = blipPos
                )
            }

            // Strict budget: build & measure callout strings for at most 12 highest-priority targets!
            // `targets` is already pre-sorted by ascending `distanceM`.
            val shouldQueueLabel = isLocked ||
                isSelected ||
                target.ecosystem == EcosystemType.OPEN_DRONE_ID ||
                labelCandidates.size < MAX_RADAR_LABELS

            if (shouldQueueLabel) {
                val tierPrefix = when (target.elevationTier) {
                    ElevationTier.CEILING_HIGH -> "▲ "
                    ElevationTier.FLOOR_LOW -> "▼ "
                    ElevationTier.DESK_MID -> ""
                }
                val baseTitle = if (target.ecosystem == EcosystemType.OPEN_DRONE_ID) {
                    "$droneMarkerLabel ${target.displayName.take(10)}"
                } else {
                    target.displayName.take(14)
                }
                val distText = formatTenthsMeters(target.distanceM, unitM)
                val agePart = if (isCoasting) " · ${target.ageSec}$unitS" else ""
                val labelStr = "$tierPrefix$baseTitle · $distText$agePart"

                val meta = labelMetaMap.getOrPut(target.id) { LabelMeta() }
                meta.text = labelStr
                meta.alpha = if (isCoasting) 0.58f else 0.94f

                val textW = measureCachedText(calloutPaint, textWidthCache, labelStr) + 12f
                // Converged targets receive a -0.35m tie-break preference over unconverged rings
                val priorityDist = if (target.isAzimuthConverged) target.distanceM - 0.35f else target.distanceM

                labelCandidates.add(
                    RadarLabelPlacer.LabelCandidate(
                        id = target.id,
                        markerX = blipPos.x,
                        markerY = blipPos.y,
                        markerRadiusPx = dotR + 2f,
                        textWidthPx = textW,
                        textHeightPx = 27f,
                        distanceM = priorityDist,
                        isLocked = isLocked,
                        isSelected = isSelected,
                        wasLabeledPrevFrame = target.id in prevLabeledIds
                    )
                )
            }

            val slot = if (hitCount < renderedBlips.size) {
                renderedBlips[hitCount]
            } else {
                RenderedBlip().also { renderedBlips.add(it) }
            }
            slot.targetId = target.id
            slot.x = blipPos.x
            slot.y = blipPos.y
            slot.hitRadiusPx = 42f
            hitCount++
        }

        if (smoothedPositions.size > targets.size + 24) {
            val iter = smoothedPositions.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().value.seenFrame != frameTag) iter.remove()
            }
        }

        // Single directional chevron on radar rim if locked/selected target is beyond current scale
        if (activeInspectId != null) {
            val offScaleLocked = targets.firstOrNull {
                it.id == activeInspectId && it.distanceM > effectiveMaxM * maxRangeMult
            }
            if (offScaleLocked != null) {
                val sm = smoothedPositions[offScaleLocked.id]
                val wx = sm?.x ?: offScaleLocked.estX
                val wy = sm?.y ?: offScaleLocked.estY
                val relRad = screenAngleForWorld(wx, wy)
                val relDeg = Math.toDegrees(relRad.toDouble()).toFloat()
                val rimR = maxRadiusPx + 4f
                val rimPt = Offset(centerX + rimR * sin(relRad), centerY - rimR * cos(relRad))
                val chevColor = RadarBandColors.colorForBand(offScaleLocked.band, offScaleLocked.id == geigerTargetId)

                rotate(degrees = relDeg, pivot = rimPt) {
                    reusablePath.reset()
                    reusablePath.moveTo(rimPt.x - 10f, rimPt.y + 7f)
                    reusablePath.lineTo(rimPt.x, rimPt.y - 6f)
                    reusablePath.lineTo(rimPt.x + 10f, rimPt.y + 7f)
                    drawPath(
                        path = reusablePath,
                        color = chevColor,
                        style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                val offLabel = formatTenthsMeters(offScaleLocked.distanceM, unitM)
                calloutPaint.color = chevColor.toArgb()
                val lblPt = Offset(
                    (centerX + (maxRadiusPx - 24f) * sin(relRad)).coerceIn(32f, size.width - 72f),
                    (centerY - (maxRadiusPx - 24f) * cos(relRad)).coerceIn(28f, size.height - 16f)
                )
                drawContext.canvas.nativeCanvas.drawText(offLabel, lblPt.x - 22f, lblPt.y, calloutPaint)
            }
        }

        // Zero-allocation AABB collision-avoided labels (capped at max 12 in Full-Screen, 8 in Card mode)
        RadarLabelPlacer.placeLabelsInto(
            candidates = labelCandidates,
            viewportWidth = size.width,
            viewportHeight = if (isFullscreen) (size.height - 120.dp.toPx()).coerceAtLeast(160f) else size.height,
            maxLabels = if (isFullscreen) MAX_RADAR_LABELS else 8,
            outPlaced = placedLabelsBuf,
            scratchSorted = scratchCandidatesBuf
        )
        val labelRadius = CornerRadius(8f, 8f)
        prevLabeledIds.clear()
        for (pIdx in 0 until placedLabelsBuf.size) {
            val pl = placedLabelsBuf[pIdx]
            prevLabeledIds.add(pl.id)
            val meta = labelMetaMap[pl.id] ?: continue
            if (isFullscreen && pl.bounds.top < 60.dp.toPx()) continue
            drawRoundRect(
                color = labelBackdropColor,
                topLeft = Offset(pl.bounds.left - 4f, pl.bounds.top - 1f),
                size = Size(
                    pl.bounds.right - pl.bounds.left + 8f,
                    pl.bounds.bottom - pl.bounds.top + 2f
                ),
                cornerRadius = labelRadius
            )
            calloutPaint.color = onSurfaceColor.copy(alpha = meta.alpha).toArgb()
            drawContext.canvas.nativeCanvas.drawText(meta.text, pl.drawX + 4f, pl.baselineY, calloutPaint)
        }

        renderedBlipCount = hitCount

        // Center observer heading chevron
        val chevronDeg = if (isHeadUp) 0f else compassDeg
        rotate(degrees = chevronDeg, pivot = center) {
            reusablePath.reset()
            reusablePath.moveTo(centerX, centerY - 15f)
            reusablePath.lineTo(centerX + 10f, centerY + 11f)
            reusablePath.lineTo(centerX, centerY + 5f)
            reusablePath.lineTo(centerX - 10f, centerY + 11f)
            reusablePath.close()
            drawPath(
                path = reusablePath,
                color = primaryAccent
            )
        }
    }
}
