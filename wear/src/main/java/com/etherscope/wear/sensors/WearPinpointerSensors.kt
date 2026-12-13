package com.etherscope.wear.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.SoundPool
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.etherscope.core.AcousticDsp
import com.etherscope.core.SonarWavSynthesizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Immutable
data class WearPinpointerState(
    val isMagnetometerSupported: Boolean = false,
    val isMagnetometerActive: Boolean = false,
    val isTareCalibrated: Boolean = false,
    val rawMagnitudeUt: Float = 0f,
    val deltaMicroTesla: Float = 0f,
    val peakDeltaUt: Float = 0f,
    val isMicActive: Boolean = false,
    val isUltrasonicDetected: Boolean = false,
    val ultrasonicPeakKhz: Float = 0f,
    val ultrasonicSnrDb: Float = 0f,
    val isPiezoDetected: Boolean = false,
    val piezoPeakKhz: Float = 0f,
    val piezoSnrDb: Float = 0f,
    val spectrumBarsDb: List<Float> = emptyList()
) {
    /** Normalized [0..1] bezel arc gauge level (`120 µT` full scale for close-range magnets/coils). */
    val normalizedArcFraction: Float
        get() = (deltaMicroTesla / 120f).coerceIn(0f, 1f)

    val isMagneticAnomaly: Boolean
        get() = deltaMicroTesla >= 10f
}

/**
 * Watch-speaker procedural 16-bit WAV player (`SonarAudioEngine`) for the MW2 120° Tactical Sonar
 * on Pixel Watch, powered by `:core`'s [SonarWavSynthesizer].
 */
class SonarAudioEngine(context: Context) {

    private val appContext = context.applicationContext
    private var soundPool: SoundPool? = null
    private var sweepSoundId: Int = 0
    private var pingSoundId: Int = 0

    @Volatile
    private var sweepLoaded = false

    @Volatile
    private var pingLoaded = false

    @Volatile
    var isEnabled: Boolean = false

    private val lastPingMs = AtomicLong(0L)

    init {
        initPool()
    }

    private fun initPool() {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val pool = SoundPool.Builder()
                .setMaxStreams(3)
                .setAudioAttributes(attrs)
                .build()

            val dir = File(appContext.cacheDir, "wear_sonar_wav").apply { mkdirs() }
            val sweepFile = File(dir, "sweep_pulse.wav")
            val pingFile = File(dir, "target_ping.wav")

            FileOutputStream(sweepFile).use { it.write(SonarWavSynthesizer.synthesizeSweepPulseWav()) }
            FileOutputStream(pingFile).use { it.write(SonarWavSynthesizer.synthesizeTargetPingWav()) }

            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    if (sampleId == sweepSoundId) sweepLoaded = true
                    if (sampleId == pingSoundId) pingLoaded = true
                }
            }

            sweepSoundId = pool.load(sweepFile.absolutePath, 1)
            pingSoundId = pool.load(pingFile.absolutePath, 1)
            soundPool = pool
        } catch (_: Throwable) {
            soundPool = null
        }
    }

    fun playSweepPulse() {
        if (!isEnabled || !sweepLoaded) return
        try {
            soundPool?.play(sweepSoundId, 0.48f, 0.48f, 1, 0, 1.0f)
        } catch (_: Throwable) {
        }
    }

    fun playTargetPing(distanceM: Float, maxRangeM: Float, bearingDeg: Float = 0f) {
        if (!isEnabled || !pingLoaded) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastPingMs.get()
        if (now - prev < 65L) return
        if (!lastPingMs.compareAndSet(prev, now)) return

        val (leftVol, rightVol) = SonarWavSynthesizer.computeStereoVolumes(distanceM, maxRangeM, bearingDeg)
        val rate = SonarWavSynthesizer.computePlaybackRate(distanceM, maxRangeM)
        try {
            soundPool?.play(pingSoundId, leftVol, rightVol, 2, 0, rate)
        } catch (_: Throwable) {
        }
    }

    fun release() {
        sweepLoaded = false
        pingLoaded = false
        try {
            soundPool?.release()
        } catch (_: Throwable) {
        } finally {
            soundPool = null
        }
    }
}

