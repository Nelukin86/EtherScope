package com.etherscope.core

import java.nio.charset.StandardCharsets

object BleFrameParser {

    fun parse(rawBytes: ByteArray, macAddress: String? = null): ParsedBleFrame {
        // Trim trailing zero padding for clean hex display while preserving real structures
        val structures = mutableListOf<AdStructure>()
        var localName: String? = null
        var isCompleteName = false
        var txPowerDbm: Int? = null
        val serviceUuids = mutableListOf<String>()
        var companyId: Int? = null
        var companyName: String? = null
        var manufacturerPayload: ByteArray? = null
        var continuitySubType: Int? = null
        var continuitySubTypeName: String? = null
        var detectedEcosystem: EcosystemType? = null
        var deviceTypeLabel: String? = null
        var swiftPairExtractedName: String? = null
        var openDroneTelemetry: DroneTelemetry? = null

        var index = 0
        var lastNonZeroEnd = 0

        while (index < rawBytes.size) {
            val len = rawBytes[index].toInt() and 0xFF
            if (len == 0) {
                // Android legacy ScanRecord.bytes is 62 bytes: 31 adv + 31 scan response.
                // Skip zero padding in the first half so scan response at offset 31 is also parsed.
                if (index < 31 && rawBytes.size > 31) {
                    index++
                    continue
                } else {
                    break
                }
            }

            if (index + len >= rawBytes.size) {
                // Truncated AD block at end of buffer
                break
            }

            val structureOffset = index
            val adType = rawBytes[index + 1].toInt() and 0xFF
            val payloadLen = len - 1
            val payload = if (payloadLen > 0) {
                rawBytes.copyOfRange(index + 2, index + 1 + len)
            } else {
                ByteArray(0)
            }
            val fullSlice = rawBytes.copyOfRange(index, index + 1 + len)
            lastNonZeroEnd = index + 1 + len

            val typeName = adTypeName(adType)
            val decodedSummary: String

            when (adType) {
                0x01 -> {
                    val flags = if (payload.isNotEmpty()) payload[0].toInt() and 0xFF else 0
                    val flagLabels = buildList {
                        if ((flags and 0x01) != 0) add("LE Limited Disc.")
                        if ((flags and 0x02) != 0) add("LE General Disc.")
                        if ((flags and 0x04) != 0) add("BR/EDR Not Supported")
                        if ((flags and 0x08) != 0) add("LE+BR/EDR Controller")
                        if ((flags and 0x10) != 0) add("LE+BR/EDR Host")
                    }
                    decodedSummary = if (flagLabels.isEmpty()) {
                        "Flags: 0x${flags.toHex2()}"
                    } else {
                        "Flags (0x${flags.toHex2()}): ${flagLabels.joinToString(", ")}"
                    }
                }

                0x02, 0x03 -> {
                    val parsedUuids = parseUuid16List(payload)
                    parsedUuids.forEach { uuid ->
                        if (uuid !in serviceUuids) serviceUuids.add(uuid)
                    }
                    if ("0xFFFA" in parsedUuids) {
                        detectedEcosystem = EcosystemType.OPEN_DRONE_ID
                        deviceTypeLabel = "Open Drone ID (Remote ID)"
                    } else if ("0xFE2C" in parsedUuids) {
                        detectedEcosystem = EcosystemType.GOOGLE_FAST_PAIR
                        deviceTypeLabel = "Google Fast Pair Audio/Accessory"
                    } else if ("0xFD44" in parsedUuids && detectedEcosystem == null) {
                        detectedEcosystem = EcosystemType.APPLE_AIRTAG_FINDMY
                        deviceTypeLabel = "Apple FindMy Accessory"
                    } else if (("0xFD5A" in parsedUuids || "0xFD59" in parsedUuids) && detectedEcosystem == null) {
                        detectedEcosystem = EcosystemType.SMART_TAG_TRACKER
                        deviceTypeLabel = "Samsung SmartTag Tracker"
                    } else if (("0xFEED" in parsedUuids || "0xFEEC" in parsedUuids) && detectedEcosystem == null) {
                        detectedEcosystem = EcosystemType.SMART_TAG_TRACKER
                        deviceTypeLabel = "Tile BLE Tracker"
                    } else if ("0xFD69" in parsedUuids && detectedEcosystem == null) {
                        detectedEcosystem = EcosystemType.SMART_TAG_TRACKER
                        deviceTypeLabel = "Find My Device Tracker"
                    } else if ("0x180D" in parsedUuids && detectedEcosystem == null) {
                        detectedEcosystem = EcosystemType.SMART_WATCH
                        deviceTypeLabel = "BLE Heart Rate / Wearable"
                    } else if ("0x1812" in parsedUuids && detectedEcosystem == null) {
                        deviceTypeLabel = "BLE HID (Keyboard/Mouse/Controller)"
                    }
                    decodedSummary = "16-bit UUIDs: ${parsedUuids.joinToString(", ").ifEmpty { "none" }}"
                }

                0x04, 0x05 -> {
                    val parsedUuids = parseUuid32List(payload)
                    parsedUuids.forEach { uuid ->
                        if (uuid !in serviceUuids) serviceUuids.add(uuid)
                    }
                    decodedSummary = "32-bit UUIDs: ${parsedUuids.joinToString(", ").ifEmpty { "none" }}"
                }

                0x06, 0x07 -> {
                    val parsedUuids = parseUuid128List(payload)
                    parsedUuids.forEach { uuid ->
                        if (uuid !in serviceUuids) serviceUuids.add(uuid)
                    }
                    decodedSummary = "128-bit UUIDs: ${parsedUuids.joinToString(", ").ifEmpty { "none" }}"
                }

                0x08, 0x09 -> {
                    val decoded = decodeSafeUtf8(payload)
                    if (decoded.isNotBlank() && (!isCompleteName || adType == 0x09)) {
                        localName = decoded
                        if (adType == 0x09) isCompleteName = true
                    }
                    val kind = if (adType == 0x09) "Complete Name" else "Short Name"
                    decodedSummary = "$kind: \"$decoded\""
                }

                0x0A -> {
                    if (payload.isNotEmpty()) {
                        val tx = payload[0].toInt() // signed byte in dBm
                        txPowerDbm = tx
                        decodedSummary = "Tx Power Level: $tx dBm"
                    } else {
                        decodedSummary = "Tx Power Level: empty"
                    }
                }

                0x16 -> {
                    if (payload.size >= 2) {
                        val uuid16 = (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8)
                        val uuidHex = "0x${uuid16.toHex4()}"
                        if (uuidHex !in serviceUuids) serviceUuids.add(uuidHex)
                        val serviceDataBytes = payload.copyOfRange(2, payload.size)
                        if (uuid16 == OpenDroneIdParser.ODID_BLE_UUID16) {
                            detectedEcosystem = EcosystemType.OPEN_DRONE_ID
                            val sessionKey = macAddress?.trim()?.uppercase() ?: "ble-odid"
                            val drone = OpenDroneIdParser.parseBleServiceData(serviceDataBytes, sessionKey)
                            if (drone != null) {
                                openDroneTelemetry = drone
                                val idPart = drone.serialId.ifBlank { "UAV" }
                                deviceTypeLabel = "${drone.uaTypeLabel} ($idPart)"
                                if (localName.isNullOrBlank() && drone.serialId.isNotBlank()) {
                                    localName = "UAV-${drone.serialId.takeLast(6)}"
                                }
                                decodedSummary = buildString {
                                    append("Open Drone ID [0xFFFA]: $idPart")
                                    if (drone.droneLatDeg != null && drone.droneLonDeg != null) {
                                        append(" • %.5f, %.5f".format(java.util.Locale.US, drone.droneLatDeg, drone.droneLonDeg))
                                    }
                                    if (drone.heightAglM != null) {
                                        append(" • AGL %.1fm".format(java.util.Locale.US, drone.heightAglM))
                                    }
                                }
                            } else {
                                deviceTypeLabel = "Open Drone ID Beacon"
                                decodedSummary = "Service Data [0xFFFA Open Drone ID]: ${serviceDataBytes.toHexSpaced()}"
                            }
                        } else if (uuid16 == 0xFE2C) {
                            detectedEcosystem = EcosystemType.GOOGLE_FAST_PAIR
                            val modelId = if (serviceDataBytes.size >= 3) {
                                "Model 0x%02X%02X%02X".format(
                                    serviceDataBytes[0].toInt() and 0xFF,
                                    serviceDataBytes[1].toInt() and 0xFF,
                                    serviceDataBytes[2].toInt() and 0xFF
                                )
                            } else {
                                "Fast Pair Beacon"
                            }
                            deviceTypeLabel = "Google Fast Pair ($modelId)"
                            decodedSummary = "Service Data [$uuidHex Google Fast Pair]: $modelId (${serviceDataBytes.toHexSpaced()})"
                        } else if (uuid16 == 0xFD5A || uuid16 == 0xFD59) {
                            detectedEcosystem = EcosystemType.SMART_TAG_TRACKER
                            deviceTypeLabel = "Samsung SmartTag Tracker"
                            decodedSummary = "Service Data [$uuidHex Samsung SmartTag]: ${serviceDataBytes.toHexSpaced()}"
                        } else if (uuid16 == 0xFEED || uuid16 == 0xFEEC) {
                            detectedEcosystem = EcosystemType.SMART_TAG_TRACKER
                            deviceTypeLabel = "Tile BLE Tracker"
                            decodedSummary = "Service Data [$uuidHex Tile]: ${serviceDataBytes.toHexSpaced()}"
                        } else if (uuid16 == 0xFD44) {
                            detectedEcosystem = EcosystemType.APPLE_AIRTAG_FINDMY
                            deviceTypeLabel = "Apple FindMy Accessory"
                            decodedSummary = "Service Data [$uuidHex Apple FindMy]: ${serviceDataBytes.toHexSpaced()}"
                        } else {
                            decodedSummary = "Service Data [$uuidHex]: ${serviceDataBytes.toHexSpaced()}"
                        }
                    } else {
                        decodedSummary = "Service Data: ${payload.toHexSpaced()}"
                    }
                }

                0xFF -> {
                    if (payload.size >= 2) {
                        val cid = (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8)
                        companyId = cid
                        manufacturerPayload = payload
                        val vendor = VendorLookup.lookupCompanyName(cid)
                        companyName = vendor ?: "Company 0x${cid.toHex4()}"

                        when (cid) {
                            0x004C -> {
                                val appleInfo = parseAppleContinuity(payload)
                                continuitySubType = appleInfo.primarySubType
                                continuitySubTypeName = appleInfo.subTypeName
                                detectedEcosystem = appleInfo.ecosystem
                                deviceTypeLabel = appleInfo.deviceLabel
                                decodedSummary = "Apple (0x004C) • ${appleInfo.summary}"
                            }

                            0x0006 -> {
                                detectedEcosystem = EcosystemType.MICROSOFT_SWIFT_PAIR
                                val msInfo = parseMicrosoftBeacon(payload)
                                deviceTypeLabel = msInfo.deviceLabel
                                if (msInfo.embeddedName != null) {
                                    swiftPairExtractedName = msInfo.embeddedName
                                }
                                decodedSummary = "Microsoft (0x0006) • ${msInfo.summary}"
                            }

                            0x00E0 -> {
                                detectedEcosystem = EcosystemType.GOOGLE_FAST_PAIR
                                deviceTypeLabel = "Google Fast Pair / Nearby"
                                val vendorData = payload.copyOfRange(2, payload.size)
                                decodedSummary = "Google (0x00E0) • Fast Pair (${vendorData.toHexSpaced()})"
                            }

                            else -> {
                                val vendorEco = VendorLookup.lookupCompanyEcosystem(cid)
                                if (vendorEco != null && detectedEcosystem == null) {
                                    detectedEcosystem = vendorEco
                                    deviceTypeLabel = "${vendor ?: "BLE"} (${vendorEco.badgeLabel})"
                                }
                                val vendorData = payload.copyOfRange(2, payload.size)
                                decodedSummary = "${companyName} (0x${cid.toHex4()}): ${vendorData.toHexSpaced()}"
                            }
                        }
                    } else {
                        decodedSummary = "Manufacturer Data (short): ${payload.toHexSpaced()}"
                    }
                }

                else -> {
                    decodedSummary = "$typeName: ${payload.toHexSpaced()}"
                }
            }

            structures.add(
                AdStructure(
                    offset = structureOffset,
                    length = len,
                    type = adType,
                    typeName = typeName,
                    rawBytesHex = fullSlice.toHexSpaced(),
                    payloadHex = payload.toHexSpaced(),
                    decodedSummary = decodedSummary
                )
            )

            index += 1 + len
        }

        if (localName == null && swiftPairExtractedName != null) {
            localName = swiftPairExtractedName
        }

        val ouiInfo = macAddress?.let { VendorLookup.lookupOui(it) }
        if (companyName == null && ouiInfo != null) {
            companyName = ouiInfo.vendor
        }
        if (detectedEcosystem == null && ouiInfo?.category != null) {
            detectedEcosystem = ouiInfo.category
        }

        if (detectedEcosystem == null && localName != null) {
            val lowerName = localName.lowercase()
            if ("smarttag" in lowerName || "galaxy tag" in lowerName || lowerName.startsWith("tile")) {
                detectedEcosystem = EcosystemType.SMART_TAG_TRACKER
            } else if ("airtag" in lowerName) {
                detectedEcosystem = EcosystemType.APPLE_AIRTAG_FINDMY
            }
        }

        val finalEcosystem = detectedEcosystem ?: EcosystemType.GENERIC_BLE
        val finalLabel = deviceTypeLabel
            ?: ouiInfo?.roleHint
            ?: localName
            ?: companyName?.let { "$it BLE Device" }
            ?: "BLE Peripheral"

        val effectiveSlice = if (lastNonZeroEnd > 0) {
            rawBytes.copyOfRange(0, lastNonZeroEnd)
        } else {
            rawBytes
        }

        return ParsedBleFrame(
            rawBytes = effectiveSlice,
            rawHex = effectiveSlice.toHexSpaced(),
            adStructures = structures,
            localName = localName,
            txPowerDbm = txPowerDbm,
            serviceUuids = serviceUuids.toList(),
            companyId = companyId,
            companyName = companyName,
            manufacturerPayload = manufacturerPayload,
            continuitySubType = continuitySubType,
            continuitySubTypeName = continuitySubTypeName,
            ecosystem = finalEcosystem,
            deviceTypeLabel = finalLabel,
            openDroneFrame = openDroneTelemetry
        )
    }

