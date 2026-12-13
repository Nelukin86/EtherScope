package com.etherscope.core

object VendorLookup {

    enum class BleAddressType {
        PUBLIC_OR_UNKNOWN,
        RESOLVABLE_PRIVATE,
        STATIC_RANDOM,
        NON_RESOLVABLE_PRIVATE
    }

    data class OuiEntry(
        val vendor: String,
        val category: EcosystemType? = null,
        val roleHint: String? = null
    )

    const val VENDOR_BLE_RPA = "Private MAC (BLE RPA)"
    const val VENDOR_BLE_STATIC = "Private MAC (BLE Static)"
    const val VENDOR_BLE_NRPA = "Private MAC (BLE NRPA)"
    const val VENDOR_WIFI_PRIVATE = "Private / Virtual BSSID"
    const val VENDOR_WIFI_GENERIC = "Wi-Fi AP Vendor"
    const val VENDOR_UNKNOWN = "Unknown Vendor"

    private val bluetoothCompanyIds: Map<Int, Pair<String, EcosystemType?>> = mapOf(
        0x004C to ("Apple, Inc." to EcosystemType.APPLE_OTHER),
        0x0006 to ("Microsoft" to EcosystemType.MICROSOFT_SWIFT_PAIR),
        0x00E0 to ("Google" to EcosystemType.GOOGLE_FAST_PAIR),
        0x0075 to ("Samsung Electronics" to null),
        0x038F to ("Xiaomi Inc." to null),
        0x0157 to ("Huami / Zepp (Amazfit)" to EcosystemType.SMART_WATCH),
        0x0087 to ("Garmin International" to EcosystemType.SMART_WATCH),
        0x02D5 to ("OMRON Healthcare" to null),
        0x0059 to ("Nordic Semiconductor" to null),
        0x012D to ("Sony Corporation" to EcosystemType.AUDIO_DEVICE),
        0x009E to ("Bose Corporation" to EcosystemType.AUDIO_DEVICE),
        0x0057 to ("Harman International (JBL)" to EcosystemType.AUDIO_DEVICE),
        0x000A to ("Qualcomm Technologies (CSR / aptX)" to EcosystemType.AUDIO_DEVICE),
        0x001D to ("Qualcomm" to null),
        0x0002 to ("Intel Corp." to null),
        0x000F to ("Broadcom" to null),
        0x0046 to ("MediaTek, Inc." to null),
        0x0171 to ("Amazon.com Services" to EcosystemType.IP_CAMERA_IOT),
        0x01DA to ("Logitech International" to null),
        0x0310 to ("Tile, Inc." to EcosystemType.SMART_TAG_TRACKER),
        0x08C3 to ("Chipolo d.o.o." to EcosystemType.SMART_TAG_TRACKER),
        0x0499 to ("Ruuvi Innovations" to EcosystemType.IP_CAMERA_IOT),
        0x02E5 to ("Espressif Inc." to EcosystemType.IP_CAMERA_IOT),
        0x07D0 to ("Tuya Smart" to EcosystemType.IP_CAMERA_IOT),
        0x027D to ("HUAWEI Technologies" to EcosystemType.SMART_WATCH),
        0x058E to ("Meta Platforms Technologies" to null),
        0x0822 to ("Flipper Devices Inc." to null),
        0x00D2 to ("Dialog Semiconductor" to null),
        0x004D to ("Staccato / TP-Link" to null),
        0x0397 to ("LEGO System A/S" to null),
        0x01A9 to ("Canon Inc." to null),
        0x05A7 to ("Sonos Inc" to EcosystemType.AUDIO_DEVICE),
        0x03C2 to ("Snapchat / Spectacles" to null),
        0x065F to ("Roborock" to EcosystemType.IP_CAMERA_IOT)
    )

