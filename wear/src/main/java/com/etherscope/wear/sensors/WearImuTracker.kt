package com.etherscope.wear.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.runtime.mutableFloatStateOf
import androidx.core.content.ContextCompat
import com.etherscope.core.SpatialEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Gimbal-lock-free 60 Hz watch orientation & PDR step tracker for Wear OS:
 * - Tracks the watch dial's **"12 o'clock" axis** via [Sensor.TYPE_GAME_ROTATION_VECTOR]
 *   (fallback [Sensor.TYPE_ROTATION_VECTOR]) with circular `sin/cos` EMA (`alpha = 0.18f`)
 *   and coordinate-system tilt protection (`35°..45°+` wrist raise never flips azimuth);
 * - Tracks walking steps via hardware [Sensor.TYPE_STEP_DETECTOR] (with linear-acceleration
 *   fallback) to advance observer pose in [SpatialEngine] (`stepLengthM = 0.72f`);
 * - Exposes [headingProvider] read **strictly inside `DrawScope`** (zero Compose recompositions!).
 */
class WearImuTracker(
    private val context: Context,
    private val spatialEngine: SpatialEngine,
    private val ingestionScope: CoroutineScope,
    private val onHeadingForCalibration: ((headingRad: Float) -> Unit)? = null,
    private val onStepDetected: ((stepCount: Int) -> Unit)? = null
) : SensorEventListener {

    companion object {
        private const val HEADING_EMA_ALPHA = 0.18f
        const val WATCH_STEP_LENGTH_M = 0.72f
        private const val MIN_STEP_INTERVAL_MS = 340L
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val stepDetectorSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val linearAccelSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

    val isRotationAvailable: Boolean = rotationSensor != null

    private val liveHeadingRadState = mutableFloatStateOf(0f)

    /** Dereferenced strictly inside `Canvas` `DrawScope` for zero-recomposition 60 FPS rotation. */
    val headingProvider: () -> Float = { liveHeadingRadState.floatValue }

    private var active = false
    private var initialYawRefRad: Float? = null
    private var filterInitialized = false
    private var smoothedSin = 0f
    private var smoothedCos = 1f
    private var lastEngineHeadingPushMs = 0L
    private var lastStepTimestampMs = 0L
    private var accelAbovePeak = false

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val flatOrientation = FloatArray(3)
    private val uprightOrientation = FloatArray(3)

    fun start() {
        if (active) return
        val sm = sensorManager ?: return
        active = true

        rotationSensor?.let {
            try {
                sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            } catch (_: Throwable) {
            }
        }

        val hasActivityPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED

        var stepSensorRegistered = false
        if (hasActivityPerm && stepDetectorSensor != null) {
            stepSensorRegistered = try {
                sm.registerListener(this, stepDetectorSensor, SensorManager.SENSOR_DELAY_FASTEST)
            } catch (_: Throwable) {
                false
            }
        }

        if (!stepSensorRegistered && linearAccelSensor != null) {
            try {
                sm.registerListener(this, linearAccelSensor, SensorManager.SENSOR_DELAY_GAME)
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        if (!active) return
        active = false
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Throwable) {
        }
    }

    fun setManualHeadingRad(newHeadingRad: Float) {
        val wrapped = wrapRad(newHeadingRad)
        smoothedSin = sin(wrapped)
        smoothedCos = cos(wrapped)
        filterInitialized = true
        liveHeadingRadState.floatValue = wrapped
        ingestionScope.launch {
            spatialEngine.updateHeading(wrapped)
            onHeadingForCalibration?.invoke(wrapped)
        }
    }

    fun recalibrateForward() {
        initialYawRefRad = null
        filterInitialized = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> handleRotationEvent(event)
            Sensor.TYPE_STEP_DETECTOR -> dispatchStep()
            Sensor.TYPE_LINEAR_ACCELERATION -> handleLinearAccelFallback(event)
        }
    }

    private fun handleRotationEvent(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)

        val upZ = rotationMatrix[8].coerceIn(-1f, 1f)
        val tiltDeg = Math.toDegrees(acos(upZ.toDouble())).toFloat()

        // Watch 12-o'clock forward axis bearing without gimbal-lock flip when wrist tilts toward face
        val rawClockwiseYaw: Float = if (tiltDeg <= 35f) {
            SensorManager.getOrientation(rotationMatrix, flatOrientation)
            flatOrientation[0]
        } else {
            val remapOk = SensorManager.remapCoordinateSystem(
                rotationMatrix,
                SensorManager.AXIS_X,
                SensorManager.AXIS_Z,
                remappedMatrix
            )
            val uprightYaw = if (remapOk) {
                SensorManager.getOrientation(remappedMatrix, uprightOrientation)
                uprightOrientation[0]
            } else {
                atan2(-rotationMatrix[2], -rotationMatrix[5])
            }
            val adjustedUpright = if (rotationMatrix[7] < -0.25f) {
                wrapRad(uprightYaw + PI.toFloat())
            } else {
                uprightYaw
            }

            if (tiltDeg >= 45f) {
                adjustedUpright
            } else {
                SensorManager.getOrientation(rotationMatrix, flatOrientation)
                val w = ((tiltDeg - 35f) / 10f).coerceIn(0f, 1f)
                val blendSin = (1f - w) * sin(flatOrientation[0]) + w * sin(adjustedUpright)
                val blendCos = (1f - w) * cos(flatOrientation[0]) + w * cos(adjustedUpright)
                atan2(blendSin, blendCos)
            }
        }

        val ref = initialYawRefRad ?: run {
            initialYawRefRad = rawClockwiseYaw
            rawClockwiseYaw
        }

        val relClockwise = wrapRad(rawClockwiseYaw - ref)
        val rawCartesian = wrapRad(-relClockwise)

        val s = sin(rawCartesian)
        val c = cos(rawCartesian)
        if (!filterInitialized) {
            smoothedSin = s
            smoothedCos = c
            filterInitialized = true
        } else {
            smoothedSin += HEADING_EMA_ALPHA * (s - smoothedSin)
            smoothedCos += HEADING_EMA_ALPHA * (c - smoothedCos)
            val norm = hypot(smoothedSin, smoothedCos)
            if (norm > 1e-4f) {
                smoothedSin /= norm
                smoothedCos /= norm
            }
        }

        val smoothedHeading = atan2(smoothedSin, smoothedCos)
        liveHeadingRadState.floatValue = smoothedHeading

        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastEngineHeadingPushMs >= 50L) {
            lastEngineHeadingPushMs = nowElapsed
            ingestionScope.launch {
                spatialEngine.updateHeading(smoothedHeading)
                onHeadingForCalibration?.invoke(smoothedHeading)
            }
        }
    }

    private fun handleLinearAccelFallback(event: SensorEvent) {
        if (event.values.size < 3) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]
        val mag = sqrt(ax * ax + ay * ay + az * az)
        if (!accelAbovePeak && mag > 3.15f) {
            accelAbovePeak = true
            dispatchStep()
        } else if (accelAbovePeak && mag < 1.35f) {
            accelAbovePeak = false
        }
    }

    private fun dispatchStep() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastStepTimestampMs < MIN_STEP_INTERVAL_MS) return
        lastStepTimestampMs = now

        val heading = liveHeadingRadState.floatValue
        ingestionScope.launch {
            val pose = spatialEngine.onStep(headingRad = heading, stepLengthM = WATCH_STEP_LENGTH_M)
            onStepDetected?.invoke(pose.stepCount)
        }
    }

    private fun wrapRad(rad: Float): Float {
        var r = rad
        val pi = PI.toFloat()
        val twoPi = (2.0 * PI).toFloat()
        while (r > pi) r -= twoPi
        while (r < -pi) r += twoPi
        return r
    }
}
