package com.etherscope.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.etherscope.R
import com.etherscope.core.TargetState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat {
    JSON,
    CSV
}

object AirspaceExporter {

    fun shareSnapshot(
        context: Context,
        format: ExportFormat,
        state: RadarUiState,
        fullTargets: List<TargetState>,
        compassDeg: Float
    ) {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        val (fileName, mimeType, payload) = when (format) {
            ExportFormat.JSON -> Triple(
                "etherscope_snapshot_$stamp.json",
                "application/json",
                buildJsonPayload(state, fullTargets, compassDeg)
            )
            ExportFormat.CSV -> Triple(
                "etherscope_snapshot_$stamp.csv",
                "text/csv",
                buildCsvPayload(fullTargets)
            )
        }

        val outFile = File(exportDir, fileName)
        outFile.writeText(payload, StandardCharsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile
        )

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "EtherScope RF Snapshot ($stamp)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooserTitle = context.resources.getString(R.string.export_chooser_title)
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun buildJsonPayload(
        state: RadarUiState,
        fullTargets: List<TargetState>,
        compassDeg: Float
    ): String {
        val root = JSONObject()
        root.put("version", "EtherScope v2.0")
        root.put("exportedAtEpochMs", System.currentTimeMillis())
        root.put("simulationMode", state.simulationMode)
        root.put("pathLossExponentN", state.pathLossN.toDouble())
        root.put(
            "observerPose",
            JSONObject().apply {
                put("x", state.observerPose.x.toDouble())
                put("y", state.observerPose.y.toDouble())
                put("z", state.observerPose.z.toDouble())
                put("headingDeg", compassDeg.toDouble())
                put("steps", state.observerPose.stepCount)
            }
        )

        val targetsArray = JSONArray()
        for (t in fullTargets) {
            targetsArray.put(targetToJson(t))
        }
        root.put("targetCount", fullTargets.size)
        root.put("targets", targetsArray)
        return root.toString(2)
    }

    private fun targetToJson(t: TargetState): JSONObject {
        val bearingDeg = Math.toDegrees(t.relativeBearingRad.toDouble())
        return JSONObject().apply {
            put("id", t.id)
            put("displayName", t.displayName)
            put("band", t.band.label)
            put("macAddress", t.currentAddress)
            put("previousAddresses", JSONArray(t.previousAddresses))
            put("macRotated", t.macRotated)
            put("vendor", t.vendorName)
            put("ecosystem", t.ecosystem.name)
            put("status", t.status.name)
            put("ageSec", t.ageSec)
            put("rawRssiDbm", t.rawRssiDbm)
            put("filteredRssiDbm", String.format(Locale.US, "%.2f", t.filteredRssiDbm).toDouble())
            put("distanceM", String.format(Locale.US, "%.2f", t.distanceM).toDouble())
            put("confidenceRadiusM", String.format(Locale.US, "%.2f", t.confidenceRadiusM).toDouble())
            if (t.rttDistanceM != null) {
                put("rttDistanceM", String.format(Locale.US, "%.2f", t.rttDistanceM).toDouble())
            }
            put("estX", String.format(Locale.US, "%.2f", t.estX).toDouble())
            put("estY", String.format(Locale.US, "%.2f", t.estY).toDouble())
            put("estZ", String.format(Locale.US, "%.2f", t.estZ).toDouble())
            put("elevationTier", t.elevationTier.name)
            put("relativeBearingDeg", String.format(Locale.US, "%.1f", bearingDeg).toDouble())
            put("isAzimuthConverged", t.isAzimuthConverged)
            put("isSuspiciousTracker", t.isSuspiciousTracker)
            t.wallObstacle?.let { wall -> put("wallObstacle", wall.name) }
            t.droneTelemetry?.let { drone ->
                put("droneSerial", drone.serialId)
                drone.droneLatDeg?.let { put("droneLat", it) }
                drone.droneLonDeg?.let { put("droneLon", it) }
                drone.operatorLatDeg?.let { put("pilotLat", it) }
                drone.operatorLonDeg?.let { put("pilotLon", it) }
            }
            t.channelInfo?.let { put("channelInfo", it) }
            t.centerFreqMhz?.let { put("centerFreqMhz", it) }
            t.channelWidthMhz?.let { put("channelWidthMhz", it) }
            put("packetCount", t.packetCount)
            t.lastParsedFrame?.let { parsed ->
                put("rawBleHex", parsed.rawHex)
            }
        }
    }

    fun buildCsvPayload(fullTargets: List<TargetState>): String {
        val sb = StringBuilder()
        sb.appendLine(
            "id,name,band,mac,vendor,ecosystem,status,age_s,rssi_dbm,distance_m,confidence_m," +
                "est_x,est_y,bearing_deg,azimuth_converged,tracker_alert,channel_info,packets,raw_hex"
        )
        for (t in fullTargets) {
            val bearingDeg = Math.toDegrees(t.relativeBearingRad.toDouble())
            val row = listOf(
                csvEscape(t.id),
                csvEscape(t.displayName),
                csvEscape(t.band.label),
                csvEscape(t.currentAddress),
                csvEscape(t.vendorName),
                csvEscape(t.ecosystem.name),
                csvEscape(t.status.name),
                t.ageSec.toString(),
                String.format(Locale.US, "%.1f", t.filteredRssiDbm),
                String.format(Locale.US, "%.2f", t.distanceM),
                String.format(Locale.US, "%.2f", t.confidenceRadiusM),
                String.format(Locale.US, "%.2f", t.estX),
                String.format(Locale.US, "%.2f", t.estY),
                String.format(Locale.US, "%.1f", bearingDeg),
                t.isAzimuthConverged.toString(),
                t.isSuspiciousTracker.toString(),
                csvEscape(t.channelInfo ?: ""),
                t.packetCount.toString(),
                csvEscape(t.lastParsedFrame?.rawHex ?: "")
            )
            sb.appendLine(row.joinToString(","))
        }
        return sb.toString()
    }

    private fun csvEscape(value: String): String {
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            return "\"${value.replace("\"", "\"\"")}\""
        }
        return value
    }
}
