package com.etherscope.ui

import android.graphics.Paint
import android.graphics.Typeface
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.etherscope.R
import com.etherscope.core.RadioBand
import com.etherscope.core.TargetUiItem
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

private data class SpectrumApEntry(
    val id: String,
    val ssid: String,
    val rssiDbm: Float,
    val channel: Int,
    val widthMhz: Int,
    val is6Ghz: Boolean
)

private val ArchPalette = listOf(
    Color(0xFF4FC3F7),
    Color(0xFFFFB74D),
    Color(0xFFC084FC),
    Color(0xFF4ADE80),
    Color(0xFFF472B6),
    Color(0xFF38BDF8),
    Color(0xFFFBBF24)
)

@Composable
fun WifiSpectrumAnalyzerSection(
    allTargets: List<TargetUiItem>,
    modifier: Modifier = Modifier
) {
    val (aps24, aps56) = remember(allTargets) {
        val list24 = mutableListOf<SpectrumApEntry>()
        val list56 = mutableListOf<SpectrumApEntry>()

        for (t in allTargets) {
            if (t.band == RadioBand.BLE) continue
            val ch = t.channelNumber ?: parseChannelFromInfo(t.channelInfo)
            val width = t.channelWidthMhz ?: parseWidthFromInfo(t.channelInfo)
            if (ch <= 0) continue

            val entry = SpectrumApEntry(
                id = t.id,
                ssid = t.displayName.take(14),
                rssiDbm = t.filteredRssiDbm.coerceIn(-96f, -28f),
                channel = ch,
                widthMhz = width,
                is6Ghz = t.band == RadioBand.WIFI_6
            )
            if (t.band == RadioBand.WIFI_24 && ch in 1..14) {
                list24.add(entry)
            } else {
                list56.add(entry)
            }
        }
        list24.sortedByDescending { it.rssiDbm } to list56.sortedByDescending { it.rssiDbm }
    }

    val bestChannel24 = remember(aps24) { recommendCleanest24Channel(aps24) }
    val bestChannel5 = remember(aps56) { recommendCleanest5Channel(aps56) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SpectrumBandCard(
                title = stringResource(R.string.spectrum_24_title),
                subtitle = stringResource(R.string.spectrum_24_subtitle),
                apCountText = stringResource(R.string.spectrum_ap_count_format, aps24.size),
                recommendationText = stringResource(R.string.spectrum_recommend_24, bestChannel24),
                accentColor = RadarBandColors.Wifi24Amber,
                isEmpty = aps24.isEmpty()
            ) {
                Spectrum24GhzCanvas(
                    aps = aps24,
                    recommendedChannel = bestChannel24,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(178.dp)
                )
            }
        }

        item {
            SpectrumBandCard(
                title = stringResource(R.string.spectrum_5_title),
                subtitle = stringResource(R.string.spectrum_5_subtitle),
                apCountText = stringResource(R.string.spectrum_ap_count_format, aps56.size),
                recommendationText = stringResource(R.string.spectrum_recommend_5, bestChannel5),
                accentColor = RadarBandColors.Wifi56Violet,
                isEmpty = aps56.isEmpty()
            ) {
                Spectrum5GhzCanvas(
                    aps = aps56,
                    recommendedChannel = bestChannel5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(178.dp)
                )
            }
        }
    }
}

@Composable
private fun SpectrumBandCard(
    title: String,
    subtitle: String,
    apCountText: String,
    recommendationText: String,
    accentColor: Color,
    isEmpty: Boolean,
    chartContent: @Composable () -> Unit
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
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    color = accentColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = apCountText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = accentColor
                    )
                }
            }

            // Recommendation pill
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = RadarBandColors.SignalGood,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = recommendationText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (isEmpty) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Router,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.spectrum_no_aps),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                chartContent()
            }
        }
    }
}

