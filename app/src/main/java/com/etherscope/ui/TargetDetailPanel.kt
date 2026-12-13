@file:OptIn(ExperimentalMaterial3Api::class)

package com.etherscope.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.etherscope.R
import com.etherscope.core.AdStructure
import com.etherscope.core.BodyShadowCalibrator
import com.etherscope.core.RssiSample
import com.etherscope.core.TargetState
import com.etherscope.core.TargetStatus
import com.etherscope.core.WallObstacleType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TargetDetailBottomSheet(
    target: TargetState,
    isGeigerLocked: Boolean,
    geigerPulseHz: Float,
    bodyShadowSnapshot: BodyShadowCalibrator.CalibrationSnapshot?,
    observerHeadingRadProvider: () -> Float,
    onToggleGeiger: () -> Unit,
    onStartBodyShadow: () -> Unit,
    onApplyBodyShadow: () -> Unit,
    onCancelBodyShadow: () -> Unit,
    onOpenPinpointer: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember(target.id) { mutableIntStateOf(0) }
    val bandColor = RadarBandColors.colorForBand(target.band, isLocked = false)
    val deviceIcon = RadarBandColors.iconForDevice(target.ecosystem, target.band)
    val unitM = stringResource(R.string.unit_meters_short)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(52.dp),
                    shape = CircleShape,
                    color = bandColor.copy(alpha = 0.16f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = deviceIcon,
                            contentDescription = null,
                            tint = bandColor,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = localizeDisplayName(target.displayName),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${localizeVendorName(target.vendorName)} · ${target.currentAddress}",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TonalTagPill(text = target.band.label, accent = bandColor)
                TonalTagPill(
                    text = target.ecosystem.localizedBadge(),
                    accent = MaterialTheme.colorScheme.primary
                )
                TonalTagPill(
                    text = target.elevationTier.localizedLabel(),
                    accent = MaterialTheme.colorScheme.secondary
                )
                target.wallObstacle?.let { obstacle ->
                    val wallAccent = when (obstacle) {
                        WallObstacleType.LOS -> RadarBandColors.SignalGood
                        WallObstacleType.PARTITION_DOOR -> RadarBandColors.Wifi24Amber
                        WallObstacleType.ONE_SOLID_WALL -> MaterialTheme.colorScheme.tertiary
                        WallObstacleType.MULTI_CONCRETE_WALLS -> MaterialTheme.colorScheme.error
                    }
                    TonalTagPill(
                        text = obstacle.localizedLabel(),
                        accent = wallAccent
                    )
                }
                if (target.isSuspiciousTracker) {
                    val mins = (target.closeProximitySec / 60).coerceAtLeast(2)
                    TonalTagPill(
                        text = stringResource(R.string.tracker_badge_warning, mins),
                        accent = MaterialTheme.colorScheme.error
                    )
                }
                if (target.status == TargetStatus.COASTING) {
                    TonalTagPill(
                        text = stringResource(R.string.badge_coasting_age, target.ageSec),
                        accent = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (target.macRotated) {
                    TonalTagPill(
                        text = stringResource(R.string.badge_mac_rotated_count, target.macRotationCount),
                        accent = MaterialTheme.colorScheme.tertiary
                    )
                }
                if (target.is80211mcResponder || target.rttDistanceM != null) {
                    TonalTagPill(
                        text = stringResource(R.string.badge_rtt),
                        accent = RadarBandColors.SignalGood
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DetailMetricCard(
                    label = stringResource(R.string.detail_rssi_kalman),
                    value = "${String.format(Locale.US, "%.1f", target.filteredRssiDbm)} dBm",
                    subValue = stringResource(R.string.detail_raw_rssi_format, target.rawRssiDbm),
                    valueColor = bandColor,
                    modifier = Modifier.weight(1f)
                )
                DetailMetricCard(
                    label = if (target.rttDistanceM != null) {
                        stringResource(R.string.detail_rtt_distance)
                    } else {
                        stringResource(R.string.detail_distance)
                    },
                    value = "${String.format(Locale.US, "%.2f", target.distanceM)} $unitM",
                    subValue = stringResource(R.string.detail_std_format, target.confidenceRadiusM),
                    valueColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                val relDeg = Math.toDegrees(target.relativeBearingRad.toDouble()).toInt()
                val signedDeg = if (relDeg > 0) "+$relDeg°" else "$relDeg°"
                val elevInt = target.elevationDeg.toInt()
                val signedElev = if (elevInt > 0) "+$elevInt°" else "$elevInt°"
                DetailMetricCard(
                    label = stringResource(R.string.detail_bearing),
                    value = "$signedDeg / $signedElev",
                    subValue = stringResource(R.string.detail_packets_format, target.packetCount),
                    valueColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(0.95f)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (isGeigerLocked) {
                Button(
                    onClick = onToggleGeiger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Icon(Icons.Rounded.StopCircle, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.detail_stop_geiger_format, geigerPulseHz),
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onToggleGeiger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.TrackChanges, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.detail_start_geiger),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedButton(
                onClick = onOpenPinpointer,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Sensors,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.pinpointer_open_cta),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            PrimaryTabRow(
                selectedTabIndex = activeTab,
                containerColor = Color.Transparent
            ) {
                CompactSheetTab(
                    selected = activeTab == 0,
                    title = stringResource(R.string.tab_overview),
                    onClick = { activeTab = 0 }
                )
                CompactSheetTab(
                    selected = activeTab == 1,
                    title = stringResource(R.string.tab_body_shadow),
                    onClick = { activeTab = 1 }
                )
                CompactSheetTab(
                    selected = activeTab == 2,
                    title = stringResource(R.string.tab_raw_hex),
                    onClick = { activeTab = 2 }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(290.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (activeTab) {
                    0 -> OverviewAndGeigerTab(
                        target = target,
                        isGeigerLocked = isGeigerLocked,
                        geigerPulseHz = geigerPulseHz,
                        accentColor = bandColor
                    )

                    1 -> BodyShadowTab(
                        target = target,
                        snapshot = bodyShadowSnapshot?.takeIf { it.targetId == target.id },
                        observerHeadingRadProvider = observerHeadingRadProvider,
                        onStart = onStartBodyShadow,
                        onApply = onApplyBodyShadow,
                        onCancel = onCancelBodyShadow
                    )

                    2 -> RawHexInspectorTab(target = target)
                }
            }
        }
    }
}

@Composable
private fun CompactSheetTab(
    selected: Boolean,
    title: String,
    onClick: () -> Unit
) {
    Tab(
        selected = selected,
        onClick = onClick
    ) {
        Text(
            text = title,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 11.dp),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OverviewAndGeigerTab(
    target: TargetState,
    isGeigerLocked: Boolean,
    geigerPulseHz: Float,
    accentColor: Color
) {
    val relDeg = Math.toDegrees(target.relativeBearingRad.toDouble()).toFloat()
    val isAligned = abs(relDeg) <= 18f
    val pointerColor = when {
        isAligned -> RadarBandColors.SignalGood
        isGeigerLocked -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.secondary
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Canvas(modifier = Modifier.size(76.dp)) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val r = min(cx, cy) * 0.90f

                drawCircle(
                    color = pointerColor.copy(alpha = 0.14f),
                    radius = r,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = pointerColor.copy(alpha = 0.70f),
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.2f)
                )

                rotate(degrees = relDeg, pivot = Offset(cx, cy)) {
                    val arrow = Path().apply {
                        moveTo(cx, cy - r * 0.72f)
                        lineTo(cx + r * 0.34f, cy + r * 0.42f)
                        lineTo(cx, cy + r * 0.16f)
                        lineTo(cx - r * 0.34f, cy + r * 0.42f)
                        close()
                    }
                    drawPath(path = arrow, color = pointerColor)
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isAligned) {
                        stringResource(R.string.overview_aligned)
                    } else {
                        stringResource(R.string.overview_direction)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = pointerColor
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isGeigerLocked) {
                        stringResource(R.string.overview_geiger_active_format, geigerPulseHz)
                    } else {
                        stringResource(R.string.overview_geiger_hint)
                    },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                target.channelInfo?.let { chInfo ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = chInfo,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                target.wallObstacle?.let { wall ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.detail_wall_format,
                            wall.localizedLabel(),
                            target.excessWallLossDb ?: 0f,
                            target.adaptivePathLossN ?: wall.defaultPathLossN
                        ),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                if (target.previousAddresses.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.overview_prev_macs_format,
                            target.previousAddresses.takeLast(2).joinToString(", ")
                        ),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.overview_signal_30s),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "${String.format(Locale.US, "%.1f", target.filteredRssiDbm)} dBm",
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = accentColor
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            BezierRssiSparkline(
                samples = target.rssiHistory,
                accentColor = accentColor,
                gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp)
            )
        }
    }

    target.droneTelemetry?.let { drone ->
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, RadarBandColors.BleSky.copy(alpha = 0.45f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Flight,
                        contentDescription = null,
                        tint = RadarBandColors.BleSky,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.drone_card_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = RadarBandColors.BleSky
                    )
                }
                if (drone.serialId.isNotEmpty()) {
                    Text(
                        text = "SN: ${drone.serialId} · ${drone.uaTypeLabel}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                val dLat = drone.droneLatDeg
                val dLon = drone.droneLonDeg
                if (dLat != null && dLon != null) {
                    Text(
                        text = stringResource(
                            R.string.drone_coords_format,
                            dLat,
                            dLon,
                            drone.heightAglM ?: drone.geodeticAltitudeM ?: 0f,
                            drone.groundSpeedMps
                        ),
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val opLat = drone.operatorLatDeg
                val opLon = drone.operatorLonDeg
                if (opLat != null && opLon != null) {
                    Text(
                        text = stringResource(
                            R.string.drone_pilot_coords_format,
                            opLat,
                            opLon,
                            drone.pilotDistanceM ?: 0f,
                            drone.pilotAzimuthDeg ?: 0f
                        ),
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = RadarBandColors.Wifi24Amber
                    )
                }
            }
        }
    }

    target.lciInfo?.let { lci ->
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.lci_card_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = lci.summary,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BezierRssiSparkline(
    samples: List<RssiSample>,
    accentColor: Color,
    gridColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 8f || h <= 8f) return@Canvas

        for (frac in listOf(0.2f, 0.5f, 0.8f)) {
            drawLine(
                color = gridColor,
                start = Offset(0f, h * frac),
                end = Offset(w, h * frac),
                strokeWidth = 1f
            )
        }

        if (samples.isEmpty()) return@Canvas

        val minDbm = -96f
        val maxDbm = -32f
        fun yForRssi(dbm: Float): Float {
            val norm = ((dbm - minDbm) / (maxDbm - minDbm)).coerceIn(0.04f, 0.96f)
            return h * (1f - norm)
        }

        if (samples.size == 1) {
            val y = yForRssi(samples[0].rssiDbm)
            drawLine(
                color = accentColor,
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
            return@Canvas
        }

        val latestTs = samples.last().timestampMs
        val earliestTs = samples.first().timestampMs
        val useTimeAxis = latestTs > earliestTs && (latestTs - earliestTs) > 500L
        val windowSpanMs = 30_000f

        val pts = ArrayList<Offset>(samples.size)
        samples.forEachIndexed { idx, sample ->
            val x = if (useTimeAxis) {
                val ageMs = (latestTs - sample.timestampMs).coerceIn(0L, 30_000L)
                w * (1f - ageMs.toFloat() / windowSpanMs)
            } else {
                w * (idx.toFloat() / (samples.size - 1).toFloat())
            }
            pts.add(Offset(x, yForRssi(sample.rssiDbm)))
        }

        val curvePath = Path()
        val fillPath = Path()
        curvePath.moveTo(pts[0].x, pts[0].y)
        fillPath.moveTo(pts[0].x, h)
        fillPath.lineTo(pts[0].x, pts[0].y)

        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            val midX = (prev.x + cur.x) * 0.5f
            curvePath.cubicTo(midX, prev.y, midX, cur.y, cur.x, cur.y)
            fillPath.cubicTo(midX, prev.y, midX, cur.y, cur.x, cur.y)
        }

        fillPath.lineTo(pts.last().x, h)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.28f),
                    accentColor.copy(alpha = 0.02f),
                    Color.Transparent
                )
            )
        )
        drawPath(
            path = curvePath,
            color = accentColor,
            style = Stroke(width = 3.0f, cap = StrokeCap.Round)
        )
        drawCircle(
            color = accentColor,
            radius = 5f,
            center = pts.last()
        )
    }
}

@Composable
private fun BodyShadowTab(
    target: TargetState,
    snapshot: BodyShadowCalibrator.CalibrationSnapshot?,
    observerHeadingRadProvider: () -> Float,
    onStart: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val trackEmptyColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (snapshot == null) {
                Text(
                    text = stringResource(R.string.shadow_title),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = stringResource(R.string.shadow_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(
                    onClick = onStart,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Radar, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            R.string.shadow_start_btn_format,
                            localizeDisplayName(target.displayName).take(18)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Canvas(modifier = Modifier.size(96.dp)) {
                        val observerHeadingRad = observerHeadingRadProvider()
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val outerR = min(cx, cy) * 0.90f
                        val arcSize = Size(outerR * 2f, outerR * 2f)
                        val topLeft = Offset(cx - outerR, cy - outerR)

                        for (bin in 0 until 36) {
                            val filled = snapshot.filledMask[bin]
                            val binRad = Math.toRadians(bin * 10.0 + 5.0).toFloat()
                            val relAngle = observerHeadingRad - binRad
                            val startDeg = Math.toDegrees(relAngle.toDouble()).toFloat() - 94f
                            drawArc(
                                color = if (filled) primaryColor else trackEmptyColor,
                                startAngle = startDeg,
                                sweepAngle = 7.5f,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = 10f, cap = StrokeCap.Round)
                            )
                        }

                        snapshot.latestResult?.let { res ->
                            val dx = cos(res.estimatedBearingRad)
                            val dy = sin(res.estimatedBearingRad)
                            val fwd = dx * cos(observerHeadingRad) + dy * sin(observerHeadingRad)
                            val right = dx * sin(observerHeadingRad) - dy * cos(observerHeadingRad)
                            val relBearing = atan2(right, fwd)
                            val end = Offset(
                                cx + outerR * 0.70f * sin(relBearing),
                                cy - outerR * 0.70f * cos(relBearing)
                            )
                            drawLine(
                                color = tertiaryColor,
                                start = Offset(cx, cy),
                                end = end,
                                strokeWidth = 4f,
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.shadow_filled_bins_format, snapshot.filledBinsCount),
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            color = primaryColor
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.shadow_rotate_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        snapshot.latestResult?.let { res ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.shadow_depth_format, res.attenuationDepthDb),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = tertiaryColor
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onApply,
                        enabled = snapshot.filledBinsCount >= 18,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.shadow_apply_btn), maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.weight(0.75f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.shadow_cancel_btn), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun RawHexInspectorTab(target: TargetState) {
    val parsed = target.lastParsedFrame
    if (parsed == null) {
        val yesNo = if (target.is80211mcResponder) {
            stringResource(R.string.yes_label)
        } else {
            stringResource(R.string.no_label)
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.hex_wifi_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(
                        R.string.hex_wifi_body_format,
                        target.currentAddress,
                        localizeDisplayName(target.displayName),
                        target.channelInfo ?: "—",
                        yesNo
                    ),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        return
    }

    val lenColor = MaterialTheme.colorScheme.tertiary
    val typeColor = MaterialTheme.colorScheme.primary
    val payloadColor = MaterialTheme.colorScheme.secondary

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = stringResource(R.string.hex_ble_pdu_header_format, parsed.rawBytes.size),
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            val highlightedHex = remember(parsed, lenColor, typeColor, payloadColor) {
                buildAnnotatedString {
                    parsed.adStructures.forEachIndexed { idx, ad ->
                        if (idx > 0) append("  ")
                        withStyle(SpanStyle(color = lenColor, fontWeight = FontWeight.Bold)) {
                            append("%02X".format(ad.length and 0xFF))
                        }
                        append(" ")
                        withStyle(SpanStyle(color = typeColor, fontWeight = FontWeight.Bold)) {
                            append("%02X".format(ad.type and 0xFF))
                        }
                        if (ad.payloadHex.isNotEmpty()) {
                            append(" ")
                            withStyle(SpanStyle(color = payloadColor)) {
                                append(ad.payloadHex)
                            }
                        }
                    }
                }
            }
            Text(
                text = highlightedHex,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 20.sp
            )
        }
    }

    parsed.adStructures.forEach { ad ->
        AdStructureM3Card(ad = ad)
    }
}

@Composable
private fun AdStructureM3Card(ad: AdStructure) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "+%02d · 0x%02X %s".format(ad.offset, ad.type, ad.typeName),
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "${ad.length} B",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Text(
                text = ad.decodedSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (ad.payloadHex.isNotEmpty()) {
                Text(
                    text = ad.payloadHex,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TonalTagPill(text: String, accent: Color) {
    Surface(
        color = accent.copy(alpha = 0.15f),
        shape = RoundedCornerShape(50)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = accent
        )
    }
}

@Composable
private fun DetailMetricCard(
    label: String,
    value: String,
    subValue: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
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
                style = MaterialTheme.typography.titleSmall.tabular(),
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
