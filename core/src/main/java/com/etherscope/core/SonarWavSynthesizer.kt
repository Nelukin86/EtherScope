package com.etherscope.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Platform-independent procedural 16-bit 44.1 kHz RIFF/WAVE PCM synthesizer shared by
 * `:app` and `:wear` (`SonarAudioEngine`) for the MW2 120° Tactical Sonar mode.
 */
object SonarWavSynthesizer {

    const val SAMPLE_RATE_HZ = 44_100
    const val SWEEP_DURATION_MS = 140
    const val PING_DURATION_MS = 240

    fun synthesizeSweepPulseWav(sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
        val totalSamples = (sampleRate * SWEEP_DURATION_MS) / 1000
        val durationSec = SWEEP_DURATION_MS / 1000.0
        val samples = ShortArray(totalSamples)

        var phase = 0.0
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate.toDouble()
            val progress = (t / durationSec).coerceIn(0.0, 1.0)
            val instFreqHz = 165.0 + (95.0 - 165.0) * progress
            phase += (2.0 * PI * instFreqHz) / sampleRate.toDouble()

            val attack = (t / 0.008).coerceIn(0.0, 1.0)
            val decay = exp(-t * 24.0)
            val tailFade = if (t > durationSec - 0.005) {
                ((durationSec - t) / 0.005).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
            val value = 0.35 * attack * decay * tailFade * sin(phase)
            samples[i] = floatSampleToPcm16(value)
        }

        return encodeMono16BitWav(samples, sampleRate)
    }

    fun synthesizeTargetPingWav(sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
        val totalSamples = (sampleRate * PING_DURATION_MS) / 1000
        val durationSec = PING_DURATION_MS / 1000.0
        val echoDelaySec = 0.055
        val samples = ShortArray(totalSamples)

        fun pingVoice(localT: Double): Double {
            if (localT < 0.0) return 0.0
            val attack = (localT / 0.003).coerceIn(0.0, 1.0)
            val decay = exp(-localT * 18.0)
            val osc = (sin(2.0 * PI * 1380.0 * localT) +
                0.18 * sin(2.0 * PI * 2760.0 * localT)) / 1.18
            return attack * decay * osc
        }

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate.toDouble()
            val tailFade = if (t > durationSec - 0.004) {
                ((durationSec - t) / 0.004).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
            val combined = 0.76 * (pingVoice(t) + 0.28 * pingVoice(t - echoDelaySec)) * tailFade
            samples[i] = floatSampleToPcm16(combined)
        }

        return encodeMono16BitWav(samples, sampleRate)
    }

    fun computeStereoVolumes(
        distanceM: Float,
        maxRangeM: Float,
        bearingDeg: Float
    ): Pair<Float, Float> {
        val pan = (bearingDeg / 60f).coerceIn(-1f, 1f)
        val panAngle = ((pan + 1f) * 0.25f * PI.toFloat()).toDouble()
        val leftPan = cos(panAngle).toFloat().coerceIn(0.10f, 1.0f)
        val rightPan = sin(panAngle).toFloat().coerceIn(0.10f, 1.0f)

        val normDist = (distanceM / maxRangeM.coerceAtLeast(2f)).coerceIn(0f, 1f)
        val distGain = (1.0f - 0.68f * normDist).coerceIn(0.22f, 1.0f)

        val leftVol = (distGain * leftPan).coerceIn(0.04f, 1.0f)
        val rightVol = (distGain * rightPan).coerceIn(0.04f, 1.0f)
        return leftVol to rightVol
    }

    fun computePlaybackRate(distanceM: Float, maxRangeM: Float): Float {
        val normDist = (distanceM / maxRangeM.coerceAtLeast(2f)).coerceIn(0f, 1f)
        return (1.12f - (1.12f - 0.96f) * normDist).coerceIn(0.96f, 1.12f)
    }

    private fun floatSampleToPcm16(sample: Double): Short {
        if (!sample.isFinite()) return 0
        val clamped = sample.coerceIn(-1.0, 1.0)
        return (clamped * 32767.0).roundToInt().coerceIn(-32767, 32767).toShort()
    }

    fun encodeMono16BitWav(samples: ShortArray, sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
        val numChannels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * numChannels * (bitsPerSample / 8)
        val blockAlign = numChannels * (bitsPerSample / 8)
        val dataChunkSize = samples.size * 2
        val riffChunkSize = 36 + dataChunkSize

        val buffer = ByteBuffer.allocate(44 + dataChunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put('R'.code.toByte())
        buffer.put('I'.code.toByte())
        buffer.put('F'.code.toByte())
        buffer.put('F'.code.toByte())
        buffer.putInt(riffChunkSize)
        buffer.put('W'.code.toByte())
        buffer.put('A'.code.toByte())
        buffer.put('V'.code.toByte())
        buffer.put('E'.code.toByte())

        buffer.put('f'.code.toByte())
        buffer.put('m'.code.toByte())
        buffer.put('t'.code.toByte())
        buffer.put(' '.code.toByte())
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(numChannels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign.toShort())
        buffer.putShort(bitsPerSample.toShort())

        buffer.put('d'.code.toByte())
        buffer.put('a'.code.toByte())
        buffer.put('t'.code.toByte())
        buffer.put('a'.code.toByte())
        buffer.putInt(dataChunkSize)
        for (s in samples) {
            buffer.putShort(s)
        }
        return buffer.array()
    }
}
