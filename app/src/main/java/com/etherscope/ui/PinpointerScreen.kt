package com.etherscope.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.etherscope.R
import com.etherscope.core.TargetUiItem
import com.etherscope.sensors.AcousticUiState
import com.etherscope.sensors.MagneticProbeState
import com.etherscope.sensors.PermissionHelper
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun PinpointerSection(
    focusedTarget: TargetUiItem?,
    magneticState: MagneticProbeState,
    acousticState: AcousticUiState,
    onStartMagnetic: () -> Unit,
    onStopPinpointer: () -> Unit,
    onCalibrateMagneticTare: () -> Unit,
    onSetAcousticEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var hasAudioPerm by remember {
        mutableStateOf(PermissionHelper.hasRecordAudioPermission(context))
    }
    val audioPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPerm = granted
        if (granted) {
            onSetAcousticEnabled(true)
        }
    }

    DisposableEffect(Unit) {
        onStartMagnetic()
        onDispose {
            onStopPinpointer()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (focusedTarget != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.TrackChanges,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.pinpointer_target_header,
                                focusedTarget.displayName,
                                focusedTarget.distanceM
                            ),
                            style = MaterialTheme.typography.labelLarge.tabular(),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 1. Uncalibrated Magnetic Flux Probe Card (1–50 cm)
        item {
            MagneticProbeCard(
                magneticState = magneticState,
                onTareClick = onCalibrateMagneticTare
            )
        }

        // 2. Dual-Mic Ultrasonic & Acoustic GCC-PHAT TDOA Card
        item {
            AcousticTdoaCard(
                acousticState = acousticState,
                hasAudioPermission = hasAudioPerm,
                onRequestPermissionAndStart = {
                    audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                onToggleEnabled = { enabled ->
                    if (enabled && !hasAudioPerm) {
                        audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        onSetAcousticEnabled(enabled)
                    }
                }
            )
        }
    }
}

@Composable
private fun MagneticProbeCard(
    magneticState: MagneticProbeState,
    onTareClick: () -> Unit
) {
    val delta = magneticState.deltaMicroTesla
    val gaugeColor = when {
        delta >= 45f -> MaterialTheme.colorScheme.error
        delta >= 15f -> Color(0xFFFFB74D)
        else -> RadarBandColors.SignalGood
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.mag_probe_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (magneticState.isUncalibratedSensor) {
                            stringResource(R.string.mag_probe_uncal)
                        } else {
                            stringResource(R.string.mag_probe_cal)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                FilledTonalButton(
                    onClick = onTareClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.mag_btn_tare),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }

            // Dial Gauge + Metrics Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier.size(112.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = min(size.width, size.height) * 0.44f
                        val topLeft = Offset(center.x - r, center.y - r)
                        val arcSize = Size(r * 2f, r * 2f)

                        drawArc(
                            color = trackColor,
                            startAngle = 150f,
                            sweepAngle = 240f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = 12f, cap = StrokeCap.Round)
                        )

                        val norm = (delta / 150f).coerceIn(0f, 1f)
                        drawArc(
                            color = gaugeColor,
                            startAngle = 150f,
                            sweepAngle = 240f * norm,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = 12f, cap = StrokeCap.Round)
                        )

                        // Peak hold marker
                        val peakNorm = (magneticState.peakDeltaUt / 150f).coerceIn(0f, 1f)
                        val peakRad = Math.toRadians((150.0 + 240.0 * peakNorm)).toFloat()
                        val pInner = Offset(center.x + (r - 9f) * cos(peakRad), center.y + (r - 9f) * sin(peakRad))
                        val pOuter = Offset(center.x + (r + 9f) * cos(peakRad), center.y + (r + 9f) * sin(peakRad))
                        drawLine(
                            color = Color.White,
                            start = pInner,
                            end = pOuter,
                            strokeWidth = 3f,
                            cap = StrokeCap.Round
                        )
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = String.format(Locale.US, "%.1f", delta),
                            style = MaterialTheme.typography.titleLarge.tabular(),
                            color = gaugeColor
                        )
                        Text(
                            text = "µT",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.mag_peak_format, magneticState.peakDeltaUt),
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.mag_grad_format, magneticState.gradientUtPerSec),
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "ΔB = (%+.1f, %+.1f, %+.1f)",
                            magneticState.rawBxUt - magneticState.tareBxUt,
                            magneticState.rawByUt - magneticState.tareByUt,
                            magneticState.rawBzUt - magneticState.tareBzUt
                        ),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = stringResource(R.string.mag_waveform_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 10s Magnetic Oscilloscope
            val gridLineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp)
            ) {
                val w = size.width
                val h = size.height
                for (f in listOf(0.25f, 0.5f, 0.75f)) {
                    drawLine(gridLineColor, Offset(0f, h * f), Offset(w, h * f), strokeWidth = 1f)
                }

                val pts = magneticState.waveform10s
                if (pts.size >= 2) {
                    val latestTs = pts.last().first
                    val maxScale = maxOf(25f, magneticState.peakDeltaUt * 1.15f)
                    val path = Path()
                    val fill = Path()
                    pts.forEachIndexed { idx, (ts, v) ->
                        val ageMs = (latestTs - ts).coerceIn(0L, 10_000L)
                        val x = w * (1f - ageMs / 10_000f)
                        val y = h * (1f - (v / maxScale).coerceIn(0.02f, 0.98f))
                        if (idx == 0) {
                            path.moveTo(x, y)
                            fill.moveTo(x, h)
                            fill.lineTo(x, y)
                        } else {
                            path.lineTo(x, y)
                            fill.lineTo(x, y)
                        }
                    }
                    fill.lineTo(w, h)
                    fill.close()

                    drawPath(
                        path = fill,
                        brush = Brush.verticalGradient(
                            colors = listOf(gaugeColor.copy(alpha = 0.28f), Color.Transparent)
                        )
                    )
                    drawPath(
                        path = path,
                        color = gaugeColor,
                        style = Stroke(width = 2.6f, cap = StrokeCap.Round)
                    )
                }
            }
        }
    }
}

