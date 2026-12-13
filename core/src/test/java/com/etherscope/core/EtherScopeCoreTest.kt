package com.etherscope.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.random.Random

class EtherScopeCoreTest {

    @Test
    fun parseAppleContinuity_airTagAndNearbyIphoneAndAirPods() {
        // 1. Real Apple AirTag / FindMy Offline Finding frame (Company ID 0x004C, Subtype 0x12)
        val airTagBytes = byteArrayOf(
            0x02, 0x01, 0x06,
            0x1B, 0xFF.toByte(),
            0x4C, 0x00, // Apple, Inc. (little-endian 0x004C)
            0x12, 0x19, // Subtype 0x12 (AirTag/FindMy), length 25
            0x10,
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(),
            0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
            0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10,
            0x11, 0x12, 0x00
        )

        val parsedAirTag = BleFrameParser.parse(airTagBytes)
        assertEquals(0x004C, parsedAirTag.companyId)
        assertEquals("Apple, Inc.", parsedAirTag.companyName)
        assertEquals(0x12, parsedAirTag.continuitySubType)
        assertEquals(EcosystemType.APPLE_AIRTAG_FINDMY, parsedAirTag.ecosystem)
        assertEquals(2, parsedAirTag.adStructures.size)

        // 2. Real Apple Nearby Info frame (active iPhone / Mac, Subtype 0x10) + TxPower 0x0A
        val nearbyIphoneBytes = byteArrayOf(
            0x02, 0x01, 0x1A,
            0x02, 0x0A, 0x0C, // TxPower = +12 dBm
            0x09, 0xFF.toByte(),
            0x4C, 0x00, // Apple, Inc.
            0x10, 0x05, // Nearby Info (0x10), length 5
            0x4B, 0x1C, 0x89.toByte(), 0x22, 0x04
        )

        val parsedIphone = BleFrameParser.parse(nearbyIphoneBytes)
        assertEquals(0x004C, parsedIphone.companyId)
        assertEquals(12, parsedIphone.txPowerDbm)
        assertEquals(0x10, parsedIphone.continuitySubType)
        assertEquals(EcosystemType.APPLE_NEARBY_DEVICE, parsedIphone.ecosystem)
        assertEquals(3, parsedIphone.adStructures.size)

        // 3. Apple AirPods Proximity Pairing (Subtype 0x07)
        val airPodsBytes = byteArrayOf(
            0x02, 0x01, 0x06,
            0x07, 0xFF.toByte(), 0x4C, 0x00, 0x07, 0x03, 0x01, 0x0E, 0x20
        )
        val parsedAirPods = BleFrameParser.parse(airPodsBytes)
        assertEquals(0x07, parsedAirPods.continuitySubType)
        assertEquals(EcosystemType.APPLE_AIRPODS, parsedAirPods.ecosystem)
    }

    @Test
    fun parseMicrosoftSwiftPair_andGoogleFastPair() {
        // Microsoft Swift Pair frame (Company ID 0x0006, Beacon Type 0x03, SubScenario 0x00 + UTF-8 name)
        val pcName = "Surface-Pro".encodeToByteArray()
        val swiftPairBytes = byteArrayOf(
            0x02, 0x01, 0x06,
            (1 + 4 + pcName.size).toByte(),
            0xFF.toByte(),
            0x06, 0x00, // Microsoft (little-endian 0x0006)
            0x03,       // Swift Pair subtype
            0x00        // Pairing payload scenario
        ) + pcName

        val parsedSwift = BleFrameParser.parse(swiftPairBytes)
        assertEquals(0x0006, parsedSwift.companyId)
        assertEquals("Microsoft", parsedSwift.companyName)
        assertEquals(EcosystemType.MICROSOFT_SWIFT_PAIR, parsedSwift.ecosystem)
        assertEquals("Surface-Pro", parsedSwift.localName)

        // Google Fast Pair frame (Service UUID 0xFE2C + Service Data)
        val fastPairBytes = byteArrayOf(
            0x02, 0x01, 0x06,
            0x03, 0x03, 0x2C, 0xFE.toByte(),
            0x06, 0x16, 0x2C, 0xFE.toByte(), 0x2A, 0x41, 0x9C.toByte()
        )
        val parsedFastPair = BleFrameParser.parse(fastPairBytes)
        assertTrue("0xFE2C" in parsedFastPair.serviceUuids)
        assertEquals(EcosystemType.GOOGLE_FAST_PAIR, parsedFastPair.ecosystem)
    }

