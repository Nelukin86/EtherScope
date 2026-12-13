package com.etherscope.wear

import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.wear.compose.foundation.CurvedDirection
import androidx.wear.compose.foundation.CurvedLayout
import androidx.wear.compose.foundation.CurvedModifier
import androidx.wear.compose.foundation.CurvedTextStyle
import androidx.wear.compose.foundation.padding
import androidx.wear.compose.material.curvedText
import com.etherscope.core.EcosystemType
import com.etherscope.core.ElevationTier
import com.etherscope.core.RadioBand
import com.etherscope.core.TargetUiItem
import com.etherscope.core.WallObstacleType
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ============================================================================
// Unified Material 3 Dark Tonal Palette (100% synced with Smartphone `:app`)
// ============================================================================

internal val WatchBg = Color(0xFF000000)
internal val M3SurfaceContainer = Color(0xFF14191F)
internal val M3CardBg = Color(0xFF161B21)
internal val M3SurfaceContainerHigh = Color(0xFF1E242B)
internal val M3OutlineVariant = Color(0xFF36404A)
internal val M3OnSurface = Color(0xFFE1E6EB)
internal val M3OnSurfaceVariant = Color(0xFFC4CDD5)
internal val M3Muted = Color(0xFF8B96A2)

// Active tab / selected filter / tonal distance pill
internal val M3SecondaryContainer = Color(0xFF124B68)
internal val M3SecondaryBorder = Color(0xFF38BDF8)
internal val M3OnSecondaryContainer = Color(0xFFB8E8FF)

// Active Clean Air Shield (`Baseline`) / active `120° Sonar` / `360° Body Shadow`
internal val M3TertiaryContainer = Color(0xFF0E3F33)
internal val M3MintAccent = Color(0xFF6EE7B7)

// Radar sweep & Rotary segment colors
internal val RadarPrimaryTeal = Color(0xFF5CE1CA)
internal val RotaryTrackInactive = Color(0xFF26323D)
internal val RotarySegmentActive = Color(0xFF7DD3FC)

// Smartphone-matched Radio Band Legend Colors (zero confusing green on regular targets!)
internal val BandBleSky = Color(0xFF38BDF8)
internal val BandWifi24Amber = Color(0xFFFBBF24)
internal val BandWifi56Purple = Color(0xFFA855F7)
internal val BandDroneCoral = Color(0xFFF87171)

internal fun targetBandColor(item: TargetUiItem): Color = when {
    item.ecosystem == EcosystemType.OPEN_DRONE_ID || item.isSuspiciousTracker -> BandDroneCoral
    item.band == RadioBand.BLE -> BandBleSky
    item.band == RadioBand.WIFI_24 -> BandWifi24Amber
    else -> BandWifi56Purple
}

internal fun elevationGlyph(tier: ElevationTier): String = when (tier) {
    ElevationTier.CEILING_HIGH -> "▲"
    ElevationTier.FLOOR_LOW -> "▼"
    ElevationTier.DESK_MID -> "•"
}

@Composable
internal fun wallShortBadge(wall: WallObstacleType?): String? = when (wall) {
    WallObstacleType.LOS -> stringResource(R.string.wear_wall_los)
    WallObstacleType.PARTITION_DOOR -> stringResource(R.string.wear_wall_part)
    WallObstacleType.ONE_SOLID_WALL -> stringResource(R.string.wear_wall_1w)
    WallObstacleType.MULTI_CONCRETE_WALLS -> stringResource(R.string.wear_wall_2w)
    null -> null
}

/**
 * Formats watch status-arc clock matching smartphone status bar (`24-hour` `HH:mm` e.g. `11:00`,
 * unless user explicitly forced `"12"` in Android system settings), independent of in-app EN/RU locale.
 */
@Composable
internal fun rememberWatchClockString(): String {
    val context = LocalContext.current
    fun formatClockNow(): String {
        val appCtx = context.applicationContext
        val explicit12h = try {
            Settings.System.getString(appCtx.contentResolver, Settings.System.TIME_12_24) == "12"
        } catch (_: Throwable) {
            false
        }
        val use24h = DateFormat.is24HourFormat(appCtx) || !explicit12h
        val pattern = if (use24h) "HH:mm" else "h:mm"
        return SimpleDateFormat(pattern, Locale.US).format(Date())
    }

    var text by remember { mutableStateOf(formatClockNow()) }
    LaunchedEffect(context) {
        while (true) {
            text = formatClockNow()
            delay(15_000L)
        }
    }
    return text
}