@Composable
private fun Spectrum24GhzCanvas(
    aps: List<SpectrumApEntry>,
    recommendedChannel: Int,
    modifier: Modifier = Modifier
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface

    val axisPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 23f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
    }
    val dbmPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 21f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
    }
    val ssidPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }

    axisPaint.color = labelColor.toArgb()
    dbmPaint.color = labelColor.copy(alpha = 0.72f).toArgb()
    ssidPaint.color = onSurfaceColor.toArgb()

    Canvas(modifier = modifier) {
        val leftPad = 68f
        val rightPad = 18f
        val topPad = 24f
        val bottomPad = 34f
        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(10f)
        val plotH = (size.height - topPad - bottomPad).coerceAtLeast(10f)
        val bottomY = topPad + plotH

        fun xForChannel(ch: Float): Float {
            // Channels 1..13 with ±2 channel margin on sides -> [-1 .. 15]
            val norm = (ch - (-1f)) / 16f
            return leftPad + norm * plotW
        }

        fun yForDbm(dbm: Float): Float {
            val clamped = dbm.coerceIn(-96f, -30f)
            val norm = (clamped - (-96f)) / 66f
            return bottomY - norm * plotH
        }

        // Horizontal dBm grid
        for (db in listOf(-40, -60, -80, -95)) {
            val y = yForDbm(db.toFloat())
            drawLine(
                color = gridColor.copy(alpha = 0.30f),
                start = Offset(leftPad, y),
                end = Offset(leftPad + plotW, y),
                strokeWidth = 1f
            )
            drawContext.canvas.nativeCanvas.drawText("${db}dB", 4f, y + 7f, dbmPaint)
        }

        // Recommended channel vertical highlight
        val recX = xForChannel(recommendedChannel.toFloat())
        drawLine(
            color = RadarBandColors.SignalGood.copy(alpha = 0.45f),
            start = Offset(recX, topPad),
            end = Offset(recX, bottomY),
            strokeWidth = 2.5f
        )

        // X-axis channels 1..13
        for (ch in 1..13) {
            val cx = xForChannel(ch.toFloat())
            val isPrimary = ch == 1 || ch == 6 || ch == 11
            axisPaint.isFakeBoldText = isPrimary || ch == recommendedChannel
            axisPaint.color = when (ch) {
                recommendedChannel -> RadarBandColors.SignalGood.toArgb()
                1, 6, 11 -> onSurfaceColor.toArgb()
                else -> labelColor.copy(alpha = 0.72f).toArgb()
            }
            drawContext.canvas.nativeCanvas.drawText("$ch", cx, bottomY + 26f, axisPaint)
        }

        // Spectral arches
        val labeledCrests = ArrayList<Pair<Float, Float>>()
        aps.forEachIndexed { index, ap ->
            val color = ArchPalette[index % ArchPalette.size]
            val halfSpanCh = if (ap.widthMhz >= 40) 4.2f else 2.2f
            val leftX = xForChannel(ap.channel - halfSpanCh)
            val centerX = xForChannel(ap.channel.toFloat())
            val rightX = xForChannel(ap.channel + halfSpanCh)
            val peakY = yForDbm(ap.rssiDbm)

            val archPath = Path().apply {
                moveTo(leftX, bottomY)
                val steps = 20
                for (s in 1..steps) {
                    val u = -1f + 2f * (s.toFloat() / steps.toFloat()) // -1 .. +1
                    val x = centerX + u * (rightX - centerX)
                    val bell = (1f - u * u).coerceAtLeast(0f)
                    val y = bottomY - (bottomY - peakY) * bell
                    lineTo(x, y)
                }
                close()
            }

            drawPath(
                path = archPath,
                brush = Brush.verticalGradient(
                    colors = listOf(color.copy(alpha = 0.30f), color.copy(alpha = 0.04f)),
                    startY = peakY,
                    endY = bottomY
                )
            )
            drawPath(
                path = archPath,
                color = color.copy(alpha = 0.90f),
                style = Stroke(width = 2.4f, cap = StrokeCap.Round)
            )

            // Non-overlapping crest label for top signals
            val overlapsLabel = labeledCrests.any { (lx, ly) ->
                abs(lx - centerX) < 88f && abs(ly - peakY) < 26f
            }
            if (!overlapsLabel && labeledCrests.size < 5) {
                labeledCrests.add(centerX to peakY)
                ssidPaint.color = color.toArgb()
                drawContext.canvas.nativeCanvas.drawText(
                    ap.ssid,
                    centerX.coerceIn(leftPad + 42f, leftPad + plotW - 42f),
                    (peakY - 7f).coerceAtLeast(16f),
                    ssidPaint
                )
            }
        }
    }
}

