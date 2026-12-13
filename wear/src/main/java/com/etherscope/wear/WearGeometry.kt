package com.etherscope.wear

import androidx.compose.runtime.Immutable
import com.etherscope.core.EcosystemType
import com.etherscope.core.RadioBand
import com.etherscope.core.TargetUiItem
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class WatchBandFilter {
    ALL,
    WIFI_24,
    WIFI_5,
    BLE,
    DRONE;

    fun next(): WatchBandFilter = when (this) {
        ALL -> WIFI_24
        WIFI_24 -> WIFI_5
        WIFI_5 -> BLE
        BLE -> DRONE
        DRONE -> ALL
    }

    fun matches(target: TargetUiItem): Boolean = when (this) {
        ALL -> true
        WIFI_24 -> target.band == RadioBand.WIFI_24
        WIFI_5 -> target.band == RadioBand.WIFI_5 || target.band == RadioBand.WIFI_6
        BLE -> target.band == RadioBand.BLE
        DRONE -> target.ecosystem == EcosystemType.OPEN_DRONE_ID
    }
}

object WatchScaleStepper {
    val SUPPORTED_SCALES = floatArrayOf(2f, 5f, 15f, 30f)

    fun indexOfScale(scaleM: Float): Int {
        var nearestIdx = 0
        var bestDiff = Float.MAX_VALUE
        for (i in SUPPORTED_SCALES.indices) {
            val diff = abs(SUPPORTED_SCALES[i] - scaleM)
            if (diff < bestDiff) {
                bestDiff = diff
                nearestIdx = i
            }
        }
        return nearestIdx
    }

    fun stepScale(currentScaleM: Float, deltaSteps: Int): Float {
        if (deltaSteps == 0) return currentScaleM
        val nearestIdx = indexOfScale(currentScaleM)
        val singleStep = deltaSteps.coerceIn(-1, 1)
        val nextIdx = (nearestIdx + singleStep).coerceIn(0, SUPPORTED_SCALES.lastIndex)
        return SUPPORTED_SCALES[nextIdx]
    }

    fun cycleNextScale(currentScaleM: Float): Float {
        val nearestIdx = indexOfScale(currentScaleM)
        return SUPPORTED_SCALES[(nearestIdx + 1) % SUPPORTED_SCALES.size]
    }

    /**
     * Soft non-linear radial compression (`pow(0.72f)`) on `15m` and `30m` scales so close targets
     * within `0.5–6 m` spread evenly around the center without clumping.
     */
    fun computeRadialFraction(distanceM: Float, maxScaleM: Float): Float {
        val safeMax = maxScaleM.coerceAtLeast(2f)
        val linear = (distanceM / safeMax).coerceIn(0f, 1f)
        return if (safeMax >= 15f) {
            linear.pow(0.72f)
        } else {
            linear
        }
    }

    fun referenceRingDistances(maxScaleM: Float): FloatArray = when {
        maxScaleM >= 25f -> floatArrayOf(2f, 5f, 15f, 30f)
        maxScaleM >= 12f -> floatArrayOf(2f, 5f, 15f)
        maxScaleM >= 4f -> floatArrayOf(1f, 2f, 5f)
        else -> floatArrayOf(0.5f, 1f, 2f)
    }
}

/**
 * Mechanical ratchet detent controller for Pixel Watch rotary crown (`2m <-> 5m <-> 15m <-> 30m`):
 * - Resets `accumulatorPx = 0f` when inter-event pause exceeds `350 ms` or scroll direction reverses;
 * - Requires a deliberate `stepThresholdPx` (`56.dp` ≈ `112–130 px`) to trigger a detent;
 * - Enforces a `200 ms` post-step cooldown during which excess inertial scroll is discarded (`accumulatorPx = 0f`);
 * - Shifts scale index by **strictly `+1` or `-1`** (never `delta / threshold`), physically preventing multi-step jumps.
 */
