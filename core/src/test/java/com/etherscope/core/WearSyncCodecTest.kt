package com.etherscope.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WearSyncCodecTest {

    @Test
    fun buildRadarStatePacket_capsAt20PriorityTargets_prioritizingLockedAndDrones_andRoundTripsJson() {
        val pose = ObserverPose(x = 1.0f, y = 2.0f, z = 0.0f, yawRad = 0.4f)

        val candidates = (1..28).map { i ->
            val isDrone = (i == 25)
            val isLocked = (i == 27)
            TargetUiItem(
                id = "t_$i",
                currentAddress = String.format("00:11:22:33:44:%02X", i),
                macRotated = false,
                macRotationCount = 0,
                band = if (i % 2 == 0) RadioBand.WIFI_5 else RadioBand.BLE,
                displayName = if (isDrone) "Mavic3_ODID" else "Device_$i",
                vendorName = "TestVendor",
                ecosystem = if (isDrone) EcosystemType.OPEN_DRONE_ID else EcosystemType.GENERIC_BLE,
                filteredRssiDbm = -60f,
                rawRssiDbm = -60,
                distanceM = i.toFloat(),
                confidenceRadiusM = 0.6f,
                rttDistanceM = null,
                is80211mcResponder = false,
                channelInfo = null,
                estX = 1.0f + i * 0.5f,
                estY = 2.0f - i * 0.3f,
                estZ = if (isLocked) 1.4f else 0.0f,
                elevationDeg = 12f,
                elevationTier = if (isLocked) ElevationTier.CEILING_HIGH else ElevationTier.DESK_MID,
                relativeBearingRad = 0.2f,
                status = if (i % 4 == 0) TargetStatus.COASTING else TargetStatus.ACTIVE,
                wallObstacle = if (i == 2) WallObstacleType.MULTI_CONCRETE_WALLS else null,
                pilotLocalX = if (isDrone) 5.0f else null,
                pilotLocalY = if (isDrone) -1.0f else null
            )
        }

        val packet = WearSyncCodec.buildRadarStatePacket(
            pose = pose,
            filteredTargets = candidates,
            isHeartbeatMode = true,
            scaleM = 15f,
            languageCode = "ru",
            isBaselineActive = true,
            lockedTargetId = "t_27",
            isAnchorPlaced = true
        )

        assertEquals(20, packet.targets.size)
        // Farther priority targets (`t_27` locked and `t_25` drone) must be retained ahead of generic distant nodes!
        assertTrue(packet.targets.any { it.id == "t_27" && it.elevationTier == "CEILING" })
        assertTrue(packet.targets.any { it.id == "t_25" && it.isDrone && it.relPilotX != null })

        val bytes = WearSyncCodec.encodeRadarState(packet)
        val decoded = WearSyncCodec.decodeRadarState(bytes)
        assertNotNull(decoded)
        decoded!!

        assertEquals("ru", decoded.languageCode)
        assertTrue(decoded.isHeartbeatMode)
        assertTrue(decoded.isBaselineActive)
        assertTrue(decoded.isAnchorPlaced)
        assertEquals("t_27", decoded.lockedTargetId)
        assertEquals(20, decoded.targets.size)
    }

    @Test
    fun watchCommandAndAnchorTelemetry_wireCompatibilityAndFaultTolerance() {
        val cmdBytes = WearSyncCodec.encodeWatchCommand(
            WearSyncCodec.WatchCommand(
                type = WearSyncCodec.WatchCommandType.DROP_ANCHOR_HERE,
                timestampMs = 998877L
            )
        )
        val parsedCmd = WearSyncCodec.decodeWatchCommand(cmdBytes)
        assertNotNull(parsedCmd)
        assertEquals(WearSyncCodec.WatchCommandType.DROP_ANCHOR_HERE, parsedCmd!!.type)
        assertEquals(998877L, parsedCmd.timestampMs)

        val batchBytes = WearSyncCodec.encodeAnchorTelemetry(
            WearSyncCodec.AnchorTelemetryWireBatch(
                senderId = "wear_abc",
                batchTimestampMs = 555_000L,
                items = listOf(
                    WearSyncCodec.AnchorSampleWire("AA:BB:CC:DD:EE:01", -62, 2440, 554_900L)
                )
            )
        )
        val parsedBatch = WearSyncCodec.decodeAnchorTelemetry(batchBytes)
        assertNotNull(parsedBatch)
        assertEquals("wear_abc", parsedBatch!!.senderId)
        assertEquals(1, parsedBatch.items.size)
        assertEquals(-62, parsedBatch.items[0].rssiDbm)
    }
}