@Composable
private fun AcousticTdoaCard(
    acousticState: AcousticUiState,
    hasAudioPermission: Boolean,
    onRequestPermissionAndStart: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = stringResource(R.string.acoustic_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = stringResource(R.string.acoustic_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = acousticState.isRunning,
                    onCheckedChange = onToggleEnabled
                )
            }

            if (!hasAudioPermission && !acousticState.isRunning) {
                Button(
                    onClick = onRequestPermissionAndStart,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.acoustic_perm_btn))
                }
            } else {
                // Detection Alert Badges (Ultrasonic 17.5-22 kHz & Piezo 2.5-4.5 kHz)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (acousticState.isUltrasonicDetected) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.acoustic_ultrasonic_alert,
                                    acousticState.ultrasonicPeakKhz
                                ),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                    if (acousticState.isPiezoBeepDetected) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.acoustic_piezo_alert,
                                    acousticState.piezoPeakKhz
                                ),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                    if (!acousticState.isUltrasonicDetected && !acousticState.isPiezoBeepDetected) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.acoustic_listening),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // 64-Bar 0..24 kHz FFT Spectrum with highlighted Piezo & Ultrasonic bands
                val barDefault = MaterialTheme.colorScheme.primary
                val piezoAccent = Color(0xFFFFB74D)
                val ultrasonicAccent = Color(0xFFC084FC)
                val zoneBackdrop = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    val bars = acousticState.spectrumBarsDb
                    val n = bars.size.coerceAtLeast(1)
                    val slotW = w / n.toFloat()

                    // Highlight Piezo (2.5..4.5 kHz -> bars 6..12) & Ultrasonic (17.5..22 kHz -> bars 46..59)
                    drawRect(
                        color = zoneBackdrop,
                        topLeft = Offset(slotW * 6f, 0f),
                        size = Size(slotW * 6.5f, h)
                    )
                    drawRect(
                        color = zoneBackdrop,
                        topLeft = Offset(slotW * 46f, 0f),
                        size = Size(slotW * 13f, h)
                    )

                    for (i in 0 until n) {
                        val db = bars[i]
                        val norm = ((db - (-105f)) / 95f).coerceIn(0.04f, 1.0f)
                        val barH = h * norm
                        val barColor = when (i) {
                            in 6..12 -> piezoAccent
                            in 46..59 -> ultrasonicAccent
                            else -> barDefault
                        }
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(i * slotW + 1f, h - barH),
                            size = Size((slotW - 2f).coerceAtLeast(1.5f), barH),
                            cornerRadius = CornerRadius(2f, 2f)
                        )
                    }
                }

                // GCC-PHAT Arrival Direction Pointer
                val arrowColor = if (acousticState.hasDirectionLock) {
                    RadarBandColors.SignalGood
                } else {
                    MaterialTheme.colorScheme.outline
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Canvas(modifier = Modifier.size(64.dp)) {
                        val r = min(size.width, size.height) * 0.44f
                        drawCircle(
                            color = arrowColor.copy(alpha = 0.16f),
                            radius = r,
                            center = center
                        )
                        drawCircle(
                            color = arrowColor.copy(alpha = 0.72f),
                            radius = r,
                            center = center,
                            style = Stroke(width = 2f)
                        )
                        rotate(degrees = acousticState.arrivalAngleDeg, pivot = center) {
                            val p = Path().apply {
                                moveTo(center.x, center.y - r * 0.72f)
                                lineTo(center.x + r * 0.34f, center.y + r * 0.40f)
                                lineTo(center.x, center.y + r * 0.15f)
                                lineTo(center.x - r * 0.34f, center.y + r * 0.40f)
                                close()
                            }
                            drawPath(p, color = arrowColor)
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f).padding(start = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.acoustic_angle_format,
                                acousticState.arrivalAngleDeg,
                                acousticState.tdoaDelaySamples
                            ),
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            color = if (acousticState.hasDirectionLock) {
                                RadarBandColors.SignalGood
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Text(
                            text = "2.5–4.5 kHz · 17.5–22.0 kHz · Base 15.5 cm",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