    @Test
    fun particleFilter_convergesUnder1Point2Meters_andHalvesConfidenceRadius_in6StepsAlongX() {
        val rng = Random(42L)
        val engine = SpatialEngine(
            initialPathLossN = 2.4f,
            particleCount = 300,
            random = rng
        )

        val trueSourceX = 4.0f
        val trueSourceY = 3.0f
        val txPower1m = -59
        val pathLossN = 2.4f
        val targetId = "emitter-4-3"

        fun idealRssiAt(obsX: Float, obsY: Float): Float {
            val d = hypot(trueSourceX - obsX, trueSourceY - obsY)
            return (txPower1m - 10.0 * pathLossN * log10(d.toDouble())).toFloat()
        }

        // Initial detection at origin (0.0, 0.0) -> particles form a 5.0m ring around observer
        var state = engine.ingestDirectRssi(
            targetId = targetId,
            rssiDbm = idealRssiAt(0f, 0f),
            txPowerDbm = txPower1m,
            nowMs = 1_000L
        )
        val initialConfidenceRadius = state.confidenceRadiusM
        assertTrue(
            "Initial ring confidence radius should reflect ~5m uncertainty, was $initialConfidenceRadius",
            initialConfidenceRadius > 3.5f
        )

        // Observer walks 6 steps along the X corridor (with slight natural pedestrian gait sway so +Y/-Y mirror resolves)
        val stepHeadings = floatArrayOf(0.0f, 0.0f, 0.06f, 0.12f, 0.18f, 0.24f)
        var clockMs = 2_000L

        for (stepIdx in 0 until 6) {
            val pose = engine.onStep(headingRad = stepHeadings[stepIdx], stepLengthM = 0.78f)
            // Simulate 5 low-latency BLE advertisements received at each step position
            repeat(5) {
                clockMs += 150L
                val noisyRssi = idealRssiAt(pose.x, pose.y) + (rng.nextFloat() - 0.5f) * 0.8f
                state = engine.ingestDirectRssi(
                    targetId = targetId,
                    rssiDbm = noisyRssi,
                    txPowerDbm = txPower1m,
                    nowMs = clockMs
                )
            }
        }

        val finalErrorM = hypot(state.estX - trueSourceX, state.estY - trueSourceY)
        val finalConfidenceRadius = state.confidenceRadiusM

        assertTrue(
            "Expected localization error < 1.2m after 6 steps along X, but got ${"%.3f".format(finalErrorM)}m (est=(${state.estX}, ${state.estY}))",
            finalErrorM < 1.2f
        )
        assertTrue(
            "Expected confidenceRadiusM ($finalConfidenceRadius) to drop to <= half of initial ($initialConfidenceRadius)",
            finalConfidenceRadius <= initialConfidenceRadius * 0.5f
        )
    }

    @Test
    fun deviceFingerprinter_mergesRandomizedMacRotationWithoutCloning() {
        val engine = SpatialEngine(random = Random(7L))
        val payload = byteArrayOf(
            0x02, 0x01, 0x1A,
            0x02, 0x0A, 0x0C,
            0x09, 0xFF.toByte(), 0x4C, 0x00, 0x10, 0x05, 0x4B, 0x1C, 0xA2.toByte(), 0x31
        )

        val first = engine.ingestBleAdvertisement(
            macAddress = "5A:10:22:33:44:55",
            rssiDbm = -64,
            scanRecordBytes = payload,
            nowMs = 1_000L
        )
        assertEquals(false, first.macRotated)

        // Device rotates its locally-administered MAC 2 seconds later at nearly identical distance
        val rotated = engine.ingestBleAdvertisement(
            macAddress = "6E:99:88:77:66:55",
            rssiDbm = -65,
            scanRecordBytes = payload,
            nowMs = 3_000L
        )

        assertEquals(first.id, rotated.id)
        assertTrue(rotated.macRotated)
        assertEquals(1, rotated.macRotationCount)
        assertEquals(1, engine.snapshotTargets().size)
    }

