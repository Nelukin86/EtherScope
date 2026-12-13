package com.etherscope.core

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt

private val EmptyFloatArray = FloatArray(0)

enum class RadioBand(val label: String) {
    BLE("BLE"),
    WIFI_24("Wi-Fi 2.4"),
    WIFI_5("Wi-Fi 5"),
    WIFI_6("Wi-Fi 6")
}

enum class TargetStatus {
    ACTIVE,
    COASTING,
    STALE
}

enum class ElevationTier {
    FLOOR_LOW,    // estZ < -0.5f
    DESK_MID,     // -0.5f .. +0.6f
    CEILING_HIGH  // estZ > +0.6f
}

enum class WallObstacleType(val defaultPathLossN: Float) {
    LOS(2.0f),
    PARTITION_DOOR(2.45f),
    ONE_SOLID_WALL(3.05f),
    MULTI_CONCRETE_WALLS(3.6f)
}

enum class EcosystemType(val badgeLabel: String) {
    OPEN_DRONE_ID("Open Drone ID (UAV)"),
    APPLE_AIRPODS("Apple AirPods / Beats"),
    APPLE_AIRTAG_FINDMY("Apple AirTag / FindMy"),
    SMART_TAG_TRACKER("SmartTag / Tile Tracker"),
    APPLE_NEARBY_DEVICE("Apple iPhone / Mac"),
    APPLE_HANDOFF("Apple Handoff"),
    APPLE_AIRDROP("Apple AirDrop"),
    APPLE_OTHER("Apple Continuity"),
    MICROSOFT_SWIFT_PAIR("Microsoft Swift Pair"),
    GOOGLE_FAST_PAIR("Google Fast Pair"),
    WIFI_AWARE_PEER("Wi-Fi Aware NAN Peer"),
    WIFI_RTT_AP("Wi-Fi 802.11mc RTT AP"),
    WIFI_AP("Wi-Fi Access Point"),
    SMART_WATCH("Smart Watch / Wearable"),
    AUDIO_DEVICE("Wireless Audio"),
    SMART_TV_MEDIA("Smart TV / Media"),
    IP_CAMERA_IOT("IP Camera / IoT"),
    GENERIC_BLE("BLE Peripheral");

    val isTrackerTag: Boolean
        get() = this == APPLE_AIRTAG_FINDMY || this == SMART_TAG_TRACKER
}

@Immutable
data class DroneTelemetry(
    val serialId: String = "",
    val uaTypeCode: Int = 0,
    val uaTypeLabel: String = "UAV",
    val droneLatDeg: Double? = null,
    val droneLonDeg: Double? = null,
    val baroAltitudeM: Float? = null,
    val geodeticAltitudeM: Float? = null,
    val heightAglM: Float? = null,
    val groundSpeedMps: Float = 0f,
    val verticalSpeedMps: Float = 0f,
    val trackHeadingDeg: Float = 0f,
    val operatorLatDeg: Double? = null,
    val operatorLonDeg: Double? = null,
    val operatorAltM: Float? = null,
    val operatorId: String? = null,
    val pilotLocalX: Float? = null,
    val pilotLocalY: Float? = null,
    val pilotDistanceM: Float? = null,
    val pilotAzimuthDeg: Float? = null
)

@Immutable
data class LciLocationInfo(
    val latitudeDeg: Double? = null,
    val longitudeDeg: Double? = null,
    val altitudeM: Float? = null,
    val floorNumber: Int? = null,
    val summary: String
)

@Immutable
data class AnchorNodeState(
    val isPlaced: Boolean = false,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val isReceivingTelemetry: Boolean = false,
    val peerPacketsReceived: Int = 0,
    val connectedWatchNodes: Int = 0,
    val udpBroadcastEnabled: Boolean = false
)

data class AdStructure(
    val offset: Int,
    val length: Int,
    val type: Int,
    val typeName: String,
    val rawBytesHex: String,
    val payloadHex: String,
    val decodedSummary: String
)

data class ParsedBleFrame(
    val rawBytes: ByteArray,
    val rawHex: String,
    val adStructures: List<AdStructure>,
    val localName: String?,
    val txPowerDbm: Int?,
    val serviceUuids: List<String>,
    val companyId: Int?,
    val companyName: String?,
    val manufacturerPayload: ByteArray?,
    val continuitySubType: Int?,
    val continuitySubTypeName: String?,
    val ecosystem: EcosystemType,
    val deviceTypeLabel: String,
    val openDroneFrame: DroneTelemetry? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedBleFrame) return false
        return rawBytes.contentEquals(other.rawBytes) &&
            localName == other.localName &&
            txPowerDbm == other.txPowerDbm &&
            serviceUuids == other.serviceUuids &&
            companyId == other.companyId &&
            continuitySubType == other.continuitySubType &&
            ecosystem == other.ecosystem &&
            openDroneFrame == other.openDroneFrame
    }

    override fun hashCode(): Int {
        var result = rawBytes.contentHashCode()
        result = 31 * result + (companyId ?: 0)
        result = 31 * result + ecosystem.hashCode()
        return result
    }
}

data class RssiSample(
    val timestampMs: Long,
    val rssiDbm: Float
)

@Immutable
data class ObserverPose(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val yawRad: Float = 0f,
    val pitchRad: Float = 0f,
    val rollRad: Float = 0f,
    val stepCount: Int = 0
) {
    /** Backward-compatible 2D horizontal heading alias. */
    val headingRad: Float
        get() = yawRad
}

