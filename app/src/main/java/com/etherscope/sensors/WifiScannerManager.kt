package com.etherscope.sensors

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.etherscope.core.RadioBand
import com.etherscope.core.SpatialEngine
import com.etherscope.core.WifiIeParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Wi-Fi 2.4 / 5 / 6 GHz scanner with:
 * - Adaptive polling based on `WifiManager.isScanThrottleEnabled`:
 *   * `28_000 ms` polite interval when OS scan limit (4 scans / 2 min) is enabled;
 *   * `1_500 ms` **Turbo Mode** interval between scan completions when unthrottled via Shizuku / ADB;
 * - Instant `triggerImmediateScan()` wakeup right after scan throttling is disabled;
 * - Automatic IEEE 802.11mc Fine Timing Measurement (Wi-Fi RTT) hardware ranging.
 */
class WifiScannerManager(
    private val context: Context,
    private val spatialEngine: SpatialEngine,
    private val scope: CoroutineScope,
    private val ingestionScope: CoroutineScope = scope,
    private val onRawRssiForCalibration: ((targetId: String, rssiDbm: Int) -> Unit)? = null
) {
    companion object {
        const val THROTTLED_SCAN_INTERVAL_MS = 28_000L
        const val TURBO_SCAN_INTERVAL_MS = 1_500L
        private const val SCAN_COMPLETION_WAIT_MS = 4_000L
    }

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val wifiRttManager: WifiRttManager? =
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)) {
            context.getSystemService(Context.WIFI_RTT_RANGING_SERVICE) as? WifiRttManager
        } else {
            null
        }

    private val isRunning = AtomicBoolean(false)
    private val packetsCounter = AtomicInteger(0)
    private var scanLoopJob: Job? = null
    private var receiverRegistered = false

    private val immediateWakeupChannel = Channel<Unit>(Channel.CONFLATED)
    private val scanFinishedChannel = Channel<Unit>(Channel.CONFLATED)

    val isRttHardwareSupported: Boolean
        get() = wifiRttManager != null

    val isRttCurrentlyAvailable: Boolean
        get() = wifiRttManager?.isAvailable == true

    val isSystemScanThrottleEnabled: Boolean
        get() = try {
            wifiManager?.isScanThrottleEnabled ?: true
        } catch (_: Throwable) {
            true
        }

    private val scanResultsReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                harvestScanResultsAndTriggerRtt()
                scanFinishedChannel.trySend(Unit)
            }
        }
    }

    fun start() {
        if (isRunning.getAndSet(true)) return
        if (!PermissionHelper.hasLocationPermission(context)) {
            isRunning.set(false)
            return
        }

        registerScanReceiver()
        harvestScanResultsAndTriggerRtt()

        scanLoopJob = scope.launch {
            while (isActive && isRunning.get()) {
                // Drain any pending signals before starting a fresh cycle
                immediateWakeupChannel.tryReceive()
                scanFinishedChannel.tryReceive()

                tryTriggerActiveScan()

                val isThrottled = isSystemScanThrottleEnabled
                if (!isThrottled) {
                    // Turbo Mode: wait for scan completion broadcast (or up to 4s), then pause 1_500 ms
                    withTimeoutOrNull(SCAN_COMPLETION_WAIT_MS) {
                        select<Unit> {
                            scanFinishedChannel.onReceive { }
                            immediateWakeupChannel.onReceive { }
                        }
                    }
                    harvestScanResultsAndTriggerRtt()

                    withTimeoutOrNull(TURBO_SCAN_INTERVAL_MS) {
                        immediateWakeupChannel.receive()
                    }
                } else {
                    // Throttled OS mode (4 scans / 2 min): pause 28_000 ms, broken immediately by triggerImmediateScan()
                    withTimeoutOrNull(THROTTLED_SCAN_INTERVAL_MS) {
                        immediateWakeupChannel.receive()
                    }
                    harvestScanResultsAndTriggerRtt()
                }
            }
        }
    }

    /**
     * Cancels the current coroutine wait and immediately fires `wifiManager.startScan()`,
     * transitioning seamlessly into 1.5s Turbo Mode as soon as Shizuku disables throttling.
     */
    fun triggerImmediateScan() {
        if (!PermissionHelper.hasLocationPermission(context)) return
        if (!isRunning.get()) {
            start()
            return
        }
        tryTriggerActiveScan()
        immediateWakeupChannel.trySend(Unit)
    }

    fun stop() {
        if (!isRunning.getAndSet(false)) return
        scanLoopJob?.cancel()
        scanLoopJob = null
        unregisterScanReceiver()
    }

    fun drainPacketCount(): Int = packetsCounter.getAndSet(0)

    private fun registerScanReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(scanResultsReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(scanResultsReceiver, filter)
            }
            receiverRegistered = true
        } catch (_: Exception) {
            receiverRegistered = false
        }
    }

    private fun unregisterScanReceiver() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(scanResultsReceiver)
        } catch (_: Exception) {
            // Ignore if already unregistered
        } finally {
            receiverRegistered = false
        }
    }

    @Suppress("DEPRECATION")
    private fun tryTriggerActiveScan() {
        if (!PermissionHelper.hasLocationPermission(context)) return
        try {
            wifiManager?.startScan()
        } catch (_: SecurityException) {
            // Missing permission
        }
    }

    @SuppressLint("MissingPermission")
    private fun harvestScanResultsAndTriggerRtt() {
        if (!PermissionHelper.hasLocationPermission(context)) return
        val results = try {
            wifiManager?.scanResults ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
        if (results.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        ingestionScope.launch {
            refreshObserverLocationReference()
            val rttResponders = mutableListOf<ScanResult>()

            for (sr in results) {
                val bssid = sr.BSSID ?: continue
                val ssid = readSsidCompat(sr)
                val freqMhz = sr.frequency
                val band = classifyWifiBand(freqMhz)
                val chNumber = frequencyToChannelNumber(freqMhz)
                val widthMhz = channelWidthToMhz(sr.channelWidth)
                val channelInfo = buildChannelSummary(sr, freqMhz, band)
                val isRtt = sr.is80211mcResponder
                val ieInspection = extractInformationElementsCompat(sr, bssid)

                val id = spatialEngine.ingestWifiFast(
                    bssid = bssid,
                    ssid = ssid,
                    rssiDbm = sr.level,
                    band = band,
                    channelInfo = channelInfo,
                    is80211mcResponder = isRtt,
                    nowMs = nowMs,
                    centerFreqMhz = freqMhz,
                    channelNumber = chNumber.takeIf { it > 0 },
                    channelWidthMhz = widthMhz,
                    droneFromIe = ieInspection.droneTelemetry,
                    lciFromIe = ieInspection.lciInfo
                )
                packetsCounter.incrementAndGet()
                onRawRssiForCalibration?.invoke(id, sr.level)

                if (isRtt) {
                    rttResponders.add(sr)
                }
            }

            if (rttResponders.isNotEmpty()) {
                launchRttRanging(rttResponders)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun launchRttRanging(responders: List<ScanResult>) {
        val rttMgr = wifiRttManager ?: return
        if (!rttMgr.isAvailable) return
        if (!PermissionHelper.hasLocationPermission(context)) return

        val maxPeers = RangingRequest.getMaxPeers().coerceAtLeast(1)
        val selected = responders.sortedByDescending { it.level }.take(maxPeers)
        val request = try {
            RangingRequest.Builder()
                .addAccessPoints(selected)
                .build()
        } catch (_: Exception) {
            return
        }

        try {
            rttMgr.startRanging(
                request,
                ContextCompat.getMainExecutor(context),
                object : RangingResultCallback() {
                    override fun onRangingFailure(code: Int) = Unit

                    override fun onRangingResults(results: MutableList<RangingResult>) {
                        val nowMs = System.currentTimeMillis()
                        for (res in results) {
                            if (res.status == RangingResult.STATUS_SUCCESS) {
                                val mac = res.macAddress?.toString() ?: continue
                                val distM = res.distanceMm / 1000.0f
                                val stdDevM = res.distanceStdDevMm / 1000.0f
                                val rssi = res.rssi
                                if (distM > 0.05f && distM < 200f) {
                                    packetsCounter.incrementAndGet()
                                    ingestionScope.launch {
                                        spatialEngine.updateWifiRttDistance(
                                            bssid = mac,
                                            rttDistanceM = distM,
                                            rttStdDevM = stdDevM,
                                            rssiDbm = rssi,
                                            nowMs = nowMs
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            )
        } catch (_: SecurityException) {
            // Missing NEARBY_WIFI_DEVICES or ACCESS_FINE_LOCATION
        }
    }

    @Suppress("DEPRECATION")
    private fun readSsidCompat(sr: ScanResult): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sr.wifiSsid?.toString()?.removeSurrounding("\"") ?: sr.SSID.orEmpty()
        } else {
            sr.SSID.orEmpty()
        }
    }

    private fun classifyWifiBand(freqMhz: Int): RadioBand = when {
        freqMhz in 5925..7125 -> RadioBand.WIFI_6
        freqMhz >= 4900 -> RadioBand.WIFI_5
        else -> RadioBand.WIFI_24
    }

    private fun buildChannelSummary(sr: ScanResult, freqMhz: Int, band: RadioBand): String {
        val chNum = frequencyToChannelNumber(freqMhz)
        val widthStr = when (sr.channelWidth) {
            ScanResult.CHANNEL_WIDTH_20MHZ -> "20 MHz"
            ScanResult.CHANNEL_WIDTH_40MHZ -> "40 MHz"
            ScanResult.CHANNEL_WIDTH_80MHZ -> "80 MHz"
            ScanResult.CHANNEL_WIDTH_160MHZ -> "160 MHz"
            ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> "80+80 MHz"
            5 -> "320 MHz"
            else -> "20 MHz"
        }
        val stdStr = when (sr.wifiStandard) {
            ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6 (11ax)"
            8 -> "Wi-Fi 7 (11be)"
            ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5 (11ac)"
            ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4 (11n)"
            ScanResult.WIFI_STANDARD_LEGACY -> "802.11a/b/g"
            else -> band.label
        }
        val freqTag = when (band) {
            RadioBand.WIFI_24 -> "2.4 GHz"
            RadioBand.WIFI_5 -> "5 GHz"
            RadioBand.WIFI_6 -> "6 GHz"
            RadioBand.BLE -> "BLE"
        }
        val rttBadge = if (sr.is80211mcResponder) " • 802.11mc RTT" else ""
        return "$freqTag • Ch $chNum ($freqMhz MHz) • $widthStr • $stdStr$rttBadge"
    }

    private fun channelWidthToMhz(channelWidth: Int): Int = when (channelWidth) {
        ScanResult.CHANNEL_WIDTH_20MHZ -> 20
        ScanResult.CHANNEL_WIDTH_40MHZ -> 40
        ScanResult.CHANNEL_WIDTH_80MHZ -> 80
        ScanResult.CHANNEL_WIDTH_160MHZ,
        ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 160
        5 -> 320
        else -> 20
    }

    @SuppressLint("MissingPermission")
    private fun refreshObserverLocationReference() {
        if (!PermissionHelper.hasLocationPermission(context)) return
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            val gps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            val net = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            val best = when {
                gps != null && net != null -> if (gps.time >= net.time) gps else net
                gps != null -> gps
                else -> net
            } ?: return
            spatialEngine.setObserverGeoReference(
                latDeg = best.latitude,
                lonDeg = best.longitude,
                altM = if (best.hasAltitude()) best.altitude.toFloat() else 0f
            )
        } catch (_: Exception) {
            // Ignore location provider quirks
        }
    }

    private fun extractInformationElementsCompat(sr: ScanResult, bssid: String): WifiIeParser.WifiIeInspection {
        return try {
            val rawList = ArrayList<WifiIeParser.RawIe>()
            for (ie in sr.informationElements) {
                val buf = ie.bytes.duplicate()
                val arr = ByteArray(buf.remaining())
                buf.get(arr)
                rawList.add(WifiIeParser.RawIe(id = ie.id, bytes = arr))
            }
            if (rawList.isEmpty()) WifiIeParser.WifiIeInspection()
            else WifiIeParser.inspectInformationElements(rawList, bssid.uppercase())
        } catch (_: Throwable) {
            WifiIeParser.WifiIeInspection()
        }
    }

    private fun frequencyToChannelNumber(freqMhz: Int): Int = when {
        freqMhz == 2484 -> 14
        freqMhz in 2412..2472 -> (freqMhz - 2407) / 5
        freqMhz in 5000..5895 -> (freqMhz - 5000) / 5
        freqMhz in 5955..7115 -> (freqMhz - 5950) / 5
        else -> 0
    }
}