    @Test
    fun bodyShadowCalibrator_identifiesSourceBearingAndCompressesParticlesOnSpot() {
        val engine = SpatialEngine(random = Random(99L))
        val targetBearing = (PI / 3.0).toFloat() // 60 degrees
        val initial = engine.ingestDirectRssi("router-1", rssiDbm = -65f, txPowerDbm = -44, nowMs = 100L)

        val calibrator = BodyShadowCalibrator("router-1")
        for (bin in 0 until 36) {
            val heading = Math.toRadians(bin * 10.0 + 5.0).toFloat()
            // Torso attenuates 8 dB when facing away from target (heading == targetBearing + PI)
            val rssi = -62f - 4.0f * (1f - cos(heading - targetBearing))
            calibrator.addSample(heading, rssi)
        }

        val result = calibrator.solve()
        assertNotNull(result)
        val bearingError = kotlin.math.abs(result!!.estimatedBearingRad - targetBearing)
        assertTrue("Expected body-shadow bearing error < 0.25 rad, got $bearingError", bearingError < 0.25f)

        val updated = engine.applyBodyShadowResult(result)
        assertNotNull(updated)
        assertTrue(updated!!.confidenceRadiusM < initial.confidenceRadiusM * 0.6f)
    }

    @Test
    fun vendorLookup_detectsBluetoothCoreSpecRpa6C_andStaticRandomAddresses() {
        // 0x6C = 0110_1100: top bits (0x6C and 0xC0) == 0x40 -> Bluetooth Core Spec RPA,
        // even though IEEE 802 LAA bit 1 (0x02) is 0!
        assertEquals(
            VendorLookup.BleAddressType.RESOLVABLE_PRIVATE,
            VendorLookup.classifyBleAddress("6C:11:22:33:44:55")
        )
        assertEquals(
            VendorLookup.VENDOR_BLE_RPA,
            VendorLookup.describePrivateBleAddress("6C:11:22:33:44:55")
        )

        // 0xDE = 1101_1110: top bits (0xDE and 0xC0) == 0xC0 -> Static Random BLE address
        assertEquals(
            VendorLookup.BleAddressType.STATIC_RANDOM,
            VendorLookup.classifyBleAddress("DE:7F:44:10:9A:03")
        )

        // Known public IEEE OUI must remain PUBLIC_OR_UNKNOWN
        assertEquals(
            VendorLookup.BleAddressType.PUBLIC_OR_UNKNOWN,
            VendorLookup.classifyBleAddress("50:C7:BF:88:19:4A")
        )

        // End-to-end BLE ingestion with generic flags-only frame from 6C:... reports RPA status
        val engine = SpatialEngine(random = Random(11L))
        val target = engine.ingestBleAdvertisement(
            macAddress = "6C:11:22:33:44:55",
            rssiDbm = -70,
            scanRecordBytes = byteArrayOf(0x02, 0x01, 0x06),
            nowMs = 1_000L
        )
        assertEquals(VendorLookup.VENDOR_BLE_RPA, target.vendorName)
    }

    @Test
    fun twoSegmentIndoorPathLoss_preventsDistanceExplosionAbove45MetersAtMinus95Dbm() {
        val engine = SpatialEngine(initialPathLossN = 2.2f, random = Random(21L))

        val wifi24Dist = engine.computeLogDistanceM(rssiFiltered = -95f, txPowerDbm = -40, n = 2.0f)
        val wifi5Dist = engine.computeLogDistanceM(rssiFiltered = -95f, txPowerDbm = -44, n = 2.2f)
        val bleDist = engine.computeLogDistanceM(rssiFiltered = -95f, txPowerDbm = -59, n = 2.4f)

        assertTrue("Expected Wi-Fi 2.4 distance <= 45m at -95 dBm, got $wifi24Dist", wifi24Dist in 15.0f..45.0f)
        assertTrue("Expected Wi-Fi 5 distance <= 45m at -95 dBm, got $wifi5Dist", wifi5Dist in 12.0f..45.0f)
        assertTrue("Expected BLE distance <= 45m at -95 dBm, got $bleDist", bleDist in 5.0f..45.0f)

        val state = engine.ingestWifiScan(
            bssid = "50:C7:BF:AA:BB:CC",
            ssid = "FarConcreteRouter",
            rssiDbm = -95,
            band = RadioBand.WIFI_24,
            channelInfo = "2.4 GHz • Ch 1",
            is80211mcResponder = false,
            nowMs = 5_000L
        )
        assertTrue("Target distanceM (${state.distanceM}) must not exceed 45m", state.distanceM <= 45.0f)
        assertTrue("Target confidenceRadiusM (${state.confidenceRadiusM}) must be <= 15m", state.confidenceRadiusM <= 15.0f)
    }

