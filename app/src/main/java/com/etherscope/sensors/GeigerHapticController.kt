package com.etherscope.sensors

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos

/**
 * Tactile Geiger Counter controller generating crisp haptic clicks via [VibrationEffect].
 * Pulse rate scales smoothly from 1.0 Hz at far distance (>= 12 m) up to 10.0 Hz at point-blank range (<= 0.4 m).
 */
class GeigerHapticController(
    context: Context,
    private val scope: CoroutineScope
) {
    private val vibrator: Vibrator? = run {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    }

    @Volatile
    private var currentDistanceM: Float = 10f

    @Volatile
    private var currentRelativeBearingRad: Float = 0f

    private var pulseJob: Job? = null

    val currentRateHz: Float
        get() = distanceToFrequencyHz(currentDistanceM)

    fun start(initialDistanceM: Float, initialBearingRad: Float) {
        currentDistanceM = initialDistanceM
        currentRelativeBearingRad = initialBearingRad
        if (pulseJob?.isActive == true) return

        pulseJob = scope.launch {
            while (isActive) {
                val freqHz = distanceToFrequencyHz(currentDistanceM)
                emitCrispClick(currentDistanceM, currentRelativeBearingRad)
                val intervalMs = (1000.0f / freqHz).toLong().coerceIn(95L, 1000L)
                delay(intervalMs)
            }
        }
    }

    fun updateTargetKinematics(distanceM: Float, relativeBearingRad: Float) {
        currentDistanceM = distanceM
        currentRelativeBearingRad = relativeBearingRad
    }

    fun stop() {
        pulseJob?.cancel()
        pulseJob = null
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
            // Ignore
        }
    }

    /**
     * Subtle micro-tick triggered when the 120-degree Heartbeat Sonar wave crosses the nearest target.
     */
    fun emitSubtleSonarTick() {
        // Yield if continuous Geiger counter clicks are already active
        if (pulseJob?.isActive == true) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        try {
            if (vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f)
                    .compose()
                vib.vibrate(effect)
            } else {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            }
        } catch (_: Exception) {
            // Ignore
        }
    }

    /**
     * Tactile confirmation when toggling Heartbeat Sensor mode via TopAppBar Easter egg.
     */
    fun emitModeToggleConfirm() {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        try {
            vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        } catch (_: Exception) {
            // Ignore
        }
    }

    /**
     * Smoothly maps [0.4 m .. 12.0 m] -> [10.0 Hz .. 1.0 Hz].
     */
    fun distanceToFrequencyHz(distanceM: Float): Float {
        val clamped = distanceM.coerceIn(0.4f, 12.0f)
        val normalizedProximity = 1.0f - ((clamped - 0.4f) / (12.0f - 0.4f))
        // Slight quadratic curve gives sharper tactile resolution in the final 3 meters
        val curved = 0.35f * normalizedProximity + 0.65f * normalizedProximity * normalizedProximity
        return (1.0f + 9.0f * curved).coerceIn(1.0f, 10.0f)
    }

    private fun emitCrispClick(distanceM: Float, relativeBearingRad: Float) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return

        // Boost intensity when user faces toward the target and gets closer
        val alignmentFactor = ((cos(relativeBearingRad) + 1f) * 0.5f).coerceIn(0.25f, 1.0f)
        val proximityFactor = (1.0f - (distanceM / 14.0f)).coerceIn(0.25f, 1.0f)
        val scale = (0.45f * alignmentFactor + 0.55f * proximityFactor).coerceIn(0.25f, 1.0f)

        try {
            val supportsTick = vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
            if (supportsTick) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, scale)
                    .compose()
                vib.vibrate(effect)
            } else if (abs(scale - 1.0f) < 0.2f) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                val amplitude = (scale * 255f).toInt().coerceIn(45, 255)
                vib.vibrate(VibrationEffect.createOneShot(14L, amplitude))
            }
        } catch (_: Exception) {
            // Ignore hardware vibrator quirks
        }
    }
}
