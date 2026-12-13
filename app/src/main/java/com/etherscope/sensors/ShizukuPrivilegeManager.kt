package com.etherscope.sensors

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.Immutable
import com.etherscope.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

enum class ShizukuStatus {
    NOT_INSTALLED,
    SERVICE_STOPPED,
    PERMISSION_REQUIRED,
    READY
}

@Immutable
data class WifiThrottleState(
    val isSystemThrottleEnabled: Boolean = true,
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val isBusy: Boolean = false,
    val statusMessage: String? = null
)

/**
 * Reactive controller for one-tap Wi-Fi scan throttle toggling via official Shizuku v13 UserService API,
 * backed by live inspection of `WifiManager.isScanThrottleEnabled`.
 */
class ShizukuPrivilegeManager(
    context: Context,
    private val externalScope: CoroutineScope? = null
) {
    companion object {
        const val SHIZUKU_PACKAGE_NAME = "moe.shizuku.privileged.api"
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 1001
        private const val BIND_TIMEOUT_MS = 6_000L
    }

    private val appContext = context.applicationContext
    private val ownedScope: CoroutineScope? =
        if (externalScope == null) CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) else null
    private val scope: CoroutineScope = externalScope ?: ownedScope!!

    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val _state = MutableStateFlow(
        WifiThrottleState(
            isSystemThrottleEnabled = querySystemThrottleEnabled(),
            shizukuStatus = queryShizukuStatus()
        )
    )
    val state: StateFlow<WifiThrottleState> = _state.asStateFlow()

    @Volatile
    private var pendingUnthrottled: Boolean? = null

    @Volatile
    private var pendingOnApplied: (() -> Unit)? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        refreshState()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode != SHIZUKU_PERMISSION_REQUEST_CODE) return@OnRequestPermissionResultListener
            refreshState()
            val desiredUnthrottled = pendingUnthrottled
            val callback = pendingOnApplied
            pendingUnthrottled = null
            pendingOnApplied = null

            if (grantResult == PackageManager.PERMISSION_GRANTED && desiredUnthrottled != null) {
                executeUserServiceToggle(desiredUnthrottled, callback ?: {})
            } else if (grantResult != PackageManager.PERMISSION_GRANTED) {
                _state.update { it.copy(isBusy = false) }
            }
        }

    init {
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
            // Safe fallback on JVM tests or non-standard environments
        }
        refreshState()
    }

    fun refreshState() {
        val throttled = querySystemThrottleEnabled()
        val shizuku = queryShizukuStatus()
        _state.update { prev ->
            prev.copy(
                isSystemThrottleEnabled = throttled,
                shizukuStatus = shizuku
            )
        }
    }

    fun setUnthrottledMode(unthrottled: Boolean, onApplied: () -> Unit = {}) {
        val currentStatus = queryShizukuStatus()
        _state.update { it.copy(shizukuStatus = currentStatus, statusMessage = null) }

        when (currentStatus) {
            ShizukuStatus.PERMISSION_REQUIRED -> {
                pendingUnthrottled = unthrottled
                pendingOnApplied = onApplied
                try {
                    Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
                } catch (t: Throwable) {
                    pendingUnthrottled = null
                    pendingOnApplied = null
                    _state.update { it.copy(statusMessage = t.message) }
                }
            }

            ShizukuStatus.READY -> {
                executeUserServiceToggle(unthrottled, onApplied)
            }

            ShizukuStatus.SERVICE_STOPPED -> {
                openShizukuManager()
            }

            ShizukuStatus.NOT_INSTALLED -> Unit
        }
    }

    fun openShizukuManager(): Boolean {
        val launchIntent = try {
            appContext.packageManager
                .getLaunchIntentForPackage(SHIZUKU_PACKAGE_NAME)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } catch (_: Exception) {
            null
        } ?: return false

        return try {
            appContext.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun close() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
            // Ignore
        }
        ownedScope?.cancel()
    }

    private fun executeUserServiceToggle(unthrottled: Boolean, onApplied: () -> Unit) {
        if (_state.value.isBusy) return
        _state.update { it.copy(isBusy = true, statusMessage = null) }

        scope.launch {
            val userServiceArgs = Shizuku.UserServiceArgs(
                ComponentName(appContext.packageName, ShizukuWifiUserService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("wifi_ctl")
                .debuggable(BuildConfig.DEBUG)
                .version(1)

            val binderDeferred = CompletableDeferred<IShizukuWifiService>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service != null && service.pingBinder()) {
                        binderDeferred.complete(IShizukuWifiService.Stub.asInterface(service))
                    } else if (!binderDeferred.isCompleted) {
                        binderDeferred.completeExceptionally(
                            IllegalStateException("Empty Shizuku UserService binder")
                        )
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) = Unit
            }

            var errorMsg: String? = null
            var succeeded = false

            try {
                val remoteService = withTimeout(BIND_TIMEOUT_MS) {
                    withContext(Dispatchers.Main) {
                        Shizuku.bindUserService(userServiceArgs, connection)
                    }
                    binderDeferred.await()
                }

                val targetThrottleEnabled = !unthrottled
                val (exitCode, serviceErr) = withContext(Dispatchers.IO) {
                    val code = remoteService.setWifiScanThrottle(targetThrottleEnabled)
                    val err = if (code != 0) remoteService.lastError else null
                    code to err
                }

                // Allow WifiServiceImpl a brief moment to commit updated throttle state
                delay(140L)
                val actualThrottled = querySystemThrottleEnabled()
                if (exitCode == 0 || actualThrottled == targetThrottleEnabled) {
                    succeeded = true
                } else {
                    errorMsg = serviceErr?.takeIf { it.isNotBlank() } ?: "cmd wifi exit code $exitCode"
                }
            } catch (t: Throwable) {
                errorMsg = t.message ?: t.javaClass.simpleName
            } finally {
                try {
                    withContext(Dispatchers.Main) {
                        Shizuku.unbindUserService(userServiceArgs, connection, true)
                    }
                } catch (_: Throwable) {
                    // Ignore unbind cleanup races
                }
            }

            val updatedThrottle = querySystemThrottleEnabled()
            val updatedShizuku = queryShizukuStatus()
            _state.update {
                it.copy(
                    isSystemThrottleEnabled = updatedThrottle,
                    shizukuStatus = updatedShizuku,
                    isBusy = false,
                    statusMessage = errorMsg
                )
            }

            if (succeeded) {
                withContext(Dispatchers.Main) {
                    onApplied()
                }
            }
        }
    }

    private fun querySystemThrottleEnabled(): Boolean {
        return try {
            wifiManager?.isScanThrottleEnabled ?: true
        } catch (_: Throwable) {
            true
        }
    }

    private fun queryShizukuStatus(): ShizukuStatus {
        val binderAlive = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }

        if (binderAlive) {
            val isPre11 = try {
                Shizuku.isPreV11()
            } catch (_: Throwable) {
                false
            }
            if (isPre11) return ShizukuStatus.PERMISSION_REQUIRED

            val granted = try {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
            return if (granted) ShizukuStatus.READY else ShizukuStatus.PERMISSION_REQUIRED
        }

        return if (isShizukuPackageInstalled()) {
            ShizukuStatus.SERVICE_STOPPED
        } else {
            ShizukuStatus.NOT_INSTALLED
        }
    }

    private fun isShizukuPackageInstalled(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    SHIZUKU_PACKAGE_NAME,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(SHIZUKU_PACKAGE_NAME, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }
    }
}
