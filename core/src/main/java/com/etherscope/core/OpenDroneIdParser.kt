package com.etherscope.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * ASTM F3411 / ASD-STAN prEN 4709-002 Open Drone ID (Remote ID) binary decoder.
 * Supports:
 * - BLE Service Data (`AD Type 0x16`, UUID `0xFFFA`), both single 25-byte messages and `Message Pack (0xF)`
 * - Wi-Fi Beacon Vendor Specific IE (`id = 221`, OUI `FA:0B:BC`, type `0x0D`)
 * - Session-level fusion of `Basic ID (0x0)`, `Location/Vector (0x1)`, `System/Operator (0x4)`, and `Operator ID (0x5)`
 * - WGS-84 local tangent-plane `(dEast, dNorth, dUp)` metric vector calculation for both Drone and Pilot
 */
object OpenDroneIdParser {

    const val ODID_BLE_UUID16 = 0xFFFA
    const val ODID_APP_CODE = 0x0D
    const val ODID_MSG_SIZE = 25
    private const val EARTH_RADIUS_M = 6_378_137.0

    data class LocalEnuVector(
        val eastM: Float,
        val northM: Float,
        val upM: Float,
        val horizontalDistanceM: Float,
        val trueAzimuthDeg: Float
    )

    private val sessionCache = LinkedHashMap<String, DroneTelemetry>()

    @Synchronized
    fun clearSessions() {
        sessionCache.clear()
    }

    /**
     * Parses BLE `0x16` Service Data payload AFTER the 2-byte `0xFFFA` UUID.
     * Per ASTM F3411, BLE payload after UUID is `[0x0D appCode][msgCounter][25-byte ODID message or pack]`.
     */
    @Synchronized
    fun parseBleServiceData(
        serviceDataAfterUuid: ByteArray,
        sessionKey: String = "default"
    ): DroneTelemetry? {
        if (serviceDataAfterUuid.size < ODID_MSG_SIZE) return null

        val msgOffset = when {
            serviceDataAfterUuid.size >= 2 + ODID_MSG_SIZE &&
                (serviceDataAfterUuid[0].toInt() and 0xFF) == ODID_APP_CODE -> 2
            serviceDataAfterUuid.size >= 1 + ODID_MSG_SIZE &&
                (serviceDataAfterUuid.size - 1) % ODID_MSG_SIZE == 0 -> 1
            else -> 0
        }

        if (serviceDataAfterUuid.size - msgOffset < ODID_MSG_SIZE) return null
        val slice = serviceDataAfterUuid.copyOfRange(msgOffset, serviceDataAfterUuid.size)
        return decodeOdidPayload(slice, sessionKey)
    }

    /**
     * Parses Wi-Fi Beacon Vendor Specific Information Element (`id = 221`) bytes.
     * Expects OUI `FA:0B:BC` + OUI Type `0x0D` + `[msgCounter]` + ODID message/pack.
     */
    @Synchronized
    fun parseWifiVendorIe(
        ieBytes: ByteArray,
        sessionKey: String
    ): DroneTelemetry? {
        if (ieBytes.size < 4 + ODID_MSG_SIZE) return null
        val b0 = ieBytes[0].toInt() and 0xFF
        val b1 = ieBytes[1].toInt() and 0xFF
        val b2 = ieBytes[2].toInt() and 0xFF
        val ouiType = ieBytes[3].toInt() and 0xFF
        if (b0 != 0xFA || b1 != 0x0B || b2 != 0xBC || ouiType != ODID_APP_CODE) {
            return null
        }

        val startOffset = if (ieBytes.size >= 5 + ODID_MSG_SIZE) 5 else 4
        val slice = ieBytes.copyOfRange(startOffset, ieBytes.size)
        return decodeOdidPayload(slice, sessionKey)
    }

