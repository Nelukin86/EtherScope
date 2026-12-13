package com.etherscope.wear.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.etherscope.core.SpatialEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standalone Wear OS low-latency BLE advertisement scanner (`SCAN_MODE_LOW_LATENCY`).
 * Feeds raw `ScanRecord.bytes` directly into `:core`'s [SpatialEngine.ingestBleFast]
 * (`BleFrameParser`, `OpenDroneIdParser`, `VendorLookup`, and `DeviceFingerprinter`).
 */
class WearBleScanner(
    private val context: Context,
    private val spatialEngine: SpatialEngine,
    private val ingestionScope: CoroutineScope,
    private val onRawRssiForCalibration: ((targetId: String, rssiDbm: Int) -> Unit)? = null
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private var activeScanner: BluetoothLeScanner? = null
    private val scanning = AtomicBoolean(false)
    private val fallbackLegacyOnly = AtomicBoolean(false)
    private val packetCounter = AtomicInteger(0)

    val isRunning: Boolean
        get() = scanning.get()

    val isBluetoothEnabled: Boolean
        get() = try {
            bluetoothManager?.adapter?.isEnabled == true
        } catch (_: Throwable) {
            false
        }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            ingestResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) {
                ingestResult(r)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning.set(false)
            // If BLE 5 Extended Advertising parameters were rejected by a watch controller, retry standard low-latency
            if (!fallbackLegacyOnly.getAndSet(true)) {
                start()
            }
        }
    }

    private fun ingestResult(result: ScanResult) {
        val mac = try {
            result.device?.address
        } catch (_: SecurityException) {
            null
        } ?: return
        val rssi = result.rssi
        if (rssi < -115 || rssi > 0) return
        val rawBytes = result.scanRecord?.bytes ?: ByteArray(0)
        val nowMs = System.currentTimeMillis()
        packetCounter.incrementAndGet()

        ingestionScope.launch {
            val targetId = spatialEngine.ingestBleFast(
                macAddress = mac,
                rssiDbm = rssi,
                scanRecordBytes = rawBytes,
                nowMs = nowMs
            )
            onRawRssiForCalibration?.invoke(targetId, rssi)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (scanning.get()) return true
        if (!hasBlePermission(context)) return false

        val adapter = try {
            bluetoothManager?.adapter
        } catch (_: Throwable) {
            null
        } ?: return false
        if (!adapter.isEnabled) return false

        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (_: Throwable) {
            null
        } ?: return false

        val settingsBuilder = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0L)

        if (!fallbackLegacyOnly.get()) {
            settingsBuilder.setLegacy(false)
        }

        return try {
            scanner.startScan(null, settingsBuilder.build(), callback)
            activeScanner = scanner
            scanning.set(true)
            true
        } catch (_: Throwable) {
            if (!fallbackLegacyOnly.getAndSet(true)) {
                try {
                    val simpleSettings = ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build()
                    scanner.startScan(null, simpleSettings, callback)
                    activeScanner = scanner
                    scanning.set(true)
                    true
                } catch (_: Throwable) {
                    scanning.set(false)
                    false
                }
            } else {
                scanning.set(false)
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!scanning.getAndSet(false)) return
        try {
            activeScanner?.stopScan(callback)
        } catch (_: Throwable) {
        } finally {
            activeScanner = null
        }
    }

    fun drainPacketCount(): Int = packetCounter.getAndSet(0)

    companion object {
        fun hasBlePermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_SCAN
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
            }
        }
    }
}