/**
 * Near-field Wrist Pinpointer ("Перчатка-щуп" `1–40 cm`) & Tactile Geiger Modulator for Wear OS:
 * 1. **Uncalibrated 3D Magnetometer** (`TYPE_MAGNETIC_FIELD_UNCALIBRATED` -> fallback `TYPE_MAGNETIC_FIELD`)
 *    with mandatory 3D vector **Tare** (`(Bx0, By0, Bz0)`) to cancel Pixel Watch band/clasp magnets;
 * 2. **Mono `48000 Hz` Microphone** running `:core`'s 1024-pt Radix-2 FFT ([AcousticDsp.analyzeMonoFrame])
 *    for `17.5–22.0 kHz` ultrasonic beacons & `2.5–4.5 kHz` piezo tracker chirps;
 * 3. **Wrist Geiger Haptics** (`VibrationEffect` `1–10 Hz`) for both RF target lock and close-in magnetic/US anomalies;
 * 4. **0% Battery Drain Outside Screen 3**: `stopPinpointerProbe()` immediately sleeps magnetometer & `AudioRecord`.
 */
class WearPinpointerSensors(
    private val context: Context,
    private val scope: CoroutineScope
) : SensorEventListener {

    companion object {
        const val SAMPLE_RATE_HZ = 48_000
        private const val MAG_EMA_ALPHA = 0.28f

        fun hasRecordAudioPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
    }

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val magnetometerSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (_: Throwable) {
        null
    }

    val sonarAudio = SonarAudioEngine(appContext)

    private val _state = MutableStateFlow(
        WearPinpointerState(isMagnetometerSupported = magnetometerSensor != null)
    )
    val state: StateFlow<WearPinpointerState> = _state.asStateFlow()

    private val magActive = AtomicBoolean(false)
    private val micActive = AtomicBoolean(false)
    private var micJob: Job? = null
    private var geigerJob: Job? = null

    private var latestBx = 0f
    private var latestBy = 0f
    private var latestBz = 0f
    private var tareBx = 0f
    private var tareBy = 0f
    private var tareBz = 0f
    private var hasTare = false
    private var smoothedDeltaUt = 0f
    private var peakDeltaUt = 0f
    private var lastStateEmitMs = 0L
    private var lastProbePulseMs = 0L

    // RF Geiger target modulation state (1..10 Hz)
    @Volatile
    private var rfGeigerActive = false

    @Volatile
    private var rfGeigerRssiDbm: Float = -95f

    fun startMagnetometerProbe() {
        val sensor = magnetometerSensor ?: return
        if (magActive.getAndSet(true)) return
        hasTare = false
        smoothedDeltaUt = 0f
        peakDeltaUt = 0f
        try {
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
            _state.update { it.copy(isMagnetometerActive = true, isTareCalibrated = false, deltaMicroTesla = 0f, peakDeltaUt = 0f) }
        } catch (_: Throwable) {
            magActive.set(false)
        }
    }

    /**
     * Captures the current 3D magnetic vector `(Bx, By, Bz)` as the zero baseline,
     * cancelling both Earth's ambient field and Pixel Watch magnetic strap lugs.
     */
    fun calibrateTare() {
        tareBx = latestBx
        tareBy = latestBy
        tareBz = latestBz
        hasTare = true
        smoothedDeltaUt = 0f
        peakDeltaUt = 0f
        vibrateCrispClick(amplitude = 180)
        _state.update {
            it.copy(
                isTareCalibrated = true,
                deltaMicroTesla = 0f,
                peakDeltaUt = 0f
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun setUltrasonicMicEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            stopMicrophoneInternal()
            return false
        }
        if (!hasRecordAudioPermission(appContext)) {
            stopMicrophoneInternal()
            return false
        }
        if (micActive.getAndSet(true)) return true

        micJob = scope.launch(Dispatchers.Default) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) {
                micActive.set(false)
                _state.update { it.copy(isMicActive = false) }
                return@launch
            }

            val bufferBytes = maxOf(minBufBytes * 2, AcousticDsp.FRAME_SAMPLES * 4)
            val recorder = createWatchAudioRecord(bufferBytes)
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                try { recorder?.release() } catch (_: Throwable) {}
                micActive.set(false)
                _state.update { it.copy(isMicActive = false) }
                return@launch
            }

            val shortBuf = ShortArray(AcousticDsp.FRAME_SAMPLES)
            val floatFrame = FloatArray(AcousticDsp.FRAME_SAMPLES)
            _state.update { it.copy(isMicActive = true) }

            try {
                recorder.startRecording()
                var lastUiPush = 0L
                while (isActive && micActive.get()) {
                    var collected = 0
                    while (collected < AcousticDsp.FRAME_SAMPLES && isActive && micActive.get()) {
                        val read = recorder.read(shortBuf, collected, AcousticDsp.FRAME_SAMPLES - collected)
                        if (read <= 0) break
                        collected += read
                    }
                    if (collected < AcousticDsp.FRAME_SAMPLES) {
                        delay(20L)
                        continue
                    }

                    for (i in 0 until AcousticDsp.FRAME_SAMPLES) {
                        floatFrame[i] = shortBuf[i] / 32768.0f
                    }

                    val res = AcousticDsp.analyzeMonoFrame(floatFrame, SAMPLE_RATE_HZ)
                    val now = SystemClock.elapsedRealtime()

                    if (res.isUltrasonicDetected || res.isPiezoBeepDetected) {
                        maybePulseProbeHaptic(
                            intensity01 = if (res.isUltrasonicDetected) 0.9f else 0.7f,
                            nowElapsedMs = now
                        )
                    }

                    if (now - lastUiPush >= 90L) {
                        lastUiPush = now
                        // Downsample 64 bars to 16 compact bars for round watch HUD
                        val compactBars = List(16) { idx ->
                            val base = idx * 4
                            maxOf(
                                res.spectrumBarsDb[base],
                                res.spectrumBarsDb[base + 1],
                                res.spectrumBarsDb[base + 2],
                                res.spectrumBarsDb[base + 3]
                            )
                        }
                        _state.update { prev ->
                            prev.copy(
                                isMicActive = true,
                                isUltrasonicDetected = res.isUltrasonicDetected,
                                ultrasonicPeakKhz = ((res.ultrasonicPeakFreqHz / 100f).roundToInt()) / 10f,
                                ultrasonicSnrDb = ((res.ultrasonicSnrDb * 10f).roundToInt()) / 10f,
                                isPiezoDetected = res.isPiezoBeepDetected,
                                piezoPeakKhz = ((res.piezoPeakFreqHz / 100f).roundToInt()) / 10f,
                                piezoSnrDb = ((res.piezoSnrDb * 10f).roundToInt()) / 10f,
                                spectrumBarsDb = compactBars
                            )
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { recorder.stop() } catch (_: Throwable) {}
                try { recorder.release() } catch (_: Throwable) {}
                micActive.set(false)
                _state.update {
                    it.copy(
                        isMicActive = false,
                        isUltrasonicDetected = false,
                        isPiezoDetected = false
                    )
                }
            }
        }
        return true
    }

    /**
     * Immediately stops both magnetometer and microphone when leaving Screen 3 (`0%` battery drain).
     */
    fun stopPinpointerProbe() {
        if (magActive.getAndSet(false)) {
            try {
                sensorManager?.unregisterListener(this)
            } catch (_: Throwable) {
            }
        }
        stopMicrophoneInternal()
        _state.update {
            it.copy(
                isMagnetometerActive = false,
                isMicActive = false,
                isUltrasonicDetected = false,
                isPiezoDetected = false
            )
        }
    }

    private fun stopMicrophoneInternal() {
        micActive.set(false)
        micJob?.cancel()
        micJob = null
        _state.update {
            it.copy(
                isMicActive = false,
                isUltrasonicDetected = false,
                isPiezoDetected = false
            )
        }
    }

    /**
     * Updates wrist Geiger click modulation (`1 Hz` far .. `10 Hz` point-blank) for a locked RF target.
     */
    fun updateRfGeigerLock(locked: Boolean, filteredRssiDbm: Float) {
        rfGeigerActive = locked
        rfGeigerRssiDbm = filteredRssiDbm
        if (!locked) {
            geigerJob?.cancel()
            geigerJob = null
            return
        }
        if (geigerJob?.isActive == true) return

        geigerJob = scope.launch {
            while (isActive && rfGeigerActive) {
                val rssi = rfGeigerRssiDbm.coerceIn(-95f, -35f)
                val norm = ((rssi + 95f) / 60f).coerceIn(0f, 1f)
                // 1 Hz (1000 ms) at -95 dBm -> 10 Hz (100 ms) at -35 dBm
                val freqHz = 1f + 9f * norm
                val intervalMs = (1000f / freqHz).toLong().coerceIn(100L, 1000L)
                val amp = (65 + (190 * norm).roundToInt()).coerceIn(50, 255)
                vibrateCrispClick(amplitude = amp)
                delay(intervalMs)
            }
        }
    }

    fun vibrateRotaryTick() {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                vib.vibrate(VibrationEffect.createOneShot(10L, 90))
            }
        } catch (_: Throwable) {
        }
    }

    fun vibrateCrispClick(amplitude: Int = 150) {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return
            vib.vibrate(VibrationEffect.createOneShot(14L, amplitude.coerceIn(1, 255)))
        } catch (_: Throwable) {
        }
    }

    fun releaseAll() {
        stopPinpointerProbe()
        updateRfGeigerLock(false, -100f)
        sonarAudio.release()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (!magActive.get()) return
        if (event.sensor.type != Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED &&
            event.sensor.type != Sensor.TYPE_MAGNETIC_FIELD
        ) return
        if (event.values.size < 3) return

        val bx = event.values[0]
        val by = event.values[1]
        val bz = event.values[2]
        latestBx = bx
        latestBy = by
        latestBz = bz

        if (!hasTare) {
            tareBx = bx
            tareBy = by
            tareBz = bz
            hasTare = true
        }

        val dx = bx - tareBx
        val dy = by - tareBy
        val dz = bz - tareBz
        val rawMag = sqrt(bx * bx + by * by + bz * bz)
        val rawDelta = sqrt(dx * dx + dy * dy + dz * dz)

        smoothedDeltaUt += MAG_EMA_ALPHA * (rawDelta - smoothedDeltaUt)
        if (smoothedDeltaUt > peakDeltaUt) {
            peakDeltaUt = smoothedDeltaUt
        }

        val now = SystemClock.elapsedRealtime()
        if (smoothedDeltaUt >= 8.0f) {
            val intensity = ((smoothedDeltaUt - 8.0f) / 90.0f).coerceIn(0.12f, 1.0f)
            maybePulseProbeHaptic(intensity01 = intensity, nowElapsedMs = now)
        }

        if (now - lastStateEmitMs >= 50L) {
            lastStateEmitMs = now
            _state.update { prev ->
                prev.copy(
                    isMagnetometerActive = true,
                    isTareCalibrated = hasTare,
                    rawMagnitudeUt = ((rawMag * 10f).roundToInt()) / 10f,
                    deltaMicroTesla = ((smoothedDeltaUt * 10f).roundToInt()) / 10f,
                    peakDeltaUt = ((peakDeltaUt * 10f).roundToInt()) / 10f
                )
            }
        }
    }

    private fun maybePulseProbeHaptic(intensity01: Float, nowElapsedMs: Long) {
        val rateHz = 1.2f + 8.8f * intensity01.coerceIn(0f, 1f)
        val minGapMs = (1000f / rateHz).toLong().coerceIn(95L, 820L)
        if (nowElapsedMs - lastProbePulseMs >= minGapMs) {
            lastProbePulseMs = nowElapsedMs
            val amp = (75 + (180 * intensity01).roundToInt()).coerceIn(60, 255)
            vibrateCrispClick(amplitude = amp)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createWatchAudioRecord(bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            try {
                val rec = AudioRecord(
                    src,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: Throwable) {
            }
        }
        return null
    }
}