    @Synchronized
    fun decodeOdidPayload(
        odidBytes: ByteArray,
        sessionKey: String = "default"
    ): DroneTelemetry? {
        if (odidBytes.size < ODID_MSG_SIZE) return null
        var current = sessionCache[sessionKey] ?: DroneTelemetry()
        var decodedAny = false

        val headerType = (odidBytes[0].toInt() ushr 4) and 0x0F
        if (headerType == 0x0F) {
            // Message Pack (0xF): [header][singleMsgSize=25][msgCount][msg_0 ... msg_{k-1}]
            if (odidBytes.size < 3) return null
            val singleSize = odidBytes[1].toInt() and 0xFF
            val count = (odidBytes[2].toInt() and 0xFF).coerceIn(0, 10)
            if (singleSize != ODID_MSG_SIZE || count == 0) return null

            var cursor = 3
            repeat(count) {
                if (cursor + ODID_MSG_SIZE <= odidBytes.size) {
                    val block = odidBytes.copyOfRange(cursor, cursor + ODID_MSG_SIZE)
                    val updated = applySingle25ByteMessage(current, block)
                    if (updated != null) {
                        current = updated
                        decodedAny = true
                    }
                    cursor += ODID_MSG_SIZE
                }
            }
        } else {
            val block = odidBytes.copyOfRange(0, ODID_MSG_SIZE)
            val updated = applySingle25ByteMessage(current, block)
            if (updated != null) {
                current = updated
                decodedAny = true
            }
        }

        if (!decodedAny) return null
        if (sessionCache.size > 64 && sessionKey !in sessionCache) {
            val firstKey = sessionCache.keys.firstOrNull()
            if (firstKey != null) sessionCache.remove(firstKey)
        }
        sessionCache[sessionKey] = current
        return current
    }

    private fun applySingle25ByteMessage(
        base: DroneTelemetry,
        msg: ByteArray
    ): DroneTelemetry? {
        if (msg.size < ODID_MSG_SIZE) return null
        val msgType = (msg[0].toInt() ushr 4) and 0x0F
        val buf = ByteBuffer.wrap(msg).order(ByteOrder.LITTLE_ENDIAN)

        return when (msgType) {
            0x0 -> {
                // Basic ID Message
                val typeByte = msg[1].toInt() and 0xFF
                val uaType = typeByte and 0x0F
                val rawIdBytes = msg.copyOfRange(2, 22)
                val endIdx = rawIdBytes.indexOfFirst { it == 0.toByte() }.let { if (it >= 0) it else rawIdBytes.size }
                val serial = String(rawIdBytes, 0, endIdx, StandardCharsets.US_ASCII).trim()
                base.copy(
                    serialId = serial.ifEmpty { base.serialId },
                    uaTypeCode = uaType,
                    uaTypeLabel = uaTypeLabel(uaType)
                )
            }

            0x1 -> {
                // Location / Vector Message
                val flags = msg[1].toInt() and 0xFF
                val speedMult = flags and 0x01
                val ewDir = (flags ushr 1) and 0x01
                val rawDir = msg[2].toInt() and 0xFF
                val headingDeg = ((rawDir + if (ewDir == 1) 180 else 0) % 360).toFloat()

                val speedRaw = msg[3].toInt() and 0xFF
                val groundSpeed = if (speedRaw == 255) {
                    0f
                } else if (speedMult == 0) {
                    speedRaw * 0.25f
                } else {
                    speedRaw * 0.75f + 255f * 0.25f
                }

                val vertSpeedRaw = msg[4].toInt() // signed int8
                val vertSpeed = if (vertSpeedRaw == 63 || vertSpeedRaw == -63) 0f else vertSpeedRaw * 0.5f

                val latRaw = buf.getInt(5)
                val lonRaw = buf.getInt(9)
                val pressAltRaw = buf.getShort(13).toInt() and 0xFFFF
                val geoAltRaw = buf.getShort(15).toInt() and 0xFFFF
                val heightAglRaw = buf.getShort(17).toInt() and 0xFFFF

                val latDeg = (latRaw * 1e-7).takeIf { latRaw != 0 && it in -90.0..90.0 }
                val lonDeg = (lonRaw * 1e-7).takeIf { lonRaw != 0 && it in -180.0..180.0 }
                val baroAlt = decodeAltitudeHalfMeter(pressAltRaw)
                val geoAlt = decodeAltitudeHalfMeter(geoAltRaw)
                val aglAlt = decodeAltitudeHalfMeter(heightAglRaw)

                base.copy(
                    droneLatDeg = latDeg ?: base.droneLatDeg,
                    droneLonDeg = lonDeg ?: base.droneLonDeg,
                    baroAltitudeM = baroAlt ?: base.baroAltitudeM,
                    geodeticAltitudeM = geoAlt ?: base.geodeticAltitudeM,
                    heightAglM = aglAlt ?: base.heightAglM,
                    groundSpeedMps = groundSpeed,
                    verticalSpeedMps = vertSpeed,
                    trackHeadingDeg = headingDeg
                )
            }

            0x4 -> {
                // System / Operator Location Message
                val opLatRaw = buf.getInt(2)
                val opLonRaw = buf.getInt(6)
                val opAltRaw = buf.getShort(18).toInt() and 0xFFFF

                val opLat = (opLatRaw * 1e-7).takeIf { opLatRaw != 0 && it in -90.0..90.0 }
                val opLon = (opLonRaw * 1e-7).takeIf { opLonRaw != 0 && it in -180.0..180.0 }
                val opAlt = decodeAltitudeHalfMeter(opAltRaw)

                base.copy(
                    operatorLatDeg = opLat ?: base.operatorLatDeg,
                    operatorLonDeg = opLon ?: base.operatorLonDeg,
                    operatorAltM = opAlt ?: base.operatorAltM
                )
            }

            0x5 -> {
                // Operator ID Message
                val rawOpBytes = msg.copyOfRange(2, 22)
                val endIdx = rawOpBytes.indexOfFirst { it == 0.toByte() }.let { if (it >= 0) it else rawOpBytes.size }
                val opId = String(rawOpBytes, 0, endIdx, StandardCharsets.US_ASCII).trim()
                base.copy(operatorId = opId.ifEmpty { base.operatorId })
            }

            else -> null
        }
    }

