package com.etherscope.core

import androidx.compose.runtime.Immutable
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared, dependency-free compact JSON wire protocol between `:app` and `:wear` (v2.0.0).
 * Operates identically on Android ART and pure JVM unit tests (zero `org.json` stub issues)
 * while maintaining full backward compatibility and fault tolerance on partial/legacy payloads.
 */
object WearSyncCodec {

    const val PATH_RADAR_STATE = "/etherscope/radar_state"
    const val PATH_WATCH_COMMAND = "/etherscope/watch_command"
    const val PATH_ANCHOR_TELEMETRY = "/etherscope/anchor_telemetry"

    const val MULTICAST_GROUP_IP = "239.255.77.88"
    const val MULTICAST_PORT = 47788

    const val MAX_WATCH_TARGETS = 20

    enum class WatchCommandType {
        LOCK_TARGET,
        SET_SCALE,
        TOGGLE_SONAR,
        DROP_ANCHOR_HERE,
        PING_SYNC;

        companion object {
            fun fromWire(raw: String?): WatchCommandType? =
                entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
        }
    }

    @Immutable
    data class WatchCommand(
        val type: WatchCommandType,
        val targetId: String? = null,
        val scaleM: Float? = null,
        val sonarEnabled: Boolean? = null,
        val timestampMs: Long = 0L
    )

    @Immutable
    data class WatchTargetWireItem(
        val id: String,
        val name: String,
        val band: String,
        val distanceM: Float,
        val confidenceRadiusM: Float,
        val worldBearingRad: Float,
        val relativeBearingRad: Float,
        val relEstX: Float,
        val relEstY: Float,
        val relEstZ: Float,
        val elevationTier: String, // "FLOOR" | "TABLE" | "CEILING"
        val status: String,        // "ACTIVE" | "COASTING"
        val isDrone: Boolean = false,
        val relPilotX: Float? = null,
        val relPilotY: Float? = null,
        val wallType: String? = null
    )

    @Immutable
    data class WatchRadarStateWirePacket(
        val version: Int = 2,
        val isHeartbeatMode: Boolean = false,
        val scaleM: Float = 15f,
        val languageCode: String = "en", // "ru" | "en"
        val isBaselineActive: Boolean = false,
        val lockedTargetId: String? = null,
        val isAnchorPlaced: Boolean = false,
        val observerYawRad: Float = 0f,
        val targets: List<WatchTargetWireItem> = emptyList()
    )

    @Immutable
    data class AnchorSampleWire(
        val mac: String,
        val rssiDbm: Int,
        val freqMhz: Int,
        val timestampMs: Long
    )

    @Immutable
    data class AnchorTelemetryWireBatch(
        val senderId: String,
        val batchTimestampMs: Long,
        val items: List<AnchorSampleWire>
    )

    // -------------------------------------------------------------------------
    // Domain -> Wire mapping helpers for `:app`
    // -------------------------------------------------------------------------

    fun elevationTierToWire(tier: ElevationTier): String = when (tier) {
        ElevationTier.FLOOR_LOW -> "FLOOR"
        ElevationTier.DESK_MID -> "TABLE"
        ElevationTier.CEILING_HIGH -> "CEILING"
    }

    fun selectPriorityWatchTargets(
        filteredTargets: List<TargetUiItem>,
        lockedTargetId: String?,
        maxCount: Int = MAX_WATCH_TARGETS
    ): List<TargetUiItem> {
        if (filteredTargets.size <= maxCount) return filteredTargets
        return filteredTargets.sortedWith(
            compareBy<TargetUiItem> { t ->
                when {
                    t.id == lockedTargetId -> 0
                    t.ecosystem == EcosystemType.OPEN_DRONE_ID || t.isSuspiciousTracker -> 1
                    t.status == TargetStatus.ACTIVE -> 2
                    else -> 3
                }
            }.thenBy { it.distanceM }
        ).take(maxCount)
    }

