package com.etherscope.core

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure Kotlin acoustic & ultrasonic signal processor implementing:
 * - Hann-windowed 1024-sample Radix-2 Cooley-Tukey FFT
 * - Live 64-band spectral analyzer (`0 .. 24 kHz` at `48 kHz` sample rate)
 * - Ultrasonic beacon detector (`17.5 – 22.0 kHz`) & Piezo tracker chirp detector (`2.5 – 4.5 kHz`)
 * - 2048-point zero-padded **GCC-PHAT** (Generalized Cross-Correlation with Phase Transform)
 *   for dual-microphone stereo Time-Difference-of-Arrival (TDOA) direction finding
 */
object AcousticDsp {

    const val DEFAULT_SAMPLE_RATE_HZ = 48_000
    const val FRAME_SAMPLES = 1024
    const val GCC_FFT_SIZE = 2048
    const val SPEED_OF_SOUND_MPS = 343.0
    const val DEFAULT_MIC_BASELINE_M = 0.155
    const val MAX_TDOA_SAMPLES_48K = 22

    data class AcousticAnalysisResult(
        val spectrumBarsDb: FloatArray,
        val isUltrasonicDetected: Boolean,
        val ultrasonicPeakFreqHz: Float,
        val ultrasonicSnrDb: Float,
        val isPiezoBeepDetected: Boolean,
        val piezoPeakFreqHz: Float,
        val piezoSnrDb: Float,
        val hasCoherentPeak: Boolean,
        val tdoaDelaySamples: Float,
        val arrivalAngleRad: Float,
        val arrivalAngleDeg: Float,
        val correlationConfidence: Float
    )

    data class MonoAcousticResult(
        val spectrumBarsDb: FloatArray,
        val isUltrasonicDetected: Boolean,
        val ultrasonicPeakFreqHz: Float,
        val ultrasonicSnrDb: Float,
        val isPiezoBeepDetected: Boolean,
        val piezoPeakFreqHz: Float,
        val piezoSnrDb: Float
    )

    private val hannWindow1024 = DoubleArray(FRAME_SAMPLES) { n ->
        0.5 * (1.0 - cos((2.0 * PI * n.toDouble()) / (FRAME_SAMPLES - 1).toDouble()))
    }

    /**
     * Single-channel 1024-sample Radix-2 FFT spectral & chirp analyzer for single-mic Wear OS watches.
     * Detects `17.5 – 22.0 kHz` ultrasonic beacons and `2.5 – 4.5 kHz` piezo tracker chirps
     * without allocating stereo 2048-point GCC-PHAT buffers.
     */
    fun analyzeMonoFrame(
        monoPcm: FloatArray,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    ): MonoAcousticResult {
        val len = minOf(FRAME_SAMPLES, monoPcm.size)
        val re = DoubleArray(FRAME_SAMPLES)
        val im = DoubleArray(FRAME_SAMPLES)
        for (i in 0 until len) {
            re[i] = monoPcm[i].toDouble() * hannWindow1024[i]
        }
        fftRadix2(re, im, inverse = false)

        val halfBins = FRAME_SAMPLES / 2
        val magDb = FloatArray(halfBins)
        val binHz = sampleRateHz.toFloat() / FRAME_SAMPLES.toFloat()

        for (k in 0 until halfBins) {
            val mag = hypot(re[k], im[k]) / (FRAME_SAMPLES * 0.25)
            magDb[k] = (20.0 * log10(max(mag, 1e-7))).toFloat().coerceIn(-120f, 0f)
        }

        val bars = FloatArray(64)
        val binsPerBar = halfBins / 64
        for (b in 0 until 64) {
            var peak = -120f
            val start = b * binsPerBar
            for (k in start until (start + binsPerBar)) {
                if (magDb[k] > peak) peak = magDb[k]
            }
            bars[b] = peak
        }

        val piezoStart = (2_500f / binHz).toInt().coerceIn(2, halfBins - 2)
        val piezoEnd = (4_500f / binHz).toInt().coerceIn(piezoStart + 1, halfBins - 1)
        val (piezoBin, piezoSnr) = detectBandPeakSnr(magDb, piezoStart, piezoEnd)
        val isPiezo = piezoSnr >= 13.5f && magDb[piezoBin] >= -68f

        val usStart = (17_500f / binHz).toInt().coerceIn(2, halfBins - 2)
        val usEnd = (22_000f / binHz).toInt().coerceIn(usStart + 1, halfBins - 1)
        val (usBin, usSnr) = detectBandPeakSnr(magDb, usStart, usEnd)
        val isUltrasonic = usSnr >= 12.0f && magDb[usBin] >= -74f

        return MonoAcousticResult(
            spectrumBarsDb = bars,
            isUltrasonicDetected = isUltrasonic,
            ultrasonicPeakFreqHz = usBin * binHz,
            ultrasonicSnrDb = usSnr,
            isPiezoBeepDetected = isPiezo,
            piezoPeakFreqHz = piezoBin * binHz,
            piezoSnrDb = piezoSnr
        )
    }

