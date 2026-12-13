package com.etherscope.wear.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standalone Wear OS Wi-Fi 2.4 / 5 / 6 GHz scanner with smart Wear OS Wi-Fi chip wake-up:
 * - On Wear OS, an active Bluetooth link to a phone puts the Wi-Fi chip to sleep.
 *   [WearWifiScanner] wakes the watch Wi-Fi radio via `ConnectivityManager.requestNetwork(TRANSPORT_WIFI)`
 *   during active scan windows (or continuously when `forceWifiAwake == true`) and **guarantees**
 *   `unregisterNetworkCallback` on pause/stop so battery is never leaked;
 * - Auto-detects `wifiManager.isScanThrottleEnabled`:
 *   * `1_500 ms` Turbo loop when scan throttling is disabled via ADB (`cmd wifi set-scan-throttle-enabled false`);
 *   * `18_000 ms` standard loop when OS throttling is active.
 */
class WearWifiScanner(
    private val context: Context,
    private val spatialEngine: SpatialEngine,
    private val scope: CoroutineScope,
    private val ingestionScope: CoroutineScope = scope,
    private val onRawRssiForCalibration: ((targetId: String, rssiDbm: Int) -> Unit)? = null
) {
    companion object {
        const val TURBO_INTERVAL_MS = 1_500L
        const val THROTTLED_INTERVAL_MS = 18_000L
        private const val SCAN_WAIT_TIMEOUT_MS = 4_000L

        fun hasWifiScanPermissions(context: Context): Boolean {
            val hasLoc = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

            val hasNearby = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.NEARBY_WIFI_DEVICES
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            return hasLoc || hasNearby
        }
    }

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val running = AtomicBoolean(false)
    private val networkLeaseActive = AtomicBoolean(false)
    private val wifiTransportAvailable = AtomicBoolean(false)
    private val packetCounter = AtomicInteger(0)

    @Volatile
    var forceWifiAwake: Boolean = false
        private set

    private var loopJob: Job? = null
    private var receiverRegistered = false

    private val wakeupChannel = Channel<Unit>(Channel.CONFLATED)
    private val scanCompleteChannel = Channel<Unit>(Channel.CONFLATED)

    private val wifiNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            wifiTransportAvailable.set(true)
        }

        override fun onLost(network: Network) {
            wifiTransportAvailable.set(false)
        }

        override fun onUnavailable() {
            wifiTransportAvailable.set(false)
        }
    }

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                harvestScanResults()
                scanCompleteChannel.trySend(Unit)
            }
        }
    }

    val isSystemScanThrottleEnabled: Boolean
        get() = try {
            wifiManager?.isScanThrottleEnabled ?: true
        } catch (_: Throwable) {
            true
        }

    val isWifiLeaseHeld: Boolean
        get() = networkLeaseActive.get()

    val isWifiRadioActive: Boolean
        get() = try {
            if (wifiTransportAvailable.get() || networkLeaseActive.get()) {
                true
            } else {
                val net = connectivityManager?.activeNetwork
                val caps = if (net != null) connectivityManager.getNetworkCapabilities(net) else null
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true || wifiManager?.isWifiEnabled == true
            }
        } catch (_: Throwable) {
            false
        }

    fun setForceWifiAwake(enabled: Boolean) {
        forceWifiAwake = enabled
        if (!running.get()) {
            if (!enabled) releaseWifiNetworkLease()
            return
        }
        if (enabled) {
            acquireWifiNetworkLease()
            wakeupChannel.trySend(Unit)
        } else if (isSystemScanThrottleEnabled) {
            releaseWifiNetworkLease()
        }
    }

    fun start() {
        if (running.getAndSet(true)) return
        if (!hasWifiScanPermissions(appContext)) {
            running.set(false)
            return
        }

        registerScanBroadcastReceiver()
        if (forceWifiAwake || !isSystemScanThrottleEnabled) {
            acquireWifiNetworkLease()
        }
        harvestScanResults()

        loopJob = scope.launch {
            while (isActive && running.get()) {
                wakeupChannel.tryReceive()
                scanCompleteChannel.tryReceive()

                // Wake up Wear OS Wi-Fi chip for the active scan window
                acquireWifiNetworkLease()
                triggerPlatformWifiScan()

                val throttled = isSystemScanThrottleEnabled
                if (!throttled) {
                    // Turbo 1.5s mode: keep Wi-Fi lease alive across rapid 1.5s sweeps
                    withTimeoutOrNull(SCAN_WAIT_TIMEOUT_MS) {
                        select<Unit> {
                            scanCompleteChannel.onReceive { }
                            wakeupChannel.onReceive { }
                        }
                    }
                    harvestScanResults()
                    withTimeoutOrNull(TURBO_INTERVAL_MS) {
                        wakeupChannel.receive()
                    }
                } else {
                    // Standard throttled mode (18s): wait up to 4s for scan completion, harvest,
                    // then release temporary Wi-Fi lease unless user enabled Force Wi-Fi!
                    withTimeoutOrNull(SCAN_WAIT_TIMEOUT_MS) {
                        select<Unit> {
                            scanCompleteChannel.onReceive { }
                            wakeupChannel.onReceive { }
                        }
                    }
                    harvestScanResults()
                    if (!forceWifiAwake) {
                        releaseWifiNetworkLease()
                    }
                    withTimeoutOrNull(THROTTLED_INTERVAL_MS) {
                        wakeupChannel.receive()
                    }
                }
            }
        }
    }

    fun triggerImmediateScan() {
        if (!hasWifiScanPermissions(appContext)) return
        if (!running.get()) {
            start()
            return
        }
        acquireWifiNetworkLease()
        triggerPlatformWifiScan()
        wakeupChannel.trySend(Unit)
    }

    fun stop() {
        running.set(false)
        loopJob?.cancel()
        loopJob = null
        unregisterScanBroadcastReceiver()
        // Mandatory cleanup so Wear OS can power down Wi-Fi immediately on pause/exit!
        releaseWifiNetworkLease()
    }

    fun drainPacketCount(): Int = packetCounter.getAndSet(0)

    private fun acquireWifiNetworkLease() {
        if (networkLeaseActive.get()) return
        val cm = connectivityManager ?: return
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.requestNetwork(request, wifiNetworkCallback)
            networkLeaseActive.set(true)
        } catch (_: Throwable) {
            networkLeaseActive.set(false)
        }
    }

    private fun releaseWifiNetworkLease() {
        if (!networkLeaseActive.getAndSet(false)) return
        wifiTransportAvailable.set(false)
        try {
            connectivityManager?.unregisterNetworkCallback(wifiNetworkCallback)
        } catch (_: Throwable) {
        }
    }

    private fun registerScanBroadcastReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(scanReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appContext.registerReceiver(scanReceiver, filter)
            }
            receiverRegistered = true
        } catch (_: Throwable) {
            receiverRegistered = false
        }
    }

    private fun unregisterScanBroadcastReceiver() {
        if (!receiverRegistered) return
        try {
            appContext.unregisterReceiver(scanReceiver)
        } catch (_: Throwable) {
        } finally {
            receiverRegistered = false
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerPlatformWifiScan() {
        if (!hasWifiScanPermissions(appContext)) return
        try {
            wifiManager?.startScan()
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun harvestScanResults() {
        if (!hasWifiScanPermissions(appContext)) return
        val results = try {
            wifiManager?.scanResults.orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        if (results.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        ingestionScope.launch {
            refreshObserverGeoReference()
            for (sr in results) {
                val bssid = sr.BSSID ?: continue
                val ssid = readSsidCompat(sr)
                val freqMhz = sr.frequency
                val band = classifyWifiBand(freqMhz)
                val chNum = frequencyToChannelNumber(freqMhz)
                val widthMhz = channelWidthToMhz(sr.channelWidth)
                val chSummary = buildChannelSummary(sr, freqMhz, band, chNum, widthMhz)
                val ieInspection = extractInformationElementsCompat(sr, bssid)

                val id = spatialEngine.ingestWifiFast(
                    bssid = bssid,
                    ssid = ssid,
                    rssiDbm = sr.level,
                    band = band,
                    channelInfo = chSummary,
                    is80211mcResponder = sr.is80211mcResponder,
                    nowMs = nowMs,
                    centerFreqMhz = freqMhz,
                    channelNumber = chNum.takeIf { it > 0 },
                    channelWidthMhz = widthMhz,
                    droneFromIe = ieInspection.droneTelemetry,
                    lciFromIe = ieInspection.lciInfo
                )
                packetCounter.incrementAndGet()
                onRawRssiForCalibration?.invoke(id, sr.level)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshObserverGeoReference() {
        try {
            val hasLoc = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasLoc) return
            val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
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
        } catch (_: Throwable) {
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

    private fun extractInformationElementsCompat(
        sr: ScanResult,
        bssid: String
    ): WifiIeParser.WifiIeInspection {
        return try {
            val rawList = ArrayList<WifiIeParser.RawIe>()
            for (ie in sr.informationElements) {
                val buf = ie.bytes.duplicate()
                val arr = ByteArray(buf.remaining())
                buf.get(arr)
                rawList.add(WifiIeParser.RawIe(id = ie.id, bytes = arr))
            }
            if (rawList.isEmpty()) WifiIeParser.WifiIeInspection()
            else WifiIeParser.inspectInformationElements(rawList, bssid.uppercase(Locale.US))
        } catch (_: Throwable) {
            WifiIeParser.WifiIeInspection()
        }
    }

    private fun classifyWifiBand(freqMhz: Int): RadioBand = when {
        freqMhz in 5925..7125 -> RadioBand.WIFI_6
        freqMhz >= 4900 -> RadioBand.WIFI_5
        else -> RadioBand.WIFI_24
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

    private fun frequencyToChannelNumber(freqMhz: Int): Int = when {
        freqMhz == 2484 -> 14
        freqMhz in 2412..2472 -> (freqMhz - 2407) / 5
        freqMhz in 5000..5895 -> (freqMhz - 5000) / 5
        freqMhz in 5955..7115 -> (freqMhz - 5950) / 5
        else -> 0
    }

    private fun buildChannelSummary(
        sr: ScanResult,
        freqMhz: Int,
        band: RadioBand,
        chNum: Int,
        widthMhz: Int
    ): String {
        val bandLabel = when (band) {
            RadioBand.WIFI_24 -> "2.4G"
            RadioBand.WIFI_5 -> "5G"
            RadioBand.WIFI_6 -> "6G"
            RadioBand.BLE -> "BLE"
        }
        val rtt = if (sr.is80211mcResponder) " • RTT" else ""
        return "$bandLabel Ch $chNum ($freqMhz MHz • ${widthMhz}MHz)$rtt"
    }
}
