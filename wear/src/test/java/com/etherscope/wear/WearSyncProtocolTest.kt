package com.etherscope.wear

import com.etherscope.core.SimulationEngine
import com.etherscope.core.SpatialEngine
import com.etherscope.core.WearSyncCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.random.Random

class WearSyncProtocolTest {

    @Test
    fun watchScaleStepper_andBandFilter_cycleCleanlyOnRoundWatch() {
        assertEquals(2f, WatchScaleStepper.stepScale(2f, -1), 0.01f)
        assertEquals(5f, WatchScaleStepper.stepScale(2f, +1), 0.01f)
        assertEquals(15f, WatchScaleStepper.stepScale(5f, +1), 0.01f)
        assertEquals(30f, WatchScaleStepper.stepScale(15f, +1), 0.01f)
        assertEquals(30f, WatchScaleStepper.stepScale(30f, +1), 0.01f)
        assertEquals(15f, WatchScaleStepper.stepScale(30f, -1), 0.01f)

        // Polar filter button cycle: ALL -> WIFI_24 -> WIFI_5 -> BLE -> DRONE -> ALL
        var filter = WatchBandFilter.ALL
        filter = filter.next()
        assertEquals(WatchBandFilter.WIFI_24, filter)
        filter = filter.next()
        assertEquals(WatchBandFilter.WIFI_5, filter)
        filter = filter.next()
        assertEquals(WatchBandFilter.BLE, filter)
        filter = filter.next()
        assertEquals(WatchBandFilter.DRONE, filter)
        filter = filter.next()
        assertEquals(WatchBandFilter.ALL, filter)

        // Watch language cycle: SYSTEM -> RU -> EN -> SYSTEM
        var lang = WatchLanguageMode.SYSTEM
        lang = lang.next()
        assertEquals(WatchLanguageMode.RU, lang)
        lang = lang.next()
        assertEquals(WatchLanguageMode.EN, lang)
        lang = lang.next()
        assertEquals(WatchLanguageMode.SYSTEM, lang)
    }

    @Test
    fun watchStandaloneSpatialEngine_200Particles_ingestsFullSimulationStandAndFiltersBands() {
        val watchEngine = SpatialEngine(
            particleCount = SpatialEngine.WATCH_PARTICLES_PER_TARGET,
            random = Random(1234L)
        )
        val sim = SimulationEngine(watchEngine, Random(1234L))

        sim.tick(nowMs = 1_000L, bodyShadowActive = false)
        val allItems = watchEngine.snapshotUiItems(1_000L)
        assertEquals(7, allItems.size)

        val bleOnly = allItems.filter { WatchBandFilter.BLE.matches(it) }
        val wifi24Only = allItems.filter { WatchBandFilter.WIFI_24.matches(it) }
        val wifi5Only = allItems.filter { WatchBandFilter.WIFI_5.matches(it) }
        val droneOnly = allItems.filter { WatchBandFilter.DRONE.matches(it) }

        assertEquals(5, bleOnly.size)
        assertEquals(1, wifi24Only.size)
        assertEquals(1, wifi5Only.size)
        assertEquals(1, droneOnly.size)
        assertNotNull(droneOnly.first().pilotLocalX)
        assertNotNull(droneOnly.first().pilotLocalY)
    }

    @Test
    fun optionalAnchor2RxWireBatch_sharedCoreCodecRoundTrip() {
        val batch = WearSyncCodec.AnchorTelemetryWireBatch(
            senderId = "wear_pw4",
            batchTimestampMs = 1_760_000_500L,
            items = listOf(
                WearSyncCodec.AnchorSampleWire("6C:4A:85:10:22:33", -58, 2440, 1_760_000_480L),
                WearSyncCodec.AnchorSampleWire("28:87:BA:41:90:E2", -66, 5220, 1_760_000_495L)
            )
        )
        val encoded = WearSyncCodec.encodeAnchorTelemetry(batch)
        val decoded = WearSyncCodec.decodeAnchorTelemetry(encoded)
        assertNotNull(decoded)
        assertEquals("wear_pw4", decoded!!.senderId)
        assertEquals(2, decoded.items.size)
        assertEquals(5220, decoded.items[1].freqMhz)
    }
}
