package com.etherscope.sensors

import android.content.Context
import android.os.Parcel
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Privileged Shizuku UserService running as `shell` (UID 2000) or `root` (UID 0)
 * to toggle Android's Wi-Fi scan throttling via the standard `cmd wifi` shell interface.
 */
@Keep
class ShizukuWifiUserService @Keep constructor() : IShizukuWifiService.Stub() {

    @Keep
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    companion object {
        private const val USER_SERVICE_TRANSACTION_DESTROY = 16777114
    }

    @Volatile
    private var lastErrorMessage: String = ""

    override fun setWifiScanThrottle(enabled: Boolean): Int {
        val flagArg = if (enabled) "true" else "false"
        return try {
            val process = ProcessBuilder(
                "cmd",
                "wifi",
                "set-scan-throttle-enabled",
                flagArg
            )
                .redirectErrorStream(true)
                .start()

            val outputBuilder = StringBuilder()
            val readerThread = thread(start = true, isDaemon = true, name = "shizuku-wifi-out") {
                try {
                    BufferedReader(
                        InputStreamReader(process.inputStream, StandardCharsets.UTF_8)
                    ).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            if (outputBuilder.isNotEmpty()) outputBuilder.append('\n')
                            outputBuilder.append(line)
                            line = reader.readLine()
                        }
                    }
                } catch (_: Exception) {
                    // Stream closed
                }
            }

            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                lastErrorMessage = "cmd wifi timed out after 5s"
                return -1
            }

            readerThread.join(500L)
            val exitCode = process.exitValue()
            if (exitCode != 0) {
                val captured = outputBuilder.toString().trim()
                lastErrorMessage = captured.ifEmpty { "cmd wifi exited with code $exitCode" }
            } else {
                lastErrorMessage = ""
            }
            exitCode
        } catch (t: Throwable) {
            lastErrorMessage = t.message ?: t.javaClass.simpleName
            -2
        }
    }

    override fun getLastError(): String = lastErrorMessage

    override fun destroy() {
        exitProcess(0)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == USER_SERVICE_TRANSACTION_DESTROY) {
            destroy()
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }
}
