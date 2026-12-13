package com.etherscope.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

@Immutable
data class MagneticProbeState(
    val isSensorAvailable: Boolean = false,
    val isUncalibratedSensor: Boolean = false,
    val rawBxUt: Float = 0f,
    val rawByUt: Float = 0f,
    val rawBzUt: Float = 0f,
    val tareBxUt: Float = 0f,
    val tareByUt: Float = 0f,
    val tareBzUt: Float = 0f,
    val deltaMicroTesla: Float = 0f,
    val peakDeltaUt: Float = 0f,
    val gradientUtPerSec: Float = 0f,
    val waveform10s: List<Pair<Long, Float>> = emptyList()
)

/**
 * Uncalibrated 3-axis magnetometer probe (`1–50 cm` close-range physical pinpointer).
 * Uses `Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED` so Android's hard-iron anomaly suppressor
 * does not filter out nearby speaker magnets (AirTag), MagSafe/Qi2 rings, or hidden camera coils.
 * Automatically zeroes internal phone bias on start and supports manual one-tap `calibrateTare()`.
 */
class MagneticPinpointer(
    context: Context,
    private val onAnomalyPulse: ((deltaUt: Float) -> Unit)? = null
) : SensorEventListener {

    companion object {
        private const val HISTORY_SPAN_MS = 10_000L
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val uncalibratedSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
    private val fallbackCalibratedSensor: Sensor? = if (uncalibratedSensor == null) {
        sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    } else {
        null
    }

    private val chosenSensor: Sensor? = uncalibratedSensor ?: fallbackCalibratedSensor

    private var active = false
    private var needsAutoTare = true
    private var tareX = 0f
    private var tareY = 0f
    private var tareZ = 0f
    private var latestRawX = 0f
    private var latestRawY = 0f
    private var latestRawZ = 0f
    private var smoothedDeltaUt = 0f
    private var prevDeltaUt = 0f
    private var prevSampleMs = 0L
    private var peakDeltaUt = 0f
    private var lastEmitUiMs = 0L
    private var lastAudioTickMs = 0L

    private val waveformDeque = ArrayDeque<Pair<Long, Float>>()

    private val _state = MutableStateFlow(
        MagneticProbeState(
            isSensorAvailable = chosenSensor != null,
            isUncalibratedSensor = uncalibratedSensor != null
        )
    )
    val state: StateFlow<MagneticProbeState> = _state.asStateFlow()

    fun start(autoTareOnEntry: Boolean = true) {
        if (active) return
        val sm = sensorManager ?: return
        val sensor = chosenSensor ?: return
        active = true
        if (autoTareOnEntry) {
            needsAutoTare = true
            peakDeltaUt = 0f
            waveformDeque.clear()
        }
        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (!active) return
        active = false
        sensorManager?.unregisterListener(this)
    }

    /**
     * Captures the phone's current ambient + internal chassis magnetic vector `(tareBx, tareBy, tareBz)`
     * so built-in Qi2/MagSafe magnets and Earth's static field are zeroed out.
     */
    fun calibrateTare() {
        tareX = latestRawX
        tareY = latestRawY
        tareZ = latestRawZ
        smoothedDeltaUt = 0f
        prevDeltaUt = 0f
        peakDeltaUt = 0f
        needsAutoTare = false
        waveformDeque.clear()
        _state.value = _state.value.copy(
            tareBxUt = tareX,
            tareByUt = tareY,
            tareBzUt = tareZ,
            deltaMicroTesla = 0f,
            peakDeltaUt = 0f,
            gradientUtPerSec = 0f,
            waveform10s = emptyList()
        )
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || event.values.size < 3) return
        val bx = event.values[0]
        val by = event.values[1]
        val bz = event.values[2]
        latestRawX = bx
        latestRawY = by
        latestRawZ = bz

        if (needsAutoTare) {
            tareX = bx
            tareY = by
            tareZ = bz
            needsAutoTare = false
        }

        val dx = bx - tareX
        val dy = by - tareY
        val dz = bz - tareZ
        val rawDelta = sqrt(dx * dx + dy * dy + dz * dz)
        smoothedDeltaUt = 0.72f * smoothedDeltaUt + 0.28f * rawDelta

        if (smoothedDeltaUt > peakDeltaUt) {
            peakDeltaUt = smoothedDeltaUt
        }

        val nowMs = System.currentTimeMillis()
        val dtSec = if (prevSampleMs > 0L) ((nowMs - prevSampleMs) / 1000f).coerceAtLeast(0.005f) else 0.02f
        val grad = ((smoothedDeltaUt - prevDeltaUt) / dtSec).coerceIn(-999f, 999f)
        prevDeltaUt = smoothedDeltaUt
        prevSampleMs = nowMs

        // Haptic / audio pitch modulation pulse when probing ferromagnetic / coil anomaly
        if (smoothedDeltaUt >= 6.0f) {
            val intervalMs = (550f / (1f + smoothedDeltaUt * 0.06f)).toLong().coerceIn(65L, 520L)
            if (nowMs - lastAudioTickMs >= intervalMs) {
                lastAudioTickMs = nowMs
                onAnomalyPulse?.invoke(smoothedDeltaUt)
            }
        }

        if (nowMs - lastEmitUiMs >= 40L) {
            lastEmitUiMs = nowMs
            waveformDeque.addLast(nowMs to smoothedDeltaUt)
            while (waveformDeque.size > 260 ||
                (waveformDeque.isNotEmpty() && nowMs - waveformDeque.first().first > HISTORY_SPAN_MS)
            ) {
                if (waveformDeque.size <= 1) break
                waveformDeque.removeFirst()
            }

            _state.value = MagneticProbeState(
                isSensorAvailable = true,
                isUncalibratedSensor = uncalibratedSensor != null,
                rawBxUt = bx,
                rawByUt = by,
                rawBzUt = bz,
                tareBxUt = tareX,
                tareByUt = tareY,
                tareBzUt = tareZ,
                deltaMicroTesla = smoothedDeltaUt,
                peakDeltaUt = peakDeltaUt,
                gradientUtPerSec = grad,
                waveform10s = waveformDeque.toList()
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