    private data class AppleContinuityResult(
        val primarySubType: Int?,
        val subTypeName: String,
        val ecosystem: EcosystemType,
        val deviceLabel: String,
        val summary: String
    )

    private fun parseAppleContinuity(payload: ByteArray): AppleContinuityResult {
        if (payload.size < 3) {
            return AppleContinuityResult(
                primarySubType = null,
                subTypeName = "Continuity",
                ecosystem = EcosystemType.APPLE_OTHER,
                deviceLabel = "Apple Device",
                summary = "Short Continuity Frame"
            )
        }

        // Special check for iBeacon: [4C 00 02 15 <16B UUID> <2B major> <2B minor> <1B txPower>]
        val firstType = payload[2].toInt() and 0xFF
        if (firstType == 0x02 && payload.size >= 4 && (payload[3].toInt() and 0xFF) == 0x15) {
            return AppleContinuityResult(
                primarySubType = 0x02,
                subTypeName = "iBeacon (0x02)",
                ecosystem = EcosystemType.APPLE_OTHER,
                deviceLabel = "Apple iBeacon",
                summary = "iBeacon Proximity Beacon"
            )
        }

        // Walk chained Apple Continuity TLVs: [type][length][data...]
        val foundSubTypes = mutableListOf<Int>()
        var cursor = 2
        while (cursor < payload.size) {
            val subType = payload[cursor].toInt() and 0xFF
            foundSubTypes.add(subType)
            if (cursor + 1 >= payload.size) break
            // Masked length in Apple Continuity TLV (lower 6 bits in some frames, full byte in standard TLVs)
            val subLen = payload[cursor + 1].toInt() and 0xFF
            if (subLen == 0 || cursor + 2 + subLen > payload.size) {
                break
            }
            cursor += 2 + subLen
        }

        // Prioritize most specific gadget identifier when chained TLVs exist
        val priorityOrder = listOf(0x07, 0x12, 0x05, 0x0C, 0x10)
        val chosen = priorityOrder.firstOrNull { it in foundSubTypes } ?: firstType

        val (subName, eco, label) = when (chosen) {
            0x07 -> Triple(
                "Proximity Pairing (0x07)",
                EcosystemType.APPLE_AIRPODS,
                "AirPods / Beats"
            )
            0x12 -> Triple(
                "Offline Finding (0x12)",
                EcosystemType.APPLE_AIRTAG_FINDMY,
                "AirTag / FindMy Tracker"
            )
            0x10 -> Triple(
                "Nearby Info (0x10)",
                EcosystemType.APPLE_NEARBY_DEVICE,
                "Active iPhone / Mac"
            )
            0x0C -> Triple(
                "Handoff (0x0C)",
                EcosystemType.APPLE_HANDOFF,
                "Apple Handoff (Mac/iPhone/Watch)"
            )
            0x05 -> Triple(
                "AirDrop (0x05)",
                EcosystemType.APPLE_AIRDROP,
                "Apple AirDrop"
            )
            0x09 -> Triple(
                "AirPlay (0x09)",
                EcosystemType.APPLE_OTHER,
                "Apple TV / AirPlay Target"
            )
            0x0F -> Triple(
                "Nearby Action (0x0F)",
                EcosystemType.APPLE_NEARBY_DEVICE,
                "Apple Nearby Action"
            )
            else -> Triple(
                "Continuity (0x${chosen.toHex2()})",
                EcosystemType.APPLE_OTHER,
                "Apple Continuity Device"
            )
        }

        val allSubNames = foundSubTypes.distinct().joinToString("+") { "0x${it.toHex2()}" }
        return AppleContinuityResult(
            primarySubType = chosen,
            subTypeName = subName,
            ecosystem = eco,
            deviceLabel = label,
            summary = "$label [$allSubNames]"
        )
    }

