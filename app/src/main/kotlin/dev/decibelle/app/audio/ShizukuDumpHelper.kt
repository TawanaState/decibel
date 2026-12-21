package dev.decibelle.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Power-user helpers around the optional `android.permission.DUMP` grant.
 *
 * Only public Shizuku 13.x APIs are used (`pingBinder`, `isPreV11`, `checkSelfPermission`,
 * `requestPermission`). The DUMP permission itself is granted by the user via ADB
 * ([adbGrantCommand]) or a Shizuku-capable shell; this object never spawns privileged processes.
 */
object ShizukuDumpHelper {

    private const val TAG = "ShizukuDumpHelper"

    /** Wall-clock budget for a single `dumpsys audio` invocation. */
    private const val DUMP_TIMEOUT_MS = 3_000L

    /** Output bounds (the parser has its own bounds as well). */
    private const val MAX_DUMP_LINES = DumpSessionParser.MAX_LINES
    private const val MAX_DUMP_CHARS = 2_000_000

    fun isDumpPermissionGranted(context: Context): Boolean = try {
        ContextCompat.checkSelfPermission(context, Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED
    } catch (e: RuntimeException) {
        false
    }

    /** True when the Shizuku service binder is alive in this process. */
    fun isShizukuAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (t: Throwable) {
        false
    }

    /** True when Shizuku is running (v11+) and has authorized this app. */
    fun isShizukuAuthorized(): Boolean = try {
        isShizukuAvailable() &&
            !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        false
    }

    /**
     * Asks Shizuku for authorization.
     *
     * @return `true` if already authorized or the permission prompt was dispatched; `false` if
     *   Shizuku is unavailable / too old or the request failed. Observe the result through
     *   `Shizuku.addRequestPermissionResultListener` or by polling [isShizukuAuthorized].
     */
    fun requestShizukuPermission(requestCode: Int = 1001): Boolean = try {
        when {
            !isShizukuAvailable() -> false
            Shizuku.isPreV11() -> false
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> true
            else -> {
                Shizuku.requestPermission(requestCode)
                true
            }
        }
    } catch (t: Throwable) {
        Log.w(TAG, "Shizuku permission request failed", t)
        false
    }

    /** One-time ADB command that grants `DUMP` to [packageName]. */
    fun adbGrantCommand(packageName: String): String =
        "adb shell pm grant ${packageName.trim()} ${Manifest.permission.DUMP}"

    fun isNotificationListenerEnabled(context: Context): Boolean = try {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    } catch (e: RuntimeException) {
        false
    }

    /**
     * Runs `dumpsys audio` and returns its (bounded) output, or `null` when `DUMP` is not
     * granted, the process fails, times out, or reports a permission denial.
     * Blocking: never call on the main thread.
     */
    @WorkerThread
    fun runDumpAudio(context: Context): String? {
        if (!isDumpPermissionGranted(context)) return null
        var process: Process? = null
        val timedOut = AtomicBoolean(false)
        var watchdog: Thread? = null
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("dumpsys", "audio"))
            process = proc
            watchdog = Thread({
                try {
                    Thread.sleep(DUMP_TIMEOUT_MS)
                    timedOut.set(true)
                    proc.destroy()
                } catch (ignored: InterruptedException) {
                    // Finished in time.
                }
            }, "DecibelleDumpWatchdog").apply {
                isDaemon = true
                start()
            }

            val out = StringBuilder(64 * 1024)
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                var lines = 0
                while (lines < MAX_DUMP_LINES && out.length < MAX_DUMP_CHARS) {
                    val line = reader.readLine() ?: break
                    out.append(line).append('\n')
                    lines++
                }
            }
            if (timedOut.get()) return null
            val text = out.toString()
            if (text.isBlank() || text.startsWith("Permission Denial")) null else text
        } catch (e: Exception) {
            Log.w(TAG, "dumpsys audio failed", e)
            null
        } finally {
            watchdog?.interrupt()
            process?.let { p ->
                runCatching { p.errorStream.close() }
                runCatching { p.outputStream.close() }
                runCatching { p.destroy() }
            }
        }
    }
}
