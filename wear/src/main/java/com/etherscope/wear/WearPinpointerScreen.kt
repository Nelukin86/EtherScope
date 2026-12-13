package com.etherscope.wear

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import com.etherscope.wear.sensors.WearPinpointerSensors
import com.etherscope.wear.sensors.WearPinpointerState
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Screen 3 — Material 3 Chronograph Manometer Pinpointer ("Перчатка-щуп" `1–40 cm`):
 * - Wide `drawArc(startAngle = 140f, sweepAngle = 260f)` magnetic/US gauge along the circular bezel;
 * - M3 `FilledTonal` buttons (`#0E3F33` / `#124B68` / `#1E242B`) strictly inside `66%` of `screenWidth`;
 * - Sleeps magnetometer & `AudioRecord` (`0%` battery drain) on exit.
 */
@Composable
fun WearPinpointerScreen(
    pinpointerSensors: WearPinpointerSensors,
    state: WearPinpointerState,
    onRequestMicPermissionAndEnable: () -> Unit,
    onReturnToRadar: () -> Unit
) {
    DisposableEffect(pinpointerSensors) {
        pinpointerSensors.startMagnetometerProbe()
        onDispose {
            pinpointerSensors.stopPinpointerProbe()
        }
    }

    val clockStr = rememberWatchClockString()
    val curvedHeader = stringResource(R.string.wear_probe_curved, clockStr)
    val unitStr = stringResource(R.string.wear_unit_ut)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(WatchBg)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val strokePx = 7.dp.toPx()
            val arcR = (size.minDimension * 0.5f) - 10.dp.toPx()
            val topLeft = Offset(cx - arcR, cy - arcR)
            val arcSize = Size(arcR * 2f, arcR * 2f)

            val startDeg = 140f
            val fullSweepDeg = 260f

            drawArc(
                color = RotaryTrackInactive,
                startAngle = startDeg,
                sweepAngle = fullSweepDeg,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )

            for (step in 0..10) {
                val deg = startDeg + step * 26f
                val rad = Math.toRadians(deg.toDouble())
                val inner = arcR - 6.5.dp.toPx()
                val outer = arcR - 3.5.dp.toPx()
                drawLine(
                    color = M3OutlineVariant,
                    start = Offset(cx + (inner * cos(rad)).toFloat(), cy + (inner * sin(rad)).toFloat()),
                    end = Offset(cx + (outer * cos(rad)).toFloat(), cy + (outer * sin(rad)).toFloat()),
                    strokeWidth = 1.1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            val usBoost = when {
                state.isUltrasonicDetected -> ((state.ultrasonicSnrDb / 28f).coerceIn(0.35f, 1f))
                state.isPiezoDetected -> ((state.piezoSnrDb / 28f).coerceIn(0.25f, 0.85f))
                else -> 0f
            }
            val gaugeFrac = max(state.normalizedArcFraction, usBoost).coerceIn(0f, 1f)
            if (gaugeFrac > 0.005f) {
                val activeColor = when {
                    state.isUltrasonicDetected || state.deltaMicroTesla >= 45f -> BandDroneCoral
                    state.isPiezoDetected || state.deltaMicroTesla >= 14f -> BandWifi24Amber
                    else -> RadarPrimaryTeal
                }
                drawArc(
                    color = activeColor,
                    startAngle = startDeg,
                    sweepAngle = fullSweepDeg * gaugeFrac,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }

            val peakFrac = (state.peakDeltaUt / 120f).coerceIn(0f, 1f)
            if (peakFrac > 0.02f) {
                val peakRad = Math.toRadians((startDeg + fullSweepDeg * peakFrac).toDouble())
                val inner = arcR - 5.dp.toPx()
                val outer = arcR + 4.5.dp.toPx()
                drawLine(
                    color = BandWifi24Amber,
                    start = Offset(cx + (inner * cos(peakRad)).toFloat(), cy + (inner * sin(peakRad)).toFloat()),
                    end = Offset(cx + (outer * cos(peakRad)).toFloat(), cy + (outer * sin(peakRad)).toFloat()),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        WatchCurvedTopTelemetry(
            text = curvedHeader,
            color = M3OnSurface
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.5.dp),
            modifier = Modifier
                .fillMaxWidth(0.66f)
                .padding(bottom = 8.dp)
        ) {
            val deltaColor = when {
                state.deltaMicroTesla >= 45f -> BandDroneCoral
                state.deltaMicroTesla >= 12f -> BandWifi24Amber
                else -> Color.White
            }
            Text(
                text = String.format(Locale.US, "+%.1f %s", state.deltaMicroTesla, unitStr),
                color = deltaColor,
                style = TextStyle(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFeatureSettings = "tnum"
                ),
                maxLines = 1,
                textAlign = TextAlign.Center
            )

            val (statusText, statusColor) = when {
                state.isUltrasonicDetected ->
                    stringResource(R.string.wear_probe_us_alert, state.ultrasonicPeakKhz) to BandDroneCoral
                state.isPiezoDetected ->
                    stringResource(R.string.wear_probe_piezo_alert, state.piezoPeakKhz) to BandWifi24Amber
                state.isMagneticAnomaly ->
                    stringResource(R.string.wear_probe_mag_alert) to BandWifi24Amber
                state.isMicActive ->
                    stringResource(R.string.wear_probe_listening) to BandBleSky
                else ->
                    stringResource(R.string.wear_probe_peak, state.peakDeltaUt) to M3Muted
            }
            Text(
                text = statusText,
                color = statusColor,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (state.isMicActive && state.spectrumBarsDb.isNotEmpty()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth(0.88f)
                        .height(12.dp)
                ) {
                    val count = state.spectrumBarsDb.size
                    val stepW = size.width / count
                    val barW = (stepW * 0.68f).coerceAtLeast(1.8f)
                    for (i in 0 until count) {
                        val db = state.spectrumBarsDb[i].coerceIn(-105f, -20f)
                        val hFrac = ((db + 105f) / 85f).coerceIn(0.1f, 1f)
                        val barH = size.height * hFrac
                        drawRect(
                            color = if (i >= 11) BandDroneCoral else BandBleSky,
                            topLeft = Offset(i * stepW, size.height - barH),
                            size = Size(barW, barH)
                        )
                    }
                }
            }

            // M3 FilledTonal Controls strictly inside <= 66% width
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(M3TertiaryContainer)
                        .border(1.dp, M3MintAccent, CircleShape)
                        .clickable { pinpointerSensors.calibrateTare() }
                        .padding(vertical = 5.5.dp, horizontal = 4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.wear_probe_tare_short),
                        color = M3MintAccent,
                        fontSize = 8.8.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (state.isMicActive) M3SecondaryContainer else M3SurfaceContainerHigh)
                        .border(
                            width = 1.dp,
                            color = if (state.isMicActive) M3SecondaryBorder else M3OutlineVariant,
                            shape = CircleShape
                        )
                        .clickable {
                            if (state.isMicActive) {
                                pinpointerSensors.setUltrasonicMicEnabled(false)
                            } else {
                                onRequestMicPermissionAndEnable()
                            }
                        }
                        .padding(vertical = 5.5.dp, horizontal = 4.dp)
                ) {
                    Text(
                        text = if (state.isMicActive) {
                            stringResource(R.string.wear_probe_us_short_on)
                        } else {
                            stringResource(R.string.wear_probe_us_short_off)
                        },
                        color = if (state.isMicActive) M3OnSecondaryContainer else M3OnSurfaceVariant,
                        fontSize = 8.8.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        WatchBottomReturnRadarOrb(
            onClick = onReturnToRadar,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