class RotaryStepController(
    stepThresholdPx: Float,
    private val pauseResetMs: Long = 350L,
    private val stepCooldownMs: Long = 200L
) {
    @Immutable
    data class StepOutcome(
        val newScaleM: Float,
        val didStep: Boolean,
        val progressToNextStep: Float
    )

    var stepThresholdPx: Float = stepThresholdPx.coerceAtLeast(24f)
        private set

    var accumulatorPx: Float = 0f
        private set

    var lastStepUptimeMs: Long = Long.MIN_VALUE / 4
        private set

    private var lastEventUptimeMs: Long = Long.MIN_VALUE / 4

    fun updateThresholdPx(newThresholdPx: Float) {
        stepThresholdPx = newThresholdPx.coerceAtLeast(24f)
    }

    fun reset() {
        accumulatorPx = 0f
    }

    fun onRotaryScroll(
        currentScaleM: Float,
        verticalScrollPixels: Float,
        nowUptimeMs: Long
    ): StepOutcome {
        if (verticalScrollPixels == 0f) {
            return StepOutcome(
                newScaleM = currentScaleM,
                didStep = false,
                progressToNextStep = (accumulatorPx / stepThresholdPx).coerceIn(-1f, 1f)
            )
        }

        // Instant reset on >350ms pause OR direction reversal
        if ((nowUptimeMs - lastEventUptimeMs) > pauseResetMs ||
            (verticalScrollPixels * accumulatorPx) < 0f
        ) {
            accumulatorPx = 0f
        }
        lastEventUptimeMs = nowUptimeMs
        accumulatorPx += verticalScrollPixels

        if (abs(accumulatorPx) >= stepThresholdPx) {
            // Inertial flick damper: discard excess if <200ms elapsed since previous step
            if ((nowUptimeMs - lastStepUptimeMs) < stepCooldownMs) {
                accumulatorPx = 0f
                return StepOutcome(
                    newScaleM = currentScaleM,
                    didStep = false,
                    progressToNextStep = 0f
                )
            }

            // Strictly +/- 1 step detent
            val dir = if (accumulatorPx > 0f) +1 else -1
            val nextScale = WatchScaleStepper.stepScale(currentScaleM, dir)
            lastStepUptimeMs = nowUptimeMs
            accumulatorPx = 0f
            return StepOutcome(
                newScaleM = nextScale,
                didStep = (nextScale != currentScaleM),
                progressToNextStep = 0f
            )
        }

        val inCooldown = (nowUptimeMs - lastStepUptimeMs) < stepCooldownMs
        val progress = if (inCooldown) 0f else (accumulatorPx / stepThresholdPx).coerceIn(-1f, 1f)
        return StepOutcome(
            newScaleM = currentScaleM,
            didStep = false,
            progressToNextStep = progress
        )
    }
}

/**
 * Polar Watchface HUD slots placed strictly along `orbitR = screenRadius - buttonRadius - 5.dp`
 * so the circular Pixel Watch bezel can mathematically never clip a single pixel.
 */
enum class PolarHudSlot(val angleDeg: Float) {
    // Upper-left bezel arc (10:30 & 9:45)
    SCALE_CYCLE(228f),
    CLEAN_AIR_BASELINE(204f),

    // Upper-right bezel arc (1:30 & 2:15)
    BAND_FILTER(312f),
    VIEW_MODE_TOGGLE(336f),

    // Lower curved navigation dock around 6 o'clock (48°..132° arc)
    NAV_RADAR(126f),
    NAV_TARGETS(102f),
    NAV_PINPOINTER(78f),
    NAV_SETTINGS(54f)
}

@Immutable
data class PolarButtonSpec(
    val slot: PolarHudSlot,
    val centerX: Float,
    val centerY: Float,
    val buttonRadiusPx: Float,
    val orbitRadiusPx: Float,
    val screenRadiusPx: Float
)