    /**
     * Builds a valid ASTM F3411 `0xFFFA` BLE Service Data frame (including the `0xFA 0xFF` UUID header
     * and `0x0D` AppCode + `0xF` Message Pack) for simulation and deterministic testing.
     */
    fun encodeBleMessagePackServiceData(
        serialNumber: String,
        uaType: Int,
        droneLatDeg: Double,
        droneLonDeg: Double,
        geodeticAltM: Float,
        heightAglM: Float,
        speedMps: Float,
        trackDeg: Float,
        operatorLatDeg: Double,
        operatorLonDeg: Double,
        msgCounter: Int = 1
    ): ByteArray {
        val basicMsg = ByteArray(ODID_MSG_SIZE)
        basicMsg[0] = ((0x0 shl 4) or 0x2).toByte() // Type 0x0, proto version 2
        basicMsg[1] = ((1 shl 4) or (uaType and 0x0F)).toByte() // ID type 1 (Serial), UA type
        val serialBytes = serialNumber.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(serialBytes, 0, basicMsg, 2, minOf(20, serialBytes.size))

        val locMsg = ByteArray(ODID_MSG_SIZE)
        val locBuf = ByteBuffer.wrap(locMsg).order(ByteOrder.LITTLE_ENDIAN)
        locMsg[0] = ((0x1 shl 4) or 0x2).toByte()
        val normTrack = ((trackDeg.toInt() % 360) + 360) % 360
        val ewFlag = if (normTrack >= 180) 1 else 0
        locMsg[1] = ((2 shl 4) or (ewFlag shl 1)).toByte() // Airborne status + EW flag
        locMsg[2] = (if (ewFlag == 1) normTrack - 180 else normTrack).toByte()
        locMsg[3] = (speedMps / 0.25f).toInt().coerceIn(0, 254).toByte()
        locMsg[4] = 0
        locBuf.putInt(5, (droneLatDeg * 1e7).toInt())
        locBuf.putInt(9, (droneLonDeg * 1e7).toInt())
        locBuf.putShort(13, encodeAltitudeHalfMeter(geodeticAltM).toShort())
        locBuf.putShort(15, encodeAltitudeHalfMeter(geodeticAltM).toShort())
        locBuf.putShort(17, encodeAltitudeHalfMeter(heightAglM).toShort())

        val sysMsg = ByteArray(ODID_MSG_SIZE)
        val sysBuf = ByteBuffer.wrap(sysMsg).order(ByteOrder.LITTLE_ENDIAN)
        sysMsg[0] = ((0x4 shl 4) or 0x2).toByte()
        sysMsg[1] = 0x01 // Live GNSS operator location
        sysBuf.putInt(2, (operatorLatDeg * 1e7).toInt())
        sysBuf.putInt(6, (operatorLonDeg * 1e7).toInt())
        sysBuf.putShort(18, encodeAltitudeHalfMeter(geodeticAltM - heightAglM).toShort())

        // Pack header (3 + 3*25 = 78 bytes) + 4-byte BLE Service Data header [FA FF 0D counter]
        val pack = ByteArray(4 + 3 + 3 * ODID_MSG_SIZE)
        pack[0] = 0xFA.toByte()
        pack[1] = 0xFF.toByte()
        pack[2] = ODID_APP_CODE.toByte()
        pack[3] = (msgCounter and 0xFF).toByte()
        pack[4] = ((0xF shl 4) or 0x2).toByte()
        pack[5] = ODID_MSG_SIZE.toByte()
        pack[6] = 3.toByte()
        System.arraycopy(basicMsg, 0, pack, 7, ODID_MSG_SIZE)
        System.arraycopy(locMsg, 0, pack, 7 + ODID_MSG_SIZE, ODID_MSG_SIZE)
        System.arraycopy(sysMsg, 0, pack, 7 + 2 * ODID_MSG_SIZE, ODID_MSG_SIZE)
        return pack
    }