    private val macOuiPrefixes: Map<String, OuiEntry> = mapOf(
        // Routers & Enterprise Wi-Fi APs
        "50:C7:BF" to OuiEntry("TP-Link Technologies", EcosystemType.WIFI_AP, "Wi-Fi Router"),
        "C0:25:E9" to OuiEntry("TP-Link Technologies", EcosystemType.WIFI_AP, "Wi-Fi Router"),
        "E8:DE:27" to OuiEntry("TP-Link Technologies", EcosystemType.WIFI_AP, "Wi-Fi Router"),
        "B0:BE:76" to OuiEntry("TP-Link Technologies", EcosystemType.WIFI_AP, "Wi-Fi Router"),
        "04:D4:C4" to OuiEntry("ASUSTek Computer", EcosystemType.WIFI_AP, "ASUS Router"),
        "2C:FD:A1" to OuiEntry("ASUSTek Computer", EcosystemType.WIFI_AP, "ASUS Router"),
        "F0:2F:74" to OuiEntry("ASUSTek Computer", EcosystemType.WIFI_AP, "ASUS Router"),
        "48:8F:5A" to OuiEntry("MikroTik", EcosystemType.WIFI_AP, "MikroTik RouterOS"),
        "C4:AD:34" to OuiEntry("MikroTik", EcosystemType.WIFI_AP, "MikroTik RouterOS"),
        "DC:2C:6E" to OuiEntry("MikroTik", EcosystemType.WIFI_AP, "MikroTik RouterOS"),
        "24:5A:4C" to OuiEntry("Ubiquiti Inc.", EcosystemType.WIFI_AP, "UniFi Access Point"),
        "78:8A:20" to OuiEntry("Ubiquiti Inc.", EcosystemType.WIFI_AP, "UniFi Access Point"),
        "F0:9F:C2" to OuiEntry("Ubiquiti Inc.", EcosystemType.WIFI_AP, "UniFi Access Point"),
        "50:FF:20" to OuiEntry("Keenetic Limited", EcosystemType.WIFI_AP, "Keenetic Router"),
        "A0:40:A0" to OuiEntry("NETGEAR", EcosystemType.WIFI_AP, "Netgear Router"),
        "9C:3D:CF" to OuiEntry("NETGEAR", EcosystemType.WIFI_AP, "Netgear Orbi AP"),
        "CC:46:D6" to OuiEntry("Cisco Systems", EcosystemType.WIFI_AP, "Cisco Meraki / Catalyst"),
        "48:DB:50" to OuiEntry("Huawei Technologies", EcosystemType.WIFI_AP, "Huawei Router"),
        "28:87:BA" to OuiEntry("Google Nest Wi-Fi", EcosystemType.WIFI_RTT_AP, "Google Wi-Fi RTT AP"),

        // Smart TVs & Media
        "38:8C:50" to OuiEntry("LG Electronics", EcosystemType.SMART_TV_MEDIA, "LG webOS Smart TV"),
        "A8:23:FE" to OuiEntry("LG Electronics", EcosystemType.SMART_TV_MEDIA, "LG Smart TV"),
        "BC:14:85" to OuiEntry("Samsung Electronics", EcosystemType.SMART_TV_MEDIA, "Samsung Tizen TV"),
        "8C:79:F5" to OuiEntry("Samsung Electronics", EcosystemType.SMART_TV_MEDIA, "Samsung Smart TV"),
        "04:5D:4B" to OuiEntry("Sony Corporation", EcosystemType.SMART_TV_MEDIA, "Sony Bravia TV"),
        "64:BC:0C" to OuiEntry("TCL King Electrical", EcosystemType.SMART_TV_MEDIA, "TCL Android TV"),

        // IP Cameras & IoT
        "44:19:B6" to OuiEntry("Hikvision Digital", EcosystemType.IP_CAMERA_IOT, "Hikvision IP Camera"),
        "C0:56:E3" to OuiEntry("Hikvision Digital", EcosystemType.IP_CAMERA_IOT, "Hikvision IP Camera"),
        "BC:AD:28" to OuiEntry("Hikvision Digital", EcosystemType.IP_CAMERA_IOT, "Hikvision IP Camera"),
        "3C:EF:8C" to OuiEntry("Dahua Technology", EcosystemType.IP_CAMERA_IOT, "Dahua IP Camera"),
        "E0:50:8B" to OuiEntry("Dahua Technology", EcosystemType.IP_CAMERA_IOT, "Dahua IP Camera"),
        "54:EF:44" to OuiEntry("Lumi United (Aqara)", EcosystemType.IP_CAMERA_IOT, "Aqara Smart Hub/Cam"),
        "78:11:DC" to OuiEntry("Xiaomi Communications", EcosystemType.IP_CAMERA_IOT, "Xiaomi Mi Home IoT"),
        "24:0A:C4" to OuiEntry("Espressif Inc.", EcosystemType.IP_CAMERA_IOT, "ESP32 IoT Node"),
        "30:AE:A4" to OuiEntry("Espressif Inc.", EcosystemType.IP_CAMERA_IOT, "ESP32 IoT Node"),
        "A4:CF:12" to OuiEntry("Espressif Inc.", EcosystemType.IP_CAMERA_IOT, "ESP8266/ESP32 Node"),
        "D8:1F:12" to OuiEntry("Tuya Smart Inc.", EcosystemType.IP_CAMERA_IOT, "Tuya Smart Camera/Plug"),

        // Wearables & Audio
        "00:1A:7D" to OuiEntry("Garmin International", EcosystemType.SMART_WATCH, "Garmin Watch"),
        "10:C6:FC" to OuiEntry("Garmin International", EcosystemType.SMART_WATCH, "Garmin Wearable"),
        "04:52:C7" to OuiEntry("Bose Corporation", EcosystemType.AUDIO_DEVICE, "Bose Headphones"),
        "FC:F1:52" to OuiEntry("Sony Corporation", EcosystemType.AUDIO_DEVICE, "Sony Audio"),
        "00:22:37" to OuiEntry("Harman / JBL", EcosystemType.AUDIO_DEVICE, "JBL Speaker"),

        // Apple & Intel NICs
        "F0:18:98" to OuiEntry("Apple, Inc.", EcosystemType.APPLE_NEARBY_DEVICE, "Apple Device"),
        "BC:D0:74" to OuiEntry("Apple, Inc.", EcosystemType.APPLE_NEARBY_DEVICE, "Apple Device"),
        "A4:83:E7" to OuiEntry("Apple, Inc.", EcosystemType.APPLE_NEARBY_DEVICE, "Apple Device"),
        "3C:97:0E" to OuiEntry("Intel Corporate", null, "Intel Wireless NIC"),
        "8C:8D:28" to OuiEntry("Intel Corporate", null, "Intel Wi-Fi 6E NIC")
    )

