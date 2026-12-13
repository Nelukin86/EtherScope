package com.etherscope.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import com.etherscope.core.BodyShadowCalibrator
import com.etherscope.core.ObserverPose
import com.etherscope.core.TargetState
import com.etherscope.core.TargetUiItem
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-Bezel Material 3 Radial Geiger Homing & Target Inspector (`WearTargetDetail.kt`).
 */
@Composable
fun WearTargetDetail(
    item: TargetUiItem,
    detail: TargetState?,
    observerPose: ObserverPose,
    headingRadProvider: () -> Float,
    isGeigerLocked: Boolean,
    bodyShadowSnapshot: BodyShadowCalibrator.CalibrationSnapshot?,
    onBack: () -> Unit,
    onToggleGeigerLock: () -> Unit,
    onStartBodyShadow: () -> Unit,
    onStopBodyShadow: (applyIfSolved: Boolean) -> Unit
) {
    BackHandler(onBack = onBack)

    val bandColor = targetBandColor(item)
    val rimAccent = if (isGeigerLocked) RotarySegmentActive else bandColor
    val wallLabel = wallShortBadge(item.wallObstacle)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(WatchBg)
    ) {
        // 1. Full-Bezel 360° Perimeter Geiger Bearing Tracker & 36-Sector Body Shadow Ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            val wristHeading = headingRadProvider()
            val relBearing = projectWatchRelativeBearingRad(
                itemX = item.estX,
                itemY = item.estY,
                observerPose = observerPose,
                wristHeadingRad = wristHeading
            )

            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val rimR = size.minDimension * 0.435f

            for (deg in 0 until 360 step 30) {
                val rad = Math.toRadians(deg.toDouble())
                val isCardinal = (deg % 90 == 0)
                val inner = rimR - (if (isCardinal) 5.dp.toPx() else 2.8.dp.toPx())
                drawLine(
                    color = if (isCardinal) M3OutlineVariant else RotaryTrackInactive,
                    start = Offset(cx + (inner * cos(rad)).toFloat(), cy + (inner * sin(rad)).toFloat()),
                    end = Offset(cx + (rimR * cos(rad)).toFloat(), cy + (rimR * sin(rad)).toFloat()),
                    strokeWidth = if (isCardinal) 1.4.dp.toPx() else 0.9.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            if (bodyShadowSnapshot != null) {
                val segSweep = 360f / 36f
                for (b in 0 until 36) {
                    val filled = bodyShadowSnapshot.filledMask.getOrElse(b) { false }
                    drawArc(
                        color = if (filled) M3MintAccent else RotaryTrackInactive,
                        startAngle = -90f + b * segSweep,
                        sweepAngle = segSweep - 2.2f,
                        useCenter = false,
                        topLeft = Offset(cx - rimR, cy - rimR),
                        size = Size(rimR * 2f, rimR * 2f),
                        style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            } else {
                drawCircle(
                    color = M3OutlineVariant.copy(alpha = 0.45f),
                    radius = rimR,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.8.dp.toPx())
                )
                val centerDeg = Math.toDegrees(relBearing.toDouble()).toFloat() - 90f
                drawArc(
                    color = rimAccent.copy(alpha = 0.72f),
                    startAngle = centerDeg - 18f,
                    sweepAngle = 36f,
                    useCenter = false,
                    topLeft = Offset(cx - rimR, cy - rimR),
                    size = Size(rimR * 2f, rimR * 2f),
                    style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Running perimeter arrow-marker on the circular bezel
            val px = cx + rimR * sin(relBearing)
            val py = cy - rimR * cos(relBearing)
            val ux = sin(relBearing)
            val uy = -cos(relBearing)
            val nx = -uy
            val ny = ux

            val tipLen = 6.dp.toPx()
            val tailLen = 5.dp.toPx()
            val wing = 5.dp.toPx()
            val pointer = Path().apply {
                moveTo(px + ux * tipLen * 0.45f, py + uy * tipLen * 0.45f)
                lineTo(px - ux * tailLen + nx * wing, py - uy * tailLen + ny * wing)
                lineTo(px - ux * (tailLen * 0.4f), py - uy * (tailLen * 0.4f))
                lineTo(px - ux * tailLen - nx * wing, py - uy * tailLen - ny * wing)
                close()
            }
            drawCircle(color = rimAccent.copy(alpha = 0.25f), radius = 9.dp.toPx(), center = Offset(px, py))
            drawPath(path = pointer, color = rimAccent)
        }

        // 2. Curved 12-o'clock Header
        val shortName = item.displayName.ifBlank { item.vendorName }.take(13)
        WatchCurvedTopTelemetry(
            text = "$shortName • ${item.filteredRssiDbm.roundToInt()}dBm",
            color = M3OnSurface
        )

        // 3. Center Inscribed Safe Dial (<= 66% width)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .fillMaxWidth(0.66f)
                .padding(bottom = 8.dp)
        ) {
            Text(
                text = String.format(Locale.US, "%.1f ± %.1f m", item.distanceM, item.confidenceRadiusM),
                color = Color.White,
                style = TextStyle(
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFeatureSettings = "tnum"
                ),
                maxLines = 1,
                textAlign = TextAlign.Center
            )

            val tierAndWall = buildString {
                append(elevationGlyph(item.elevationTier))
                append(String.format(Locale.US, " %+.0f°", item.elevationDeg))
                if (wallLabel != null) {
                    append(" • ")
                    append(wallLabel)
                }
            }
            Text(
                text = tierAndWall,
                color = bandColor,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )

            val protoSummary = buildString {
                val drone = detail?.droneTelemetry
                if (drone?.pilotDistanceM != null) {
                    append(String.format(Locale.US, "%s %.0fm", stringResource(R.string.wear_pilot_tag), drone.pilotDistanceM))
                } else {
                    append(detail?.lastParsedFrame?.continuitySubTypeName ?: item.ecosystem.badgeLabel.take(14))
                    if (item.macRotated) {
                        append(" • RPA")
                    }
                }
            }
            Text(
                text = protoSummary,
                color = M3OnSurfaceVariant,
                fontSize = 8.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )

            Text(
                text = item.currentAddress,
                color = M3Muted,
                fontSize = 8.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (bodyShadowSnapshot == null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // M3 Tertiary Mint Button: 360° Body Shadow
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.25f)
                            .clip(CircleShape)
                            .background(M3TertiaryContainer)
                            .border(1.dp, M3MintAccent, CircleShape)
                            .clickable(onClick = onStartBodyShadow)
                            .padding(vertical = 5.dp, horizontal = 4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.wear_shadow_btn),
                            color = M3MintAccent,
                            fontSize = 8.8.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // M3 Secondary / Neutral Tonal Button: Geiger Lock
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(0.95f)
                            .clip(CircleShape)
                            .background(if (isGeigerLocked) M3SecondaryContainer else M3SurfaceContainerHigh)
                            .border(
                                width = 1.dp,
                                color = if (isGeigerLocked) M3SecondaryBorder else M3OutlineVariant,
                                shape = CircleShape
                            )
                            .clickable(onClick = onToggleGeigerLock)
                            .padding(vertical = 5.dp, horizontal = 4.dp)
                    ) {
                        Text(
                            text = if (isGeigerLocked) {
                                stringResource(R.string.wear_geiger_unlock_btn)
                            } else {
                                stringResource(R.string.wear_geiger_lock_btn)
                            },
                            color = if (isGeigerLocked) M3OnSecondaryContainer else M3OnSurfaceVariant,
                            fontSize = 8.8.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.wear_shadow_active, bodyShadowSnapshot.filledBinsCount),
                    color = M3MintAccent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (bodyShadowSnapshot.filledBinsCount >= 18) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(M3TertiaryContainer)
                                .border(1.dp, M3MintAccent, CircleShape)
                                .clickable { onStopBodyShadow(true) }
                                .padding(vertical = 4.5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.wear_shadow_apply),
                                color = M3MintAccent,
                                fontSize = 8.8.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(M3SurfaceContainerHigh)
                            .border(1.dp, M3OutlineVariant, CircleShape)
                            .clickable { onStopBodyShadow(false) }
                            .padding(vertical = 4.5.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.wear_shadow_stop),
                            color = M3OnSurfaceVariant,
                            fontSize = 8.8.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        WatchBottomReturnRadarOrb(
            onClick = onBack,
            glyph = WatchVectorGlyph.ARROW_BACK,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