@Immutable
data class TargetState(
    val id: String,
    val currentAddress: String,
    val previousAddresses: List<String>,
    val macRotated: Boolean,
    val macRotationCount: Int,
    val band: RadioBand,
    val displayName: String,
    val vendorName: String,
    val ecosystem: EcosystemType,
    val deviceTypeLabel: String,
    val rawRssiDbm: Int,
    val filteredRssiDbm: Float,
    val txPowerDbm: Int,
    val distanceM: Float,
    val rttDistanceM: Float?,
    val rttStdDevM: Float?,
    val is80211mcResponder: Boolean,
    val channelInfo: String?,
    val centerFreqMhz: Int? = null,
    val channelNumber: Int? = null,
    val channelWidthMhz: Int? = null,
    val estX: Float,
    val estY: Float,
    val estZ: Float = 0f,
    val elevationDeg: Float = 0f,
    val elevationTier: ElevationTier = ElevationTier.DESK_MID,
    val confidenceRadiusM: Float,
    val worldBearingRad: Float,
    val relativeBearingRad: Float,
    val isAzimuthConverged: Boolean = false,
    val status: TargetStatus = TargetStatus.ACTIVE,
    val ageSec: Int = 0,
    val isSuspiciousTracker: Boolean = false,
    val closeProximitySec: Int = 0,
    val wallObstacle: WallObstacleType? = null,
    val excessWallLossDb: Float? = null,
    val adaptivePathLossN: Float? = null,
    val droneTelemetry: DroneTelemetry? = null,
    val lciInfo: LciLocationInfo? = null,
    val anchorDistanceM: Float? = null,
    val rssiHistory: List<RssiSample>,
    val lastParsedFrame: ParsedBleFrame?,
    val lastSeenMs: Long,
    val packetCount: Long,
    val particles: List<Pair<Float, Float>>
)

/**
 * Lightweight, allocation-free UI projection of a radio target for 60 FPS RadarCanvas,
 * LazyColumn rows, AR HUD, and Spectrum Analyzer.
 * Deliberately excludes raw BLE bytes, AD structure lists, 120-sample sparklines, and particle lists.
 */
@Immutable
data class TargetUiItem(
    val id: String,
    val currentAddress: String,
    val macRotated: Boolean,
    val macRotationCount: Int,
    val band: RadioBand,
    val displayName: String,
    val vendorName: String,
    val ecosystem: EcosystemType,
    val filteredRssiDbm: Float,
    val rawRssiDbm: Int,
    val distanceM: Float,
    val confidenceRadiusM: Float,
    val rttDistanceM: Float?,
    val is80211mcResponder: Boolean,
    val channelInfo: String?,
    val centerFreqMhz: Int? = null,
    val channelNumber: Int? = null,
    val channelWidthMhz: Int? = null,
    val estX: Float,
    val estY: Float,
    val estZ: Float = 0f,
    val elevationDeg: Float = 0f,
    val elevationTier: ElevationTier = ElevationTier.DESK_MID,
    val relativeBearingRad: Float = 0f,
    val isAzimuthConverged: Boolean = false,
    val status: TargetStatus = TargetStatus.ACTIVE,
    val ageSec: Int = 0,
    val isSuspiciousTracker: Boolean = false,
    val closeProximitySec: Int = 0,
    val wallObstacle: WallObstacleType? = null,
    val droneHeightAglM: Float? = null,
    val pilotLocalX: Float? = null,
    val pilotLocalY: Float? = null
)

/**
 * Flat `[x0, y0, x1, y1, ...]` buffer for the single inspected/locked target's particle cloud.
 */
@Immutable
class PackedPoints2D(
    val xy: FloatArray = EmptyFloatArray,
    val count: Int = 0
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PackedPoints2D) return false
        if (count != other.count) return false
        for (i in 0 until count * 2) {
            if (xy[i] != other.xy[i]) return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = count
        for (i in 0 until minOf(count * 2, 16)) {
            result = 31 * result + xy[i].toBits()
        }
        return result
    }

    companion object {
        val Empty = PackedPoints2D()
    }
}

fun TargetState.toUiItem(): TargetUiItem = TargetUiItem(
    id = id,
    currentAddress = currentAddress,
    macRotated = macRotated,
    macRotationCount = macRotationCount,
    band = band,
    displayName = displayName,
    vendorName = vendorName,
    ecosystem = ecosystem,
    filteredRssiDbm = (filteredRssiDbm * 10f).roundToInt() / 10f,
    rawRssiDbm = rawRssiDbm,
    distanceM = (distanceM * 20f).roundToInt() / 20f,
    confidenceRadiusM = (confidenceRadiusM * 20f).roundToInt() / 20f,
    rttDistanceM = rttDistanceM,
    is80211mcResponder = is80211mcResponder,
    channelInfo = channelInfo,
    centerFreqMhz = centerFreqMhz,
    channelNumber = channelNumber,
    channelWidthMhz = channelWidthMhz,
    estX = estX,
    estY = estY,
    estZ = estZ,
    elevationDeg = elevationDeg,
    elevationTier = elevationTier,
    relativeBearingRad = relativeBearingRad,
    isAzimuthConverged = isAzimuthConverged,
    status = status,
    ageSec = ageSec,
    isSuspiciousTracker = isSuspiciousTracker,
    closeProximitySec = closeProximitySec,
    wallObstacle = wallObstacle,
    droneHeightAglM = droneTelemetry?.heightAglM ?: droneTelemetry?.geodeticAltitudeM,
    pilotLocalX = droneTelemetry?.pilotLocalX,
    pilotLocalY = droneTelemetry?.pilotLocalY
)