    fun buildRadarStatePacket(
        pose: ObserverPose,
        filteredTargets: List<TargetUiItem>,
        isHeartbeatMode: Boolean,
        scaleM: Float,
        languageCode: String,
        isBaselineActive: Boolean,
        lockedTargetId: String?,
        isAnchorPlaced: Boolean
    ): WatchRadarStateWirePacket {
        val selected = selectPriorityWatchTargets(filteredTargets, lockedTargetId, MAX_WATCH_TARGETS)
        val wireTargets = ArrayList<WatchTargetWireItem>(selected.size)
        for (t in selected) {
            val dx = t.estX - pose.x
            val dy = t.estY - pose.y
            val dz = t.estZ - pose.z
            val wb = atan2(dy, dx)
            val isDrone = t.ecosystem == EcosystemType.OPEN_DRONE_ID || t.pilotLocalX != null
            val px = t.pilotLocalX?.let { it - pose.x }
            val py = t.pilotLocalY?.let { it - pose.y }
            val wireStatus = if (t.status == TargetStatus.ACTIVE) "ACTIVE" else "COASTING"
            wireTargets.add(
                WatchTargetWireItem(
                    id = t.id,
                    name = t.displayName.take(16),
                    band = t.band.name,
                    distanceM = round2(t.distanceM),
                    confidenceRadiusM = round2(t.confidenceRadiusM),
                    worldBearingRad = round3(wb),
                    relativeBearingRad = round3(t.relativeBearingRad),
                    relEstX = round2(dx),
                    relEstY = round2(dy),
                    relEstZ = round2(dz),
                    elevationTier = elevationTierToWire(t.elevationTier),
                    status = wireStatus,
                    isDrone = isDrone,
                    relPilotX = px?.let(::round2),
                    relPilotY = py?.let(::round2),
                    wallType = t.wallObstacle?.name
                )
            )
        }

        val normLang = if (languageCode.lowercase(Locale.ROOT).startsWith("ru")) "ru" else "en"
        return WatchRadarStateWirePacket(
            version = 2,
            isHeartbeatMode = isHeartbeatMode,
            scaleM = round1(scaleM.coerceIn(2f, 30f)),
            languageCode = normLang,
            isBaselineActive = isBaselineActive,
            lockedTargetId = lockedTargetId?.takeIf { it.isNotBlank() },
            isAnchorPlaced = isAnchorPlaced,
            observerYawRad = round3(pose.yawRad),
            targets = wireTargets
        )
    }

    // -------------------------------------------------------------------------
    // Encoders (UTF-8 compact JSON)
    // -------------------------------------------------------------------------

