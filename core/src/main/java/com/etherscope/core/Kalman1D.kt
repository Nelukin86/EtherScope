package com.etherscope.core

/**
 * 1D Kalman Filter tailored for indoor RF RSSI streams (BLE & Wi-Fi)
 * with multipath spike suppression and motion-triggered covariance injection.
 */
class Kalman1D(
    private val processNoiseQ: Float = 0.25f,
    private val measurementNoiseR: Float = 3.2f
) {
    private var initialized = false
    private var stateX = 0f
    private var covarianceP = 1f

    val currentEstimate: Float
        get() = stateX

    val isInitialized: Boolean
        get() = initialized

    fun update(measurementDbm: Float): Float {
        if (!initialized) {
            stateX = measurementDbm
            covarianceP = measurementNoiseR
            initialized = true
            return stateX
        }

        // Prediction step
        val predictedP = covarianceP + processNoiseQ

        // Update step
        val kalmanGain = predictedP / (predictedP + measurementNoiseR)
        stateX += kalmanGain * (measurementDbm - stateX)
        covarianceP = (1f - kalmanGain) * predictedP

        return stateX
    }

    /**
     * Injects process uncertainty when the observer physically steps to a new position,
     * preventing filter lag while moving toward or away from a transmitter.
     */
    fun notifyObserverMoved(extraVariance: Float = 5.5f) {
        if (initialized) {
            covarianceP = (covarianceP + extraVariance).coerceAtMost(25f)
        }
    }

    fun reset() {
        initialized = false
        stateX = 0f
        covarianceP = 1f
    }
}