/**
 * Flat Material Rounded vector icons for Wear OS buttons & cards (zero 3D system emojis!).
 */
internal enum class WatchVectorGlyph {
    SHIELD,
    RADAR_360,
    SONAR_120,
    NAV_RADAR,
    NAV_LIST,
    NAV_PINPOINTER,
    NAV_SETTINGS,
    DEVICE_BLE,
    DEVICE_WIFI,
    DEVICE_DRONE,
    GLOBE,
    ARROW_BACK
}

@Composable
internal fun WatchVectorIcon(
    glyph: WatchVectorGlyph,
    tint: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val sw = (w * 0.125f).coerceAtLeast(1.4f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (glyph) {
            WatchVectorGlyph.SHIELD -> {
                val p = Path().apply {
                    moveTo(cx, h * 0.10f)
                    lineTo(w * 0.84f, h * 0.24f)
                    lineTo(w * 0.84f, h * 0.52f)
                    cubicTo(w * 0.84f, h * 0.74f, cx + w * 0.16f, h * 0.86f, cx, h * 0.92f)
                    cubicTo(cx - w * 0.16f, h * 0.86f, w * 0.16f, h * 0.74f, w * 0.16f, h * 0.52f)
                    lineTo(w * 0.16f, h * 0.24f)
                    close()
                }
                drawPath(path = p, color = tint, style = stroke)
            }

            WatchVectorGlyph.RADAR_360, WatchVectorGlyph.NAV_RADAR -> {
                val r = w * 0.40f
                drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = stroke)
                drawCircle(color = tint.copy(alpha = 0.75f), radius = r * 0.44f, center = Offset(cx, cy), style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(cx, cy),
                    end = Offset(cx + r * 0.72f, cy - r * 0.68f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }

            WatchVectorGlyph.SONAR_120 -> {
                val apexY = h * 0.84f
                val r = h * 0.70f
                drawArc(
                    color = tint,
                    startAngle = -145f,
                    sweepAngle = 110f,
                    useCenter = true,
                    topLeft = Offset(cx - r, apexY - r),
                    size = Size(r * 2f, r * 2f),
                    style = stroke
                )
                val innerR = r * 0.56f
                drawArc(
                    color = tint.copy(alpha = 0.8f),
                    startAngle = -140f,
                    sweepAngle = 100f,
                    useCenter = false,
                    topLeft = Offset(cx - innerR, apexY - innerR),
                    size = Size(innerR * 2f, innerR * 2f),
                    style = stroke
                )
            }

            WatchVectorGlyph.NAV_LIST -> {
                for (row in 0..2) {
                    val y = h * (0.27f + row * 0.23f)
                    drawCircle(color = tint, radius = sw * 0.65f, center = Offset(w * 0.20f, y))
                    drawLine(
                        color = tint,
                        start = Offset(w * 0.36f, y),
                        end = Offset(w * 0.84f, y),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                }
            }

            WatchVectorGlyph.NAV_PINPOINTER -> {
                val r = w * 0.30f
                drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = stroke)
                drawLine(tint, Offset(cx, h * 0.08f), Offset(cx, h * 0.26f), sw, StrokeCap.Round)
                drawLine(tint, Offset(cx, h * 0.74f), Offset(cx, h * 0.92f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.08f, cy), Offset(w * 0.26f, cy), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.74f, cy), Offset(w * 0.92f, cy), sw, StrokeCap.Round)
                drawCircle(color = tint, radius = sw * 0.6f, center = Offset(cx, cy), style = Fill)
            }

            WatchVectorGlyph.NAV_SETTINGS -> {
                val rOuter = w * 0.24f
                drawCircle(color = tint, radius = rOuter, center = Offset(cx, cy), style = stroke)
                for (k in 0 until 6) {
                    val a = k * (PI / 3.0)
                    val x0 = cx + (w * 0.28f * cos(a)).toFloat()
                    val y0 = cy + (w * 0.28f * sin(a)).toFloat()
                    val x1 = cx + (w * 0.41f * cos(a)).toFloat()
                    val y1 = cy + (w * 0.41f * sin(a)).toFloat()
                    drawLine(tint, Offset(x0, y0), Offset(x1, y1), sw, StrokeCap.Round)
                }
            }

            WatchVectorGlyph.DEVICE_BLE -> {
                val p = Path().apply {
                    moveTo(w * 0.30f, h * 0.30f)
                    lineTo(w * 0.70f, h * 0.70f)
                    lineTo(cx, h * 0.90f)
                    lineTo(cx, h * 0.10f)
                    lineTo(w * 0.70f, h * 0.30f)
                    lineTo(w * 0.30f, h * 0.70f)
                }
                drawPath(p, color = tint, style = stroke)
            }

            WatchVectorGlyph.DEVICE_WIFI -> {
                val base = Offset(cx, h * 0.78f)
                drawCircle(color = tint, radius = sw * 0.8f, center = base)
                for (frac in floatArrayOf(0.32f, 0.58f)) {
                    val r = w * frac
                    drawArc(
                        color = tint,
                        startAngle = -135f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(cx - r, base.y - r),
                        size = Size(r * 2f, r * 2f),
                        style = stroke
                    )
                }
            }

            WatchVectorGlyph.DEVICE_DRONE -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), sw, StrokeCap.Round)
                for (pt in arrayOf(
                    Offset(w * 0.22f, h * 0.22f),
                    Offset(w * 0.78f, h * 0.22f),
                    Offset(w * 0.22f, h * 0.78f),
                    Offset(w * 0.78f, h * 0.78f)
                )) {
                    drawCircle(color = tint, radius = w * 0.11f, center = pt, style = stroke)
                }
            }

            WatchVectorGlyph.GLOBE -> {
                val r = w * 0.38f
                drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = stroke)
                drawLine(tint, Offset(cx - r, cy), Offset(cx + r, cy), sw * 0.85f, StrokeCap.Round)
                drawLine(tint, Offset(cx, cy - r), Offset(cx, cy + r), sw * 0.85f, StrokeCap.Round)
            }

            WatchVectorGlyph.ARROW_BACK -> {
                drawLine(tint, Offset(w * 0.78f, cy), Offset(w * 0.24f, cy), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.48f, h * 0.24f), Offset(w * 0.22f, cy), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.48f, h * 0.76f), Offset(w * 0.22f, cy), sw, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun WatchCurvedTopTelemetry(
    text: String,
    color: Color = M3OnSurface,
    modifier: Modifier = Modifier
) {
    CurvedLayout(
        anchor = 270f,
        modifier = modifier.fillMaxSize()
    ) {
        curvedText(
            text = text,
            angularDirection = CurvedDirection.Angular.Clockwise,
            modifier = CurvedModifier.padding(3.dp),
            style = CurvedTextStyle(
                fontSize = 10.sp,
                color = color,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}

@Composable
internal fun PolarHudOverlayLayout(
    buttonDiameter: Dp = PolarWatchLayout.BUTTON_DIAMETER_DP.dp,
    edgeMargin: Dp = PolarWatchLayout.EDGE_MARGIN_DP.dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier.fillMaxSize()
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val btnPx = buttonDiameter.roundToPx()
        val marginPx = edgeMargin.toPx()
        val fixedConstraints = Constraints.fixed(btnPx, btnPx)

        val placeables = measurables.map { measurable ->
            val slot = measurable.layoutId as? PolarHudSlot
            val placeable = measurable.measure(fixedConstraints)
            slot to placeable
        }

        layout(w, h) {
            for ((slot, placeable) in placeables) {
                if (slot == null) continue
                val spec = PolarWatchLayout.computeButtonPosition(
                    slot = slot,
                    widthPx = w.toFloat(),
                    heightPx = h.toFloat(),
                    buttonDiameterPx = btnPx.toFloat(),
                    edgeMarginPx = marginPx
                )
                val left = (spec.centerX - btnPx * 0.5f).roundToInt()
                val top = (spec.centerY - btnPx * 0.5f).roundToInt()
                placeable.place(left, top)
            }
        }
    }
}

/**
 * M3 Tonal 6-o'clock Return Orb (`surfaceContainerHigh = #1E242B` + neutral `#36404A` border).
 */
@Composable
internal fun WatchBottomReturnRadarOrb(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glyph: WatchVectorGlyph = WatchVectorGlyph.NAV_RADAR
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .padding(bottom = 5.dp)
            .size(26.dp)
            .clip(CircleShape)
            .background(M3SurfaceContainerHigh)
            .border(1.dp, M3OutlineVariant, CircleShape)
            .clickable(onClick = onClick)
    ) {
        WatchVectorIcon(
            glyph = glyph,
            tint = M3OnSurfaceVariant,
            size = 13.dp
        )
    }
}
