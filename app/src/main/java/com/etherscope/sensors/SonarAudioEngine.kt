package com.etherscope.sensors

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Procedural 16-bit 44.1 kHz PCM synthesizer and spatial SoundPool player for the
 * "Heartbeat Sensor (MW2 Tactical Sonar 120°)" mode.
 * Requires zero external binary audio assets (.mp3/.ogg).
 */
class SonarAudioEngine(context: Context) {

    companion object {
        const val SAMPLE_RATE_HZ = 44_100
        const val SWEEP_DURATION_MS = 140
        const val PING_DURATION_MS = 240
        const val MIN_PING_COOLDOWN_MS = 55L

        /**
         * Synthesizes `sweep_pulse.wav` (140 ms):
         * Soft low-frequency sonar thump sweeping smoothly from 165 Hz down to 95 Hz,
         * 8 ms linear attack, exponential decay exp(-t * 24.0), amplitude 0.35.
         */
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

                val attack = if (t < 0.008) (t / 0.008) else 1.0
                val tailFade = if (t > durationSec - 0.004) {
                    ((durationSec - t) / 0.004).coerceIn(0.0, 1.0)
                } else {
                    1.0
                }
                val env = 0.35 * attack * exp(-t * 24.0) * tailFade
                val value = env * sin(phase)
                samples[i] = floatSampleToPcm16(value)
            }

            return encodeMono16BitWav(samples, sampleRate)
        }

        /**
         * Synthesizes `target_ping.wav` (240 ms):
         * Crystalline MW2 sonar ping: 1380 Hz fundamental + 2760 Hz 2nd harmonic (weight 0.18),
         * click-free 4 ms linear attack, exponential decay exp(-t * 18.0), plus secondary
         * echo tap at +65 ms with gain 0.28.
         */
        fun synthesizeTargetPingWav(sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
            val totalSamples = (sampleRate * PING_DURATION_MS) / 1000
            val durationSec = PING_DURATION_MS / 1000.0
            // ~65.2 ms (+65 ms) phase-aligned to 90 cycles of 1380 Hz to prevent comb cancellation
            val echoDelaySec = 90.0 / 1380.0
            val samples = ShortArray(totalSamples)

            fun pingVoice(localT: Double): Double {
                if (localT <= 0.0) return 0.0
                val attack = if (localT < 0.004) (localT / 0.004) else 1.0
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
                // Master headroom 0.76 ensures primary + 0.28 echo never exceeds [-1.0, +1.0]
                val combined = 0.76 * (pingVoice(t) + 0.28 * pingVoice(t - echoDelaySec)) * tailFade
                samples[i] = floatSampleToPcm16(combined)
            }

            return encodeMono16BitWav(samples, sampleRate)
        }

        /**
         * Computes stereo panorama gains (leftVolume, rightVolume) for a target bearing
         * within [-60 deg .. +60 deg] and distance within [0 .. maxRangeM].
         */
        fun computeStereoVolumes(
            distanceM: Float,
            maxRangeM: Float,
            bearingDeg: Float
        ): Pair<Float, Float> {
            val pan = (bearingDeg / 60f).coerceIn(-1f, 1f)
            // Equal-power panning curve across [-1..+1] -> [0..PI/2]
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

        /**
         * Packs 16-bit signed mono PCM samples with a valid 44-byte RIFF/WAVE header.
         */
        fun encodeMono16BitWav(samples: ShortArray, sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
            val numChannels = 1
            val bitsPerSample = 16
            val byteRate = sampleRate * numChannels * (bitsPerSample / 8)
            val blockAlign = numChannels * (bitsPerSample / 8)
            val dataChunkSize = samples.size * 2
            val riffChunkSize = 36 + dataChunkSize

            val buffer = ByteBuffer.allocate(44 + dataChunkSize).order(ByteOrder.LITTLE_ENDIAN)
            // RIFF chunk descriptor
            buffer.put('R'.code.toByte())
            buffer.put('I'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.putInt(riffChunkSize)
            buffer.put('W'.code.toByte())
            buffer.put('A'.code.toByte())
            buffer.put('V'.code.toByte())
            buffer.put('E'.code.toByte())

            // "fmt " sub-chunk
            buffer.put('f'.code.toByte())
            buffer.put('m'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put(' '.code.toByte())
            buffer.putInt(16) // Subchunk1Size for PCM
            buffer.putShort(1.toShort()) // AudioFormat = 1 (Linear PCM)
            buffer.putShort(numChannels.toShort())
            buffer.putInt(sampleRate)
            buffer.putInt(byteRate)
            buffer.putShort(blockAlign.toShort())
            buffer.putShort(bitsPerSample.toShort())

            // "data" sub-chunk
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

    private var soundPool: SoundPool? = null
    private var sweepSoundId: Int = 0
    private var pingSoundId: Int = 0

    @Volatile
    private var sweepLoaded = false

    @Volatile
    private var pingLoaded = false

    @Volatile
    var isMuted: Boolean = false

    private val lastPingTimestampMs = AtomicLong(0L)

    init {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val pool = SoundPool.Builder()
                .setMaxStreams(6)
                .setAudioAttributes(attrs)
                .build()

            val cacheDir = File(context.cacheDir, "sonar_pcm").apply { mkdirs() }
            val sweepFile = File(cacheDir, "sweep_pulse.wav")
            val pingFile = File(cacheDir, "target_ping.wav")

            FileOutputStream(sweepFile).use { it.write(synthesizeSweepPulseWav()) }
            FileOutputStream(pingFile).use { it.write(synthesizeTargetPingWav()) }

            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    if (sampleId == sweepSoundId) sweepLoaded = true
                    if (sampleId == pingSoundId) pingLoaded = true
                }
            }

            sweepSoundId = pool.load(sweepFile.absolutePath, 1)
            pingSoundId = pool.load(pingFile.absolutePath, 1)
            soundPool = pool
        } catch (_: Exception) {
            soundPool = null
        }
    }

    fun playSweepPulse() {
        if (isMuted || !sweepLoaded) return
        val pool = soundPool ?: return
        pool.play(sweepSoundId, 0.55f, 0.55f, 1, 0, 1.0f)
    }

    fun playTargetPing(distanceM: Float, maxRangeM: Float, bearingDeg: Float) {
        if (isMuted || !pingLoaded) return
        val pool = soundPool ?: return

        val nowMs = SystemClock.elapsedRealtime()
        val prevMs = lastPingTimestampMs.get()
        if (nowMs - prevMs < MIN_PING_COOLDOWN_MS) return
        if (!lastPingTimestampMs.compareAndSet(prevMs, nowMs)) return

        val (leftVol, rightVol) = computeStereoVolumes(distanceM, maxRangeM, bearingDeg)
        val rate = computePlaybackRate(distanceM, maxRangeM)
        pool.play(pingSoundId, leftVol, rightVol, 2, 0, rate)
    }

    fun release() {
        sweepLoaded = false
        pingLoaded = false
        try {
            soundPool?.release()
        } catch (_: Exception) {
            // Ignore
        } finally {
            soundPool = null
        }
    }
}
