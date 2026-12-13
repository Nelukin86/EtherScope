package com.etherscope.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Inertial Measurement Unit (IMU) tracker v1.2 providing:
 * 1. Gimbal-lock-free heading via [Sensor.TYPE_GAME_ROTATION_VECTOR]:
 *    - Computes device tilt angle from the gravity row `(R[6], R[7], R[8])` of the rotation matrix;
 *    - When the phone is tilted toward the user steeper than `40°`, remaps axes via
 *      `SensorManager.remapCoordinateSystem(rotationMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remappedMatrix)`
 *      (with smooth circular blending across `35°..45°`) so vertical handheld posture never triggers 180° yaw flips;
 *    - Applies a circular low-pass EMA filter on `sin(heading)` and `cos(heading)` (`alpha = 0.18f`)
 *      for silky-smooth Head-Up grid rotation without hand micro-tremor.
 * 2. Pedestrian Dead Reckoning step detection via [Sensor.TYPE_STEP_DETECTOR] with an automatic
 *    real-time peak detector fallback on [Sensor.TYPE_LINEAR_ACCELERATION].
 */
class ImuTracker(
    private val context: Context,
    private val onHeadingUpdated: (cartesianHeadingRad: Float, clockwiseDeg: Float) -> Unit,
    private val onStepDetected: (cartesianHeadingRad: Float) -> Unit
) : SensorEventListener {

    companion object {
        const val HEADING_EMA_ALPHA = 0.18f
        const val TILT_REMAP_DEG = 40f
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gameRotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val stepDetectorSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val linearAccelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rawAccelSensor: Sensor? = if (linearAccelSensor == null) {
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    } else {
        null
    }

    private var active = false
    private var initialYawReferenceRad: Float? = null
    private var filterInitialized = false
    private var smoothedSin = 0f
    private var smoothedCos = 1f
    private var currentCartesianHeadingRad = 0f

    // Step detection state
    private var lastHardwareStepMs = 0L
    private var lastEmittedStepMs = 0L

    // Linear acceleration peak detector state
    private var filteredDynamicMag = 0f
    private var prevFilteredMag = 0f
    private var rising = false
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 9.81f

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val flatOrientation = FloatArray(3)
    private val uprightOrientation = FloatArray(3)

    fun start() {
        if (active) return
        val sm = sensorManager ?: return
        active = true

        gameRotationSensor?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        if (stepDetectorSensor != null && PermissionHelper.hasActivityRecognitionPermission(context)) {
            sm.registerListener(this, stepDetectorSensor, SensorManager.SENSOR_DELAY_FASTEST)
        }

        val fallbackSensor = linearAccelSensor ?: rawAccelSensor
        fallbackSensor?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        if (!active) return
        active = false
        sensorManager?.unregisterListener(this)
    }

    fun recalibrateForwardHeading() {
        initialYawReferenceRad = null
        filterInitialized = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return

        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> handleRotationVector(event)

            Sensor.TYPE_STEP_DETECTOR -> {
                if (event.values.isNotEmpty() && event.values[0] >= 1.0f) {
                    val nowMs = System.currentTimeMillis()
                    lastHardwareStepMs = nowMs
                    if (nowMs - lastEmittedStepMs >= 280L) {
                        lastEmittedStepMs = nowMs
                        onStepDetected(currentCartesianHeadingRad)
                    }
                }
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]
                val mag = hypot(hypot(ax.toDouble(), ay.toDouble()), az.toDouble()).toFloat()
                processFallbackAccelerationMagnitude(mag)
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val alpha = 0.85f
                gravityX = alpha * gravityX + (1f - alpha) * event.values[0]
                gravityY = alpha * gravityY + (1f - alpha) * event.values[1]
                gravityZ = alpha * gravityZ + (1f - alpha) * event.values[2]
                val lx = event.values[0] - gravityX
                val ly = event.values[1] - gravityY
                val lz = event.values[2] - gravityZ
                val mag = hypot(hypot(lx.toDouble(), ly.toDouble()), lz.toDouble()).toFloat()
                processFallbackAccelerationMagnitude(mag)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleRotationVector(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)

        // Row 2 of rotationMatrix `(R[6], R[7], R[8])` is the unit World-Up (gravity) vector in device coords.
        // R[8] == +1 -> flat face-up (0 deg); R[8] == 0 -> vertical (90 deg); R[8] < 0 -> tilted past vertical.
        val upZ = rotationMatrix[8].coerceIn(-1f, 1f)
        val tiltDeg = Math.toDegrees(acos(upZ.toDouble())).toFloat()

        // Compute flat orientation and upright remapped orientation (AXIS_X, AXIS_Z) when tilted > 40 deg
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
            // Fallback horizontal projection of -Z_device if remap fails
            val uprightYaw = if (remapOk) {
                SensorManager.getOrientation(remappedMatrix, uprightOrientation)
                uprightOrientation[0]
            } else {
                atan2(-rotationMatrix[2], -rotationMatrix[5])
            }

            // When phone top edge tilts downward away from user (R[7] < -0.25f), invert upright normal
            val adjustedUprightYaw = if (rotationMatrix[7] < -0.25f) {
                wrapRad(uprightYaw + PI.toFloat())
            } else {
                uprightYaw
            }

            if (tiltDeg >= 45f) {
                adjustedUprightYaw
            } else {
                // Smooth 35..45 deg circular transition centered at 40 deg
                SensorManager.getOrientation(rotationMatrix, flatOrientation)
                val flatYaw = flatOrientation[0]
                val blend = ((tiltDeg - 35f) / 10f).coerceIn(0f, 1f)
                val bx = (1f - blend) * cos(flatYaw) + blend * cos(adjustedUprightYaw)
                val by = (1f - blend) * sin(flatYaw) + blend * sin(adjustedUprightYaw)
                atan2(by, bx)
            }
        }

        val ref = initialYawReferenceRad ?: rawClockwiseYaw.also { initialYawReferenceRad = it }
        val relClockwiseYaw = wrapRad(rawClockwiseYaw - ref)

        // Circular low-pass EMA filter on sin/cos (alpha = 0.18f)
        val targetSin = sin(relClockwiseYaw)
        val targetCos = cos(relClockwiseYaw)
        if (!filterInitialized) {
            smoothedSin = targetSin
            smoothedCos = targetCos
            filterInitialized = true
        } else {
            smoothedSin = (1f - HEADING_EMA_ALPHA) * smoothedSin + HEADING_EMA_ALPHA * targetSin
            smoothedCos = (1f - HEADING_EMA_ALPHA) * smoothedCos + HEADING_EMA_ALPHA * targetCos
        }
        val smoothClockwiseRad = atan2(smoothedSin, smoothedCos)

        currentCartesianHeadingRad = wrapRad(-smoothClockwiseRad)

        var deg = Math.toDegrees(smoothClockwiseRad.toDouble()).toFloat() % 360f
        if (deg < 0f) deg += 360f

        onHeadingUpdated(currentCartesianHeadingRad, deg)
    }

    private fun processFallbackAccelerationMagnitude(dynamicMagnitudeMs2: Float) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastHardwareStepMs < 2_000L) return

        val smoothAlpha = 0.26f
        filteredDynamicMag = (1f - smoothAlpha) * filteredDynamicMag + smoothAlpha * dynamicMagnitudeMs2

        val stepThresholdMs2 = 1.55f
        val minStepIntervalMs = 360L

        if (filteredDynamicMag > prevFilteredMag) {
            rising = true
        } else if (rising && prevFilteredMag >= stepThresholdMs2) {
            rising = false
            if (nowMs - lastEmittedStepMs >= minStepIntervalMs) {
                lastEmittedStepMs = nowMs
                onStepDetected(currentCartesianHeadingRad)
            }
        }
        prevFilteredMag = filteredDynamicMag
    }

    private fun wrapRad(rad: Float): Float {
        val twoPi = (2.0 * PI).toFloat()
        var a = rad % twoPi
        if (a <= -PI.toFloat()) a += twoPi
        if (a > PI.toFloat()) a -= twoPi
        return a
    }
}