    /**
     * Analyzes one stereo frame (`leftPcm`, `rightPcm` of length >= 1024) at [sampleRateHz].
     */
    fun analyzeStereoFrame(
        leftPcm: FloatArray,
        rightPcm: FloatArray,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
        micBaselineM: Double = DEFAULT_MIC_BASELINE_M
    ): AcousticAnalysisResult {
        val len = minOf(FRAME_SAMPLES, leftPcm.size, rightPcm.size)
        val reL = DoubleArray(FRAME_SAMPLES)
        val imL = DoubleArray(FRAME_SAMPLES)
        for (i in 0 until len) {
            reL[i] = leftPcm[i].toDouble() * hannWindow1024[i]
        }
        fftRadix2(reL, imL, inverse = false)

        val halfBins = FRAME_SAMPLES / 2 // 512 bins -> 0 .. 24 kHz
        val magDb = FloatArray(halfBins)
        val binHz = sampleRateHz.toFloat() / FRAME_SAMPLES.toFloat()

        for (k in 0 until halfBins) {
            val mag = hypot(reL[k], imL[k]) / (FRAME_SAMPLES * 0.25)
            magDb[k] = (20.0 * log10(max(mag, 1e-7))).toFloat().coerceIn(-120f, 0f)
        }

        // Downsample 512 bins into 64 smooth display bars
        val bars = FloatArray(64)
        val binsPerBar = halfBins / 64
        for (b in 0 until 64) {
            var peak = -120f
            val start = b * binsPerBar
            for (k in start until (start + binsPerBar)) {
                if (magDb[k] > peak) peak = magDb[k]
            }
            bars[b] = peak
        }

        // 1. Piezo tracker band: 2.5 kHz .. 4.5 kHz
        val piezoStart = (2_500f / binHz).toInt().coerceIn(2, halfBins - 2)
        val piezoEnd = (4_500f / binHz).toInt().coerceIn(piezoStart + 1, halfBins - 1)
        val (piezoBin, piezoSnr) = detectBandPeakSnr(magDb, piezoStart, piezoEnd)
        val isPiezo = piezoSnr >= 13.5f && magDb[piezoBin] >= -68f

        // 2. Ultrasonic beacon band: 17.5 kHz .. 22.0 kHz
        val usStart = (17_500f / binHz).toInt().coerceIn(2, halfBins - 2)
        val usEnd = (22_000f / binHz).toInt().coerceIn(usStart + 1, halfBins - 1)
        val (usBin, usSnr) = detectBandPeakSnr(magDb, usStart, usEnd)
        val isUltrasonic = usSnr >= 12.0f && magDb[usBin] >= -74f

        // Broad acoustic activity check (> 800 Hz)
        val midStart = (800f / binHz).toInt().coerceIn(2, halfBins - 2)
        val (_, broadSnr) = detectBandPeakSnr(magDb, midStart, usEnd)
        val coherentTrigger = isPiezo || isUltrasonic || broadSnr >= 11.0f

        val gcc = computeGccPhat(
            leftPcm = leftPcm,
            rightPcm = rightPcm,
            sampleRateHz = sampleRateHz,
            micBaselineM = micBaselineM
        )

        return AcousticAnalysisResult(
            spectrumBarsDb = bars,
            isUltrasonicDetected = isUltrasonic,
            ultrasonicPeakFreqHz = usBin * binHz,
            ultrasonicSnrDb = usSnr,
            isPiezoBeepDetected = isPiezo,
            piezoPeakFreqHz = piezoBin * binHz,
            piezoSnrDb = piezoSnr,
            hasCoherentPeak = coherentTrigger && gcc.confidence >= 0.16f,
            tdoaDelaySamples = gcc.delaySamples,
            arrivalAngleRad = gcc.angleRad,
            arrivalAngleDeg = Math.toDegrees(gcc.angleRad.toDouble()).toFloat(),
            correlationConfidence = gcc.confidence
        )
    }