@Composable
private fun Spectrum5GhzCanvas(
    aps: List<SpectrumApEntry>,
    recommendedChannel: Int,
    modifier: Modifier = Modifier
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface

    val baseSlots = remember(aps, recommendedChannel) {
        val slots = linkedSetOf(36, 40, 44, 48, 52, 60, 100, 149, 153, 157, 161)
        slots.add(recommendedChannel)
        for (ap in aps) slots.add(ap.channel)
        slots.sorted()
    }

    val axisPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
    }
    val dbmPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 21f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
    }
    val ssidPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }

    dbmPaint.color = labelColor.copy(alpha = 0.72f).toArgb()

    Canvas(modifier = modifier) {
        val leftPad = 68f
        val rightPad = 18f
        val topPad = 24f
        val bottomPad = 34f
        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(10f)
        val plotH = (size.height - topPad - bottomPad).coerceAtLeast(10f)
        val bottomY = topPad + plotH
        val slotCount = baseSlots.size.coerceAtLeast(1)
        val slotSpacing = plotW / (slotCount + 1).toFloat()

        fun xForSlotIndex(idx: Float): Float = leftPad + (idx + 1f) * slotSpacing

        fun yForDbm(dbm: Float): Float {
            val clamped = dbm.coerceIn(-96f, -30f)
            val norm = (clamped - (-96f)) / 66f
            return bottomY - norm * plotH
        }

        for (db in listOf(-40, -60, -80, -95)) {
            val y = yForDbm(db.toFloat())
            drawLine(
                color = gridColor.copy(alpha = 0.30f),
                start = Offset(leftPad, y),
                end = Offset(leftPad + plotW, y),
                strokeWidth = 1f
            )
            drawContext.canvas.nativeCanvas.drawText("${db}dB", 4f, y + 7f, dbmPaint)
        }

        baseSlots.forEachIndexed { idx, ch ->
            val cx = xForSlotIndex(idx.toFloat())
            if (ch == recommendedChannel) {
                drawLine(
                    color = RadarBandColors.SignalGood.copy(alpha = 0.45f),
                    start = Offset(cx, topPad),
                    end = Offset(cx, bottomY),
                    strokeWidth = 2.5f
                )
            }
            axisPaint.color = if (ch == recommendedChannel) {
                RadarBandColors.SignalGood.toArgb()
            } else {
                labelColor.toArgb()
            }
            drawContext.canvas.nativeCanvas.drawText("$ch", cx, bottomY + 26f, axisPaint)
        }

        val labeledCrests = ArrayList<Pair<Float, Float>>()
        aps.forEachIndexed { index, ap ->
            val slotIdx = baseSlots.indexOf(ap.channel).takeIf { it >= 0 } ?: 0
            val color = ArchPalette[(index + 2) % ArchPalette.size]
            val halfSlots = when {
                ap.widthMhz >= 160 -> 2.8f
                ap.widthMhz >= 80 -> 1.85f
                ap.widthMhz >= 40 -> 1.05f
                else -> 0.60f
            }
            val centerX = xForSlotIndex(slotIdx.toFloat())
            val halfPx = halfSlots * slotSpacing
            val leftX = (centerX - halfPx).coerceAtLeast(leftPad)
            val rightX = (centerX + halfPx).coerceAtMost(leftPad + plotW)
            val peakY = yForDbm(ap.rssiDbm)

            val archPath = Path().apply {
                moveTo(leftX, bottomY)
                val steps = 20
                for (s in 1..steps) {
                    val u = -1f + 2f * (s.toFloat() / steps.toFloat())
                    val x = centerX + u * ((rightX - leftX) * 0.5f)
                    val bell = (1f - u * u).coerceAtLeast(0f)
                    val y = bottomY - (bottomY - peakY) * bell
                    lineTo(x, y)
                }
                close()
            }

            drawPath(
                path = archPath,
                brush = Brush.verticalGradient(
                    colors = listOf(color.copy(alpha = 0.30f), color.copy(alpha = 0.04f)),
                    startY = peakY,
                    endY = bottomY
                )
            )
            drawPath(
                path = archPath,
                color = color.copy(alpha = 0.90f),
                style = Stroke(width = 2.4f, cap = StrokeCap.Round)
            )

            val overlapsLabel = labeledCrests.any { (lx, ly) ->
                abs(lx - centerX) < 92f && abs(ly - peakY) < 26f
            }
            if (!overlapsLabel && labeledCrests.size < 5) {
                labeledCrests.add(centerX to peakY)
                ssidPaint.color = color.toArgb()
                val label = "${ap.ssid} (${ap.widthMhz}M)"
                drawContext.canvas.nativeCanvas.drawText(
                    label,
                    centerX.coerceIn(leftPad + 50f, leftPad + plotW - 50f),
                    (peakY - 7f).coerceAtLeast(16f),
                    ssidPaint
                )
            }
        }
    }
}

private fun recommendCleanest24Channel(aps: List<SpectrumApEntry>): Int {
    val candidates = listOf(1, 6, 11)
    return candidates.minByOrNull { ch ->
        var load = 0.0
        for (ap in aps) {
            val halfSpan = if (ap.widthMhz >= 40) 4.5 else 2.5
            val dist = abs(ch - ap.channel).toDouble()
            if (dist < halfSpan) {
                val overlap = 1.0 - (dist / halfSpan)
                val mwWeight = 10.0.pow((ap.rssiDbm + 96f).toDouble() / 12.0)
                load += overlap * mwWeight
            }
        }
        load
    } ?: 1
}

private fun recommendCleanest5Channel(aps: List<SpectrumApEntry>): Int {
    val candidates = listOf(36, 40, 44, 48, 149, 153, 157, 161)
    return candidates.minByOrNull { ch ->
        var load = 0.0
        for (ap in aps) {
            val halfChSpan = max(4, (ap.widthMhz / 20) * 4)
            val dist = abs(ch - ap.channel)
            if (dist <= halfChSpan) {
                val overlap = 1.0 - (dist.toDouble() / (halfChSpan + 2).toDouble())
                val mwWeight = 10.0.pow((ap.rssiDbm + 96f).toDouble() / 12.0)
                load += overlap * mwWeight
            }
        }
        load
    } ?: 36
}

private val ChannelRegex = Regex("""Ch\s+(\d+)""")
private val WidthRegex = Regex("""(\d+)\s*MHz""")

private fun parseChannelFromInfo(info: String?): Int {
    if (info == null) return 0
    return ChannelRegex.find(info)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
}

private fun parseWidthFromInfo(info: String?): Int {
    if (info == null) return 20
    return WidthRegex.find(info)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 20
}
