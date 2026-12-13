package com.etherscope.sensors

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.etherscope.core.SpatialEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Low-latency BLE advertisement scanner feeding raw AD frames into [SpatialEngine]
 * via a dedicated single-threaded ingestion scope (`Dispatchers.Default.limitedParallelism(1)`).
 */
class BleScannerManager(
    private val context: Context,
    private val spatialEngine: SpatialEngine,
    private val ingestionScope: CoroutineScope,
    private val onRawRssiForCalibration: ((targetId: String, rssiDbm: Int) -> Unit)? = null
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private var activeScanner: BluetoothLeScanner? = null
    private val isScanning = AtomicBoolean(false)
    private val packetsSinceLastWindow = AtomicInteger(0)

    val isRunning: Boolean
        get() = isScanning.get()

    val isBluetoothEnabled: Boolean
        get() = try {
            bluetoothManager?.adapter?.isEnabled == true
        } catch (_: Throwable) {
            false
        }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            processScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (res in results) {
                processScanResult(res)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning.set(false)
        }
    }

    private fun processScanResult(result: ScanResult) {
        val address = result.device?.address ?: return
        val rawBytes = result.scanRecord?.bytes ?: ByteArray(0)
        val rssi = result.rssi
        if (rssi < -115 || rssi > 0) return

        val nowMs = System.currentTimeMillis()
        packetsSinceLastWindow.incrementAndGet()
        ingestionScope.launch {
            val id = spatialEngine.ingestBleFast(
                macAddress = address,
                rssiDbm = rssi,
                scanRecordBytes = rawBytes,
                nowMs = nowMs
            )
            onRawRssiForCalibration?.invoke(id, rssi)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (isScanning.get()) return true
        if (!PermissionHelper.hasBluetoothScanPermission(context)) return false

        val adapter = bluetoothManager?.adapter ?: return false
        if (!adapter.isEnabled) return false

        val scanner = adapter.bluetoothLeScanner ?: return false
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setLegacy(false)
            .setReportDelay(0L)
            .build()

        return try {
            scanner.startScan(null, settings, scanCallback)
            activeScanner = scanner
            isScanning.set(true)
            true
        } catch (_: SecurityException) {
            isScanning.set(false)
            false
        } catch (_: IllegalStateException) {
            isScanning.set(false)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!isScanning.getAndSet(false)) return
        try {
            activeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
            // Adapter may have been turned off mid-scan
        } finally {
            activeScanner = null
        }
    }

    /**
     * Drains accumulated packet count for telemetry pkt/s calculation.
     */
    fun drainPacketCount(): Int = packetsSinceLastWindow.getAndSet(0)
}