    fun encodeRadarState(packet: WatchRadarStateWirePacket): ByteArray {
        val sb = StringBuilder(256 + packet.targets.size * 128)
        sb.append('{')
        sb.append("\"v\":").append(packet.version)
        sb.append(",\"hb\":").append(packet.isHeartbeatMode)
        sb.append(",\"sc\":").append(fmt2(packet.scaleM))
        sb.append(",\"lang\":\"").append(escapeJson(packet.languageCode)).append('"')
        sb.append(",\"base\":").append(packet.isBaselineActive)
        sb.append(",\"anc\":").append(packet.isAnchorPlaced)
        sb.append(",\"yaw\":").append(fmt3(packet.observerYawRad))
        if (!packet.lockedTargetId.isNullOrBlank()) {
            sb.append(",\"lock\":\"").append(escapeJson(packet.lockedTargetId)).append('"')
        }
        sb.append(",\"t\":[")
        packet.targets.forEachIndexed { idx, t ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":\"").append(escapeJson(t.id)).append('"')
            sb.append(",\"n\":\"").append(escapeJson(t.name)).append('"')
            sb.append(",\"band\":\"").append(escapeJson(t.band)).append('"')
            sb.append(",\"d\":").append(fmt2(t.distanceM))
            sb.append(",\"cr\":").append(fmt2(t.confidenceRadiusM))
            sb.append(",\"wb\":").append(fmt3(t.worldBearingRad))
            sb.append(",\"b\":").append(fmt3(t.relativeBearingRad))
            sb.append(",\"x\":").append(fmt2(t.relEstX))
            sb.append(",\"y\":").append(fmt2(t.relEstY))
            sb.append(",\"z\":").append(fmt2(t.relEstZ))
            sb.append(",\"tier\":\"").append(escapeJson(t.elevationTier)).append('"')
            sb.append(",\"st\":\"").append(escapeJson(t.status)).append('"')
            if (t.isDrone) sb.append(",\"dr\":true")
            if (t.relPilotX != null && t.relPilotY != null) {
                sb.append(",\"px\":").append(fmt2(t.relPilotX))
                sb.append(",\"py\":").append(fmt2(t.relPilotY))
            }
            if (!t.wallType.isNullOrBlank()) {
                sb.append(",\"wall\":\"").append(escapeJson(t.wallType)).append('"')
            }
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeWatchCommand(cmd: WatchCommand): ByteArray {
        val sb = StringBuilder(96)
        sb.append('{')
        sb.append("\"cmd\":\"").append(cmd.type.name).append('"')
        if (cmd.targetId != null) {
            sb.append(",\"tid\":\"").append(escapeJson(cmd.targetId)).append('"')
        }
        if (cmd.scaleM != null) {
            sb.append(",\"sc\":").append(fmt2(cmd.scaleM))
        }
        if (cmd.sonarEnabled != null) {
            sb.append(",\"hb\":").append(cmd.sonarEnabled)
        }
        sb.append(",\"ts\":").append(cmd.timestampMs)
        sb.append('}')
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeAnchorTelemetry(batch: AnchorTelemetryWireBatch): ByteArray {
        val sb = StringBuilder(96 + batch.items.size * 64)
        sb.append('{')
        sb.append("\"sender\":\"").append(escapeJson(batch.senderId)).append('"')
        sb.append(",\"ts\":").append(batch.batchTimestampMs)
        sb.append(",\"items\":[")
        batch.items.forEachIndexed { idx, s ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"mac\":\"").append(escapeJson(s.mac)).append('"')
            sb.append(",\"rssi\":").append(s.rssiDbm)
            sb.append(",\"freq\":").append(s.freqMhz)
            sb.append(",\"ts\":").append(s.timestampMs)
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    // -------------------------------------------------------------------------
    // Fault-tolerant Decoders (never throw on partial/malformed payloads)
    // -------------------------------------------------------------------------

    fun decodeRadarState(bytes: ByteArray): WatchRadarStateWirePacket? =
        decodeRadarState(String(bytes, StandardCharsets.UTF_8))

    fun decodeRadarState(jsonText: String): WatchRadarStateWirePacket? {
        val map = MiniJsonParser.parseObject(jsonText) ?: return null
        if (map.containsKey("cmd") || map.containsKey("items") || (!map.containsKey("t") && !map.containsKey("yaw"))) return null
        val yaw = map.float("yaw", 0f)
        val hb = map.bool("hb", false)
        val scale = map.float("sc", 15f).coerceIn(2f, 30f)
        val langRaw = map.str("lang", "en").lowercase(Locale.ROOT)
        val lang = if (langRaw.startsWith("ru")) "ru" else "en"
        val base = map.bool("base", false)
        val anc = map.bool("anc", false)
        val lock = map.strOrNull("lock")?.takeIf { it.isNotBlank() }

        val rawList = map.objList("t")
        val parsed = ArrayList<WatchTargetWireItem>(rawList.size)
        for (item in rawList) {
            val id = item.str("id", "")
            if (id.isBlank()) continue
            val name = item.str("n", "RF")
            val band = item.str("band", "BLE")
            val dist = item.float("d", 10f).coerceAtLeast(0.05f)
            val conf = item.float("cr", 1.5f).coerceAtLeast(0.15f)
            val relB = item.float("b", 0f)
            val hasXY = item.containsKey("x") && item.containsKey("y")
            val wb = if (item.containsKey("wb")) {
                item.float("wb", yaw - relB)
            } else {
                yaw - relB
            }
            val rx = if (hasXY) item.float("x", 0f) else round2(dist * cos(wb))
            val ry = if (hasXY) item.float("y", 0f) else round2(dist * sin(wb))
            val rz = item.float("z", 0f)
            val tier = when (item.str("tier", "TABLE").uppercase(Locale.ROOT)) {
                "FLOOR", "FLOOR_LOW" -> "FLOOR"
                "CEILING", "CEILING_HIGH" -> "CEILING"
                else -> "TABLE"
            }
            val status = when (item.str("st", "ACTIVE").uppercase(Locale.ROOT)) {
                "COASTING", "STALE" -> "COASTING"
                else -> "ACTIVE"
            }
            val dr = item.bool("dr", false)
            val px = item.floatOrNull("px")
            val py = item.floatOrNull("py")
            val wall = item.strOrNull("wall")?.takeIf { it.isNotBlank() }

            parsed.add(
                WatchTargetWireItem(
                    id = id,
                    name = name,
                    band = band,
                    distanceM = dist,
                    confidenceRadiusM = conf,
                    worldBearingRad = wb,
                    relativeBearingRad = relB,
                    relEstX = rx,
                    relEstY = ry,
                    relEstZ = rz,
                    elevationTier = tier,
                    status = status,
                    isDrone = dr,
                    relPilotX = px,
                    relPilotY = py,
                    wallType = wall
                )
            )
        }

        return WatchRadarStateWirePacket(
            version = map.int("v", 1),
            isHeartbeatMode = hb,
            scaleM = scale,
            languageCode = lang,
            isBaselineActive = base,
            lockedTargetId = lock,
            isAnchorPlaced = anc,
            observerYawRad = yaw,
            targets = parsed
        )
    }

    fun decodeWatchCommand(bytes: ByteArray): WatchCommand? =
        decodeWatchCommand(String(bytes, StandardCharsets.UTF_8))

    fun decodeWatchCommand(jsonText: String): WatchCommand? {
        val map = MiniJsonParser.parseObject(jsonText) ?: return null
        val type = WatchCommandType.fromWire(map.strOrNull("cmd")) ?: return null
        return WatchCommand(
            type = type,
            targetId = map.strOrNull("tid"),
            scaleM = map.floatOrNull("sc"),
            sonarEnabled = map.boolOrNull("hb"),
            timestampMs = map.long("ts", 0L)
        )
    }

    fun decodeAnchorTelemetry(bytes: ByteArray, defaultNowMs: Long = 0L): AnchorTelemetryWireBatch? =
        decodeAnchorTelemetry(String(bytes, StandardCharsets.UTF_8), defaultNowMs)

    fun decodeAnchorTelemetry(jsonText: String, defaultNowMs: Long = 0L): AnchorTelemetryWireBatch? {
        val map = MiniJsonParser.parseObject(jsonText) ?: return null
        val sender = map.str("sender", "")
        val batchTs = map.long("ts", defaultNowMs)
        val rawItems = map.objList("items")
        if (rawItems.isEmpty() && !map.containsKey("items")) return null
        val items = ArrayList<AnchorSampleWire>(rawItems.size)
        for (it in rawItems) {
            val mac = it.str("mac", "").trim()
            if (mac.isEmpty()) continue
            val rssi = it.int("rssi", -90)
            val freq = it.int("freq", 2440)
            val sampleTs = it.long("ts", batchTs)
            items.add(
                AnchorSampleWire(
                    mac = mac,
                    rssiDbm = rssi,
                    freqMhz = freq,
                    timestampMs = sampleTs
                )
            )
        }
        return AnchorTelemetryWireBatch(
            senderId = sender,
            batchTimestampMs = batchTs,
            items = items
        )
    }

    // -------------------------------------------------------------------------
    // Numeric & JSON formatting helpers
    // -------------------------------------------------------------------------

    private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    private fun round3(v: Float): Float = (v * 1000f).roundToInt() / 1000f

    private fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)
    private fun fmt3(v: Float): String = String.format(Locale.US, "%.3f", v)

    private fun escapeJson(s: String): String {
        val sb = StringBuilder(s.length + 4)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    private fun Map<String, Any?>.str(key: String, default: String): String =
        (this[key] as? String) ?: default

    private fun Map<String, Any?>.strOrNull(key: String): String? =
        this[key] as? String

    private fun Map<String, Any?>.float(key: String, default: Float): Float =
        floatOrNull(key) ?: default

    private fun Map<String, Any?>.floatOrNull(key: String): Float? = when (val v = this[key]) {
        is Number -> v.toFloat()
        is String -> v.toFloatOrNull()
        else -> null
    }

    private fun Map<String, Any?>.int(key: String, default: Int): Int = when (val v = this[key]) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: default
        else -> default
    }

    private fun Map<String, Any?>.long(key: String, default: Long): Long = when (val v = this[key]) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: default
        else -> default
    }

    private fun Map<String, Any?>.bool(key: String, default: Boolean): Boolean =
        boolOrNull(key) ?: default

    private fun Map<String, Any?>.boolOrNull(key: String): Boolean? = when (val v = this[key]) {
        is Boolean -> v
        is String -> v.toBooleanStrictOrNull()
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.objList(key: String): List<Map<String, Any?>> {
        val list = this[key] as? List<*> ?: return emptyList()
        val out = ArrayList<Map<String, Any?>>(list.size)
        for (el in list) {
            if (el is Map<*, *>) {
                out.add(el as Map<String, Any?>)
            }
        }
        return out
    }

    /**
     * Minimal, zero-crash recursive descent JSON parser supporting objects, arrays,
     * escaped UTF-8 strings, numbers, booleans, and nulls.
     */
    private class MiniJsonParser(private val src: String) {
        private var pos = 0
        private val len = src.length

        companion object {
            fun parseObject(text: String): Map<String, Any?>? {
                return try {
                    val p = MiniJsonParser(text)
                    p.skipWs()
                    if (p.pos >= p.len || p.src[p.pos] != '{') null else p.readObject()
                } catch (_: Throwable) {
                    null
                }
            }
        }

        private fun skipWs() {
            while (pos < len && src[pos].isWhitespace()) pos++
        }

        private fun readValue(): Any? {
            skipWs()
            if (pos >= len) return null
            return when (src[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't', 'f' -> readBoolean()
                'n' -> readNull()
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // skip '{'
            skipWs()
            if (pos < len && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < len) {
                skipWs()
                if (pos >= len || src[pos] != '"') break
                val key = readString()
                skipWs()
                if (pos < len && src[pos] == ':') pos++
                val value = readValue()
                map[key] = value
                skipWs()
                if (pos < len && src[pos] == ',') {
                    pos++
                } else if (pos < len && src[pos] == '}') {
                    pos++
                    break
                } else {
                    break
                }
            }
            return map
        }

        private fun readArray(): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // skip '['
            skipWs()
            if (pos < len && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < len) {
                list.add(readValue())
                skipWs()
                if (pos < len && src[pos] == ',') {
                    pos++
                } else if (pos < len && src[pos] == ']') {
                    pos++
                    break
                } else {
                    break
                }
            }
            return list
        }

        private fun readString(): String {
            pos++ // skip opening '"'
            val sb = StringBuilder()
            while (pos < len) {
                val c = src[pos++]
                if (c == '"') break
                if (c == '\\' && pos < len) {
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (pos + 4 <= len) {
                            val hex = src.substring(pos, pos + 4)
                            hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun readBoolean(): Boolean {
            return if (src.startsWith("true", pos)) {
                pos += 4
                true
            } else if (src.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                pos++
                false
            }
        }

        private fun readNull(): Any? {
            if (src.startsWith("null", pos)) pos += 4 else pos++
            return null
        }

        private fun readNumber(): Number? {
            val start = pos
            while (pos < len && (src[pos].isDigit() || src[pos] in "-+.eE")) {
                pos++
            }
            val token = src.substring(start, pos)
            return if ('.' in token || 'e' in token || 'E' in token) {
                token.toDoubleOrNull()
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
            }
        }
    }
}