    @Test
    fun targetLifecycle_retainsTargetInCoastingWindow_andRespectsLockedPruneTimeout() {
        val engine = SpatialEngine(random = Random(33L))
        val t1 = engine.ingestDirectRssi("beacon-a", rssiDbm = -66f, nowMs = 1_000L)
        val t2 = engine.ingestDirectRssi("beacon-locked", rssiDbm = -68f, nowMs = 1_000L)
        assertEquals(TargetStatus.ACTIVE, t1.status)
        assertEquals(false, t1.isAzimuthConverged)

        // 13 seconds later (12s age -> inside 8..35s COASTING window)
        engine.pruneStaleTargets(nowMs = 13_000L, lockedTargetId = t2.id)
        val snap12s = engine.snapshotTargets(nowMs = 13_000L)
        assertEquals(2, snap12s.size)
        val coastingA = snap12s.first { it.id == "beacon-a" }
        assertEquals(TargetStatus.COASTING, coastingA.status)
        assertEquals(12, coastingA.ageSec)
        assertTrue("Particle cloud must remain intact while COASTING", coastingA.particles.isNotEmpty())

        // 65 seconds after last packet: unlocked target is pruned (>60s), locked target survives (<=120s)
        engine.pruneStaleTargets(nowMs = 66_000L, lockedTargetId = t2.id)
        val snap65s = engine.snapshotTargets(nowMs = 66_000L)
        assertEquals(1, snap65s.size)
        assertEquals("beacon-locked", snap65s.first().id)

        // 125 seconds after last packet: locked target also expires (>120s)
        engine.pruneStaleTargets(nowMs = 126_000L, lockedTargetId = t2.id)
        assertTrue(engine.snapshotTargets(nowMs = 126_000L).isEmpty())
    }

    @Test
    fun radarLabelPlacer_avoidsAabbOverlapsAcross4Slots_andAppliesHysteresis() {
        // 5 targets at the exact same pixel location: 4 slots (RIGHT, TOP, LEFT, BOTTOM) fit, 5th must be hidden
        val colocated = (1..5).map { idx ->
            RadarLabelPlacer.LabelCandidate(
                id = "node-$idx",
                markerX = 220f,
                markerY = 220f,
                markerRadiusPx = 7f,
                textWidthPx = 92f,
                textHeightPx = 26f,
                distanceM = idx.toFloat()
            )
        }
        val placed = RadarLabelPlacer.placeLabels(
            candidates = colocated,
            viewportWidth = 480f,
            viewportHeight = 480f,
            maxLabels = 10
        )
        assertEquals("Exactly 4 non-overlapping slots should be placed, hiding the 5th", 4, placed.size)
        assertEquals(
            setOf(
                RadarLabelPlacer.AnchorSlot.RIGHT,
                RadarLabelPlacer.AnchorSlot.TOP,
                RadarLabelPlacer.AnchorSlot.LEFT,
                RadarLabelPlacer.AnchorSlot.BOTTOM
            ),
            placed.map { it.slot }.toSet()
        )
        for (i in placed.indices) {
            for (j in i + 1 until placed.size) {
                assertEquals(
                    "Labels ${placed[i].id} and ${placed[j].id} must not overlap",
                    false,
                    placed[i].bounds.intersects(placed[j].bounds)
                )
            }
        }

        // Verify -0.6m priority hysteresis prevents label flicker between closely spaced routers
        val routerA = RadarLabelPlacer.LabelCandidate(
            id = "router-a",
            markerX = 200f,
            markerY = 200f,
            textWidthPx = 90f,
            textHeightPx = 26f,
            distanceM = 5.0f,
            wasLabeledPrevFrame = false
        )
        val routerBPrevLabeled = RadarLabelPlacer.LabelCandidate(
            id = "router-b",
            markerX = 200f,
            markerY = 200f,
            textWidthPx = 90f,
            textHeightPx = 26f,
            distanceM = 5.35f,
            wasLabeledPrevFrame = true
        )
        val singleSlotWinner = RadarLabelPlacer.placeLabels(
            candidates = listOf(routerA, routerBPrevLabeled),
            viewportWidth = 480f,
            viewportHeight = 480f,
            maxLabels = 1
        )
        assertEquals("router-b", singleSlotWinner.single().id)
    }
}
