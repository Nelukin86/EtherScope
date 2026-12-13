package com.etherscope.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.etherscope.core.WearSyncCodec
import com.etherscope.wear.sensors.WearBleScanner
import com.etherscope.wear.sensors.WearWifiScanner
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@Immutable
data class AnchorRuntimeStats(
    val isRunning: Boolean = false,
    val packetsPerSec: Int = 0,
    val bleNodeCount: Int = 0,
    val wifiNodeCount: Int = 0,
    val batchesSent: Int = 0,
    val isWearableLinked: Boolean = false,
    val isUdpActive: Boolean = false
)

/**
 * Optional cooperative `2-RX Stationary Anchor` service on Wear OS (`targetSdk = 35`).
 * - **Strictly OFF by default**: the watch runs 100% standalone and never polls for a phone
 *   unless the user explicitly activates the `2-RX` toggle on Screen 4;
 * - Uses `:core`'s [WearSyncCodec] to transmit `{mac, rssi, freqMhz, timestampMs}` batches
 *   over Google Wearable Data Layer (`/etherscope/anchor_telemetry`) and UDP Multicast.
 */
class AnchorService : Service() {

    companion object {
        const val ACTION_START = "com.etherscope.wear.action.START_ANCHOR"
        const val ACTION_STOP = "com.etherscope.wear.action.STOP_ANCHOR"
        const val EXTRA_LANG = "lang"

        private const val CHANNEL_ID = "etherscope_anchor_2rx"
        private const val NOTIF_ID = 2048
        private const val BATCH_INTERVAL_MS = 250L
        private const val FRESH_WINDOW_MS = 10_000L

        private val _runtimeStats = MutableStateFlow(AnchorRuntimeStats())
        val runtimeStats: StateFlow<AnchorRuntimeStats> = _runtimeStats.asStateFlow()

        fun startFromForeground(context: Context, languageMode: WatchLanguageMode) {
            if (!WearBleScanner.hasBlePermission(context) && !WearWifiScanner.hasWifiScanPermissions(context)) {
                return
            }
            val intent = Intent(context, AnchorService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LANG, languageMode.code)
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, AnchorService::class.java))
            } catch (_: Throwable) {
            }
            _runtimeStats.value = AnchorRuntimeStats()
        }
    }

    private data class LocalAnchorEntry(
        val mac: String,
        val rssiDbm: Int,
        val freqMhz: Int,
        val timestampMs: Long,
        val isWifi: Boolean
    )

    private var serviceScope: CoroutineScope? = null
    private var txLoopJob: Job? = null
    private var bleScanning = false
    private var promotedForeground = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val senderId = "wear_${UUID.randomUUID().toString().take(8)}"
    private val radioMap = ConcurrentHashMap<String, LocalAnchorEntry>()
    private val rawPacketCounter = AtomicInteger(0)

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val mac = try { result.device?.address?.uppercase(Locale.US) } catch (_: Throwable) { null } ?: return
            rawPacketCounter.incrementAndGet()
            radioMap[mac] = LocalAnchorEntry(
                mac = mac,
                rssiDbm = result.rssi,
                freqMhz = 2440,
                timestampMs = System.currentTimeMillis(),
                isWifi = false
            )
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            val now = System.currentTimeMillis()
            for (r in results) {
                val mac = try { r.device?.address?.uppercase(Locale.US) } catch (_: Throwable) { null } ?: continue
                rawPacketCounter.incrementAndGet()
                radioMap[mac] = LocalAnchorEntry(
                    mac = mac,
                    rssiDbm = r.rssi,
                    freqMhz = 2440,
                    timestampMs = now,
                    isWifi = false
                )
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdownAndStopSelf()
            return START_NOT_STICKY
        }

        val langMode = WatchLanguageMode.fromCode(intent?.getStringExtra(EXTRA_LANG))
        tryPromoteToForeground(langMode)
        startScanningAndBatchLoop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupResources()
        super.onDestroy()
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

    private fun tryPromoteToForeground(languageMode: WatchLanguageMode) {
        if (!hasLocationPermission()) return
        try {
            val locCtx = applicationContext.withWearLanguage(languageMode)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    locCtx.getString(R.string.wear_notif_channel),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(channel)
            }

            val openIntent = Intent(this, WearMainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentPi = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_anchor)
                .setContentTitle(locCtx.getString(R.string.wear_notif_title))
                .setContentText(locCtx.getString(R.string.wear_notif_text))
                .setContentIntent(contentPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            promotedForeground = true
        } catch (_: Throwable) {
            promotedForeground = false
        }
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun startScanningAndBatchLoop() {
        if (txLoopJob?.isActive == true) return
        if (!WearBleScanner.hasBlePermission(applicationContext) &&
            !WearWifiScanner.hasWifiScanPermissions(applicationContext)
        ) {
            shutdownAndStopSelf()
            return
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serviceScope = scope

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (wakeLock == null) {
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EtherScope:WearAnchorWake")?.apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60 * 1000L)
                }
            }
        } catch (_: Throwable) {
        }

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("etherscope_wear_mcast")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Throwable) {
        }

        if (WearBleScanner.hasBlePermission(applicationContext)) {
            val btManager = applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            try {
                val adapter = btManager?.adapter
                val scanner = if (adapter?.isEnabled == true) adapter.bluetoothLeScanner else null
                if (scanner != null && !bleScanning) {
                    val settings = ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build()
                    scanner.startScan(null, settings, bleCallback)
                    bleScanning = true
                }
            } catch (_: Throwable) {
            }
        }

        _runtimeStats.update { it.copy(isRunning = true) }

        txLoopJob = scope.launch {
            var multicastSock: MulticastSocket? = null
            val groupAddr = try {
                InetAddress.getByName(WearSyncCodec.MULTICAST_GROUP_IP)
            } catch (_: Throwable) {
                null
            }
            try {
                multicastSock = MulticastSocket()
            } catch (_: Throwable) {
            }

            // Notify paired phone (if any) to drop stationary anchor coordinate at start
            sendDropAnchorCommand(multicastSock, groupAddr)

            var tickCounter = 0
            var lastRateWindowMs = System.currentTimeMillis()
            var displayedPktPerSec = 0

            while (isActive) {
                val nowMs = System.currentTimeMillis()

                if (!bleScanning && tickCounter % 8 == 0 && WearBleScanner.hasBlePermission(applicationContext)) {
                    try {
                        val bt = applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                        val adapter = bt?.adapter
                        val scanner = if (adapter?.isEnabled == true) adapter.bluetoothLeScanner else null
                        if (scanner != null) {
                            scanner.startScan(
                                null,
                                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                                bleCallback
                            )
                            bleScanning = true
                        }
                    } catch (_: Throwable) {
                    }
                }

                if (tickCounter % 8 == 0 && WearWifiScanner.hasWifiScanPermissions(applicationContext)) {
                    try {
                        @Suppress("DEPRECATION")
                        wifiManager?.startScan()
                        val scanResults = wifiManager?.scanResults.orEmpty()
                        for (sr in scanResults) {
                            val bssid = sr.BSSID?.uppercase(Locale.US) ?: continue
                            rawPacketCounter.incrementAndGet()
                            radioMap[bssid] = LocalAnchorEntry(
                                mac = bssid,
                                rssiDbm = sr.level,
                                freqMhz = sr.frequency,
                                timestampMs = nowMs,
                                isWifi = true
                            )
                        }
                    } catch (_: Throwable) {
                    }
                }
                tickCounter++

                val elapsedRate = nowMs - lastRateWindowMs
                if (elapsedRate >= 1_000L) {
                    val drained = rawPacketCounter.getAndSet(0)
                    displayedPktPerSec = ((drained * 1000L) / elapsedRate).toInt()
                    lastRateWindowMs = nowMs
                }

                var bleCount = 0
                var wifiCount = 0
                val freshEntries = ArrayList<LocalAnchorEntry>(radioMap.size)
                for ((k, entry) in radioMap) {
                    if (nowMs - entry.timestampMs <= FRESH_WINDOW_MS) {
                        freshEntries.add(entry)
                        if (entry.isWifi) wifiCount++ else bleCount++
                    } else {
                        radioMap.remove(k)
                    }
                }

                freshEntries.sortByDescending { it.rssiDbm }
                val batchSamples = freshEntries.take(32).map { e ->
                    WearSyncCodec.AnchorSampleWire(
                        mac = e.mac,
                        rssiDbm = e.rssiDbm,
                        freqMhz = e.freqMhz,
                        timestampMs = e.timestampMs
                    )
                }

                var wearableSent = false
                var udpSent = false

                val encodedPayload: ByteArray? = if (batchSamples.isNotEmpty()) {
                    WearSyncCodec.encodeAnchorTelemetry(
                        WearSyncCodec.AnchorTelemetryWireBatch(
                            senderId = senderId,
                            batchTimestampMs = nowMs,
                            items = batchSamples
                        )
                    )
                } else {
                    null
                }

                try {
                    val nodes = Tasks.await(Wearable.getNodeClient(applicationContext).connectedNodes)
                    if (nodes.isNotEmpty()) {
                        wearableSent = true
                        if (encodedPayload != null) {
                            val msgClient = Wearable.getMessageClient(applicationContext)
                            for (node in nodes) {
                                msgClient.sendMessage(node.id, WearSyncCodec.PATH_ANCHOR_TELEMETRY, encodedPayload)
                            }
                        }
                    }
                } catch (_: Throwable) {
                }

                val wifiActive = isWifiTransportConnected()
                if (wifiActive && multicastSock != null && groupAddr != null && encodedPayload != null) {
                    try {
                        val dgram = DatagramPacket(
                            encodedPayload,
                            encodedPayload.size,
                            groupAddr,
                            WearSyncCodec.MULTICAST_PORT
                        )
                        multicastSock.send(dgram)
                        udpSent = true
                    } catch (_: Throwable) {
                    }
                }

                val sentBatch = encodedPayload != null && (wearableSent || udpSent)
                _runtimeStats.update { prev ->
                    prev.copy(
                        isRunning = true,
                        packetsPerSec = displayedPktPerSec,
                        bleNodeCount = bleCount,
                        wifiNodeCount = wifiCount,
                        batchesSent = prev.batchesSent + (if (sentBatch) 1 else 0),
                        isWearableLinked = wearableSent,
                        isUdpActive = wifiActive
                    )
                }

                delay(BATCH_INTERVAL_MS)
            }

            try {
                multicastSock?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun sendDropAnchorCommand(sock: MulticastSocket?, groupAddr: InetAddress?) {
        val cmdBytes = WearSyncCodec.encodeWatchCommand(
            WearSyncCodec.WatchCommand(
                type = WearSyncCodec.WatchCommandType.DROP_ANCHOR_HERE,
                timestampMs = System.currentTimeMillis()
            )
        )
        try {
            val nodes = Tasks.await(Wearable.getNodeClient(applicationContext).connectedNodes)
            val msgClient = Wearable.getMessageClient(applicationContext)
            for (n in nodes) {
                msgClient.sendMessage(n.id, WearSyncCodec.PATH_WATCH_COMMAND, cmdBytes)
            }
        } catch (_: Throwable) {
        }
        if (sock != null && groupAddr != null && isWifiTransportConnected()) {
            try {
                sock.send(DatagramPacket(cmdBytes, cmdBytes.size, groupAddr, WearSyncCodec.MULTICAST_PORT))
            } catch (_: Throwable) {
            }
        }
    }

    private fun isWifiTransportConnected(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (_: Throwable) {
        false
    }

    private fun shutdownAndStopSelf() {
        cleanupResources()
        if (promotedForeground) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Throwable) {
            }
            promotedForeground = false
        }
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun cleanupResources() {
        txLoopJob?.cancel()
        txLoopJob = null
        serviceScope?.cancel()
        serviceScope = null

        if (bleScanning) {
            try {
                val bt = applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                bt?.adapter?.bluetoothLeScanner?.stopScan(bleCallback)
            } catch (_: Throwable) {
            }
            bleScanning = false
        }

        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Throwable) {
        }
        multicastLock = null

        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null

        radioMap.clear()
        rawPacketCounter.set(0)
        _runtimeStats.value = AnchorRuntimeStats()
    }
}
