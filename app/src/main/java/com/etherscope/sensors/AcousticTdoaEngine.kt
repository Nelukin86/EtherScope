package com.etherscope.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.runtime.Immutable
import com.etherscope.core.AcousticDsp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

@Immutable
data class AcousticUiState(
    val isRunning: Boolean = false,
    val spectrumBarsDb: List<Float> = List(64) { -110f },
    val isUltrasonicDetected: Boolean = false,
    val ultrasonicPeakKhz: Float = 0f,
    val isPiezoBeepDetected: Boolean = false,
    val piezoPeakKhz: Float = 0f,
    val hasDirectionLock: Boolean = false,
    val arrivalAngleDeg: Float = 0f,
    val tdoaDelaySamples: Float = 0f,
    val confidence: Float = 0f
)

/**
 * Dual-microphone stereo acoustic & ultrasonic direction finder (`48 kHz`, 16-bit stereo PCM).
 * Uses `AudioSource.UNPROCESSED` (with automatic fallback to `AudioSource.MIC`) and delegates
 * 1024-pt Radix-2 FFT + 2048-pt GCC-PHAT cross-correlation to [AcousticDsp].
 */
class AcousticTdoaEngine(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private var captureJob: Job? = null
    private var smoothedSin = 0f
    private var smoothedCos = 1f
    private var angleInitialized = false

    private val _state = MutableStateFlow(AcousticUiState())
    val state: StateFlow<AcousticUiState> = _state.asStateFlow()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (captureJob?.isActive == true) return true
        if (!PermissionHelper.hasRecordAudioPermission(context)) return false

        val sampleRate = AcousticDsp.DEFAULT_SAMPLE_RATE_HZ
        val channelConfig = AudioFormat.CHANNEL_IN_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBufBytes = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBufBytes <= 0) return false

        val bufferSizeBytes = max(minBufBytes * 2, AcousticDsp.FRAME_SAMPLES * 4 * 2)
        val record = createStereoAudioRecord(sampleRate, channelConfig, encoding, bufferSizeBytes)
            ?: return false

        angleInitialized = false
        _state.value = _state.value.copy(isRunning = true)

        captureJob = scope.launch(Dispatchers.Default) {
            val interleavedShorts = ShortArray(AcousticDsp.FRAME_SAMPLES * 2)
            val leftFloat = FloatArray(AcousticDsp.FRAME_SAMPLES)
            val rightFloat = FloatArray(AcousticDsp.FRAME_SAMPLES)

            try {
                record.startRecording()
                while (isActive) {
                    var totalShortsRead = 0
                    while (isActive && totalShortsRead < interleavedShorts.size) {
                        val n = record.read(
                            interleavedShorts,
                            totalShortsRead,
                            interleavedShorts.size - totalShortsRead
                        )
                        if (n <= 0) break
                        totalShortsRead += n
                    }
                    if (totalShortsRead < interleavedShorts.size) continue

                    val norm = 1f / 32768f
                    for (i in 0 until AcousticDsp.FRAME_SAMPLES) {
                        leftFloat[i] = interleavedShorts[i * 2] * norm
                        rightFloat[i] = interleavedShorts[i * 2 + 1] * norm
                    }

                    val analysis = AcousticDsp.analyzeStereoFrame(
                        leftPcm = leftFloat,
                        rightPcm = rightFloat,
                        sampleRateHz = sampleRate
                    )

                    val displayDeg: Float = if (analysis.hasCoherentPeak) {
                        val s = sin(analysis.arrivalAngleRad)
                        val c = cos(analysis.arrivalAngleRad)
                        if (!angleInitialized) {
                            smoothedSin = s
                            smoothedCos = c
                            angleInitialized = true
                        } else {
                            smoothedSin = 0.72f * smoothedSin + 0.28f * s
                            smoothedCos = 0.72f * smoothedCos + 0.28f * c
                        }
                        Math.toDegrees(atan2(smoothedSin, smoothedCos).toDouble()).toFloat()
                    } else {
                        _state.value.arrivalAngleDeg
                    }

                    _state.value = AcousticUiState(
                        isRunning = true,
                        spectrumBarsDb = analysis.spectrumBarsDb.toList(),
                        isUltrasonicDetected = analysis.isUltrasonicDetected,
                        ultrasonicPeakKhz = analysis.ultrasonicPeakFreqHz / 1000f,
                        isPiezoBeepDetected = analysis.isPiezoBeepDetected,
                        piezoPeakKhz = analysis.piezoPeakFreqHz / 1000f,
                        hasDirectionLock = analysis.hasCoherentPeak,
                        arrivalAngleDeg = displayDeg,
                        tdoaDelaySamples = analysis.tdoaDelaySamples,
                        confidence = analysis.correlationConfidence
                    )
                }
            } catch (_: Throwable) {
                // Hardware audio capture interrupted
            } finally {
                try {
                    record.stop()
                } catch (_: Throwable) {
                }
                try {
                    record.release()
                } catch (_: Throwable) {
                }
                _state.value = _state.value.copy(isRunning = false)
            }
        }
        return true
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        _state.value = _state.value.copy(isRunning = false)
    }

    @SuppressLint("MissingPermission")
    private fun createStereoAudioRecord(
        sampleRate: Int,
        channelConfig: Int,
        encoding: Int,
        bufferBytes: Int
    ): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            try {
                val rec = AudioRecord(src, sampleRate, channelConfig, encoding, bufferBytes)
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: Throwable) {
                // Try next source
            }
        }
        return null
    }
}