    data class GccPhatEstimate(
        val delaySamples: Float,
        val angleRad: Float,
        val confidence: Float
    )

    /**
     * Generalized Cross-Correlation with Phase Transform (GCC-PHAT).
     * Positive `delaySamples` means the wavefront arrived at `leftPcm` BEFORE `rightPcm`
     * (`right[n] = left[n - delaySamples]`).
     */
    fun computeGccPhat(
        leftPcm: FloatArray,
        rightPcm: FloatArray,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
        micBaselineM: Double = DEFAULT_MIC_BASELINE_M
    ): GccPhatEstimate {
        val frameLen = minOf(FRAME_SAMPLES, leftPcm.size, rightPcm.size)
        if (frameLen < 64) return GccPhatEstimate(0f, 0f, 0f)

        val reL = DoubleArray(GCC_FFT_SIZE)
        val imL = DoubleArray(GCC_FFT_SIZE)
        val reR = DoubleArray(GCC_FFT_SIZE)
        val imR = DoubleArray(GCC_FFT_SIZE)

        for (i in 0 until frameLen) {
            val w = if (frameLen == FRAME_SAMPLES) {
                hannWindow1024[i]
            } else {
                0.5 * (1.0 - cos((2.0 * PI * i.toDouble()) / (frameLen - 1).toDouble()))
            }
            reL[i] = leftPcm[i].toDouble() * w
            reR[i] = rightPcm[i].toDouble() * w
        }

        fftRadix2(reL, imL, inverse = false)
        fftRadix2(reR, imR, inverse = false)

        // Cross-power spectrum P[k] = X_R[k] * conj(X_L[k]) normalized by |P[k]| + eps
        // so right[n] = left[n - tau] produces an IFFT impulse at index m = +tau!
        val crossRe = DoubleArray(GCC_FFT_SIZE)
        val crossIm = DoubleArray(GCC_FFT_SIZE)
        val minHighPassBin = max(2, ((450.0 / sampleRateHz.toDouble()) * GCC_FFT_SIZE).toInt())
        val nyquistBin = GCC_FFT_SIZE / 2

        for (k in 0 until GCC_FFT_SIZE) {
            val distFromDc = if (k <= nyquistBin) k else (GCC_FFT_SIZE - k)
            if (distFromDc < minHighPassBin) {
                crossRe[k] = 0.0
                crossIm[k] = 0.0
                continue
            }
            // (reR + j*imR) * (reL - j*imL) = (reR*reL + imR*imL) + j*(imR*reL - reR*imL)
            val prodRe = reR[k] * reL[k] + imR[k] * imL[k]
            val prodIm = imR[k] * reL[k] - reR[k] * imL[k]
            val mag = hypot(prodRe, prodIm) + 1e-12
            crossRe[k] = prodRe / mag
            crossIm[k] = prodIm / mag
        }

        fftRadix2(crossRe, crossIm, inverse = true)

        val maxLag = ((micBaselineM / SPEED_OF_SOUND_MPS) * sampleRateHz.toDouble()).toInt()
            .coerceIn(4, 64)

        var bestLag = 0
        var bestVal = -1.0
        var energySum = 0.0
        var count = 0

        for (lag in -maxLag..maxLag) {
            val idx = if (lag >= 0) lag else (GCC_FFT_SIZE + lag)
            val v = crossRe[idx]
            energySum += kotlin.math.abs(v)
            count++
            if (v > bestVal) {
                bestVal = v
                bestLag = lag
            }
        }

        // Parabolic 3-point sub-sample interpolation around bestLag
        fun corrAt(lag: Int): Double {
            val idx = ((lag % GCC_FFT_SIZE) + GCC_FFT_SIZE) % GCC_FFT_SIZE
            return crossRe[idx]
        }

        val yMinus = corrAt(bestLag - 1)
        val yZero = corrAt(bestLag)
        val yPlus = corrAt(bestLag + 1)
        val denom = (yMinus - 2.0 * yZero + yPlus)
        val subOffset = if (kotlin.math.abs(denom) > 1e-9) {
            (0.5 * (yMinus - yPlus) / denom).coerceIn(-0.5, 0.5)
        } else {
            0.0
        }

        val refinedLag = (bestLag.toDouble() + subOffset).toFloat()
        val delaySec = refinedLag.toDouble() / sampleRateHz.toDouble()
        val sinTheta = ((delaySec * SPEED_OF_SOUND_MPS) / micBaselineM).coerceIn(-1.0, 1.0)
        val angleRad = asin(sinTheta).toFloat()

        val meanAbs = if (count > 0) energySum / count.toDouble() else 1e-6
        val confidence = if (bestVal > 0.0) {
            ((bestVal / max(meanAbs * 6.0, 1e-6))).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

        return GccPhatEstimate(
            delaySamples = refinedLag,
            angleRad = angleRad,
            confidence = confidence
        )
    }

    /**
     * Iterative in-place Radix-2 Cooley-Tukey Complex FFT / IFFT (`real.size` must be a power of 2).
     */
    fun fftRadix2(real: DoubleArray, imag: DoubleArray, inverse: Boolean) {
        val n = real.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of 2, got $n" }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n ushr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val halfLen = len ushr 1
            val angle = sign * 2.0 * PI / len.toDouble()
            val wLenRe = cos(angle)
            val wLenIm = sin(angle)

            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until halfLen) {
                    val uIdx = i + k
                    val vIdx = uIdx + halfLen
                    val vr = real[vIdx] * wRe - imag[vIdx] * wIm
                    val vi = real[vIdx] * wIm + imag[vIdx] * wRe

                    real[vIdx] = real[uIdx] - vr
                    imag[vIdx] = imag[uIdx] - vi
                    real[uIdx] += vr
                    imag[uIdx] += vi

                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1.0 / n.toDouble()
            for (i in 0 until n) {
                real[i] *= invN
                imag[i] *= invN
            }
        }
    }

    private fun detectBandPeakSnr(magDb: FloatArray, startBin: Int, endBin: Int): Pair<Int, Float> {
        var peakBin = startBin
        var peakDb = -120f
        var sumDb = 0f
        var count = 0
        for (k in startBin..endBin) {
            val v = magDb[k]
            sumDb += v
            count++
            if (v > peakDb) {
                peakDb = v
                peakBin = k
            }
        }
        val floorDb = if (count > 1) (sumDb - peakDb) / (count - 1).toFloat() else peakDb
        val snrDb = (peakDb - floorDb).coerceAtLeast(0f)
        return peakBin to snrDb
    }
}
