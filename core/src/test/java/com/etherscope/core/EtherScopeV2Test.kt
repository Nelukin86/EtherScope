package com.etherscope.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class EtherScopeV2Test {

    @Before
    fun resetParserState() {
        OpenDroneIdParser.clearSessions()
    }

    @Test
    fun openDroneIdParser_decodes0xFFFA_droneLatLonAlt_andPilotCoordinates() {
        val refLat = 55.755800
        val refLon = 37.617300
        val refAltM = 150.0f

        val droneLat = 55.756250   // ~50.1 m North
        val droneLon = 37.618100   // ~50.1 m East
        val droneGeoAltM = 192.5f
        val droneAglM = 42.5f
        val pilotLat = 55.755500
        val pilotLon = 37.616900

        val serviceDataWithUuid = OpenDroneIdParser.encodeBleMessagePackServiceData(
            serialNumber = "DJI-MAVIC3E-901",
            uaType = 2,
            droneLatDeg = droneLat,
            droneLonDeg = droneLon,
            geodeticAltM = droneGeoAltM,
            heightAglM = droneAglM,
            speedMps = 8.5f,
            trackDeg = 215f,
            operatorLatDeg = pilotLat,
            operatorLonDeg = pilotLon,
            msgCounter = 7
        )

        // Wrap into full BLE AD Structure: [length][0x16 Service Data][FA FF 0D ...]
        val adFrame = ByteArray(2 + serviceDataWithUuid.size)
        adFrame[0] = (1 + serviceDataWithUuid.size).toByte()
        adFrame[1] = 0x16.toByte()
        System.arraycopy(serviceDataWithUuid, 0, adFrame, 2, serviceDataWithUuid.size)

        val parsedBle = BleFrameParser.parse(adFrame, "60:60:1F:AA:BB:01")
        assertEquals(EcosystemType.OPEN_DRONE_ID, parsedBle.ecosystem)
        val odid = parsedBle.openDroneFrame
        assertNotNull("Expected decoded Open Drone ID frame", odid)
        assertEquals("DJI-MAVIC3E-901", odid!!.serialId)
        assertEquals(droneLat, odid.droneLatDeg!!, 1e-5)
        assertEquals(droneLon, odid.droneLonDeg!!, 1e-5)
        assertEquals(droneAglM, odid.heightAglM!!, 0.6f)
        assertEquals(8.5f, odid.groundSpeedMps, 0.3f)
        assertEquals(215f, odid.trackHeadingDeg, 1.0f)
        assertEquals(pilotLat, odid.operatorLatDeg!!, 1e-5)
        assertEquals(pilotLon, odid.operatorLonDeg!!, 1e-5)

        // Feed into SpatialEngine and verify local 3D ENU coordinates for UAV + Pilot
        val engine = SpatialEngine(random = Random(101))
        engine.setObserverGeoReference(refLat, refLon, refAltM)
        val target = engine.ingestBleAdvertisement(
            macAddress = "60:60:1F:AA:BB:01",
            rssiDbm = -68,
            scanRecordBytes = adFrame,
            nowMs = 1_000L
        )

        assertTrue("Open Drone ID target should be converged immediately", target.isAzimuthConverged)
        assertTrue("UAV North (+X) should be ~50 m, got ${target.estX}", target.estX in 46f..54f)
        assertTrue("UAV East (-Y) should be ~-50 m, got ${target.estY}", target.estY in -54f..-46f)
        assertEquals(droneAglM, target.estZ, 1.0f)
        assertEquals(ElevationTier.CEILING_HIGH, target.elevationTier)
        assertNotNull("Pilot local X should be projected", target.droneTelemetry?.pilotLocalX)
        assertNotNull("Pilot local Y should be projected", target.droneTelemetry?.pilotLocalY)
        assertTrue((target.droneTelemetry?.pilotDistanceM ?: 0f) > 25f)
    }

    @Test
    fun dualBandWallAnalyzer_distinguishesLosFromConcreteWall_andScalesAdaptivePathLossN() {
        // 1. Line-of-Sight co-located dual-band router: 2.4 GHz = -48 dBm, 5 GHz = -54.2 dBm
        // Free-space Friis delta is 6.6 dB -> excess high-band loss = (6.2 - 6.6) = -0.4 dB (< 2.5 dB -> LOS)
        val losCandidates = listOf(
            DualBandWallAnalyzer.ApCandidate(
                id = "wifi-AA:BB:CC:11:22:10",
                bssid = "AA:BB:CC:11:22:10",
                ssid = "LabRouter_2.4G",
                band = RadioBand.WIFI_24,
                rssiDbm = -48.0f
            ),
            DualBandWallAnalyzer.ApCandidate(
                id = "wifi-AA:BB:CC:11:22:11",
                bssid = "AA:BB:CC:11:22:11",
                ssid = "LabRouter_5G",
                band = RadioBand.WIFI_5,
                rssiDbm = -54.2f
            )
        )
        val losMap = DualBandWallAnalyzer.analyzeTargets(losCandidates)
        val losRes = losMap["wifi-AA:BB:CC:11:22:10"]
        assertNotNull(losRes)
        assertEquals(WallObstacleType.LOS, losRes!!.obstacleType)
        assertTrue("LOS adaptive n should be near 2.0..2.15, got ${losRes.adaptivePathLossN}", losRes.adaptivePathLossN <= 2.16f)

        // 2. Multi-concrete wall scenario: 2.4 GHz = -59 dBm, 5 GHz = -81.5 dBm
        // Raw delta = 22.5 dB, minus 6.6 dB Friis = +15.9 dB excess wall loss (> 13 dB -> MULTI_CONCRETE_WALLS)
        val engine = SpatialEngine(random = Random(202))
        engine.ingestWifiScan(
            bssid = "50:C7:BF:88:10:01",
            ssid = "BunkerNet_2.4G",
            rssiDbm = -59,
            band = RadioBand.WIFI_24,
            channelInfo = "Ch 6 (20 MHz)",
            is80211mcResponder = false,
            nowMs = 1_000L
        )
        val wallTarget5G = engine.ingestWifiScan(
            bssid = "50:C7:BF:88:10:02",
            ssid = "BunkerNet_5G",
            rssiDbm = -82,
            band = RadioBand.WIFI_5,
            channelInfo = "Ch 44 (80 MHz)",
            is80211mcResponder = false,
            nowMs = 1_050L
        )

        assertEquals(WallObstacleType.MULTI_CONCRETE_WALLS, wallTarget5G.wallObstacle)
        assertTrue(
            "Concrete wall adaptivePathLossN should scale >= 3.4, got ${wallTarget5G.adaptivePathLossN}",
            (wallTarget5G.adaptivePathLossN ?: 0f) >= 3.40f
        )
    }

    @Test
    fun spatialEngine3D_convergesAlongVerticalZAxis_andClassifiesElevationTier() {
        val engine = SpatialEngine(
            initialPathLossN = 2.2f,
            particleCount = 300,
            random = Random(303)
        )

        val trueX = 1.8f
        val trueY = 0.2f
        val trueCeilingZ = 1.35f // High on ceiling (+1.35m above initial phone level)

        // Sweep observer across a 3D trajectory (horizontal + vertical aperture)
        val poses = listOf(
            Triple(0.0f, 0.0f, -0.45f),
            Triple(0.5f, -0.4f, 0.0f),
            Triple(0.9f, 0.4f, 0.55f),
            Triple(0.2f, 0.8f, 0.85f),
            Triple(-0.3f, 0.3f, 0.35f),
            Triple(0.0f, 0.0f, 0.0f)
        )

        var latestState: TargetState? = null
        var nowMs = 1_000L
        for ((ux, uy, uz) in poses) {
            engine.updatePose6DoF(x = ux, y = uy, z = uz)
            val dx = trueX - ux
            val dy = trueY - uy
            val dz = trueCeilingZ - uz
            val trueDist3D = sqrt(dx * dx + dy * dy + dz * dz)

            repeat(3) {
                nowMs += 120L
                latestState = engine.ingestWifiScan(
                    bssid = "AC:23:3F:55:66:77",
                    ssid = "CeilingSmokeSensor_AP",
                    rssiDbm = -52,
                    band = RadioBand.WIFI_5,
                    channelInfo = "Ch 36 (80 MHz)",
                    is80211mcResponder = true,
                    nowMs = nowMs,
                    rttDistanceM = trueDist3D,
                    rttStdDevM = 0.22f
                )
            }
        }

        val resolved = latestState!!
        assertTrue("Expected 3D target convergence", resolved.isAzimuthConverged)
        assertTrue(
            "Expected estZ to converge into upper tier (> +0.75m), got ${resolved.estZ}",
            resolved.estZ > 0.75f
        )
        assertEquals(ElevationTier.CEILING_HIGH, resolved.elevationTier)
        assertTrue("Expected positive elevation angle, got ${resolved.elevationDeg}", resolved.elevationDeg > 18f)
    }

    @Test
    fun acousticDsp_gccPhatRecovers10SampleStereoDelay_andComputesArrivalAngle() {
        val sampleRate = 48_000
        val micBaselineM = 0.155
        val trueDelaySamples = 10
        val totalLen = AcousticDsp.FRAME_SAMPLES + 32

        // Broadband + 19.2 kHz ultrasonic composite signal so phase correlation is sharp and unambiguous
        val source = FloatArray(totalLen)
        val rng = Random(404)
        for (n in 0 until totalLen) {
            val t = n.toDouble() / sampleRate.toDouble()
            val chirp = 0.45 * sin(2.0 * PI * (1800.0 * t + 4200.0 * t * t * 20.0))
            val harmonic = 0.25 * cos(2.0 * PI * 3450.0 * t)
            val ultrasonic = 0.35 * sin(2.0 * PI * 19_200.0 * t)
            val microTexture = (rng.nextDouble() - 0.5) * 0.08
            source[n] = (chirp + harmonic + ultrasonic + microTexture).toFloat()
        }

        val left = FloatArray(AcousticDsp.FRAME_SAMPLES)
        val right = FloatArray(AcousticDsp.FRAME_SAMPLES)
        val offsetBase = 16
        for (i in 0 until AcousticDsp.FRAME_SAMPLES) {
            left[i] = source[offsetBase + i]
            // Wavefront arrives at Left first, then Right 10 samples later: right[i] = left[i - 10]
            right[i] = source[offsetBase + i - trueDelaySamples]
        }

        val analysis = AcousticDsp.analyzeStereoFrame(
            leftPcm = left,
            rightPcm = right,
            sampleRateHz = sampleRate,
            micBaselineM = micBaselineM
        )

        assertTrue("Expected ultrasonic beacon at 19.2 kHz to be detected", analysis.isUltrasonicDetected)
        assertTrue(
            "Expected ultrasonic peak near 19.2 kHz, got ${analysis.ultrasonicPeakFreqHz}",
            analysis.ultrasonicPeakFreqHz in 18_950f..19_450f
        )
        assertEquals(
            "GCC-PHAT should recover +10 sample delay",
            trueDelaySamples.toFloat(),
            analysis.tdoaDelaySamples,
            0.30f
        )

        val expectedAngleRad = asin((trueDelaySamples.toDouble() / sampleRate.toDouble()) * 343.0 / micBaselineM).toFloat()
        val expectedAngleDeg = Math.toDegrees(expectedAngleRad.toDouble()).toFloat()
        assertEquals(expectedAngleDeg, analysis.arrivalAngleDeg, 1.5f)
    }

    @Test
    fun spatialEngine_twoRxCooperativeAnchor_acceleratesParticleCloudCompression() {
        val targetX = 2.6f
        val targetY = 2.2f
        val targetZ = 0.0f
        val txPower1m = -59
        val pathLossN = 2.4f

        fun idealRssiAt(rxX: Float, rxY: Float, rxZ: Float): Int {
            val d = sqrt(
                (targetX - rxX) * (targetX - rxX) +
                    (targetY - rxY) * (targetY - rxY) +
                    (targetZ - rxZ) * (targetZ - rxZ)
            ).coerceAtLeast(0.25f)
            return (txPower1m - 10.0 * pathLossN * log10(d.toDouble())).toInt()
        }

        val blePayload = byteArrayOf(0x02, 0x01, 0x06, 0x05, 0x09, 'T'.code.toByte(), 'A'.code.toByte(), 'G'.code.toByte(), '1'.code.toByte())
        val mac = "DE:AD:BE:EF:12:34"

        // Engine A: Single smartphone standing at (2.8m, 0m, 0m) WITHOUT stationary Anchor and 0 steps walked
        val singleRxEngine = SpatialEngine(initialPathLossN = pathLossN, random = Random(505))
        singleRxEngine.updatePose6DoF(x = 2.8f, y = 0.0f, z = 0.0f)

        // Engine B: Cooperative 2-RX mode — Anchor dropped at (0m, 0m, 0m), phone at (2.8m, 0m, 0m)
        val dualRxEngine = SpatialEngine(initialPathLossN = pathLossN, random = Random(505))
        dualRxEngine.updatePose6DoF(x = 0.0f, y = 0.0f, z = 0.0f)
        dualRxEngine.dropAnchorAtObserver() // Anchor at (0, 0, 0)
        dualRxEngine.updatePose6DoF(x = 2.8f, y = 0.0f, z = 0.0f)

        val phoneRssi = idealRssiAt(2.8f, 0.0f, 0.0f)
        val anchorRssi = idealRssiAt(0.0f, 0.0f, 0.0f)

        var singleState: TargetState? = null
        var dualState: TargetState? = null
        var nowMs = 1_000L

        repeat(6) {
            nowMs += 250L
            singleState = singleRxEngine.ingestBleAdvertisement(
                macAddress = mac,
                rssiDbm = phoneRssi,
                scanRecordBytes = blePayload,
                nowMs = nowMs,
                overrideReferenceTxPower1m = txPower1m
            )

            dualRxEngine.ingestBleAdvertisement(
                macAddress = mac,
                rssiDbm = phoneRssi,
                scanRecordBytes = blePayload,
                nowMs = nowMs,
                overrideReferenceTxPower1m = txPower1m
            )
            dualState = dualRxEngine.ingestAnchorTelemetry(
                macOrBssid = mac,
                rssiDbm = anchorRssi,
                freqMhz = 2440,
                nowMs = nowMs
            )
        }

        val s1 = singleState!!
        val s2 = dualState!!

        assertTrue(
            "2-RX Cooperative Anchor must compress particle uncertainty vs single stationary RX " +
                "(single=${s1.confidenceRadiusM} m, dual=${s2.confidenceRadiusM} m)",
            s2.confidenceRadiusM < s1.confidenceRadiusM * 0.72f
        )
        assertNotNull("Anchor distance should be recorded on TargetState", s2.anchorDistanceM)
    }

    @Test
    fun spatialEngine_benchmark80SimultaneousTargets_500PacketsUnder150Ms() {
        val macPool = Array(80) { idx ->
            "00:1A:2B:33:%02X:%02X".format((idx ushr 4) and 0xFF, idx and 0xFF)
        }
        val bleFrames = Array(60) { idx ->
            val nameBytes = "BLE_Node_%02d".format(idx).encodeToByteArray()
            byteArrayOf(
                0x02, 0x01, 0x06,
                0x02, 0x0A, (-59).toByte(),
                (1 + nameBytes.size).toByte(), 0x09
            ) + nameBytes
        }

        // JIT warm-up across both BLE and Wi-Fi ingestion, resampling, PDR step, and UI snapshot
        val warmup = SpatialEngine(particleCount = 300, random = Random(1))
        var warmClockMs = 500L
        for (pktIdx in 0 until 160) {
            val targetIdx = pktIdx % 80
            warmClockMs += 15L
            val rssi = -56 - (targetIdx % 26)
            if (targetIdx < 60) {
                warmup.ingestBleFast(macPool[targetIdx], rssi, bleFrames[targetIdx], warmClockMs)
            } else {
                warmup.ingestWifiFast(
                    bssid = macPool[targetIdx],
                    ssid = "WarmAP_${targetIdx / 2}_${if (targetIdx % 2 == 0) "2.4G" else "5G"}",
                    rssiDbm = rssi,
                    band = if (targetIdx % 2 == 0) RadioBand.WIFI_24 else RadioBand.WIFI_5,
                    channelInfo = "Ch 36",
                    is80211mcResponder = false,
                    nowMs = warmClockMs
                )
            }
            if (pktIdx == 80) {
                warmup.onStep(headingRad = 0.2f, stepLengthM = 0.72f)
            }
        }
        warmup.snapshotUiItems(warmClockMs)

        // Timed benchmark: 80 concurrent targets (24,000 3D particles), 500 consecutive RF packets + UI snapshot
        val engine = SpatialEngine(particleCount = 300, random = Random(909))
        var clockMs = 1_000L

        val startNanos = System.nanoTime()
        for (pktIdx in 0 until 500) {
            val targetIdx = pktIdx % 80
            clockMs += 15L
            val rssi = -56 - (targetIdx % 26)
            if (targetIdx < 60) {
                engine.ingestBleFast(
                    macAddress = macPool[targetIdx],
                    rssiDbm = rssi,
                    scanRecordBytes = bleFrames[targetIdx],
                    nowMs = clockMs
                )
            } else {
                engine.ingestWifiFast(
                    bssid = macPool[targetIdx],
                    ssid = "DenseAP_${targetIdx / 2}_${if (targetIdx % 2 == 0) "2.4G" else "5G"}",
                    rssiDbm = rssi,
                    band = if (targetIdx % 2 == 0) RadioBand.WIFI_24 else RadioBand.WIFI_5,
                    channelInfo = "Ch 36",
                    is80211mcResponder = false,
                    nowMs = clockMs
                )
            }
            if (pktIdx == 250) {
                engine.onStep(headingRad = 0.2f, stepLengthM = 0.72f)
            }
        }
        val uiSnapshot = engine.snapshotUiItems(clockMs)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

        val isCi = System.getenv("CI").equals("true", ignoreCase = true)
        val maxAllowedMs = if (isCi) 1500.0 else 150.0

        assertEquals(80, uiSnapshot.size)
        assertTrue(
            "Expected 80 targets x 500 packets + UI snapshot in < ${maxAllowedMs.toInt()} ms (CI=$isCi), took ${"%.2f".format(elapsedMs)} ms",
            elapsedMs < maxAllowedMs
        )
    }

    @Test
    fun watchStandaloneProfile_200ParticleSoAConverges_andMonoFftDetectsUltrasonicAndPiezo() {
        val watchEngine = SpatialEngine(
            initialPathLossN = 2.4f,
            particleCount = SpatialEngine.WATCH_PARTICLES_PER_TARGET,
            random = Random(77L)
        )
        assertEquals(200, watchEngine.particleCount)

        val trueX = 3.6f
        val trueY = 2.8f
        var nowMs = 1_000L
        fun idealRssi(ox: Float, oy: Float): Float {
            val d = kotlin.math.hypot(trueX - ox, trueY - oy).coerceAtLeast(0.2f)
            return (-59.0 - 24.0 * kotlin.math.log10(d.toDouble())).toFloat()
        }

        watchEngine.ingestDirectRssi("watch-tag", idealRssi(0f, 0f), -59, nowMs)
        for (step in 1..6) {
            val heading = if (step <= 3) 0.0f else 0.9f
            val pose = watchEngine.onStep(headingRad = heading, stepLengthM = 0.72f)
            repeat(4) {
                nowMs += 150L
                watchEngine.ingestDirectRssi("watch-tag", idealRssi(pose.x, pose.y), -59, nowMs)
            }
        }

        val packed = watchEngine.exportPackedParticles("watch-tag", maxPreview = 250)
        assertEquals(200, packed.count)
        val est = watchEngine.getTarget("watch-tag", nowMs)!!
        val posErr = kotlin.math.hypot(est.estX - trueX, est.estY - trueY)
        assertTrue("Expected watch 200-particle SoA error < 1.35 m, got $posErr", posErr < 1.35f)

        // Verify mono 48 kHz 1024-pt FFT ultrasonic (19.5 kHz) + piezo (3.4 kHz) detection
        val sr = 48_000
        val monoFrame = FloatArray(1024) { n ->
            val t = n.toDouble() / sr.toDouble()
            (0.45 * sin(2.0 * PI * 19_500.0 * t) + 0.35 * sin(2.0 * PI * 3_400.0 * t)).toFloat()
        }
        val monoRes = AcousticDsp.analyzeMonoFrame(monoFrame, sr)
        assertTrue(monoRes.isUltrasonicDetected)
        assertEquals(19_500f, monoRes.ultrasonicPeakFreqHz, 120f)
        assertTrue(monoRes.isPiezoBeepDetected)
        assertEquals(3_400f, monoRes.piezoPeakFreqHz, 120f)
    }
}
