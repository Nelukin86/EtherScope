package com.etherscope.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * IEEE 802.11 Information Element (IE) inspector for:
 * - Vendor Specific (`id = 221`) Open Drone ID (`FA:0B:BC`, type `0x0D`)
 * - IEEE 802.11k/v Measurement Report / Location Configuration Information (`id = 39` / `70`)
 * - IEEE 802.11u Interworking (`id = 107`) venue classification
 */
object WifiIeParser {

    data class RawIe(
        val id: Int,
        val bytes: ByteArray
    )

    data class WifiIeInspection(
        val droneTelemetry: DroneTelemetry? = null,
        val lciInfo: LciLocationInfo? = null
    )

    fun inspectInformationElements(
        elements: List<RawIe>,
        bssidSessionKey: String
    ): WifiIeInspection {
        var drone: DroneTelemetry? = null
        var lci: LciLocationInfo? = null

        for (ie in elements) {
            when (ie.id) {
                221 -> {
                    val parsedDrone = OpenDroneIdParser.parseWifiVendorIe(ie.bytes, bssidSessionKey)
                    if (parsedDrone != null) {
                        drone = parsedDrone
                    }
                }

                39 -> {
                    // Measurement Report IE (802.11k): [token][mode][type] -> type 8 = LCI, type 11 = Civic
                    val parsedLci = parseMeasurementReportLci(ie.bytes)
                    if (parsedLci != null) {
                        lci = parsedLci
                    }
                }

                70 -> {
                    // RM Enabled Capabilities IE (5 bytes): bit 12 indicates LCI Measurement capable AP
                    if (lci == null && ie.bytes.size >= 2) {
                        val b1 = ie.bytes[1].toInt() and 0xFF
                        if ((b1 and 0x10) != 0) {
                            lci = LciLocationInfo(summary = "802.11k LCI Capable Responder")
                        }
                    }
                }

                107 -> {
                    // 802.11u Interworking IE (Venue Group / Type)
                    if (lci == null && ie.bytes.size >= 3) {
                        val venueGroup = ie.bytes[1].toInt() and 0xFF
                        val venueName = when (venueGroup) {
                            1 -> "Assembly Venue"
                            2 -> "Business / Office"
                            3 -> "Educational"
                            7 -> "Residential"
                            10 -> "Transportation Hub"
                            else -> "802.11u Hotspot"
                        }
                        lci = LciLocationInfo(summary = "802.11u Interworking ($venueName)")
                    }
                }
            }
        }

        return WifiIeInspection(
            droneTelemetry = drone,
            lciInfo = lci
        )
    }

    /**
     * Parses IEEE 802.11k Measurement Report (Type 8 = LCI) fixed-point 34-bit Lat/Lon & 30-bit Altitude/Floor.
     */
    fun parseMeasurementReportLci(bytes: ByteArray): LciLocationInfo? {
        if (bytes.size < 3) return null
        val measType = bytes[2].toInt() and 0xFF
        if (measType == 11) {
            return LciLocationInfo(summary = "802.11v Civic Location Broadcast")
        }
        if (measType != 8 || bytes.size < 19) {
            return null
        }

        // Simplified RFC 6225 / 802.11k LCI 16-byte subelement payload starting at offset 3 (or 5 if subelement header)
        val lciStart = if (bytes.size >= 21 && (bytes[3].toInt() and 0xFF) == 0 && (bytes[4].toInt() and 0xFF) >= 16) 5 else 3
        if (bytes.size < lciStart + 16) {
            return LciLocationInfo(summary = "802.11k LCI Report Present")
        }

        val buf = ByteBuffer.wrap(bytes, lciStart, 16).order(ByteOrder.BIG_ENDIAN)
        val first64 = buf.long
        val second64 = buf.long

        // Extract 34-bit two's-complement fixed-point latitude (25 fractional bits) after 6-bit uncertainty
        val latFixed34 = (first64 ushr 24) and 0x3FFFFFFFFL
        val signedLat = if ((latFixed34 and (1L shl 33)) != 0L) latFixed34 or (-1L shl 34) else latFixed34
        val latDeg = signedLat.toDouble() / (1L shl 25).toDouble()

        // Extract 34-bit longitude spanning low 18 bits of first64 (after 6-bit lonUnc) and top 16 bits of second64
        val lonHigh18 = first64 and 0x3FFFFL
        val lonLow16 = (second64 ushr 48) and 0xFFFFL
        val lonFixed34 = (lonHigh18 shl 16) or lonLow16
        val signedLon = if ((lonFixed34 and (1L shl 33)) != 0L) lonFixed34 or (-1L shl 34) else lonFixed34
        val lonDeg = signedLon.toDouble() / (1L shl 25).toDouble()

        val altType = ((second64 ushr 44) and 0x0FL).toInt()
        val altFixed30 = ((second64 ushr 8) and 0x3FFFFFFFL)
        val signedAlt = if ((altFixed30 and (1L shl 29)) != 0L) altFixed30 or (-1L shl 30) else altFixed30
        val altValue = (signedAlt.toDouble() / 256.0).toFloat()

        if (latDeg !in -90.0..90.0 || lonDeg !in -180.0..180.0) {
            return LciLocationInfo(summary = "802.11k LCI Frame")
        }

        val floor = if (altType == 2) altValue.toInt() else null
        val altM = if (altType == 1) altValue else null
        val summary = buildString {
            append("%.5f, %.5f".format(java.util.Locale.US, latDeg, lonDeg))
            if (floor != null) append(" • Floor $floor")
            if (altM != null) append(" • %.1fm".format(java.util.Locale.US, altM))
        }

        return LciLocationInfo(
            latitudeDeg = latDeg,
            longitudeDeg = lonDeg,
            altitudeM = altM,
            floorNumber = floor,
            summary = summary
        )
    }
}
