package com.etherscope.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RotaryScaleStepperTest {

    @Test
    fun rapidInertialFlick_15EventsOf25PxIn60Ms_stepsStrictlyOnceFrom2mTo5m_neverSkipsTo30m() {
        // 56.dp at Pixel Watch 2.0x density = 112f px
        val controller = RotaryStepController(
            stepThresholdPx = 112f,
            pauseResetMs = 350L,
            stepCooldownMs = 200L
        )

        var currentScale = 2f
        var stepClicks = 0
        val startMs = 1_000L

        // 15 rapid events of +25f px within 60 ms (4 ms apart -> 375 px total inertial flick!)
        for (i in 0 until 15) {
            val tMs = startMs + i * 4L
            val res = controller.onRotaryScroll(
                currentScaleM = currentScale,
                verticalScrollPixels = 25f,
                nowUptimeMs = tMs
            )
            currentScale = res.newScaleM
            if (res.didStep) stepClicks++
        }

        assertEquals("Rapid flick from 2m must land strictly on 5m (1 step)", 5f, currentScale, 0.001f)
        assertEquals("Must emit exactly 1 tactile tick for the burst", 1, stepClicks)
        assertEquals(0f, controller.accumulatorPx, 0.001f)
    }

    @Test
    fun deliberateDetentTurns_spaced250MsApart_traverseAllScalesForwardAndBackward() {
        val controller = RotaryStepController(
            stepThresholdPx = 112f,
            pauseResetMs = 350L,
            stepCooldownMs = 200L
        )

        var scale = 2f
        var nowMs = 5_000L

        fun performSingleDetentGesture(scrollPerEventPx: Float): Float {
            // 5 events of +/-28f px = +/-140f px (>= 112f threshold) over 32 ms
            for (k in 0 until 5) {
                val res = controller.onRotaryScroll(scale, scrollPerEventPx, nowMs + k * 8L)
                scale = res.newScaleM
            }
            nowMs += 32L
            return scale
        }

        // Forward: 2m -> 5m -> 15m -> 30m with 250 ms between turns
        assertEquals(5f, performSingleDetentGesture(+28f), 0.001f)
        nowMs += 250L
        assertEquals(15f, performSingleDetentGesture(+28f), 0.001f)
        nowMs += 250L
        assertEquals(30f, performSingleDetentGesture(+28f), 0.001f)

        // Reverse: 30m -> 15m -> 5m -> 2m with 250 ms between turns
        nowMs += 250L
        assertEquals(15f, performSingleDetentGesture(-28f), 0.001f)
        nowMs += 250L
        assertEquals(5f, performSingleDetentGesture(-28f), 0.001f)
        nowMs += 250L
        assertEquals(2f, performSingleDetentGesture(-28f), 0.001f)
    }

    @Test
    fun directionReversal_andPauseOver350Ms_resetAccumulatorCleanly() {
        val controller = RotaryStepController(stepThresholdPx = 112f)

        // Accumulate +90 px (< 112), then reverse direction with -20 px -> accumulator resets to -20 px
        controller.onRotaryScroll(15f, +90f, 1_000L)
        assertTrue(controller.accumulatorPx > 80f)
        val reversed = controller.onRotaryScroll(15f, -20f, 1_050L)
        assertFalse(reversed.didStep)
        assertEquals(-20f, controller.accumulatorPx, 0.01f)

        // Pause > 350 ms resets partial accumulator so stale micro-touches never add up later
        controller.onRotaryScroll(15f, -70f, 1_100L) // acc = -90
        val afterPause = controller.onRotaryScroll(15f, -30f, 1_600L) // 500 ms later -> resets to -30
        assertFalse(afterPause.didStep)
        assertEquals(-30f, controller.accumulatorPx, 0.01f)
    }
}