    /**
     * Converts target WGS-84 coordinates `(targetLat, targetLon, targetAlt)` relative to the
     * smartphone's reference coordinates `(refLat, refLon, refAlt)` into metric East/North/Up.
     */
    fun geoToLocalEnu(
        refLatDeg: Double,
        refLonDeg: Double,
        refAltM: Float,
        targetLatDeg: Double,
        targetLonDeg: Double,
        targetAltM: Float?
    ): LocalEnuVector {
        val dLatRad = Math.toRadians(targetLatDeg - refLatDeg)
        val dLonRad = Math.toRadians(targetLonDeg - refLonDeg)
        val meanLatRad = Math.toRadians((refLatDeg + targetLatDeg) * 0.5)

        val northM = (dLatRad * EARTH_RADIUS_M).toFloat()
        val eastM = (dLonRad * EARTH_RADIUS_M * cos(meanLatRad)).toFloat()
        val upM = if (targetAltM != null) targetAltM - refAltM else 0f
        val horizDist = hypot(eastM, northM)
        var azDeg = Math.toDegrees(atan2(eastM.toDouble(), northM.toDouble())).toFloat()
        if (azDeg < 0f) azDeg += 360f

        return LocalEnuVector(
            eastM = eastM,
            northM = northM,
            upM = upM,
            horizontalDistanceM = horizDist,
            trueAzimuthDeg = azDeg
        )
    }

    private fun decodeAltitudeHalfMeter(rawUint16: Int): Float? {
        if (rawUint16 == 0 || rawUint16 == 0xFFFF) return null
        val alt = rawUint16 * 0.5f - 1000.0f
        return alt.takeIf { it in -999.0f..31_766.0f }
    }

    private fun encodeAltitudeHalfMeter(altM: Float): Int =
        ((altM + 1000.0f) * 2.0f).toInt().coerceIn(1, 0xFFFE)

    private fun uaTypeLabel(code: Int): String = when (code) {
        1 -> "Fixed-Wing UAV"
        2 -> "Multirotor / Quadcopter"
        3 -> "Gyroplane"
        4 -> "Hybrid VTOL"
        6 -> "Glider"
        else -> "UAV / Drone"
    }
}
