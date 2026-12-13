package com.etherscope.core

import kotlin.math.abs

/**
 * Dual-band differential path-loss analyzer (2.4 GHz vs 5 / 6 GHz).
 * Pairs 2.4 GHz and 5/6 GHz radios hosted on the same physical Access Point via BSSID prefix
 * or normalized SSID root, subtracts Friis free-space frequency delta (`6.6 dB` for 5 GHz,
 * `8.0 dB` for 6 GHz), classifies structural wall obstacles, and derives per-target `adaptivePathLossN`.
 */
object DualBandWallAnalyzer {

    const val FREE_SPACE_DELTA_5GHZ_DB = 6.6f
    const val FREE_SPACE_DELTA_6GHZ_DB = 8.0f

    data class WallAssessment(
        val obstacleType: WallObstacleType,
        val excessHighBandLossDb: Float,
        val adaptivePathLossN: Float,
        val pairedTargetId: String
    )

    private val BandSuffixRegex = Regex(
        pattern = """(?i)[\s_\-.]*(2\.4g(hz)?|2g(hz)?|5g(hz)?|6g(hz)?|6e|wifi6|guest)$"""
    )

    /**
     * Evaluates excess high-band wall attenuation from a 2.4 GHz RSSI and a 5/6 GHz RSSI.
     */
    fun evaluatePair(
        rssi24Dbm: Float,
        rssiHighDbm: Float,
        highBand: RadioBand,
        pairedTargetId: String = ""
    ): WallAssessment {
        val freeSpaceDeltaDb = if (highBand == RadioBand.WIFI_6) {
            FREE_SPACE_DELTA_6GHZ_DB
        } else {
            FREE_SPACE_DELTA_5GHZ_DB
        }
        val excessLossDb = (rssi24Dbm - rssiHighDbm) - freeSpaceDeltaDb

        val obstacle = when {
            excessLossDb < 2.5f -> WallObstacleType.LOS
            excessLossDb <= 6.5f -> WallObstacleType.PARTITION_DOOR
            excessLossDb <= 13.0f -> WallObstacleType.ONE_SOLID_WALL
            else -> WallObstacleType.MULTI_CONCRETE_WALLS
        }

        val adaptiveN = when {
            excessLossDb < 2.5f -> {
                val t = (excessLossDb / 2.5f).coerceIn(0f, 1f)
                2.0f + 0.15f * t
            }
            excessLossDb <= 6.5f -> {
                val t = ((excessLossDb - 2.5f) / 4.0f).coerceIn(0f, 1f)
                2.30f + 0.35f * t
            }
            excessLossDb <= 13.0f -> {
                val t = ((excessLossDb - 6.5f) / 6.5f).coerceIn(0f, 1f)
                2.80f + 0.45f * t
            }
            else -> {
                val t = ((excessLossDb - 13.0f) / 8.0f).coerceIn(0f, 1f)
                3.40f + 0.20f * t
            }
        }.coerceIn(2.0f, 3.6f)

        return WallAssessment(
            obstacleType = obstacle,
            excessHighBandLossDb = excessLossDb,
            adaptivePathLossN = adaptiveN,
            pairedTargetId = pairedTargetId
        )
    }

    /**
     * Scans all discovered Wi-Fi Access Points, pairs co-located 2.4 GHz and 5/6 GHz radios,
     * and returns a map of `targetId -> WallAssessment`.
     */
    fun analyzeTargets(targets: Collection<ApCandidate>): Map<String, WallAssessment> {
        val lowBand = targets.filter { it.band == RadioBand.WIFI_24 }
        val highBand = targets.filter { it.band == RadioBand.WIFI_5 || it.band == RadioBand.WIFI_6 }
        if (lowBand.isEmpty() || highBand.isEmpty()) return emptyMap()

        val results = HashMap<String, WallAssessment>()
        for (ap24 in lowBand) {
            val matchHigh = highBand
                .filter { apHigh -> areSamePhysicalRouter(ap24, apHigh) }
                .minByOrNull { apHigh -> abs(ap24.rssiDbm - apHigh.rssiDbm) }
                ?: continue

            val for24 = evaluatePair(
                rssi24Dbm = ap24.rssiDbm,
                rssiHighDbm = matchHigh.rssiDbm,
                highBand = matchHigh.band,
                pairedTargetId = matchHigh.id
            )
            val forHigh = for24.copy(pairedTargetId = ap24.id)
            results[ap24.id] = for24
            results[matchHigh.id] = forHigh
        }
        return results
    }

    data class ApCandidate(
        val id: String,
        val bssid: String,
        val ssid: String,
        val band: RadioBand,
        val rssiDbm: Float
    )

    fun areSamePhysicalRouter(a: ApCandidate, b: ApCandidate): Boolean {
        if (a.id == b.id) return false
        if (bssidBelongsToSameChassis(a.bssid, b.bssid)) return true

        val rootA = normalizeSsidRoot(a.ssid)
        val rootB = normalizeSsidRoot(b.ssid)
        return rootA != null && rootA == rootB
    }

    fun normalizeSsidRoot(ssid: String): String? {
        val trimmed = ssid.trim()
        if (trimmed.isEmpty() || trimmed == "<Hidden SSID>") return null
        var cleaned = trimmed.replace(BandSuffixRegex, "").trim()
        cleaned = cleaned.replace(BandSuffixRegex, "").trim()
        return cleaned.lowercase().takeIf { it.length >= 3 }
    }

    fun bssidBelongsToSameChassis(bssidA: String, bssidB: String): Boolean {
        val octA = parseMacOctets(bssidA) ?: return false
        val octB = parseMacOctets(bssidB) ?: return false
        // Compare OUI bytes 1..3 (allowing LAA bit flip in byte 0 on virtual VAPs) and byte 4..5 nibbles
        if ((octA[0] and 0xFD) != (octB[0] and 0xFD)) return false
        if (octA[1] != octB[1] || octA[2] != octB[2] || octA[3] != octB[3]) return false
        val diff4 = abs(octA[4] - octB[4])
        val diff5 = abs(octA[5] - octB[5])
        return (diff4 == 0 && diff5 <= 0x0F) || (diff4 <= 0x02 && (octA[5] and 0xF0) == (octB[5] and 0xF0))
    }

    private fun parseMacOctets(mac: String): IntArray? {
        val parts = mac.trim().uppercase().replace('-', ':').split(':')
        if (parts.size != 6) return null
        val out = IntArray(6)
        for (i in 0 until 6) {
            out[i] = parts[i].toIntOrNull(16) ?: return null
        }
        return out
    }
}