    private data class MicrosoftBeaconResult(
        val deviceLabel: String,
        val embeddedName: String?,
        val summary: String
    )

    private fun parseMicrosoftBeacon(payload: ByteArray): MicrosoftBeaconResult {
        if (payload.size < 3) {
            return MicrosoftBeaconResult(
                deviceLabel = "Windows PC / Swift Pair",
                embeddedName = null,
                summary = "Microsoft Beacon"
            )
        }
        val beaconType = payload[2].toInt() and 0xFF
        return when (beaconType) {
            0x03 -> {
                // Microsoft Swift Pair: [06 00] [03] [subScenario] ...
                var embeddedName: String? = null
                if (payload.size > 4) {
                    val subScenario = payload[3].toInt() and 0xFF
                    val nameStart = when (subScenario) {
                        0x00 -> 4
                        0x01 -> 5
                        0x02 -> 8
                        else -> 4
                    }
                    if (nameStart < payload.size) {
                        val candidate = decodeSafeUtf8(payload.copyOfRange(nameStart, payload.size)).trim()
                        if (candidate.isNotEmpty() && candidate.all { it.code in 32..126 }) {
                            embeddedName = candidate
                        }
                    }
                }
                val label = if (embeddedName != null) {
                    "Swift Pair ($embeddedName)"
                } else {
                    "Windows PC / Swift Pair"
                }
                MicrosoftBeaconResult(
                    deviceLabel = label,
                    embeddedName = embeddedName,
                    summary = "$label [0x03]"
                )
            }

            0x01 -> {
                // Microsoft Rome / Connected Devices Platform (CDP)
                val deviceKindCode = if (payload.size >= 4) payload[3].toInt() and 0x3F else 0
                val osLabel = when (deviceKindCode) {
                    0x09 -> "Windows 10/11 Desktop"
                    0x0F -> "Windows 10/11 Laptop"
                    0x0B, 0x0C -> "Windows Device"
                    0x06 -> "Xbox Console"
                    else -> "Windows PC (Swift Pair / CDP)"
                }
                MicrosoftBeaconResult(
                    deviceLabel = osLabel,
                    embeddedName = null,
                    summary = "$osLabel [CDP 0x01]"
                )
            }

            else -> MicrosoftBeaconResult(
                deviceLabel = "Windows PC / Swift Pair",
                embeddedName = null,
                summary = "Microsoft Swift Pair / Beacon [0x${beaconType.toHex2()}]"
            )
        }
    }