    fun lookupCompanyName(companyId: Int): String? = bluetoothCompanyIds[companyId]?.first

    fun lookupCompanyEcosystem(companyId: Int): EcosystemType? = bluetoothCompanyIds[companyId]?.second

    fun lookupOui(macAddress: String): OuiEntry? {
        val normalized = macAddress.trim().uppercase().replace('-', ':')
        if (normalized.length < 8) return null
        val prefix = normalized.substring(0, 8)
        return macOuiPrefixes[prefix]
    }

    /**
     * Classifies BLE random addresses per Bluetooth Core Specification Vol 6, Part B, §1.3.2.
     * In standard MSB-first string notation `B0:B1:B2:B3:B4:B5`:
     * - `(b0 and 0xC0) == 0x40` -> Resolvable Private Address (RPA, e.g. `6C:11:22:33:44:55`)
     * - `(b0 and 0xC0) == 0xC0` -> Static Random Address (e.g. `DE:7F:44:10:9A:03`)
     * - `(b0 and 0xC0) == 0x00` with IEEE LAA bit `(b0 and 0x02) != 0` -> Non-Resolvable Private Address
     */
    fun classifyBleAddress(macAddress: String): BleAddressType {
        if (lookupOui(macAddress) != null) return BleAddressType.PUBLIC_OR_UNKNOWN
        val b0 = parseFirstOctet(macAddress) ?: return BleAddressType.PUBLIC_OR_UNKNOWN
        return when (b0 and 0xC0) {
            0x40 -> BleAddressType.RESOLVABLE_PRIVATE
            0xC0 -> BleAddressType.STATIC_RANDOM
            0x00 -> if ((b0 and 0x02) != 0) BleAddressType.NON_RESOLVABLE_PRIVATE else BleAddressType.PUBLIC_OR_UNKNOWN
            else -> if ((b0 and 0x02) != 0) BleAddressType.NON_RESOLVABLE_PRIVATE else BleAddressType.PUBLIC_OR_UNKNOWN
        }
    }

    fun isBleRandomAddress(macAddress: String): Boolean =
        classifyBleAddress(macAddress) != BleAddressType.PUBLIC_OR_UNKNOWN

    fun describePrivateBleAddress(macAddress: String): String? = when (classifyBleAddress(macAddress)) {
        BleAddressType.RESOLVABLE_PRIVATE -> VENDOR_BLE_RPA
        BleAddressType.STATIC_RANDOM -> VENDOR_BLE_STATIC
        BleAddressType.NON_RESOLVABLE_PRIVATE -> VENDOR_BLE_NRPA
        BleAddressType.PUBLIC_OR_UNKNOWN -> null
    }

    /**
     * Checks bit 1 of the first octet (Locally Administered Address bit in IEEE 802 Wi-Fi BSSIDs).
     */
    fun isLocallyAdministeredMac(macAddress: String): Boolean {
        val b0 = parseFirstOctet(macAddress) ?: return false
        return (b0 and 0x02) != 0
    }

    private fun parseFirstOctet(macAddress: String): Int? {
        val normalized = macAddress.trim().uppercase().replace('-', ':')
        if (normalized.length < 2) return null
        return normalized.substring(0, 2).toIntOrNull(16)
    }
}
