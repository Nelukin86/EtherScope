package com.etherscope.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.etherscope.core.SpatialEngine
import java.nio.charset.StandardCharsets

/**
 * Wi-Fi Aware (Neighbor Awareness Networking / NAN) P2P Discovery & 802.11mc RTT Ranging manager.
 * Discovers nearby smartphones running `etherscope_nan` and performs direct peer-to-peer
 * time-of-flight ranging via `RangingRequest.Builder().addWifiAwarePeer(peerHandle)` without an AP.
 */
class WifiAwareRangingManager(
    private val context: Context,
    private val spatialEngine: SpatialEngine
) {
    companion object {
        const val NAN_SERVICE_NAME = "etherscope_nan"
    }

    private val appContext = context.applicationContext
    private val awareManager: WifiAwareManager? =
        if (appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) {
            appContext.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager
        } else {
            null
        }
    private val rttManager: WifiRttManager? =
        if (appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)) {
            appContext.getSystemService(Context.WIFI_RTT_RANGING_SERVICE) as? WifiRttManager
        } else {
            null
        }

    private var awareSession: WifiAwareSession? = null
    private var publishSession: PublishDiscoverySession? = null
    private var subscribeSession: SubscribeDiscoverySession? = null
    private var running = false

    val isSupported: Boolean
        get() = awareManager != null

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        val mgr = awareManager ?: return
        if (!mgr.isAvailable) return
        if (!PermissionHelper.hasLocationPermission(appContext)) return
        running = true

        try {
            mgr.attach(
                object : AttachCallback() {
                    override fun onAttached(session: WifiAwareSession) {
                        if (!running) {
                            session.close()
                            return
                        }
                        awareSession = session
                        startNanPublishAndSubscribe(session)
                    }

                    override fun onAttachFailed() {
                        running = false
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (_: Throwable) {
            running = false
        }
    }

    fun stop() {
        running = false
        try {
            publishSession?.close()
            subscribeSession?.close()
            awareSession?.close()
        } catch (_: Throwable) {
            // Ignore cleanup exceptions
        } finally {
            publishSession = null
            subscribeSession = null
            awareSession = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startNanPublishAndSubscribe(session: WifiAwareSession) {
        try {
            val infoBytes = android.os.Build.MODEL.take(18).toByteArray(StandardCharsets.UTF_8)
            val pubConfig = PublishConfig.Builder()
                .setServiceName(NAN_SERVICE_NAME)
                .setServiceSpecificInfo(infoBytes)
                .setRangingEnabled(true)
                .build()

            session.publish(
                pubConfig,
                object : DiscoverySessionCallback() {
                    override fun onPublishStarted(session: PublishDiscoverySession) {
                        publishSession = session
                    }
                },
                Handler(Looper.getMainLooper())
            )

            val subConfig = SubscribeConfig.Builder()
                .setServiceName(NAN_SERVICE_NAME)
                .build()

            session.subscribe(
                subConfig,
                object : DiscoverySessionCallback() {
                    override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
                        subscribeSession = session
                    }

                    override fun onServiceDiscovered(
                        peerHandle: PeerHandle,
                        serviceSpecificInfo: ByteArray?,
                        matchFilter: MutableList<ByteArray>?
                    ) {
                        val peerName = serviceSpecificInfo?.let {
                            String(it, StandardCharsets.UTF_8).trim()
                        }?.takeIf { it.isNotEmpty() } ?: "NAN Peer"
                        rangeWifiAwarePeer(peerHandle, peerName)
                    }

                    override fun onServiceDiscoveredWithinRange(
                        peerHandle: PeerHandle,
                        serviceSpecificInfo: ByteArray?,
                        matchFilter: MutableList<ByteArray>?,
                        distanceMm: Int
                    ) {
                        val peerName = serviceSpecificInfo?.let {
                            String(it, StandardCharsets.UTF_8).trim()
                        }?.takeIf { it.isNotEmpty() } ?: "NAN Peer"
                        val distM = (distanceMm / 1000f).coerceAtLeast(0.15f)
                        spatialEngine.ingestWifiAwarePeerRtt(
                            peerKey = peerHandle.hashCode().toUInt().toString(16).uppercase(),
                            peerName = peerName,
                            distanceM = distM,
                            stdDevM = 0.45f,
                            rssiDbm = -58,
                            nowMs = System.currentTimeMillis()
                        )
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (_: Throwable) {
            // Ignore hardware NAN capability mismatches
        }
    }

    @SuppressLint("MissingPermission")
    private fun rangeWifiAwarePeer(peerHandle: PeerHandle, peerName: String) {
        val rtt = rttManager ?: return
        if (!rtt.isAvailable) return
        if (!PermissionHelper.hasLocationPermission(appContext)) return

        try {
            val request = RangingRequest.Builder()
                .addWifiAwarePeer(peerHandle)
                .build()

            rtt.startRanging(
                request,
                ContextCompat.getMainExecutor(appContext),
                object : RangingResultCallback() {
                    override fun onRangingFailure(code: Int) = Unit

                    override fun onRangingResults(results: MutableList<RangingResult>) {
                        val nowMs = System.currentTimeMillis()
                        for (res in results) {
                            if (res.status == RangingResult.STATUS_SUCCESS) {
                                val distM = (res.distanceMm / 1000f).coerceAtLeast(0.10f)
                                val stdM = (res.distanceStdDevMm / 1000f).coerceAtLeast(0.15f)
                                val peerKey = (res.peerHandle ?: peerHandle)
                                    .hashCode()
                                    .toUInt()
                                    .toString(16)
                                    .uppercase()
                                spatialEngine.ingestWifiAwarePeerRtt(
                                    peerKey = peerKey,
                                    peerName = peerName,
                                    distanceM = distM,
                                    stdDevM = stdM,
                                    rssiDbm = res.rssi,
                                    nowMs = nowMs
                                )
                            }
                        }
                    }
                }
            )
        } catch (_: Throwable) {
            // Ignore if NAN peer does not respond to 802.11mc FTM
        }
    }
}