    private fun parseUuid16List(payload: ByteArray): List<String> {
        val list = mutableListOf<String>()
        var i = 0
        while (i + 1 < payload.size) {
            val uuid16 = (payload[i].toInt() and 0xFF) or ((payload[i + 1].toInt() and 0xFF) shl 8)
            list.add("0x${uuid16.toHex4()}")
            i += 2
        }
        return list
    }

    private fun parseUuid32List(payload: ByteArray): List<String> {
        val list = mutableListOf<String>()
        var i = 0
        while (i + 3 < payload.size) {
            val uuid32 = (payload[i].toLong() and 0xFFL) or
                ((payload[i + 1].toLong() and 0xFFL) shl 8) or
                ((payload[i + 2].toLong() and 0xFFL) shl 16) or
                ((payload[i + 3].toLong() and 0xFFL) shl 24)
            list.add("0x%08X".format(uuid32))
            i += 4
        }
        return list
    }

    private fun parseUuid128List(payload: ByteArray): List<String> {
        val list = mutableListOf<String>()
        var i = 0
        while (i + 15 < payload.size) {
            // BLE 128-bit UUID is transmitted in little-endian byte order
            val b = ByteArray(16) { idx -> payload[i + 15 - idx] }
            val formatted = "%02X%02X%02X%02X-%02X%02X-%02X%02X-%02X%02X-%02X%02X%02X%02X%02X%02X".format(
                b[0].toInt() and 0xFF, b[1].toInt() and 0xFF, b[2].toInt() and 0xFF, b[3].toInt() and 0xFF,
                b[4].toInt() and 0xFF, b[5].toInt() and 0xFF,
                b[6].toInt() and 0xFF, b[7].toInt() and 0xFF,
                b[8].toInt() and 0xFF, b[9].toInt() and 0xFF,
                b[10].toInt() and 0xFF, b[11].toInt() and 0xFF, b[12].toInt() and 0xFF,
                b[13].toInt() and 0xFF, b[14].toInt() and 0xFF, b[15].toInt() and 0xFF
            )
            list.add(formatted)
            i += 16
        }
        return list
    }