object PolarWatchLayout {
    const val DOCK_ARC_START_DEG = 48f
    const val DOCK_ARC_SWEEP_DEG = 84f
    const val BUTTON_DIAMETER_DP = 26f
    const val EDGE_MARGIN_DP = 5f

    fun computeOrbitRadiusPx(
        screenRadiusPx: Float,
        buttonRadiusPx: Float,
        edgeMarginPx: Float
    ): Float = (screenRadiusPx - buttonRadiusPx - edgeMarginPx).coerceAtLeast(buttonRadiusPx)

    fun computeButtonPosition(
        slot: PolarHudSlot,
        widthPx: Float,
        heightPx: Float,
        buttonDiameterPx: Float,
        edgeMarginPx: Float
    ): PolarButtonSpec {
        val cx = widthPx * 0.5f
        val cy = heightPx * 0.5f
        val screenR = min(widthPx, heightPx) * 0.5f
        val btnR = buttonDiameterPx * 0.5f
        val orbitR = computeOrbitRadiusPx(screenR, btnR, edgeMarginPx)
        val rad = Math.toRadians(slot.angleDeg.toDouble())
        val bx = cx + (orbitR * cos(rad)).toFloat()
        val by = cy + (orbitR * sin(rad)).toFloat()
        return PolarButtonSpec(
            slot = slot,
            centerX = bx,
            centerY = by,
            buttonRadiusPx = btnR,
            orbitRadiusPx = orbitR,
            screenRadiusPx = screenR
        )
    }

    fun computeAllButtons(
        widthPx: Float,
        heightPx: Float,
        buttonDiameterPx: Float,
        edgeMarginPx: Float
    ): List<PolarButtonSpec> = PolarHudSlot.entries.map { slot ->
        computeButtonPosition(
            slot = slot,
            widthPx = widthPx,
            heightPx = heightPx,
            buttonDiameterPx = buttonDiameterPx,
            edgeMarginPx = edgeMarginPx
        )
    }
}

/**
 * Closed-form geometry for inscribing a `120°` (`±60°` upward) MW2 sonar sector inside a
 * circular AMOLED watch bezel of radius `safeCircleRadius` with zero clipping at curved edges
 * and clean clearance above the curved lower polar dock.
 */
@Immutable
data class SonarCircleFitGeometry(
    val centerX: Float,
    val centerY: Float,
    val safeCircleRadius: Float,
    val originX: Float,
    val originY: Float,
    val sectorRadius: Float
) {
    companion object {
        fun compute(
            canvasWidthPx: Float,
            canvasHeightPx: Float,
            safeBezelMarginPx: Float,
            topHudReservePx: Float = 0f,
            bottomHudReservePx: Float = 0f
        ): SonarCircleFitGeometry {
            val cx = canvasWidthPx * 0.5f
            val cy = canvasHeightPx * 0.5f
            val safeR = (min(cx, cy) - safeBezelMarginPx).coerceAtLeast(24f)

            val topBoundY = cy - safeR + topHudReservePx
            val bottomBoundY = cy + safeR - bottomHudReservePx

            val maxApexBelowCenter = (bottomBoundY - cy).coerceAtLeast(0f)
            val y0 = min(maxApexBelowCenter, safeR * 0.52f)
            val originY = cy + y0

            val maxByTop = (originY - topBoundY).coerceAtLeast(16f)
            val disc = (4.0 * safeR * safeR - 3.0 * y0 * y0).coerceAtLeast(0.0)
            val maxByCircle = ((y0 + sqrt(disc)) * 0.5).toFloat()

            val radius = min(maxByTop, maxByCircle).coerceAtLeast(16f)

            return SonarCircleFitGeometry(
                centerX = cx,
                centerY = cy,
                safeCircleRadius = safeR,
                originX = cx,
                originY = originY,
                sectorRadius = radius
            )
        }
    }
}
