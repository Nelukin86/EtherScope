package com.etherscope.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Spatial Solver v2.0 combining:
 * - Per-target 1D Kalman RSSI smoothing + Dual-Band Wall Differential adaptive path-loss `n`
 * - 3D Particle Filter (N = 300 particles `(x, y, z, weight)`) with 6DoF observer pose,
 *   elevation angle & tier classification (`FLOOR_LOW`, `DESK_MID`, `CEILING_HIGH`)
 * - Cooperative 2-RX Trilateration fusing smartphone range `d_phone` and stationary Anchor range `d_anchor`
 * - ASTM F3411 Open Drone ID exact GNSS-to-ENU `(dX, dY, dZ)` mapping for both UAV and Pilot
 * - Target lifecycle (`ACTIVE` 0..8s, `COASTING` 8..35s, `STALE` >35s; pruned at 60s / 120s locked)
 */
class SpatialEngine(
    initialPathLossN: Float = DEFAULT_PATH_LOSS_N,
    particleCount: Int = DEFAULT_PARTICLES_PER_TARGET,
    private val random: Random = Random.Default,
    private val fingerprinter: DeviceFingerprinter = DeviceFingerprinter()
) {
    val particleCount: Int = particleCount.coerceIn(32, 2_000)
    val particlesPerTarget: Int
        get() = particleCount

    companion object {
        const val DEFAULT_PATH_LOSS_N = 2.4f
        const val DEFAULT_PARTICLES_PER_TARGET = 300
        const val WATCH_PARTICLES_PER_TARGET = 200
        const val DEFAULT_STEP_LENGTH_M = 0.72f
        const val DEFAULT_BLE_TX_POWER_1M = -59
        const val DEFAULT_WIFI_24_TX_POWER_1M = -40
        const val DEFAULT_WIFI_5_TX_POWER_1M = -44

        const val ACTIVE_MAX_AGE_MS = 8_000L
        const val COASTING_MAX_AGE_MS = 35_000L
        const val STALE_TARGET_TIMEOUT_MS = 60_000L
        const val LOCKED_TARGET_TIMEOUT_MS = 120_000L
        const val TRACKER_ALERT_DURATION_MS = 120_000L
        const val ANCHOR_FRESH_WINDOW_MS = 8_500L
        const val MAX_CONFIDENCE_RADIUS_M = 15.0f
        const val MEAN_SHIFT_SWITCH_HYSTERESIS = 1.25
        const val PARTICLE_UPDATE_MIN_INTERVAL_MS = 250L
        const val WALL_ANALYSIS_INTERVAL_MS = 2_000L
        private const val GRID_DIM = 12
        private const val GRID_CELLS = GRID_DIM * GRID_DIM

        private const val HISTORY_WINDOW_MS = 35_000L
        private const val TWO_PI = 2.0 * PI

        fun deterministicAnchorAngleRad(targetId: String): Float {
            var h = targetId.hashCode()
            h = h xor (h ushr 16)
            h *= -0x7a143595
            h = h xor (h ushr 13)
            h *= -0x3d4d51cb
            h = h xor (h ushr 16)
            val u = (h.toLong() and 0xFFFFFFFFL).toDouble() / 4294967296.0
            return ((u * TWO_PI) - PI).toFloat()
        }

        fun classifyStatusByAgeMs(ageMs: Long): TargetStatus = when {
            ageMs <= ACTIVE_MAX_AGE_MS -> TargetStatus.ACTIVE
            ageMs <= COASTING_MAX_AGE_MS -> TargetStatus.COASTING
            else -> TargetStatus.STALE
        }

        fun classifyElevationTier(estZ: Float): ElevationTier = when {
            estZ < -0.5f -> ElevationTier.FLOOR_LOW
            estZ > 0.6f -> ElevationTier.CEILING_HIGH
            else -> ElevationTier.DESK_MID
        }
    }

    @Volatile
    var pathLossN: Float = initialPathLossN.coerceIn(1.5f, 4.5f)
        private set

    private var observerX = 0f
    private var observerY = 0f
    private var observerZ = 0f
    private var observerYawRad = 0f
    private var observerPitchRad = 0f
    private var observerRollRad = 0f
    private var stepCount = 0
    private var latestClockMs = 0L

    // Reference WGS-84 coordinates of the observer for Open Drone ID & LCI local ENU projection
    private var hasObserverGeoRef = false
    private var observerRefLatDeg = 55.755800
    private var observerRefLonDeg = 37.617300
    private var observerRefAltM = 150.0f

    // Stationary 2nd receiver ("Anchor Node": Wear OS watch or 2nd Android phone via UDP Multicast)
    private var anchorPlaced = false
    private var anchorX = 0f
    private var anchorY = 0f
    private var anchorZ = 0f
    private var anchorPacketCount = 0
    private var lastAnchorTelemetryMs = 0L
    private var lastWallAnalysisMs = Long.MIN_VALUE / 2

    private data class CloudEstimate3D(
        val estX: Float,
        val estY: Float,
        val estZ: Float,
        val stdRadius: Float,
        val globalStd: Float,
        val modeMass: Double
    )

    private class ParticleCloud3D(
        val n: Int,
        private val rng: Random
    ) {
        // Structure of Arrays (SoA): 4 primitive FloatArrays + reusable resample & 12x12 grid scratch buffers
        val px = FloatArray(n)
        val py = FloatArray(n)
        val pz = FloatArray(n)
        val pw = FloatArray(n)

        private val bufPx = FloatArray(n)
        private val bufPy = FloatArray(n)
        private val bufPz = FloatArray(n)

        private val gridWeights = FloatArray(GRID_CELLS)
        private val gridSumX = FloatArray(GRID_CELLS)
        private val gridSumY = FloatArray(GRID_CELLS)
        private val gridSumZ = FloatArray(GRID_CELLS)

        var initialized = false
        var estimateDirty = true
        private var cachedEstimate: CloudEstimate3D? = null
        private var cachedPrevKeyX: Float = Float.NaN
        private var cachedPrevKeyY: Float = Float.NaN

        fun markDirty() {
            estimateDirty = true
        }

        fun initializeShell3D(centerX: Float, centerY: Float, centerZ: Float, radiusM: Float) {
            val radialSigma = max(0.25f, radiusM * 0.10f).coerceAtMost(4.5f)
            val angleStep = TWO_PI / n.toDouble()
            val uniformWeight = 1.0f / n.toFloat()
            for (i in 0 until n) {
                val jitterAngle = (rng.nextDouble() - 0.5) * angleStep
                val angle = i * angleStep + jitterAngle
                val r = max(0.18f, radiusM + nextGaussian() * radialSigma)

                // Initialize height layer across [-1.5m .. +2.2m] relative to phone level,
                // bounded to 78% of 3D range so horizontal radius stays well-conditioned.
                val rawDz = -1.5f + rng.nextFloat() * 3.7f
                val maxVert = max(0.12f, r * 0.78f)
                val dz = rawDz.coerceIn(-maxVert, maxVert)
                val horizR = sqrt(max(0.02f, r * r - dz * dz))

                px[i] = centerX + horizR * cos(angle).toFloat()
                py[i] = centerY + horizR * sin(angle).toFloat()
                pz[i] = centerZ + dz
                pw[i] = uniformWeight
            }
            initialized = true
            estimateDirty = true
        }

        fun updateRangeLikelihood3D(
            userX: Float,
            userY: Float,
            userZ: Float,
            measuredPhoneD: Float,
            sigmaPhoneM: Float,
            anchorActive: Boolean = false,
            ancX: Float = 0f,
            ancY: Float = 0f,
            ancZ: Float = 0f,
            measuredAnchorD: Float? = null,
            sigmaAnchorM: Float = 1.0f
        ) {
            if (!initialized) {
                initializeShell3D(userX, userY, userZ, measuredPhoneD)
                if (!anchorActive || measuredAnchorD == null) return
            }

            val invTwoSigmaPhoneSq = 1.0 / (2.0 * sigmaPhoneM.toDouble() * sigmaPhoneM.toDouble())
            val useAnchor = anchorActive && measuredAnchorD != null
            val invTwoSigmaAnchorSq = 1.0 / (2.0 * sigmaAnchorM.toDouble() * sigmaAnchorM.toDouble())
            val anchorD = measuredAnchorD?.toDouble() ?: 0.0
            val phoneD = measuredPhoneD.toDouble()

            var weightSum = 0.0
            for (i in 0 until n) {
                val dx = px[i] - userX
                val dy = py[i] - userY
                val dz = pz[i] - userZ
                val distPhone = sqrt((dx * dx + dy * dy + dz * dz).toDouble())
                val diffPhone = distPhone - phoneD
                var likelihood = exp(-(diffPhone * diffPhone) * invTwoSigmaPhoneSq)

                if (useAnchor) {
                    val ax = px[i] - ancX
                    val ay = py[i] - ancY
                    val az = pz[i] - ancZ
                    val distAnc = sqrt((ax * ax + ay * ay + az * az).toDouble())
                    val diffAnc = distAnc - anchorD
                    val likAnc = exp(-(diffAnc * diffAnc) * invTwoSigmaAnchorSq)
                    likelihood *= max(likAnc, 1e-12)
                }

                val updated = pw[i].toDouble() * max(likelihood, 1e-18)
                pw[i] = updated.toFloat()
                weightSum += updated
            }

            if (weightSum <= 1e-32 || !weightSum.isFinite()) {
                initializeShell3D(userX, userY, userZ, measuredPhoneD)
                return
            }

            val invWeightSum = (1.0 / weightSum).toFloat()
            var sumSq = 0.0
            for (i in 0 until n) {
                val w = pw[i] * invWeightSum
                pw[i] = w
                sumSq += w.toDouble() * w.toDouble()
            }

            val nEff = if (sumSq > 0.0) 1.0 / sumSq else 0.0
            if (nEff < n * 0.52) {
                val diffusionSigma = (measuredPhoneD * 0.05f).coerceIn(0.04f, 0.16f)
                systematicResample3D(diffusionSigma)
            }
            estimateDirty = true
        }

        fun applyDirectionalConstraint(
            userX: Float,
            userY: Float,
            targetWorldBearingRad: Float,
            angularSpreadRad: Float
        ) {
            if (!initialized) return
            val invTwoSpreadSq = 1.0 / (2.0 * angularSpreadRad.toDouble() * angularSpreadRad.toDouble())
            var weightSum = 0.0
            for (i in 0 until n) {
                val angle = atan2((py[i] - userY).toDouble(), (px[i] - userX).toDouble())
                val diff = wrapRad(angle - targetWorldBearingRad.toDouble())
                val likelihood = exp(-(diff * diff) * invTwoSpreadSq)
                val w = pw[i].toDouble() * max(likelihood, 1e-9)
                pw[i] = w.toFloat()
                weightSum += w
            }

            if (weightSum > 1e-25 && weightSum.isFinite()) {
                val invSum = (1.0 / weightSum).toFloat()
                var sumSq = 0.0
                for (i in 0 until n) {
                    val w = pw[i] * invSum
                    pw[i] = w
                    sumSq += w.toDouble() * w.toDouble()
                }
                val nEff = if (sumSq > 0.0) 1.0 / sumSq else 0.0
                if (nEff < n * 0.65) {
                    systematicResample3D(diffusionSigma = 0.06f)
                }
            }
            estimateDirty = true
        }

        private fun systematicResample3D(diffusionSigma: Float) {
            val step = 1.0f / n.toFloat()
            val r = rng.nextFloat() * step
            var c = pw[0]
            var i = 0
            val zSigma = (diffusionSigma * 0.75f).coerceIn(0.03f, 0.12f)

            for (m in 0 until n) {
                val u = r + m * step
                while (u > c && i < n - 1) {
                    i++
                    c += pw[i]
                }
                bufPx[m] = px[i] + nextGaussian() * diffusionSigma
                bufPy[m] = py[i] + nextGaussian() * diffusionSigma
                bufPz[m] = (pz[i] + nextGaussian() * zSigma).coerceIn(-6.0f, 12.0f)
            }

            System.arraycopy(bufPx, 0, px, 0, n)
            System.arraycopy(bufPy, 0, py, 0, n)
            System.arraycopy(bufPz, 0, pz, 0, n)
            pw.fill(step)
        }

        /**
         * O(N) 12x12 Spatial Grid Mode Finder + 2-iteration local center-of-mass refinement.
         * Zero heap allocations per call; caches result while [estimateDirty] is false.
         */
        fun estimate3D(prevX: Float?, prevY: Float?, prevZ: Float?): CloudEstimate3D {
            val pKeyX = prevX ?: Float.NaN
            val pKeyY = prevY ?: Float.NaN
            val cached = cachedEstimate
            if (!estimateDirty && cached != null && pKeyX.toBits() == cachedPrevKeyX.toBits() && pKeyY.toBits() == cachedPrevKeyY.toBits()) {
                return cached
            }

            // Pass 1: O(N) global weighted mean + XY bounding box
            var globalMeanX = 0.0
            var globalMeanY = 0.0
            var globalMeanZ = 0.0
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY

            for (i in 0 until n) {
                val w = pw[i].toDouble()
                val x = px[i]
                val y = py[i]
                globalMeanX += w * x
                globalMeanY += w * y
                globalMeanZ += w * pz[i]
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }

            if (!minX.isFinite() || !maxX.isFinite()) {
                val fallback = CloudEstimate3D(0f, 0f, 0f, MAX_CONFIDENCE_RADIUS_M, MAX_CONFIDENCE_RADIUS_M, 0.0)
                cachedEstimate = fallback
                estimateDirty = false
                return fallback
            }

            // Pass 2: O(N) global variance + bin weights into 12x12 spatial grid
            gridWeights.fill(0f)
            gridSumX.fill(0f)
            gridSumY.fill(0f)
            gridSumZ.fill(0f)

            val pad = 0.45f
            val originGridX = minX - pad
            val originGridY = minY - pad
            val spanX = max(2.4f, (maxX - minX) + pad * 2f)
            val spanY = max(2.4f, (maxY - minY) + pad * 2f)
            val invCellW = GRID_DIM.toFloat() / spanX
            val invCellH = GRID_DIM.toFloat() / spanY

            var globalVarSum = 0.0
            for (i in 0 until n) {
                val x = px[i]
                val y = py[i]
                val z = pz[i]
                val w = pw[i]
                val dx = x - globalMeanX
                val dy = y - globalMeanY
                globalVarSum += w.toDouble() * (dx * dx + dy * dy)

                val gx = ((x - originGridX) * invCellW).toInt().coerceIn(0, GRID_DIM - 1)
                val gy = ((y - originGridY) * invCellH).toInt().coerceIn(0, GRID_DIM - 1)
                val cellIdx = gy * GRID_DIM + gx
                gridWeights[cellIdx] += w
                gridSumX[cellIdx] += w * x
                gridSumY[cellIdx] += w * y
                gridSumZ[cellIdx] += w * z
            }
            val globalStd = sqrt(max(0.01, globalVarSum)).toFloat().coerceAtMost(MAX_CONFIDENCE_RADIUS_M)

            // O(1) scan over the 144 grid cells (3x3 local neighborhood mass + hysteresis bonus)
            var bestScore = -1.0
            var bestSeedX = globalMeanX
            var bestSeedY = globalMeanY
            var bestSeedZ = globalMeanZ

            for (gy in 0 until GRID_DIM) {
                val y0 = max(0, gy - 1)
                val y1 = min(GRID_DIM - 1, gy + 1)
                for (gx in 0 until GRID_DIM) {
                    val centerCellW = gridWeights[gy * GRID_DIM + gx]
                    if (centerCellW <= 1e-6f) continue

                    val x0 = max(0, gx - 1)
                    val x1 = min(GRID_DIM - 1, gx + 1)
                    var neighW = 0.0
                    var neighX = 0.0
                    var neighY = 0.0
                    var neighZ = 0.0

                    for (ny in y0..y1) {
                        val rowBase = ny * GRID_DIM
                        for (nx in x0..x1) {
                            val idx = rowBase + nx
                            val cw = gridWeights[idx].toDouble()
                            if (cw > 0.0) {
                                neighW += cw
                                neighX += gridSumX[idx].toDouble()
                                neighY += gridSumY[idx].toDouble()
                                neighZ += gridSumZ[idx].toDouble()
                            }
                        }
                    }

                    if (neighW > 1e-9) {
                        val cx = neighX / neighW
                        val cy = neighY / neighW
                        val cz = neighZ / neighW
                        var score = neighW + centerCellW.toDouble() * 0.35
                        if (prevX != null && prevY != null) {
                            val distPrev = hypot(cx - prevX.toDouble(), cy - prevY.toDouble())
                            if (distPrev <= 1.85) {
                                score *= MEAN_SHIFT_SWITCH_HYSTERESIS
                            }
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestSeedX = cx
                            bestSeedY = cy
                            bestSeedZ = cz
                        }
                    }
                }
            }

            // 2 O(N) local refinement iterations within the winning neighborhood radius
            var mx = bestSeedX
            var my = bestSeedY
            var mz = if (prevZ != null && prevX != null && prevY != null &&
                hypot(mx - prevX.toDouble(), my - prevY.toDouble()) <= 1.85
            ) {
                0.7 * bestSeedZ + 0.3 * prevZ.toDouble()
            } else {
                bestSeedZ
            }

            val cellSpanMax = max(spanX / GRID_DIM.toFloat(), spanY / GRID_DIM.toFloat()).toDouble()
            val refineRadius = max(1.65, min(3.0, cellSpanMax * 1.85))
            val refineRadiusSq = refineRadius * refineRadius
            val invTwoBwSq = 1.0 / 3.125

            repeat(2) {
                var numX = 0.0
                var numY = 0.0
                var numZ = 0.0
                var den = 0.0
                for (j in 0 until n) {
                    val dx = px[j] - mx
                    val dy = py[j] - my
                    val horizSq = dx * dx + dy * dy
                    if (horizSq <= refineRadiusSq) {
                        val dz = (pz[j] - mz) * 0.65
                        val kw = pw[j].toDouble() * exp(-(horizSq + dz * dz) * invTwoBwSq)
                        numX += kw * px[j]
                        numY += kw * py[j]
                        numZ += kw * pz[j]
                        den += kw
                    }
                }
                if (den > 1e-12) {
                    mx = numX / den
                    my = numY / den
                    mz = numZ / den
                }
            }

            var modeMass = 0.0
            var modeVarSum = 0.0
            var weightedZNum = 0.0
            var weightedZDen = 0.0
            for (j in 0 until n) {
                val dx = px[j] - mx
                val dy = py[j] - my
                val horizSq = dx * dx + dy * dy
                if (horizSq <= 4.0) {
                    val w = pw[j].toDouble()
                    modeMass += w
                    modeVarSum += w * horizSq
                    val dz = pz[j] - mz
                    val zw = w * exp(-(dz * dz) / 3.0)
                    weightedZNum += zw * pz[j]
                    weightedZDen += zw
                }
            }

            val refinedZ = if (weightedZDen > 1e-12) (weightedZNum / weightedZDen).toFloat() else mz.toFloat()

            val stdRadius = if (modeMass >= 0.38) {
                val localStd = sqrt(max(0.02, modeVarSum / modeMass))
                val dominance = modeMass.coerceIn(0.0, 1.0)
                (dominance * localStd + (1.0 - dominance) * globalStd.toDouble()).toFloat()
                    .coerceIn(0.15f, MAX_CONFIDENCE_RADIUS_M)
            } else {
                globalStd
            }

            val result = CloudEstimate3D(
                estX = mx.toFloat(),
                estY = my.toFloat(),
                estZ = refinedZ,
                stdRadius = stdRadius,
                globalStd = globalStd,
                modeMass = modeMass
            )
            cachedEstimate = result
            cachedPrevKeyX = pKeyX
            cachedPrevKeyY = pKeyY
            estimateDirty = false
            return result
        }

        fun exportParticles2D(maxPreview: Int = 120): List<Pair<Float, Float>> {
            val stride = max(1, n / maxPreview)
            val list = ArrayList<Pair<Float, Float>>(minOf(n, maxPreview))
            var idx = 0
            while (idx < n && list.size < maxPreview) {
                list.add(px[idx] to py[idx])
                idx += stride
            }
            return list
        }

        fun exportPackedPoints2D(maxPreview: Int = 120): PackedPoints2D {
            if (!initialized || n <= 0) return PackedPoints2D.Empty
            val stride = max(1, n / maxPreview)
            val cap = minOf(n, maxPreview)
            val xy = FloatArray(cap * 2)
            var idx = 0
            var count = 0
            while (idx < n && count < cap) {
                val base = count * 2
                xy[base] = px[idx]
                xy[base + 1] = py[idx]
                count++
                idx += stride
            }
            return PackedPoints2D(xy = xy, count = count)
        }

        private fun nextGaussian(): Float {
            var u1 = rng.nextDouble()
            if (u1 < 1e-12) u1 = 1e-12
            val u2 = rng.nextDouble()
            return (sqrt(-2.0 * kotlin.math.ln(u1)) * cos(TWO_PI * u2)).toFloat()
        }

        private fun wrapRad(rad: Double): Double {
            var a = rad % TWO_PI
            if (a <= -PI) a += TWO_PI
            if (a > PI) a -= TWO_PI
            return a
        }
    }

    private class InternalTarget(
        val id: String,
        var currentAddress: String,
        var previousAddresses: List<String>,
        var macRotated: Boolean,
        var macRotationCount: Int,
        var band: RadioBand,
        var displayName: String,
        var vendorName: String,
        var ecosystem: EcosystemType,
        var deviceTypeLabel: String,
        var txPowerDbm: Int,
        var is80211mcResponder: Boolean,
        var channelInfo: String?,
        val capturedAtStepCount: Int,
        val capturedObserverZ: Float,
        val anchorAngleRad: Float,
        val kalman: Kalman1D,
        val anchorKalman: Kalman1D,
        val cloud: ParticleCloud3D
    ) {
        var centerFreqMhz: Int? = null
        var channelNumber: Int? = null
        var channelWidthMhz: Int? = null

        var rawRssiDbm: Int = -80
        var filteredRssiDbm: Float = -80f
        var distanceM: Float = 5f
        var rttDistanceM: Float? = null
        var rttStdDevM: Float? = null
        var rttTimestampMs: Long = 0L
        var lastParsedFrame: ParsedBleFrame? = null
        var lastSeenMs: Long = 0L
        var packetCount: Long = 0L

        var bodyShadowCalibrated: Boolean = false
        var hasPrevEstimate: Boolean = false
        var prevEstX: Float = 0f
        var prevEstY: Float = 0f
        var prevEstZ: Float = 0f
        var cachedConfRadiusM: Float = MAX_CONFIDENCE_RADIUS_M

        var lastCloudUpdateMs: Long = Long.MIN_VALUE / 2
        var forceCloudUpdate: Boolean = true

        var minObservedUserX: Float = Float.POSITIVE_INFINITY
        var maxObservedUserX: Float = Float.NEGATIVE_INFINITY
        var minObservedUserY: Float = Float.POSITIVE_INFINITY
        var maxObservedUserY: Float = Float.NEGATIVE_INFINITY
        var minObservedUserZ: Float = capturedObserverZ
        var maxObservedUserZ: Float = capturedObserverZ

        // Dual-band wall obstacle assessment
        var wallObstacle: WallObstacleType? = null
        var excessWallLossDb: Float? = null
        var adaptivePathLossN: Float? = null

        // Open Drone ID & 802.11k/v LCI
        var droneTelemetry: DroneTelemetry? = null
        var lciInfo: LciLocationInfo? = null

        // Stationary 2nd receiver (Anchor Node) range
        var anchorDistanceM: Float? = null
        var anchorTimestampMs: Long = 0L

        var closeProximitySinceMs: Long? = null
        var lastWithin5mMs: Long = 0L

        val rssiHistory = ArrayDeque<RssiSample>()
    }

    private val targets = LinkedHashMap<String, InternalTarget>()

    @Synchronized
    fun setPathLossExponent(n: Float) {
        pathLossN = n.coerceIn(1.5f, 4.5f)
    }

    @Synchronized
    fun setObserverGeoReference(latDeg: Double, lonDeg: Double, altM: Float = 0f) {
        if (latDeg in -90.0..90.0 && lonDeg in -180.0..180.0) {
            hasObserverGeoRef = true
            observerRefLatDeg = latDeg
            observerRefLonDeg = lonDeg
            observerRefAltM = altM
        }
    }

    @Synchronized
    fun getObserverGeoReference(): Triple<Double, Double, Float> =
        Triple(observerRefLatDeg, observerRefLonDeg, observerRefAltM)

    @Synchronized
    fun getObserverPose(): ObserverPose = ObserverPose(
        x = observerX,
        y = observerY,
        z = observerZ,
        yawRad = observerYawRad,
        pitchRad = observerPitchRad,
        rollRad = observerRollRad,
        stepCount = stepCount
    )

    @Synchronized
    fun updateHeading(headingRad: Float) {
        observerYawRad = wrapAngleRad(headingRad)
    }

    @Synchronized
    fun updateOrientation(yawRad: Float, pitchRad: Float, rollRad: Float) {
        observerYawRad = wrapAngleRad(yawRad)
        observerPitchRad = pitchRad.coerceIn((-PI * 0.5).toFloat(), (PI * 0.5).toFloat())
        observerRollRad = wrapAngleRad(rollRad)
    }

    /**
     * Updates full 6DoF observer pose from ARCore VIO or IMU+ZUPT sweep tracker.
     */
    @Synchronized
    fun updatePose6DoF(
        x: Float = observerX,
        y: Float = observerY,
        z: Float = observerZ,
        yawRad: Float = observerYawRad,
        pitchRad: Float = observerPitchRad,
        rollRad: Float = observerRollRad
    ): ObserverPose {
        val moved = hypot(x - observerX, y - observerY) > 0.08f || kotlin.math.abs(z - observerZ) > 0.08f
        observerX = x
        observerY = y
        observerZ = z.coerceIn(-4.0f, 6.0f)
        observerYawRad = wrapAngleRad(yawRad)
        observerPitchRad = pitchRad
        observerRollRad = rollRad
        if (moved) {
            for (t in targets.values) {
                t.kalman.notifyObserverMoved()
                t.forceCloudUpdate = true
            }
        }
        return getObserverPose()
    }

    @Synchronized
    fun applyPoseDelta3D(dx: Float, dy: Float, dz: Float): ObserverPose {
        return updatePose6DoF(
            x = observerX + dx,
            y = observerY + dy,
            z = (observerZ + dz).coerceIn(-3.0f, 4.0f)
        )
    }

    @Synchronized
    fun onStep(headingRad: Float = observerYawRad, stepLengthM: Float = DEFAULT_STEP_LENGTH_M): ObserverPose {
        observerYawRad = wrapAngleRad(headingRad)
        observerX += stepLengthM * cos(observerYawRad)
        observerY += stepLengthM * sin(observerYawRad)
        stepCount += 1

        for (target in targets.values) {
            target.kalman.notifyObserverMoved()
            target.forceCloudUpdate = true
        }
        return getObserverPose()
    }

    // --- Cooperative 2-RX Anchor Management ---

    @Synchronized
    fun dropAnchorAtObserver(): AnchorNodeState {
        anchorPlaced = true
        anchorX = observerX
        anchorY = observerY
        anchorZ = observerZ
        return getAnchorState(latestClockMs)
    }

    @Synchronized
    fun setAnchorPosition(x: Float, y: Float, z: Float = 0f): AnchorNodeState {
        anchorPlaced = true
        anchorX = x
        anchorY = y
        anchorZ = z
        return getAnchorState(latestClockMs)
    }

    @Synchronized
    fun clearAnchor(): AnchorNodeState {
        anchorPlaced = false
        for (t in targets.values) {
            t.anchorDistanceM = null
            t.anchorTimestampMs = 0L
        }
        return getAnchorState(latestClockMs)
    }

    @Synchronized
    fun getAnchorState(
        nowMs: Long = latestClockMs,
        connectedWatchNodes: Int = 0,
        udpBroadcastEnabled: Boolean = false
    ): AnchorNodeState {
        val receiving = anchorPlaced && lastAnchorTelemetryMs > 0L &&
            (nowMs <= 0L || (nowMs - lastAnchorTelemetryMs) <= ANCHOR_FRESH_WINDOW_MS)
        return AnchorNodeState(
            isPlaced = anchorPlaced,
            x = anchorX,
            y = anchorY,
            z = anchorZ,
            isReceivingTelemetry = receiving,
            peerPacketsReceived = anchorPacketCount,
            connectedWatchNodes = connectedWatchNodes,
            udpBroadcastEnabled = udpBroadcastEnabled
        )
    }

    /**
     * Ingests a remote `{mac, rssi, freq}` packet from the stationary Anchor Node (Wear OS watch or 2nd phone).
     */
    @Synchronized
    fun ingestAnchorTelemetry(
        macOrBssid: String,
        rssiDbm: Int,
        freqMhz: Int = 0,
        nowMs: Long
    ): TargetState? {
        if (!anchorPlaced) return null
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val normMac = macOrBssid.trim().uppercase()

        val target = targets["wifi-$normMac"]
            ?: targets.values.firstOrNull {
                it.currentAddress == normMac || normMac in it.previousAddresses
            }
            ?: return null

        val smoothedAnchorRssi = target.anchorKalman.update(rssiDbm.toFloat())
        val effN = target.adaptivePathLossN ?: pathLossN
        val anchorDist = computeLogDistanceM(smoothedAnchorRssi, target.txPowerDbm, effN)
        return applyAnchorDistanceInternal(target, anchorDist, nowMs)
    }

    /**
     * Direct deterministic anchor distance injection (used by Wi-Fi RTT peers and JVM unit tests).
     */
    @Synchronized
    fun ingestAnchorDistance(
        targetId: String,
        anchorDistanceM: Float,
        nowMs: Long
    ): TargetState? {
        if (!anchorPlaced) return null
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val target = targets[targetId] ?: return null
        return applyAnchorDistanceInternal(target, anchorDistanceM.coerceAtLeast(0.15f), nowMs)
    }

    private fun applyAnchorDistanceInternal(
        target: InternalTarget,
        anchorDistM: Float,
        nowMs: Long
    ): TargetState {
        target.anchorDistanceM = anchorDistM
        target.anchorTimestampMs = nowMs
        lastAnchorTelemetryMs = nowMs
        anchorPacketCount += 1

        val sigmaPhone = (target.distanceM * 0.16f).coerceIn(0.45f, 6.5f)
        val sigmaAnchor = (anchorDistM * 0.16f).coerceIn(0.45f, 6.5f)
        target.cloud.updateRangeLikelihood3D(
            userX = observerX,
            userY = observerY,
            userZ = observerZ,
            measuredPhoneD = target.distanceM,
            sigmaPhoneM = sigmaPhone,
            anchorActive = true,
            ancX = anchorX,
            ancY = anchorY,
            ancZ = anchorZ,
            measuredAnchorD = anchorDistM,
            sigmaAnchorM = sigmaAnchor
        )
        return toTargetState(target, nowMs)
    }

    @Synchronized
    fun resetCoordinates() {
        val dx = -observerX
        val dy = -observerY
        val dz = -observerZ
        observerX = 0f
        observerY = 0f
        observerZ = 0f
        stepCount = 0
        if (anchorPlaced) {
            anchorX += dx
            anchorY += dy
            anchorZ += dz
        }
        for (t in targets.values) {
            if (t.cloud.initialized) {
                for (i in 0 until t.cloud.n) {
                    t.cloud.px[i] += dx
                    t.cloud.py[i] += dy
                    t.cloud.pz[i] += dz
                }
                t.cloud.markDirty()
            }
            if (t.hasPrevEstimate) {
                t.prevEstX += dx
                t.prevEstY += dy
                t.prevEstZ += dz
            }
            if (t.minObservedUserX.isFinite()) {
                t.minObservedUserX += dx
                t.maxObservedUserX += dx
                t.minObservedUserY += dy
                t.maxObservedUserY += dy
            }
            t.minObservedUserZ += dz
            t.maxObservedUserZ += dz
        }
    }

    @Synchronized
    fun clearAll() {
        targets.clear()
        fingerprinter.clear()
        OpenDroneIdParser.clearSessions()
        observerX = 0f
        observerY = 0f
        observerZ = 0f
        observerYawRad = 0f
        observerPitchRad = 0f
        observerRollRad = 0f
        stepCount = 0
        latestClockMs = 0L
        anchorPlaced = false
        anchorPacketCount = 0
        lastAnchorTelemetryMs = 0L
        lastWallAnalysisMs = Long.MIN_VALUE / 2
    }

    fun computeLogDistanceM(
        rssiFiltered: Float,
        txPowerDbm: Int,
        n: Float = pathLossN
    ): Float {
        val effN = n.toDouble().coerceAtLeast(1.5)
        val rawDistM = if (rssiFiltered >= -75.0f) {
            val exponent = (txPowerDbm.toDouble() - rssiFiltered.toDouble()) / (10.0 * effN)
            10.0.pow(exponent)
        } else {
            val expAt75 = (txPowerDbm.toDouble() - (-75.0)) / (10.0 * effN)
            val dAt75 = 10.0.pow(expAt75)
            val weakExcessDb = (-75.0 - rssiFiltered.toDouble()).coerceAtMost(35.0)
            val compressedDb = weakExcessDb * 0.44
            val extraExp = compressedDb / (10.0 * effN)
            dAt75 * 10.0.pow(extraExp)
        }

        val softCeilingM = 42.5
        val kneeM = 24.0
        val indoorBoundedM = if (rawDistM <= kneeM) {
            rawDistM
        } else {
            kneeM + (softCeilingM - kneeM) * (1.0 - exp(-(rawDistM - kneeM) / 18.0))
        }
        return indoorBoundedM.toFloat().coerceIn(0.15f, 43.5f)
    }

    fun normalizeBleReferencePower1m(advertisedTxPower: Int?): Int {
        if (advertisedTxPower == null) return DEFAULT_BLE_TX_POWER_1M
        return if (advertisedTxPower > -25) {
            (advertisedTxPower - 65).coerceIn(-75, -42)
        } else {
            advertisedTxPower.coerceIn(-85, -30)
        }
    }

    @Synchronized
    fun ingestBleAdvertisement(
        macAddress: String,
        rssiDbm: Int,
        scanRecordBytes: ByteArray,
        nowMs: Long,
        overrideReferenceTxPower1m: Int? = null
    ): TargetState {
        val target = ingestBleInternal(macAddress, rssiDbm, scanRecordBytes, nowMs, overrideReferenceTxPower1m)
        return toTargetState(target, nowMs)
    }

    /**
     * Zero-snapshot-allocation BLE ingestion path for high-rate scanner callbacks and actors.
     */
    @Synchronized
    fun ingestBleFast(
        macAddress: String,
        rssiDbm: Int,
        scanRecordBytes: ByteArray,
        nowMs: Long,
        overrideReferenceTxPower1m: Int? = null
    ): String {
        return ingestBleInternal(macAddress, rssiDbm, scanRecordBytes, nowMs, overrideReferenceTxPower1m).id
    }

    private fun ingestBleInternal(
        macAddress: String,
        rssiDbm: Int,
        scanRecordBytes: ByteArray,
        nowMs: Long,
        overrideReferenceTxPower1m: Int? = null
    ): InternalTarget {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val parsed = BleFrameParser.parse(scanRecordBytes, macAddress)
        val refTx1m = overrideReferenceTxPower1m ?: normalizeBleReferencePower1m(parsed.txPowerDbm)
        val prelimDistM = computeLogDistanceM(rssiDbm.toFloat(), refTx1m)

        val resolution = fingerprinter.resolveBleTargetFast(
            macAddress = macAddress,
            frame = parsed,
            estimatedDistanceM = prelimDistM,
            nowMs = nowMs,
            spatialHintProvider = { canonicalId ->
                val existing = targets[canonicalId]
                if (existing != null) {
                    val dist = if (existing.hasPrevEstimate) {
                        hypot(existing.prevEstX - observerX, existing.prevEstY - observerY)
                    } else {
                        existing.distanceM
                    }
                    dist to existing.cachedConfRadiusM
                } else {
                    null
                }
            }
        )

        val normMac = macAddress.trim().uppercase()
        val existingTarget = targets[resolution.canonicalId]
        val target = if (existingTarget != null) {
            existingTarget
        } else {
            val displayName = parsed.localName?.takeIf { it.isNotBlank() }
                ?: parsed.deviceTypeLabel
            val vendorName = if (parsed.ecosystem == EcosystemType.OPEN_DRONE_ID) {
                "ASTM F3411 Remote ID"
            } else {
                parsed.companyName
                    ?: VendorLookup.lookupOui(normMac)?.vendor
                    ?: VendorLookup.describePrivateBleAddress(normMac)
                    ?: VendorLookup.VENDOR_UNKNOWN
            }
            InternalTarget(
                id = resolution.canonicalId,
                currentAddress = normMac,
                previousAddresses = resolution.previousAddresses,
                macRotated = resolution.macRotated,
                macRotationCount = resolution.rotationCount,
                band = RadioBand.BLE,
                displayName = displayName,
                vendorName = vendorName,
                ecosystem = parsed.ecosystem,
                deviceTypeLabel = parsed.deviceTypeLabel,
                txPowerDbm = refTx1m,
                is80211mcResponder = false,
                channelInfo = if (parsed.ecosystem == EcosystemType.OPEN_DRONE_ID) {
                    "BLE 0xFFFA Remote ID"
                } else {
                    "BLE 2.4 GHz Adv"
                },
                capturedAtStepCount = stepCount,
                capturedObserverZ = observerZ,
                anchorAngleRad = deterministicAnchorAngleRad(resolution.canonicalId),
                kalman = Kalman1D(),
                anchorKalman = Kalman1D(),
                cloud = ParticleCloud3D(particlesPerTarget, random)
            ).also { targets[resolution.canonicalId] = it }
        }

        target.currentAddress = normMac
        target.previousAddresses = resolution.previousAddresses
        target.macRotated = resolution.macRotated
        target.macRotationCount = resolution.rotationCount
        if (!parsed.localName.isNullOrBlank()) {
            target.displayName = parsed.localName
        }
        if (parsed.ecosystem == EcosystemType.OPEN_DRONE_ID) {
            target.vendorName = "ASTM F3411 Remote ID"
            target.ecosystem = parsed.ecosystem
            target.deviceTypeLabel = parsed.deviceTypeLabel
        } else if (parsed.companyName != null) {
            target.vendorName = parsed.companyName
            target.ecosystem = parsed.ecosystem
            target.deviceTypeLabel = parsed.deviceTypeLabel
        }
        target.txPowerDbm = refTx1m
        target.lastParsedFrame = parsed
        if (parsed.openDroneFrame != null) {
            target.droneTelemetry = enrichDroneWithLocalVectors(parsed.openDroneFrame)
        }

        updateTargetMeasurement(target, rssiDbm, nowMs)
        return target
    }

    @Synchronized
    fun ingestWifiScan(
        bssid: String,
        ssid: String,
        rssiDbm: Int,
        band: RadioBand,
        channelInfo: String,
        is80211mcResponder: Boolean,
        nowMs: Long,
        rttDistanceM: Float? = null,
        rttStdDevM: Float? = null,
        txPowerAt1m: Int? = null,
        centerFreqMhz: Int? = null,
        channelNumber: Int? = null,
        channelWidthMhz: Int? = null,
        droneFromIe: DroneTelemetry? = null,
        lciFromIe: LciLocationInfo? = null
    ): TargetState {
        val target = ingestWifiInternal(
            bssid = bssid,
            ssid = ssid,
            rssiDbm = rssiDbm,
            band = band,
            channelInfo = channelInfo,
            is80211mcResponder = is80211mcResponder,
            nowMs = nowMs,
            rttDistanceM = rttDistanceM,
            rttStdDevM = rttStdDevM,
            txPowerAt1m = txPowerAt1m,
            centerFreqMhz = centerFreqMhz,
            channelNumber = channelNumber,
            channelWidthMhz = channelWidthMhz,
            droneFromIe = droneFromIe,
            lciFromIe = lciFromIe
        )
        return toTargetState(target, nowMs)
    }

    @Synchronized
    fun ingestWifiFast(
        bssid: String,
        ssid: String,
        rssiDbm: Int,
        band: RadioBand,
        channelInfo: String,
        is80211mcResponder: Boolean,
        nowMs: Long,
        rttDistanceM: Float? = null,
        rttStdDevM: Float? = null,
        txPowerAt1m: Int? = null,
        centerFreqMhz: Int? = null,
        channelNumber: Int? = null,
        channelWidthMhz: Int? = null,
        droneFromIe: DroneTelemetry? = null,
        lciFromIe: LciLocationInfo? = null
    ): String {
        return ingestWifiInternal(
            bssid = bssid,
            ssid = ssid,
            rssiDbm = rssiDbm,
            band = band,
            channelInfo = channelInfo,
            is80211mcResponder = is80211mcResponder,
            nowMs = nowMs,
            rttDistanceM = rttDistanceM,
            rttStdDevM = rttStdDevM,
            txPowerAt1m = txPowerAt1m,
            centerFreqMhz = centerFreqMhz,
            channelNumber = channelNumber,
            channelWidthMhz = channelWidthMhz,
            droneFromIe = droneFromIe,
            lciFromIe = lciFromIe
        ).id
    }

    private fun ingestWifiInternal(
        bssid: String,
        ssid: String,
        rssiDbm: Int,
        band: RadioBand,
        channelInfo: String,
        is80211mcResponder: Boolean,
        nowMs: Long,
        rttDistanceM: Float? = null,
        rttStdDevM: Float? = null,
        txPowerAt1m: Int? = null,
        centerFreqMhz: Int? = null,
        channelNumber: Int? = null,
        channelWidthMhz: Int? = null,
        droneFromIe: DroneTelemetry? = null,
        lciFromIe: LciLocationInfo? = null
    ): InternalTarget {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val normBssid = bssid.trim().uppercase()
        val id = "wifi-$normBssid"
        val defaultTx = when (band) {
            RadioBand.WIFI_24 -> DEFAULT_WIFI_24_TX_POWER_1M
            RadioBand.WIFI_5, RadioBand.WIFI_6 -> DEFAULT_WIFI_5_TX_POWER_1M
            RadioBand.BLE -> DEFAULT_BLE_TX_POWER_1M
        }
        val effectiveTx = txPowerAt1m ?: defaultTx
        val cleanSsid = ssid.takeIf { it.isNotBlank() } ?: "<Hidden SSID>"

        var isBrandNewWifiAp = false
        val target = targets.getOrPut(id) {
            isBrandNewWifiAp = true
            val oui = VendorLookup.lookupOui(normBssid)
            val eco = when {
                droneFromIe != null -> EcosystemType.OPEN_DRONE_ID
                is80211mcResponder || rttDistanceM != null -> EcosystemType.WIFI_RTT_AP
                oui?.category != null -> oui.category
                else -> EcosystemType.WIFI_AP
            }
            val vendor = when {
                droneFromIe != null -> "Wi-Fi Beacon Remote ID"
                oui != null -> oui.vendor
                VendorLookup.isLocallyAdministeredMac(normBssid) -> VendorLookup.VENDOR_WIFI_PRIVATE
                else -> VendorLookup.VENDOR_WIFI_GENERIC
            }
            val label = when {
                droneFromIe != null -> "${droneFromIe.uaTypeLabel} (${droneFromIe.serialId.ifBlank { "UAV" }})"
                is80211mcResponder -> "Wi-Fi 802.11mc RTT Responder"
                else -> oui?.roleHint ?: "${band.label} Access Point"
            }
            InternalTarget(
                id = id,
                currentAddress = normBssid,
                previousAddresses = emptyList(),
                macRotated = false,
                macRotationCount = 0,
                band = band,
                displayName = cleanSsid,
                vendorName = vendor,
                ecosystem = eco,
                deviceTypeLabel = label,
                txPowerDbm = effectiveTx,
                is80211mcResponder = is80211mcResponder,
                channelInfo = channelInfo,
                capturedAtStepCount = stepCount,
                capturedObserverZ = observerZ,
                anchorAngleRad = deterministicAnchorAngleRad(id),
                kalman = Kalman1D(processNoiseQ = 0.20f, measurementNoiseR = 2.8f),
                anchorKalman = Kalman1D(processNoiseQ = 0.20f, measurementNoiseR = 2.8f),
                cloud = ParticleCloud3D(particlesPerTarget, random)
            )
        }

        target.band = band
        if (ssid.isNotBlank()) target.displayName = ssid
        target.txPowerDbm = effectiveTx
        target.is80211mcResponder = is80211mcResponder || target.is80211mcResponder
        if (target.is80211mcResponder && target.ecosystem == EcosystemType.WIFI_AP) {
            target.ecosystem = EcosystemType.WIFI_RTT_AP
        }
        target.channelInfo = channelInfo
        if (centerFreqMhz != null) target.centerFreqMhz = centerFreqMhz
        if (channelNumber != null) target.channelNumber = channelNumber
        if (channelWidthMhz != null) target.channelWidthMhz = channelWidthMhz
        if (droneFromIe != null) {
            target.ecosystem = EcosystemType.OPEN_DRONE_ID
            target.vendorName = "Wi-Fi Beacon Remote ID"
            target.droneTelemetry = enrichDroneWithLocalVectors(droneFromIe)
        }
        if (lciFromIe != null) {
            target.lciInfo = lciFromIe
        }

        if (rttDistanceM != null && rttDistanceM > 0f) {
            target.rttDistanceM = rttDistanceM
            target.rttStdDevM = rttStdDevM ?: 0.45f
            target.rttTimestampMs = nowMs
            target.forceCloudUpdate = true
        }

        updateTargetMeasurementFloat(target, rssiDbm.toFloat(), nowMs, forceWallRefresh = isBrandNewWifiAp)
        return target
    }

    /**
     * Ingests a Wi-Fi Aware (NAN) P2P smartphone peer ranged via 802.11mc RTT without an AP.
     */
    @Synchronized
    fun ingestWifiAwarePeerRtt(
        peerKey: String,
        peerName: String,
        distanceM: Float,
        stdDevM: Float,
        rssiDbm: Int,
        nowMs: Long
    ): TargetState {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val id = "nan-$peerKey"
        val target = targets.getOrPut(id) {
            InternalTarget(
                id = id,
                currentAddress = peerKey,
                previousAddresses = emptyList(),
                macRotated = false,
                macRotationCount = 0,
                band = RadioBand.WIFI_5,
                displayName = peerName,
                vendorName = "Wi-Fi Aware P2P Peer",
                ecosystem = EcosystemType.WIFI_AWARE_PEER,
                deviceTypeLabel = "NAN 802.11mc P2P Peer",
                txPowerDbm = DEFAULT_WIFI_5_TX_POWER_1M,
                is80211mcResponder = true,
                channelInfo = "Wi-Fi Aware NAN • P2P RTT",
                capturedAtStepCount = stepCount,
                capturedObserverZ = observerZ,
                anchorAngleRad = deterministicAnchorAngleRad(id),
                kalman = Kalman1D(),
                anchorKalman = Kalman1D(),
                cloud = ParticleCloud3D(particlesPerTarget, random)
            )
        }
        target.rttDistanceM = distanceM.coerceAtLeast(0.10f)
        target.rttStdDevM = stdDevM.coerceAtLeast(0.15f)
        target.rttTimestampMs = nowMs
        target.is80211mcResponder = true
        updateTargetMeasurement(target, rssiDbm, nowMs)
        return toTargetState(target, nowMs)
    }

    @Synchronized
    fun updateWifiRttDistance(
        bssid: String,
        rttDistanceM: Float,
        rttStdDevM: Float,
        rssiDbm: Int?,
        nowMs: Long
    ): TargetState? {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val normBssid = bssid.trim().uppercase()
        val id = "wifi-$normBssid"
        val target = targets[id] ?: return null

        target.rttDistanceM = rttDistanceM.coerceAtLeast(0.1f)
        target.rttStdDevM = rttStdDevM.coerceAtLeast(0.15f)
        target.rttTimestampMs = nowMs
        target.is80211mcResponder = true
        target.forceCloudUpdate = true
        if (target.ecosystem != EcosystemType.OPEN_DRONE_ID) {
            target.ecosystem = EcosystemType.WIFI_RTT_AP
        }

        val rssiToUse = rssiDbm ?: target.rawRssiDbm
        updateTargetMeasurement(target, rssiToUse, nowMs)
        return toTargetState(target, nowMs)
    }

    @Synchronized
    fun ingestDirectRssi(
        targetId: String,
        rssiDbm: Float,
        txPowerDbm: Int = DEFAULT_BLE_TX_POWER_1M,
        nowMs: Long = 0L,
        band: RadioBand = RadioBand.BLE,
        displayName: String = targetId
    ): TargetState {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val target = targets.getOrPut(targetId) {
            InternalTarget(
                id = targetId,
                currentAddress = targetId,
                previousAddresses = emptyList(),
                macRotated = false,
                macRotationCount = 0,
                band = band,
                displayName = displayName,
                vendorName = "Test Emitter",
                ecosystem = EcosystemType.GENERIC_BLE,
                deviceTypeLabel = "RF Source",
                txPowerDbm = txPowerDbm,
                is80211mcResponder = false,
                channelInfo = null,
                capturedAtStepCount = stepCount,
                capturedObserverZ = observerZ,
                anchorAngleRad = deterministicAnchorAngleRad(targetId),
                kalman = Kalman1D(),
                anchorKalman = Kalman1D(),
                cloud = ParticleCloud3D(particlesPerTarget, random)
            )
        }
        target.txPowerDbm = txPowerDbm
        updateTargetMeasurementFloat(target, rssiDbm, nowMs)
        return toTargetState(target, nowMs)
    }

    @Synchronized
    fun applyBodyShadowResult(result: BodyShadowCalibrator.BodyShadowResult): TargetState? {
        val target = targets[result.targetId] ?: return null
        target.bodyShadowCalibrated = true
        target.cloud.applyDirectionalConstraint(
            userX = observerX,
            userY = observerY,
            targetWorldBearingRad = result.estimatedBearingRad,
            angularSpreadRad = result.angularSpreadRad
        )
        return toTargetState(target, latestClockMs)
    }

    @Synchronized
    fun pruneStaleTargets(
        nowMs: Long,
        lockedTargetId: String? = null,
        maxAgeMs: Long = STALE_TARGET_TIMEOUT_MS
    ) {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        val iter = targets.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val timeout = if (lockedTargetId != null && entry.key == lockedTargetId) {
                max(maxAgeMs, LOCKED_TARGET_TIMEOUT_MS)
            } else {
                maxAgeMs
            }
            if (nowMs - entry.value.lastSeenMs > timeout) {
                iter.remove()
            }
        }
    }

    @Synchronized
    fun snapshotTargets(nowMs: Long = latestClockMs): List<TargetState> {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        return targets.values.map { toTargetState(it, nowMs) }
    }

    /**
     * Lightweight UI snapshot building `@Immutable TargetUiItem` without allocating
     * `rssiHistory`, `rawBytes`/`adStructures`, or per-target `particles` lists.
     */
    @Synchronized
    fun snapshotUiItems(nowMs: Long = latestClockMs): List<TargetUiItem> {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        if (targets.isEmpty()) return emptyList()
        val out = ArrayList<TargetUiItem>(targets.size)
        for (t in targets.values) {
            out.add(toTargetUiItem(t, nowMs))
        }
        return out
    }

    /**
     * Exports flat `[x0, y0, ...]` particle cloud ONLY for the single inspected/locked target.
     */
    @Synchronized
    fun exportPackedParticles(targetId: String?, maxPreview: Int = 120): PackedPoints2D {
        if (targetId == null) return PackedPoints2D.Empty
        val t = targets[targetId] ?: return PackedPoints2D.Empty
        return t.cloud.exportPackedPoints2D(maxPreview)
    }

    @Synchronized
    fun getTarget(targetId: String, nowMs: Long = latestClockMs): TargetState? {
        if (nowMs > latestClockMs) latestClockMs = nowMs
        return targets[targetId]?.let { toTargetState(it, nowMs) }
    }

    private fun refreshDualBandWallAssessments(nowMs: Long, force: Boolean = false) {
        if (!force && nowMs > 0L && (nowMs - lastWallAnalysisMs) < WALL_ANALYSIS_INTERVAL_MS) {
            return
        }
        lastWallAnalysisMs = nowMs

        val wifiCandidates = ArrayList<DualBandWallAnalyzer.ApCandidate>()
        for (t in targets.values) {
            if (t.band != RadioBand.BLE) {
                wifiCandidates.add(
                    DualBandWallAnalyzer.ApCandidate(
                        id = t.id,
                        bssid = t.currentAddress,
                        ssid = t.displayName,
                        band = t.band,
                        rssiDbm = t.filteredRssiDbm
                    )
                )
            }
        }
        if (wifiCandidates.size < 2) return
        val assessments = DualBandWallAnalyzer.analyzeTargets(wifiCandidates)
        for ((targetId, wall) in assessments) {
            val t = targets[targetId] ?: continue
            t.wallObstacle = wall.obstacleType
            t.excessWallLossDb = wall.excessHighBandLossDb
            t.adaptivePathLossN = wall.adaptivePathLossN
        }
    }

    private fun enrichDroneWithLocalVectors(drone: DroneTelemetry): DroneTelemetry {
        var out = drone
        if (drone.operatorLatDeg != null && drone.operatorLonDeg != null) {
            val pilotEnu = OpenDroneIdParser.geoToLocalEnu(
                refLatDeg = observerRefLatDeg,
                refLonDeg = observerRefLonDeg,
                refAltM = observerRefAltM,
                targetLatDeg = drone.operatorLatDeg,
                targetLonDeg = drone.operatorLonDeg,
                targetAltM = drone.operatorAltM
            )
            // +X = North, -Y = East in SpatialEngine's right-handed frame
            val pilotWorldX = observerX + pilotEnu.northM
            val pilotWorldY = observerY - pilotEnu.eastM
            out = out.copy(
                pilotLocalX = pilotWorldX,
                pilotLocalY = pilotWorldY,
                pilotDistanceM = pilotEnu.horizontalDistanceM,
                pilotAzimuthDeg = pilotEnu.trueAzimuthDeg
            )
        }
        return out
    }

    private fun buildSnapshotMapInternal(nowMs: Long): Map<String, TargetState> {
        val map = HashMap<String, TargetState>(targets.size)
        for ((k, v) in targets) {
            map[k] = toTargetState(v, nowMs)
        }
        return map
    }

    private fun updateTargetMeasurement(target: InternalTarget, rawRssiInt: Int, nowMs: Long) {
        updateTargetMeasurementFloat(target, rawRssiInt.toFloat(), nowMs, forceWallRefresh = false)
    }

    private fun updateTargetMeasurementFloat(
        target: InternalTarget,
        rawRssi: Float,
        nowMs: Long,
        forceWallRefresh: Boolean = false
    ) {
        target.rawRssiDbm = rawRssi.toInt()
        val smoothed = target.kalman.update(rawRssi)
        target.filteredRssiDbm = smoothed
        if (target.band != RadioBand.BLE) {
            refreshDualBandWallAssessments(nowMs = nowMs, force = forceWallRefresh)
        }
        target.minObservedUserX = min(target.minObservedUserX, observerX)
        target.maxObservedUserX = max(target.maxObservedUserX, observerX)
        target.minObservedUserY = min(target.minObservedUserY, observerY)
        target.maxObservedUserY = max(target.maxObservedUserY, observerY)
        target.minObservedUserZ = min(target.minObservedUserZ, observerZ)
        target.maxObservedUserZ = max(target.maxObservedUserZ, observerZ)

        val effectivePathLossN = target.adaptivePathLossN ?: pathLossN
        val rssiDistanceM = computeLogDistanceM(smoothed, target.txPowerDbm, effectivePathLossN)

        val hasFreshRtt = target.rttDistanceM != null &&
            (nowMs == 0L || (nowMs - target.rttTimestampMs) <= 15_000L)

        // If target carries live Open Drone ID GNSS coordinates, compute exact 3D metric distance
        val droneGeoVec = target.droneTelemetry?.let { d ->
            if (d.droneLatDeg != null && d.droneLonDeg != null) {
                OpenDroneIdParser.geoToLocalEnu(
                    refLatDeg = observerRefLatDeg,
                    refLonDeg = observerRefLonDeg,
                    refAltM = observerRefAltM,
                    targetLatDeg = d.droneLatDeg,
                    targetLonDeg = d.droneLonDeg,
                    targetAltM = d.geodeticAltitudeM
                )
            } else null
        }

        val effectiveDistanceM: Float
        val likelihoodSigmaM: Float
        if (droneGeoVec != null) {
            val zDelta = target.droneTelemetry?.heightAglM ?: droneGeoVec.upM
            effectiveDistanceM = sqrt(
                droneGeoVec.horizontalDistanceM * droneGeoVec.horizontalDistanceM + zDelta * zDelta
            ).coerceIn(0.25f, 500.0f)
            likelihoodSigmaM = 0.85f
        } else if (hasFreshRtt) {
            val rttD = target.rttDistanceM!!.coerceIn(0.15f, 60.0f)
            effectiveDistanceM = 0.88f * rttD + 0.12f * rssiDistanceM
            likelihoodSigmaM = max(0.30f, target.rttStdDevM ?: 0.45f).coerceAtMost(6.0f)
        } else {
            effectiveDistanceM = rssiDistanceM
            likelihoodSigmaM = (effectiveDistanceM * 0.16f).coerceIn(0.45f, 6.5f)
        }

        target.distanceM = effectiveDistanceM
        target.lastSeenMs = nowMs
        target.packetCount += 1L

        if (nowMs > 0L) {
            if (effectiveDistanceM <= 5.0f) {
                if (target.closeProximitySinceMs == null) {
                    target.closeProximitySinceMs = nowMs
                }
                target.lastWithin5mMs = nowMs
            } else if (effectiveDistanceM > 6.2f ||
                (target.lastWithin5mMs > 0L && nowMs - target.lastWithin5mMs > 15_000L)
            ) {
                target.closeProximitySinceMs = null
            }
        }

        target.rssiHistory.addLast(RssiSample(nowMs, smoothed))
        while (target.rssiHistory.size > 120 ||
            (nowMs > 0L && target.rssiHistory.isNotEmpty() && nowMs - target.rssiHistory.first().timestampMs > HISTORY_WINDOW_MS)
        ) {
            if (target.rssiHistory.size <= 1) break
            target.rssiHistory.removeFirst()
        }

        // Per-target 4 Hz (250 ms) particle cloud throttling; bypassed immediately on initialization,
        // PDR step / 6DoF motion (`forceCloudUpdate`), or fresh hardware RTT ranging.
        val shouldUpdateCloud = !target.cloud.initialized ||
            target.forceCloudUpdate ||
            hasFreshRtt ||
            nowMs <= 0L ||
            (nowMs - target.lastCloudUpdateMs) >= PARTICLE_UPDATE_MIN_INTERVAL_MS

        if (shouldUpdateCloud) {
            target.lastCloudUpdateMs = nowMs
            target.forceCloudUpdate = false

            val hasFreshAnchor = anchorPlaced && target.anchorDistanceM != null &&
                (nowMs <= 0L || (nowMs - target.anchorTimestampMs) <= ANCHOR_FRESH_WINDOW_MS)
            val anchorSigma = ((target.anchorDistanceM ?: 3f) * 0.16f).coerceIn(0.45f, 6.5f)

            target.cloud.updateRangeLikelihood3D(
                userX = observerX,
                userY = observerY,
                userZ = observerZ,
                measuredPhoneD = effectiveDistanceM,
                sigmaPhoneM = likelihoodSigmaM,
                anchorActive = hasFreshAnchor,
                ancX = anchorX,
                ancY = anchorY,
                ancZ = anchorZ,
                measuredAnchorD = if (hasFreshAnchor) target.anchorDistanceM else null,
                sigmaAnchorM = anchorSigma
            )
        }
    }

    private fun toTargetState(target: InternalTarget, referenceNowMs: Long): TargetState {
        // Check if Open Drone ID broadcasts exact GNSS coordinates
        val drone = target.droneTelemetry?.let { enrichDroneWithLocalVectors(it) }
        if (drone != null) {
            target.droneTelemetry = drone
        }
        val droneEnu = if (drone?.droneLatDeg != null && drone.droneLonDeg != null) {
            OpenDroneIdParser.geoToLocalEnu(
                refLatDeg = observerRefLatDeg,
                refLonDeg = observerRefLonDeg,
                refAltM = observerRefAltM,
                targetLatDeg = drone.droneLatDeg,
                targetLonDeg = drone.droneLonDeg,
                targetAltM = drone.geodeticAltitudeM
            )
        } else null

        val cloudEst = target.cloud.estimate3D(
            prevX = if (target.hasPrevEstimate) target.prevEstX else null,
            prevY = if (target.hasPrevEstimate) target.prevEstY else null,
            prevZ = if (target.hasPrevEstimate) target.prevEstZ else null
        )

        val stepsWalked = (stepCount - target.capturedAtStepCount).coerceAtLeast(0)
        val verticalApertureM = (target.maxObservedUserZ - target.minObservedUserZ).coerceAtLeast(0f)
        val horizApertureM = if (target.minObservedUserX.isFinite()) {
            hypot(
                (target.maxObservedUserX - target.minObservedUserX).coerceAtLeast(0f),
                (target.maxObservedUserY - target.minObservedUserY).coerceAtLeast(0f)
            )
        } else 0f
        val hasFreshRtt = target.rttDistanceM != null &&
            (referenceNowMs <= 0L || (referenceNowMs - target.rttTimestampMs) <= 15_000L)
        val hasFreshAnchor = anchorPlaced && target.anchorDistanceM != null &&
            (referenceNowMs <= 0L || (referenceNowMs - target.anchorTimestampMs) <= ANCHOR_FRESH_WINDOW_MS) &&
            hypot(observerX - anchorX, observerY - anchorY) >= 0.5f

        val hasTriangulationEvidence = stepsWalked >= 3 ||
            horizApertureM >= 0.75f ||
            verticalApertureM >= 0.45f ||
            target.bodyShadowCalibrated ||
            hasFreshRtt ||
            hasFreshAnchor ||
            droneEnu != null

        val isAzimuthConverged = droneEnu != null || (hasTriangulationEvidence && cloudEst.modeMass >= 0.38)

        val estX: Float
        val estY: Float
        val estZ: Float
        val confRadiusM: Float

        if (droneEnu != null) {
            estX = observerX + droneEnu.northM
            estY = observerY - droneEnu.eastM
            estZ = observerZ + (drone?.heightAglM ?: droneEnu.upM)
            confRadiusM = 0.8f
            target.prevEstX = estX
            target.prevEstY = estY
            target.prevEstZ = estZ
            target.hasPrevEstimate = true
        } else if (isAzimuthConverged) {
            estX = cloudEst.estX
            estY = cloudEst.estY
            estZ = if (verticalApertureM >= 0.16f) cloudEst.estZ else (cloudEst.estZ * 0.35f)
            confRadiusM = cloudEst.stdRadius.coerceIn(0.15f, MAX_CONFIDENCE_RADIUS_M)
            target.prevEstX = estX
            target.prevEstY = estY
            target.prevEstZ = estZ
            target.hasPrevEstimate = true
        } else {
            val anchorAngle = if (target.hasPrevEstimate) {
                atan2(target.prevEstY - observerY, target.prevEstX - observerX)
            } else {
                target.anchorAngleRad
            }
            estX = observerX + target.distanceM * cos(anchorAngle)
            estY = observerY + target.distanceM * sin(anchorAngle)
            estZ = if (verticalApertureM >= 0.16f) cloudEst.estZ else observerZ
            confRadiusM = cloudEst.globalStd.coerceIn(0.25f, MAX_CONFIDENCE_RADIUS_M)
        }

        target.cachedConfRadiusM = confRadiusM

        val dx = estX - observerX
        val dy = estY - observerY
        val dz = estZ - observerZ
        val horizDist = hypot(dx, dy).coerceAtLeast(0.12f)
        val elevationDeg = Math.toDegrees(atan2(dz.toDouble(), horizDist.toDouble())).toFloat()
        val elevationTier = classifyElevationTier(dz)
        val worldBearing = atan2(dy, dx)

        val forwardProj = dx * cos(observerYawRad) + dy * sin(observerYawRad)
        val rightProj = dx * sin(observerYawRad) - dy * cos(observerYawRad)
        val relativeClockwiseBearing = atan2(rightProj, forwardProj)

        val ageMs = if (referenceNowMs > 0L && target.lastSeenMs > 0L) {
            (referenceNowMs - target.lastSeenMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val status = classifyStatusByAgeMs(ageMs)
        val ageSec = (ageMs / 1000L).toInt()

        val closeSince = target.closeProximitySinceMs
        val closeDurationMs = if (closeSince != null && referenceNowMs > closeSince) {
            referenceNowMs - closeSince
        } else {
            0L
        }
        val isSuspiciousTracker = target.ecosystem.isTrackerTag && closeDurationMs >= TRACKER_ALERT_DURATION_MS

        return TargetState(
            id = target.id,
            currentAddress = target.currentAddress,
            previousAddresses = target.previousAddresses,
            macRotated = target.macRotated,
            macRotationCount = target.macRotationCount,
            band = target.band,
            displayName = target.displayName,
            vendorName = target.vendorName,
            ecosystem = target.ecosystem,
            deviceTypeLabel = target.deviceTypeLabel,
            rawRssiDbm = target.rawRssiDbm,
            filteredRssiDbm = target.filteredRssiDbm,
            txPowerDbm = target.txPowerDbm,
            distanceM = target.distanceM,
            rttDistanceM = target.rttDistanceM,
            rttStdDevM = target.rttStdDevM,
            is80211mcResponder = target.is80211mcResponder,
            channelInfo = target.channelInfo,
            centerFreqMhz = target.centerFreqMhz,
            channelNumber = target.channelNumber,
            channelWidthMhz = target.channelWidthMhz,
            estX = estX,
            estY = estY,
            estZ = estZ,
            elevationDeg = elevationDeg,
            elevationTier = elevationTier,
            confidenceRadiusM = confRadiusM,
            worldBearingRad = worldBearing,
            relativeBearingRad = relativeClockwiseBearing,
            isAzimuthConverged = isAzimuthConverged,
            status = status,
            ageSec = ageSec,
            isSuspiciousTracker = isSuspiciousTracker,
            closeProximitySec = (closeDurationMs / 1000L).toInt(),
            wallObstacle = target.wallObstacle,
            excessWallLossDb = target.excessWallLossDb,
            adaptivePathLossN = target.adaptivePathLossN,
            droneTelemetry = drone,
            lciInfo = target.lciInfo,
            anchorDistanceM = target.anchorDistanceM,
            rssiHistory = target.rssiHistory.toList(),
            lastParsedFrame = target.lastParsedFrame,
            lastSeenMs = target.lastSeenMs,
            packetCount = target.packetCount,
            particles = target.cloud.exportParticles2D()
        )
    }

    private fun toTargetUiItem(target: InternalTarget, referenceNowMs: Long): TargetUiItem {
        val drone = target.droneTelemetry?.let { enrichDroneWithLocalVectors(it) }
        if (drone != null) {
            target.droneTelemetry = drone
        }
        val droneEnu = if (drone?.droneLatDeg != null && drone.droneLonDeg != null) {
            OpenDroneIdParser.geoToLocalEnu(
                refLatDeg = observerRefLatDeg,
                refLonDeg = observerRefLonDeg,
                refAltM = observerRefAltM,
                targetLatDeg = drone.droneLatDeg,
                targetLonDeg = drone.droneLonDeg,
                targetAltM = drone.geodeticAltitudeM
            )
        } else null

        val cloudEst = target.cloud.estimate3D(
            prevX = if (target.hasPrevEstimate) target.prevEstX else null,
            prevY = if (target.hasPrevEstimate) target.prevEstY else null,
            prevZ = if (target.hasPrevEstimate) target.prevEstZ else null
        )

        val stepsWalked = (stepCount - target.capturedAtStepCount).coerceAtLeast(0)
        val verticalApertureM = (target.maxObservedUserZ - target.minObservedUserZ).coerceAtLeast(0f)
        val horizApertureM = if (target.minObservedUserX.isFinite()) {
            hypot(
                (target.maxObservedUserX - target.minObservedUserX).coerceAtLeast(0f),
                (target.maxObservedUserY - target.minObservedUserY).coerceAtLeast(0f)
            )
        } else 0f
        val hasFreshRtt = target.rttDistanceM != null &&
            (referenceNowMs <= 0L || (referenceNowMs - target.rttTimestampMs) <= 15_000L)
        val hasFreshAnchor = anchorPlaced && target.anchorDistanceM != null &&
            (referenceNowMs <= 0L || (referenceNowMs - target.anchorTimestampMs) <= ANCHOR_FRESH_WINDOW_MS) &&
            hypot(observerX - anchorX, observerY - anchorY) >= 0.5f

        val hasTriangulationEvidence = stepsWalked >= 3 ||
            horizApertureM >= 0.75f ||
            verticalApertureM >= 0.45f ||
            target.bodyShadowCalibrated ||
            hasFreshRtt ||
            hasFreshAnchor ||
            droneEnu != null

        val isAzimuthConverged = droneEnu != null || (hasTriangulationEvidence && cloudEst.modeMass >= 0.38)

        val estX: Float
        val estY: Float
        val estZ: Float
        val confRadiusM: Float

        if (droneEnu != null) {
            estX = observerX + droneEnu.northM
            estY = observerY - droneEnu.eastM
            estZ = observerZ + (drone?.heightAglM ?: droneEnu.upM)
            confRadiusM = 0.8f
            target.prevEstX = estX
            target.prevEstY = estY
            target.prevEstZ = estZ
            target.hasPrevEstimate = true
        } else if (isAzimuthConverged) {
            estX = cloudEst.estX
            estY = cloudEst.estY
            estZ = if (verticalApertureM >= 0.16f) cloudEst.estZ else (cloudEst.estZ * 0.35f)
            confRadiusM = cloudEst.stdRadius.coerceIn(0.15f, MAX_CONFIDENCE_RADIUS_M)
            target.prevEstX = estX
            target.prevEstY = estY
            target.prevEstZ = estZ
            target.hasPrevEstimate = true
        } else {
            val anchorAngle = if (target.hasPrevEstimate) {
                atan2(target.prevEstY - observerY, target.prevEstX - observerX)
            } else {
                target.anchorAngleRad
            }
            estX = observerX + target.distanceM * cos(anchorAngle)
            estY = observerY + target.distanceM * sin(anchorAngle)
            estZ = if (verticalApertureM >= 0.16f) cloudEst.estZ else observerZ
            confRadiusM = cloudEst.globalStd.coerceIn(0.25f, MAX_CONFIDENCE_RADIUS_M)
        }
        target.cachedConfRadiusM = confRadiusM

        val dx = estX - observerX
        val dy = estY - observerY
        val dz = estZ - observerZ
        val horizDist = hypot(dx, dy).coerceAtLeast(0.12f)
        val elevationDeg = Math.toDegrees(atan2(dz.toDouble(), horizDist.toDouble())).toFloat()
        val elevationTier = classifyElevationTier(dz)

        val forwardProj = dx * cos(observerYawRad) + dy * sin(observerYawRad)
        val rightProj = dx * sin(observerYawRad) - dy * cos(observerYawRad)
        val relativeClockwiseBearing = atan2(rightProj, forwardProj)

        val ageMs = if (referenceNowMs > 0L && target.lastSeenMs > 0L) {
            (referenceNowMs - target.lastSeenMs).coerceAtLeast(0L)
        } else 0L
        val status = classifyStatusByAgeMs(ageMs)
        val ageSec = (ageMs / 1000L).toInt()

        val closeSince = target.closeProximitySinceMs
        val closeDurationMs = if (closeSince != null && referenceNowMs > closeSince) {
            referenceNowMs - closeSince
        } else 0L
        val isSuspiciousTracker = target.ecosystem.isTrackerTag && closeDurationMs >= TRACKER_ALERT_DURATION_MS

        return TargetUiItem(
            id = target.id,
            currentAddress = target.currentAddress,
            macRotated = target.macRotated,
            macRotationCount = target.macRotationCount,
            band = target.band,
            displayName = target.displayName,
            vendorName = target.vendorName,
            ecosystem = target.ecosystem,
            filteredRssiDbm = kotlin.math.round(target.filteredRssiDbm * 10f) / 10f,
            rawRssiDbm = target.rawRssiDbm,
            distanceM = kotlin.math.round(target.distanceM * 20f) / 20f,
            confidenceRadiusM = kotlin.math.round(confRadiusM * 20f) / 20f,
            rttDistanceM = target.rttDistanceM,
            is80211mcResponder = target.is80211mcResponder,
            channelInfo = target.channelInfo,
            centerFreqMhz = target.centerFreqMhz,
            channelNumber = target.channelNumber,
            channelWidthMhz = target.channelWidthMhz,
            estX = estX,
            estY = estY,
            estZ = estZ,
            elevationDeg = elevationDeg,
            elevationTier = elevationTier,
            relativeBearingRad = relativeClockwiseBearing,
            isAzimuthConverged = isAzimuthConverged,
            status = status,
            ageSec = ageSec,
            isSuspiciousTracker = isSuspiciousTracker,
            closeProximitySec = (closeDurationMs / 1000L).toInt(),
            wallObstacle = target.wallObstacle,
            droneHeightAglM = drone?.heightAglM ?: drone?.geodeticAltitudeM,
            pilotLocalX = drone?.pilotLocalX,
            pilotLocalY = drone?.pilotLocalY
        )
    }

    private fun wrapAngleRad(angle: Float): Float {
        var a = (angle.toDouble() % TWO_PI)
        if (a <= -PI) a += TWO_PI
        if (a > PI) a -= TWO_PI
        return a.toFloat()
    }
}