    private fun decodeSafeUtf8(bytes: ByteArray): String {
        val cleanEnd = bytes.indexOfFirst { it == 0.toByte() }.let { if (it >= 0) it else bytes.size }
        return String(bytes, 0, cleanEnd, StandardCharsets.UTF_8)
    }

    private fun adTypeName(type: Int): String = when (type) {
        0x01 -> "Flags"
        0x02 -> "Incomplete 16-bit UUIDs"
        0x03 -> "Complete 16-bit UUIDs"
        0x04 -> "Incomplete 32-bit UUIDs"
        0x05 -> "Complete 32-bit UUIDs"
        0x06 -> "Incomplete 128-bit UUIDs"
        0x07 -> "Complete 128-bit UUIDs"
        0x08 -> "Shortened Local Name"
        0x09 -> "Complete Local Name"
        0x0A -> "Tx Power Level"
        0x12 -> "Slave Conn. Interval"
        0x16 -> "Service Data (16-bit UUID)"
        0x19 -> "Appearance"
        0x20 -> "Service Data (32-bit UUID)"
        0x21 -> "Service Data (128-bit UUID)"
        0x24 -> "URI"
        0xFF -> "Manufacturer Specific Data"
        else -> "AD Type 0x${type.toHex2()}"
    }

    fun ByteArray.toHexSpaced(): String =
        joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    private fun Int.toHex2(): String = "%02X".format(this and 0xFF)
    private fun Int.toHex4(): String = "%04X".format(this and 0xFFFF)
}
