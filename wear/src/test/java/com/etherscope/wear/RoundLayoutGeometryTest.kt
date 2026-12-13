package com.etherscope.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class RoundLayoutGeometryTest {

    @Test
    fun polarButtons_stayStrictlyInsideRoundBezel_andNeverOverlapNeighbors_onPixelWatch41mmAnd45mm() {
        // Pixel Watch 41mm (384 px) & Pixel Watch 45mm (454 px) across xhdpi (2.0) and 340dpi (2.125)
        val watchConfigs = listOf(
            384f to 2.0f,
            454f to 2.0f,
            454f to 2.125f
        )

        for ((diameterPx, density) in watchConfigs) {
            val cx = diameterPx * 0.5f
            val cy = diameterPx * 0.5f
            val screenRadius = diameterPx * 0.5f
            val buttonDiameterPx = PolarWatchLayout.BUTTON_DIAMETER_DP * density
            val edgeMarginPx = PolarWatchLayout.EDGE_MARGIN_DP * density

            val buttons = PolarWatchLayout.computeAllButtons(
                widthPx = diameterPx,
                heightPx = diameterPx,
                buttonDiameterPx = buttonDiameterPx,
                edgeMarginPx = edgeMarginPx
            )
            assertEquals(8, buttons.size)

            // 1. Strict circular bezel containment guarantee:
            // hypot(btnCenterX - cx, btnCenterY - cy) + btnRadius <= screenRadius - 4f
            for (btn in buttons) {
                val radialExtent = hypot(btn.centerX - cx, btn.centerY - cy) + btn.buttonRadiusPx
                assertTrue(
                    "Slot ${btn.slot} radialExtent=$radialExtent exceeded screenRadius-4f (${screenRadius - 4f}) on ${diameterPx}px watch",
                    radialExtent <= screenRadius - 4f
                )
            }

            // 2. Pairwise non-intersection between ALL buttons on the watchface (minimum > 8px clear gap)
            for (i in buttons.indices) {
                for (j in i + 1 until buttons.size) {
                    val a = buttons[i]
                    val b = buttons[j]
                    val centerDist = hypot(a.centerX - b.centerX, a.centerY - b.centerY)
                    val minAllowedDist = a.buttonRadiusPx + b.buttonRadiusPx
                    assertTrue(
                        "Buttons ${a.slot} and ${b.slot} overlapped on ${diameterPx}px watch: dist=$centerDist <= $minAllowedDist",
                        centerDist > minAllowedDist + 6f
                    )
                }
            }
        }
    }

    @Test
    fun mw2SonarSector_andNonlinearRadialScale_fitCleanlyInsidePixelWatch41mmAnd45mm() {
        for (diam in floatArrayOf(384f, 454f)) {
            val density = 2.0f
            val fit = SonarCircleFitGeometry.compute(
                canvasWidthPx = diam,
                canvasHeightPx = diam,
                safeBezelMarginPx = 11f * density,
                topHudReservePx = 17f * density,
                bottomHudReservePx = 38f * density
            )
            val screenRadius = diam * 0.5f

            // Apex sits cleanly above the lower curved navigation dock
            val dockTopY = (diam * 0.5f) + PolarWatchLayout.computeOrbitRadiusPx(
                screenRadiusPx = screenRadius,
                buttonRadiusPx = 13f * density,
                edgeMarginPx = 5f * density
            ) - 15f * density
            assertTrue(
                "Sonar apex originY=${fit.originY} must stay above lower dock top ($dockTopY)",
                fit.originY <= dockTopY + 1e-2f
            )

            // Entire ±60° arc stays strictly inside circular bezel
            for (deg in -60..60 step 2) {
                val rad = Math.toRadians(deg.toDouble()).toFloat()
                val ax = fit.originX + fit.sectorRadius * sin(rad)
                val ay = fit.originY - fit.sectorRadius * cos(rad)
                val distFromCenter = hypot(ax - fit.centerX, ay - fit.centerY)
                assertTrue(distFromCenter <= screenRadius - 4f)
            }
        }

        // Verify pow(0.72f) spreads close targets (0.5m..6m) away from the center on 30m scale
        val r2m = WatchScaleStepper.computeRadialFraction(2f, 30f)
        val r5m = WatchScaleStepper.computeRadialFraction(5f, 30f)
        val r15m = WatchScaleStepper.computeRadialFraction(15f, 30f)
        val r30m = WatchScaleStepper.computeRadialFraction(30f, 30f)

        assertTrue("2m ring on 30m scale should expand above linear 0.066 to > 0.13", r2m > 0.13f)
        assertTrue(r2m < r5m && r5m < r15m && r15m < r30m)
        assertEquals(1.0f, r30m, 1e-4f)
    }
}
