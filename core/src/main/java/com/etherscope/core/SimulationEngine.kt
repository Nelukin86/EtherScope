package com.etherscope.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Built-in RF environment simulator ("Simulation Mode") generating 7 realistic virtual
 * radio emitters around the user:
 * 1. iPhone 16 Pro (Apple Continuity 0x10 + BLE RPA 0x6C:... MAC rotation)
 * 2. AirTag Tracker (Apple FindMy 0x12)
 * 3. ThinkPad-X1 (Microsoft Swift Pair)
 * 4. OfficeNet-5G-RTT (5 GHz 80 MHz 802.11mc RTT router, paired with OfficeNet-2.4G for Wall Detector)
 * 5. ES-Beacon-FP (Google Fast Pair 0xFE2C)
 * 6. OfficeNet-2.4G (2.4 GHz Ch 6 router, paired chassis `28:87:BA:41:90:E0` for Dual-Band Wall Analyzer)
 * 7. Orbiting Quadcopter UAV broadcasting live binary ASTM F3411 Open Drone ID (`0xFFFA`) + Pilot coordinates
 */
class SimulationEngine(
    private val spatialEngine: SpatialEngine,
    private val random: Random = Random.Default
) {
    companion object {
        private const val SIM_REF_LAT = 55.755800
        private const val SIM_REF_LON = 37.617300
        private const val SIM_REF_ALT_M = 150.0f
        private const val METERS_PER_DEG_LAT = 111_320.0
    }

    private data class VirtualEmitter(
        val key: String,
        val initialMac: String,
        val rotatedMac: String?,
        val band: RadioBand,
        val trueX: Float,
        val trueY: Float,
        val trueZ: Float = 0f,
        val txPower1m: Int,
        val ssidOrName: String,
        val channelInfo: String,
        val centerFreqMhz: Int? = null,
        val channelNumber: Int? = null,
        val channelWidthMhz: Int? = null,
        val extraWallAttenuationDb: Float = 0f,
        val isRttResponder: Boolean,
        val rawBlePayloadProvider: ((rotated: Boolean) -> ByteArray)?
    )

    private val emitters = listOf(
        // 1. Active iPhone (Apple Continuity Nearby Info 0x10 + BLE RPA rotation)
        VirtualEmitter(
            key = "sim-iphone",
            initialMac = "5A:34:1B:89:C2:11",
            rotatedMac = "6C:91:4F:20:A8:77",
            band = RadioBand.BLE,
            trueX = 3.8f,
            trueY = 2.6f,
            trueZ = 0.1f,
            txPower1m = -58,
            ssidOrName = "iPhone 16 Pro",
            channelInfo = "BLE Ch 37/38/39",
            isRttResponder = false,
            rawBlePayloadProvider = { _ ->
                byteArrayOf(
                    0x02, 0x01, 0x1A,
                    0x02, 0x0A, 0x0C,
                    0x09, 0xFF.toByte(), 0x4C, 0x00, 0x10, 0x05, 0x4B, 0x1C, 0xA2.toByte(), 0x31
                )
            }
        ),
        // 2. Apple AirTag (FindMy 0x12, low floor/bag tier)
        VirtualEmitter(
            key = "sim-airtag",
            initialMac = "DE:7F:44:10:9A:03",
            rotatedMac = null,
            band = RadioBand.BLE,
            trueX = -2.1f,
            trueY = 3.1f,
            trueZ = -0.75f,
            txPower1m = -59,
            ssidOrName = "AirTag Tracker",
            channelInfo = "BLE Adv 2.4 GHz",
            isRttResponder = false,
            rawBlePayloadProvider = { _ ->
                byteArrayOf(
                    0x02, 0x01, 0x06,
                    0x0A, 0xFF.toByte(), 0x4C, 0x00, 0x12, 0x06, 0x10, 0x55, 0x8A.toByte(), 0x9F.toByte(), 0x2C
                )
            }
        ),
        // 3. Windows Laptop with Microsoft Swift Pair
        VirtualEmitter(
            key = "sim-swiftpair",
            initialMac = "72:B8:09:4E:12:D4",
            rotatedMac = null,
            band = RadioBand.BLE,
            trueX = 5.1f,
            trueY = -2.9f,
            trueZ = 0.0f,
            txPower1m = -57,
            ssidOrName = "ThinkPad-X1",
            channelInfo = "BLE Swift Pair",
            isRttResponder = false,
            rawBlePayloadProvider = { _ ->
                val nameBytes = "ThinkPad-X1".encodeToByteArray()
                val mfgLen = (1 + 4 + nameBytes.size).toByte()
                byteArrayOf(
                    0x02, 0x01, 0x06,
                    mfgLen, 0xFF.toByte(), 0x06, 0x00, 0x03, 0x00
                ) + nameBytes
            }
        ),
        // 4. Dual-Band Router 5 GHz Radio (paired with OfficeNet-2.4G behind 1 solid wall -> ~9 dB extra 5G loss)
        VirtualEmitter(
            key = "sim-rtt-router",
            initialMac = "28:87:BA:41:90:E2",
            rotatedMac = null,
            band = RadioBand.WIFI_5,
            trueX = -4.6f,
            trueY = -2.7f,
            trueZ = 1.1f,
            txPower1m = -46,
            ssidOrName = "OfficeNet_5G",
            channelInfo = "5 GHz • Ch 44 (5220 MHz) • 80 MHz • Wi-Fi 6 (11ax) • 802.11mc RTT",
            centerFreqMhz = 5220,
            channelNumber = 44,
            channelWidthMhz = 80,
            extraWallAttenuationDb = -9.0f,
            isRttResponder = true,
            rawBlePayloadProvider = null
        ),
        // 5. BLE Asset Beacon with Google Fast Pair
        VirtualEmitter(
            key = "sim-beacon",
            initialMac = "FE:2C:91:04:77:B5",
            rotatedMac = null,
            band = RadioBand.BLE,
            trueX = 1.5f,
            trueY = -2.2f,
            trueZ = 0.95f,
            txPower1m = -59,
            ssidOrName = "ES-Beacon-FP",
            channelInfo = "BLE Fast Pair (0xFE2C)",
            isRttResponder = false,
            rawBlePayloadProvider = { _ ->
                val nameBytes = "ES-Beacon-FP".encodeToByteArray()
                byteArrayOf(
                    0x02, 0x01, 0x06,
                    0x03, 0x03, 0x2C, 0xFE.toByte(),
                    0x06, 0x16, 0x2C, 0xFE.toByte(), 0x71, 0x8A.toByte(), 0x05,
                    0x02, 0x0A, (-59).toByte(),
                    (1 + nameBytes.size).toByte(), 0x09
                ) + nameBytes
            }
        ),
        // 6. Dual-Band Router 2.4 GHz Radio (same physical chassis 28:87:BA:41:90:E0 as OfficeNet_5G)
        VirtualEmitter(
            key = "sim-wifi24",
            initialMac = "28:87:BA:41:90:E0",
            rotatedMac = null,
            band = RadioBand.WIFI_24,
            trueX = -4.6f,
            trueY = -2.7f,
            trueZ = 1.1f,
            txPower1m = -40,
            ssidOrName = "OfficeNet_2.4G",
            channelInfo = "2.4 GHz • Ch 6 (2437 MHz) • 20 MHz • Wi-Fi 4 (11n)",
            centerFreqMhz = 2437,
            channelNumber = 6,
            channelWidthMhz = 20,
            isRttResponder = false,
            rawBlePayloadProvider = null
        )
    )

    private var startEpochMs: Long = 0L
    private var droneMsgCounter: Int = 1

    fun tick(nowMs: Long, bodyShadowActive: Boolean): Int {
        if (startEpochMs == 0L) {
            startEpochMs = nowMs
            spatialEngine.setObserverGeoReference(SIM_REF_LAT, SIM_REF_LON, SIM_REF_ALT_M)
        }
        val elapsedMs = nowMs - startEpochMs
        val pose = spatialEngine.getObserverPose()
        val n = spatialEngine.pathLossN
        var packetsGenerated = 0

        for (emitter in emitters) {
            val dx = emitter.trueX - pose.x
            val dy = emitter.trueY - pose.y
            val dz = emitter.trueZ - pose.z
            val trueDistM = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.25f)
            val worldAngle = atan2(dy, dx)
            val angleDiff = wrapRad(worldAngle - pose.headingRad)

            val shadowDb = if (bodyShadowActive) {
                -4.25f * (1f - cos(angleDiff))
            } else {
                -0.40f * (1f - cos(angleDiff))
            }

            val noiseDb = nextGaussian() * 0.90f
            val simulatedRssi = (
                emitter.txPower1m - 10.0f * n * log10(trueDistM) + emitter.extraWallAttenuationDb + shadowDb + noiseDb
            ).roundToInt().coerceIn(-98, -22)

            if (emitter.rawBlePayloadProvider != null) {
                val useRotatedMac = emitter.rotatedMac != null && elapsedMs > 18_000L
                if (emitter.rotatedMac != null && elapsedMs in 17_600L..18_050L) {
                    continue
                }
                val activeMac = if (useRotatedMac) emitter.rotatedMac!! else emitter.initialMac
                val payload = emitter.rawBlePayloadProvider.invoke(useRotatedMac)
                spatialEngine.ingestBleFast(
                    macAddress = activeMac,
                    rssiDbm = simulatedRssi,
                    scanRecordBytes = payload,
                    nowMs = nowMs,
                    overrideReferenceTxPower1m = emitter.txPower1m
                )
                packetsGenerated++
            } else {
                val rttDist = if (emitter.isRttResponder) {
                    (trueDistM + nextGaussian() * 0.18f).coerceAtLeast(0.20f)
                } else {
                    null
                }
                spatialEngine.ingestWifiFast(
                    bssid = emitter.initialMac,
                    ssid = emitter.ssidOrName,
                    rssiDbm = simulatedRssi,
                    band = emitter.band,
                    channelInfo = emitter.channelInfo,
                    is80211mcResponder = emitter.isRttResponder,
                    nowMs = nowMs,
                    rttDistanceM = rttDist,
                    rttStdDevM = if (emitter.isRttResponder) 0.25f else null,
                    txPowerAt1m = emitter.txPower1m,
                    centerFreqMhz = emitter.centerFreqMhz,
                    channelNumber = emitter.channelNumber,
                    channelWidthMhz = emitter.channelWidthMhz
                )
                packetsGenerated++
            }
        }

        // 7. Orbiting Quadcopter UAV with binary ASTM F3411 Open Drone ID (0xFFFA) + Pilot at (+6.5m, -4.8m)
        val orbitAngle = (elapsedMs.toDouble() / 1000.0) * 0.28 // ~22.4s full orbit
        val orbitRadiusM = 11.5
        val droneNorthM = orbitRadiusM * cos(orbitAngle)
        val droneEastM = orbitRadiusM * sin(orbitAngle)
        val droneHeightAglM = 12.5f

        val metersPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(SIM_REF_LAT))
        val droneLat = SIM_REF_LAT + (droneNorthM / METERS_PER_DEG_LAT)
        val droneLon = SIM_REF_LON + (droneEastM / metersPerDegLon)

        // Pilot with controller standing at North = +5.2m, East = +6.0m
        val pilotLat = SIM_REF_LAT + (5.2 / METERS_PER_DEG_LAT)
        val pilotLon = SIM_REF_LON + (6.0 / metersPerDegLon)

        val tangentHeadingDeg = ((Math.toDegrees(orbitAngle + PI * 0.5) % 360.0) + 360.0) % 360.0
        val odidServiceData = OpenDroneIdParser.encodeBleMessagePackServiceData(
            serialNumber = "1581F5BKD2409001",
            uaType = 2, // Multirotor
            droneLatDeg = droneLat,
            droneLonDeg = droneLon,
            geodeticAltM = SIM_REF_ALT_M + droneHeightAglM,
            heightAglM = droneHeightAglM,
            speedMps = 3.25f,
            trackDeg = tangentHeadingDeg.toFloat(),
            operatorLatDeg = pilotLat,
            operatorLonDeg = pilotLon,
            msgCounter = droneMsgCounter++
        )
        // Wrap in BLE Extended Advertising PDU AD structure [len][0x16][FA FF 0D ...]
        val droneAdvFrame = byteArrayOf(
            0x02, 0x01, 0x06,
            (1 + odidServiceData.size).toByte(),
            0x16
        ) + odidServiceData

        val droneDist3D = hypot(hypot(droneNorthM, droneEastM), droneHeightAglM.toDouble()).toFloat()
        val droneRssi = (-54f - 20f * log10(droneDist3D.coerceAtLeast(1f)) + nextGaussian()).roundToInt()
            .coerceIn(-92, -35)

        spatialEngine.ingestBleFast(
            macAddress = "60:60:1F:88:42:09",
            rssiDbm = droneRssi,
            scanRecordBytes = droneAdvFrame,
            nowMs = nowMs
        )
        packetsGenerated++

        // Also simulate 2-RX Anchor telemetry if user dropped an anchor in Simulation Mode!
        val anchorState = spatialEngine.getAnchorState(nowMs)
        if (anchorState.isPlaced) {
            for (emitter in emitters) {
                val adx = emitter.trueX - anchorState.x
                val ady = emitter.trueY - anchorState.y
                val adz = emitter.trueZ - anchorState.z
                val aDist = kotlin.math.sqrt(adx * adx + ady * ady + adz * adz).coerceAtLeast(0.25f)
                val aRssi = (emitter.txPower1m - 10.0f * n * log10(aDist) + emitter.extraWallAttenuationDb + nextGaussian() * 0.8f)
                    .roundToInt().coerceIn(-98, -22)
                spatialEngine.ingestAnchorTelemetry(
                    macOrBssid = emitter.initialMac,
                    rssiDbm = aRssi,
                    freqMhz = emitter.centerFreqMhz ?: 2440,
                    nowMs = nowMs
                )
            }
        }

        return packetsGenerated
    }

    fun reset() {
        startEpochMs = 0L
        droneMsgCounter = 1
    }

    private fun nextGaussian(): Float {
        var u1 = random.nextDouble()
        if (u1 < 1e-12) u1 = 1e-12
        val u2 = random.nextDouble()
        return (kotlin.math.sqrt(-2.0 * kotlin.math.ln(u1)) * cos(2.0 * PI * u2)).toFloat()
    }

    private fun wrapRad(rad: Float): Float {
        val twoPi = (2.0 * PI).toFloat()
        var a = rad % twoPi
        if (a <= -PI.toFloat()) a += twoPi
        if (a > PI.toFloat()) a -= twoPi
        return a
    }
}
