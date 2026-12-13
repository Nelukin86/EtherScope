package com.etherscope.core

import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Stationary 360-degree Direction Finding ("Body Shadow" / Torso Attenuation).
 *
 * As the user rotates 360 degrees in place holding the phone at chest level,
 * the human body attenuates 2.4 / 5 GHz RF by ~6-10 dB when standing between
 * the transmitter and the phone (transmitter behind the user's back).
 *
 * Collects RSSI across 36 angular bins (10 degrees each), detects the shadow
 * trough (source behind back) and opposite direct-LOS peak, and produces a
 * directional likelihood constraint to collapse the Particle Filter without walking.
 */
class BodyShadowCalibrator(
    val targetId: String
) {
    companion object {
        const val NUM_BINS = 36
        const val BIN_WIDTH_DEG = 10.0
        private const val TWO_PI = 2.0 * PI
    }

    data class BodyShadowResult(
        val targetId: String,
        val estimatedBearingRad: Float,
        val shadowNullAngleRad: Float,
        val attenuationDepthDb: Float,
        val angularSpreadRad: Float,
        val smoothedBinsDbm: FloatArray
    )

    @Immutable
    data class CalibrationSnapshot(
        val targetId: String,
        val filledBinsCount: Int,
        val totalBins: Int = NUM_BINS,
        val completionFraction: Float,
        val filledMask: BooleanArray,
        val rawBinAveragesDbm: FloatArray,
        val canSolve: Boolean,
        val isFullCircle: Boolean,
        val latestResult: BodyShadowResult?
    )

    private val binSums = DoubleArray(NUM_BINS)
    private val binCounts = IntArray(NUM_BINS)
    private var cachedResult: BodyShadowResult? = null

    @Synchronized
    fun addSample(observerHeadingRad: Float, rssiDbm: Float): CalibrationSnapshot {
        val bin = angleToBin(observerHeadingRad)
        binSums[bin] += rssiDbm.toDouble()
        binCounts[bin] += 1

        val filled = binCounts.count { it > 0 }
        if (filled >= 24) {
            cachedResult = computeSolution()
        }
        return snapshot()
    }

    @Synchronized
    fun snapshot(): CalibrationSnapshot {
        val filledMask = BooleanArray(NUM_BINS) { binCounts[it] > 0 }
        val averages = FloatArray(NUM_BINS) { idx ->
            if (binCounts[idx] > 0) (binSums[idx] / binCounts[idx]).toFloat() else Float.NaN
        }
        val filled = binCounts.count { it > 0 }
        return CalibrationSnapshot(
            targetId = targetId,
            filledBinsCount = filled,
            completionFraction = filled.toFloat() / NUM_BINS.toFloat(),
            filledMask = filledMask,
            rawBinAveragesDbm = averages,
            canSolve = filled >= 24,
            isFullCircle = filled >= 34,
            latestResult = cachedResult
        )
    }

    @Synchronized
    fun solve(): BodyShadowResult? {
        val filled = binCounts.count { it > 0 }
        if (filled < 18) return null
        val res = computeSolution()
        cachedResult = res
        return res
    }

    private fun computeSolution(): BodyShadowResult {
        // 1. Interpolate any missing bins circularly between nearest populated neighbors
        val dense = DoubleArray(NUM_BINS)
        for (i in 0 until NUM_BINS) {
            if (binCounts[i] > 0) {
                dense[i] = binSums[i] / binCounts[i]
            } else {
                var leftDist = 1
                while (leftDist < NUM_BINS && binCounts[(i - leftDist + NUM_BINS) % NUM_BINS] == 0) {
                    leftDist++
                }
                var rightDist = 1
                while (rightDist < NUM_BINS && binCounts[(i + rightDist) % NUM_BINS] == 0) {
                    rightDist++
                }
                val leftIdx = (i - leftDist + NUM_BINS) % NUM_BINS
                val rightIdx = (i + rightDist) % NUM_BINS
                val leftVal = if (binCounts[leftIdx] > 0) binSums[leftIdx] / binCounts[leftIdx] else -75.0
                val rightVal = if (binCounts[rightIdx] > 0) binSums[rightIdx] / binCounts[rightIdx] else -75.0
                val totalSpan = (leftDist + rightDist).toDouble()
                dense[i] = (leftVal * rightDist + rightVal * leftDist) / totalSpan
            }
        }

        // 2. 5-tap circular smoothing kernel to isolate wide torso shadow (~50 deg) from narrow multipath dips
        val kernel = doubleArrayOf(0.10, 0.20, 0.40, 0.20, 0.10)
        val smoothed = DoubleArray(NUM_BINS)
        for (i in 0 until NUM_BINS) {
            var acc = 0.0
            for (k in -2..2) {
                val idx = (i + k + NUM_BINS) % NUM_BINS
                acc += dense[idx] * kernel[k + 2]
            }
            smoothed[i] = acc
        }

        // 3. Find deepest shadow null (source behind user's back) & opposite peak, fused with cardioid harmonic
        var bestIdx = 0
        var bestFrontBackScore = Double.NEGATIVE_INFINITY
        for (k in 0 until NUM_BINS) {
            val oppositeShadowIdx = (k + NUM_BINS / 2) % NUM_BINS
            val frontBackDiff = smoothed[k] - smoothed[oppositeShadowIdx]

            // First-harmonic cardioid correlation across all 36 bins
            val targetAngle = binCenterRad(k)
            var harmonicProjection = 0.0
            for (j in 0 until NUM_BINS) {
                harmonicProjection += smoothed[j] * cos(binCenterRad(j) - targetAngle)
            }
            val normalizedHarmonic = harmonicProjection / (NUM_BINS / 2.0)

            val score = 0.55 * frontBackDiff + 0.45 * normalizedHarmonic
            if (score > bestFrontBackScore) {
                bestFrontBackScore = score
                bestIdx = k
            }
        }

        // Sub-bin vector refinement around the winning peak & opposite shadow trough
        var vx = 0.0
        var vy = 0.0
        val meanRssi = smoothed.average()
        for (j in 0 until NUM_BINS) {
            val theta = binCenterRad(j)
            val delta = smoothed[j] - meanRssi
            // Positive RSSI anomaly votes for theta; negative shadow anomaly votes for theta + PI
            vx += delta * cos(theta)
            vy += delta * sin(theta)
        }

        val refinedHarmonicAngle = atan2(vy, vx)
        val discretePeakAngle = binCenterRad(bestIdx)
        // Blend discrete peak-vs-null winner with harmonic vector angle
        val blendedX = 0.5 * cos(discretePeakAngle) + 0.5 * cos(refinedHarmonicAngle)
        val blendedY = 0.5 * sin(discretePeakAngle) + 0.5 * sin(refinedHarmonicAngle)
        val finalBearingRad = atan2(blendedY, blendedX).toFloat()

        // Shadow trough is opposite to the source bearing (when user faces away, torso blocks RF)
        val shadowNullBin = (bestIdx + NUM_BINS / 2) % NUM_BINS
        val minVal = smoothed.minOrNull() ?: -85.0
        val maxVal = smoothed.maxOrNull() ?: -60.0
        val depthDb = (maxVal - minVal).coerceAtLeast(0.5).toFloat()

        val shadowNullAngle = wrapAngleRad((finalBearingRad + PI).toFloat())

        // Stronger torso shadow (6-10 dB) yields tighter angular cone (~20 deg = 0.35 rad)
        val spreadRad = when {
            depthDb >= 8.0f -> 0.28f
            depthDb >= 5.5f -> 0.36f
            depthDb >= 3.5f -> 0.48f
            else -> 0.65f
        }

        return BodyShadowResult(
            targetId = targetId,
            estimatedBearingRad = finalBearingRad,
            shadowNullAngleRad = shadowNullAngle,
            attenuationDepthDb = depthDb,
            angularSpreadRad = spreadRad,
            smoothedBinsDbm = FloatArray(NUM_BINS) { smoothed[it].toFloat() }
        )
    }

    private fun angleToBin(angleRad: Float): Int {
        var norm = angleRad.toDouble() % TWO_PI
        if (norm < 0) norm += TWO_PI
        val deg = Math.toDegrees(norm)
        return (deg / BIN_WIDTH_DEG).toInt().coerceIn(0, NUM_BINS - 1)
    }

    private fun binCenterRad(bin: Int): Double {
        val deg = (bin + 0.5) * BIN_WIDTH_DEG
        return Math.toRadians(deg)
    }

    private fun wrapAngleRad(angle: Float): Float {
        var a = (angle.toDouble() % TWO_PI)
        if (a <= -PI) a += TWO_PI
        if (a > PI) a -= TWO_PI
        return a.toFloat()
    }
}
