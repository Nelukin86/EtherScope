package com.etherscope.sensors

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.etherscope.core.ObserverPose
import com.etherscope.core.SpatialEngine
import com.etherscope.core.TargetUiItem
import com.etherscope.core.WearSyncCodec
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class PhoneWatchSyncInput(
    val pose: ObserverPose,
    val filteredTargets: List<TargetUiItem>,
    val isHeartbeatMode: Boolean,
    val scaleM: Float,
    val languageCode: String,
    val isBaselineActive: Boolean,
    val lockedTargetId: String?,
    val isAnchorPlaced: Boolean
)

/**
 * Cooperative 2-RX & Watch HUD link manager bridging `:app` and `:wear` (v2.0.0):
 * 1. Pushes `/etherscope/radar_state` at up to 5 Hz (200 ms) over `Wearable.getMessageClient`
 *    plus automatic LAN/Hotspot UDP Multicast fallback (`239.255.77.88:47788`) so sideloaded
 *    APKs sync even if re-signed by third-party installers (e.g. Bugjaeger);
 * 2. Receives reverse wrist commands `/etherscope/watch_command` over both Wearable & UDP;
 * 3. Receives 4 Hz batched anchor telemetry `/etherscope/anchor_telemetry` over both Wearable & UDP.
 */
class AnchorLinkManager(
    context: Context,
    private val spatialEngine: SpatialEngine,
    private val scope: CoroutineScope
) : MessageClient.OnMessageReceivedListener {

    companion object {
        const val PATH_RADAR_STATE = WearSyncCodec.PATH_RADAR_STATE
        const val PATH_WATCH_COMMAND = WearSyncCodec.PATH_WATCH_COMMAND
        const val PATH_ANCHOR_TELEMETRY = WearSyncCodec.PATH_ANCHOR_TELEMETRY
        const val MULTICAST_GROUP_IP = WearSyncCodec.MULTICAST_GROUP_IP
        const val MULTICAST_PORT = WearSyncCodec.MULTICAST_PORT

        private const val WATCH_STATE_SYNC_INTERVAL_MS = 200L // 5 Hz
    }

    private val appContext = context.applicationContext
    private val nodeInstanceId = "phone_${UUID.randomUUID().toString().take(8)}"
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpReceiverJob: Job? = null
    private var wearSyncJob: Job? = null
    private var udpAnchorTxJob: Job? = null
    private var udpSocket: MulticastSocket? = null
    private var watchCommandHandler: ((WearSyncCodec.WatchCommand) -> Unit)? = null

    private val immediateSyncSignal = Channel<Unit>(Channel.CONFLATED)
    private val udpBroadcasterEnabled = AtomicBoolean(false)
    private val connectedWatches = AtomicInteger(0)

    val connectedWatchCount: Int
        get() = connectedWatches.get()

    val isUdpBroadcasterEnabled: Boolean
        get() = udpBroadcasterEnabled.get()

    fun start(
        syncInputProvider: () -> PhoneWatchSyncInput,
        onWatchCommand: (WearSyncCodec.WatchCommand) -> Unit
    ) {
        watchCommandHandler = onWatchCommand
        try {
            Wearable.getMessageClient(appContext).addListener(this)
        } catch (_: Throwable) {
        }

        startUdpMulticastListener()
        startWatchStateSyncLoop(syncInputProvider)
        startPhoneUdpAnchorBroadcastLoop(syncInputProvider)
    }

    fun requestImmediateWatchSync() {
        immediateSyncSignal.trySend(Unit)
    }

    fun setUdpBroadcasterEnabled(enabled: Boolean) {
        udpBroadcasterEnabled.set(enabled)
    }

    fun stop() {
        watchCommandHandler = null
        udpReceiverJob?.cancel()
        udpReceiverJob = null
        wearSyncJob?.cancel()
        wearSyncJob = null
        udpAnchorTxJob?.cancel()
        udpAnchorTxJob = null
        try {
            Wearable.getMessageClient(appContext).removeListener(this)
        } catch (_: Throwable) {
        }
        try {
            udpSocket?.close()
        } catch (_: Throwable) {
        } finally {
            udpSocket = null
        }
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Throwable) {
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            PATH_ANCHOR_TELEMETRY -> ingestAnchorTelemetryBytes(event.data)
            PATH_WATCH_COMMAND -> handleIncomingWatchCommandBytes(event.data)
        }
    }

    private fun handleIncomingWatchCommandBytes(bytes: ByteArray) {
        val cmd = WearSyncCodec.decodeWatchCommand(bytes) ?: return
        val handler = watchCommandHandler
        if (handler != null && cmd.type != WearSyncCodec.WatchCommandType.PING_SYNC) {
            scope.launch(Dispatchers.Main.immediate) {
                handler(cmd)
                requestImmediateWatchSync()
            }
        } else {
            requestImmediateWatchSync()
        }
    }

    private fun startUdpMulticastListener() {
        if (udpReceiverJob?.isActive == true) return
        udpReceiverJob = scope.launch(Dispatchers.IO) {
            try {
                val lock = wifiManager?.createMulticastLock("etherscope_anchor_mcast")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
                multicastLock = lock

                val group = InetAddress.getByName(MULTICAST_GROUP_IP)
                val sock = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(MULTICAST_PORT))
                    @Suppress("DEPRECATION")
                    joinGroup(group)
                }
                udpSocket = sock

                val buf = ByteArray(12288)
                while (isActive) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val slice = pkt.data.copyOfRange(pkt.offset, pkt.offset + pkt.length)
                    // Distinguish Anchor Telemetry (`"items"`) vs Watch Command (`"cmd"`)
                    val batch = WearSyncCodec.decodeAnchorTelemetry(slice, System.currentTimeMillis())
                    if (batch != null) {
                        ingestDecodedAnchorBatch(batch)
                    } else {
                        handleIncomingWatchCommandBytes(slice)
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun startWatchStateSyncLoop(syncInputProvider: () -> PhoneWatchSyncInput) {
        wearSyncJob?.cancel()
        wearSyncJob = scope.launch(Dispatchers.IO) {
            val groupAddr = try {
                InetAddress.getByName(MULTICAST_GROUP_IP)
            } catch (_: Throwable) {
                null
            }
            var udpStateTick = 0

            while (isActive) {
                var payloadBytes: ByteArray? = null

                // 1. Primary link: Google Wearable MessageClient (5 Hz over Bluetooth/Cloud node)
                try {
                    val nodes = Tasks.await(Wearable.getNodeClient(appContext).connectedNodes)
                    connectedWatches.set(nodes.size)
                    if (nodes.isNotEmpty()) {
                        val input = syncInputProvider()
                        payloadBytes = WearSyncCodec.encodeRadarState(
                            WearSyncCodec.buildRadarStatePacket(
                                pose = input.pose,
                                filteredTargets = input.filteredTargets,
                                isHeartbeatMode = input.isHeartbeatMode,
                                scaleM = input.scaleM,
                                languageCode = input.languageCode,
                                isBaselineActive = input.isBaselineActive,
                                lockedTargetId = input.lockedTargetId,
                                isAnchorPlaced = input.isAnchorPlaced
                            )
                        )
                        val msgClient = Wearable.getMessageClient(appContext)
                        for (node in nodes) {
                            msgClient.sendMessage(node.id, PATH_RADAR_STATE, payloadBytes)
                        }
                    }
                } catch (_: Throwable) {
                    connectedWatches.set(0)
                }

                // 2. Automatic Wi-Fi UDP Multicast fallback (2.5 Hz) so watches on same Wi-Fi/Hotspot
                //    sync even if an APK installer re-signed one side!
                udpStateTick++
                if (udpStateTick % 2 == 0 && groupAddr != null) {
                    try {
                        if (isWifiActive()) {
                            val bytes = payloadBytes ?: run {
                                val input = syncInputProvider()
                                WearSyncCodec.encodeRadarState(
                                    WearSyncCodec.buildRadarStatePacket(
                                        pose = input.pose,
                                        filteredTargets = input.filteredTargets,
                                        isHeartbeatMode = input.isHeartbeatMode,
                                        scaleM = input.scaleM,
                                        languageCode = input.languageCode,
                                        isBaselineActive = input.isBaselineActive,
                                        lockedTargetId = input.lockedTargetId,
                                        isAnchorPlaced = input.isAnchorPlaced
                                    )
                                )
                            }
                            val dgram = DatagramPacket(bytes, bytes.size, groupAddr, MULTICAST_PORT)
                            udpSocket?.send(dgram)
                        }
                    } catch (_: Throwable) {
                    }
                }

                withTimeoutOrNull(WATCH_STATE_SYNC_INTERVAL_MS) {
                    immediateSyncSignal.receive()
                }
            }
        }
    }

    private fun startPhoneUdpAnchorBroadcastLoop(syncInputProvider: () -> PhoneWatchSyncInput) {
        udpAnchorTxJob?.cancel()
        udpAnchorTxJob = scope.launch(Dispatchers.IO) {
            val groupAddr = try {
                InetAddress.getByName(MULTICAST_GROUP_IP)
            } catch (_: Throwable) {
                null
            }
            while (isActive) {
                if (udpBroadcasterEnabled.get() && groupAddr != null) {
                    val input = syncInputProvider()
                    if (input.filteredTargets.isNotEmpty()) {
                        try {
                            val nowMs = System.currentTimeMillis()
                            val samples = input.filteredTargets.take(30).map { t ->
                                WearSyncCodec.AnchorSampleWire(
                                    mac = t.currentAddress,
                                    rssiDbm = t.rawRssiDbm,
                                    freqMhz = t.centerFreqMhz ?: 2440,
                                    timestampMs = nowMs
                                )
                            }
                            val batch = WearSyncCodec.AnchorTelemetryWireBatch(
                                senderId = nodeInstanceId,
                                batchTimestampMs = nowMs,
                                items = samples
                            )
                            val bytes = WearSyncCodec.encodeAnchorTelemetry(batch)
                            val dgram = DatagramPacket(bytes, bytes.size, groupAddr, MULTICAST_PORT)
                            udpSocket?.send(dgram)
                        } catch (_: Throwable) {
                        }
                    }
                }
                kotlinx.coroutines.delay(250L)
            }
        }
    }

    private fun isWifiActive(): Boolean = try {
        val cm = connectivityManager
        val net = cm?.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (_: Throwable) {
        false
    }

    private fun ingestAnchorTelemetryBytes(bytes: ByteArray) {
        val nowMs = System.currentTimeMillis()
        val batch = WearSyncCodec.decodeAnchorTelemetry(bytes, defaultNowMs = nowMs) ?: return
        ingestDecodedAnchorBatch(batch)
    }

    private fun ingestDecodedAnchorBatch(batch: WearSyncCodec.AnchorTelemetryWireBatch) {
        if (batch.senderId == nodeInstanceId) return
        val nowMs = System.currentTimeMillis()
        for (item in batch.items) {
            if (item.mac.isBlank()) continue
            spatialEngine.ingestAnchorTelemetry(
                macOrBssid = item.mac,
                rssiDbm = item.rssiDbm,
                freqMhz = item.freqMhz,
                nowMs = nowMs
            )
        }
    }
}
