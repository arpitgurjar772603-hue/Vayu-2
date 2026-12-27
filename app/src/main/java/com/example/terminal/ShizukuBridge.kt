package com.example.terminal

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.IOException

data class ShizukuStatus(
    val appInstalled: Boolean,
    val serviceRunning: Boolean,
    val permissionGranted: Boolean,
    val summary: String,
    val guidance: String = ""
)

/**
 * Real Shizuku bridge built directly on dev.rikka.shizuku:api (13.1.5).
 * Provides binder/permission listeners, honest error reporting, self-granting
 * WRITE_SECURE_SETTINGS, IME switching for Part 14, and elevated shell execution
 * guarded by ShellSafetyPolicy.
 */
object ShizukuBridge {
    private const val TAG = "VayuShizuku"
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val DEFAULT_PERMISSION_REQ_CODE = 9001

    @Volatile
    private var listenersRegistered = false

    @Volatile
    private var lastListenerError: String = ""

    private var onStatusChangedCallback: ((Boolean) -> Unit)? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        lastListenerError = ""
        Log.i(TAG, "Shizuku binder received")
        onStatusChangedCallback?.invoke(true)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.w(TAG, "Shizuku binder died")
        onStatusChangedCallback?.invoke(false)
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == DEFAULT_PERMISSION_REQ_CODE) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                Log.i(TAG, "Shizuku permission result granted=$granted")
                onStatusChangedCallback?.invoke(granted)
            }
        }

    @Synchronized
    fun registerListeners(onStatusChanged: ((Boolean) -> Unit)? = null) {
        if (onStatusChanged != null) onStatusChangedCallback = onStatusChanged
        if (listenersRegistered) return
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
            listenersRegistered = true
        }.onFailure { err ->
            lastListenerError = err.message.orEmpty()
            Log.w(TAG, "Failed registering Shizuku listeners: ${err.message}")
        }
    }

    @Synchronized
    fun unregisterListeners() {
        if (!listenersRegistered) return
        runCatching {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        }
        listenersRegistered = false
        onStatusChangedCallback = null
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun checkStatus(context: Context): ShizukuStatus {
        val installed = isInstalled(context)
        if (!installed) {
            return ShizukuStatus(
                appInstalled = false,
                serviceRunning = false,
                permissionGranted = false,
                summary = "Shizuku app not installed",
                guidance = "Install Shizuku ($SHIZUKU_PACKAGE) from Play Store or GitHub to enable elevated ADB tools."
            )
        }
        val running = runCatching { Shizuku.pingBinder() }.getOrElse { err ->
            lastListenerError = err.message.orEmpty()
            false
        }
        if (!running) {
            return ShizukuStatus(
                appInstalled = true,
                serviceRunning = false,
                permissionGranted = false,
                summary = "Shizuku installed, service not running",
                guidance = "Open Shizuku → enable Wireless Debugging in Developer Options → tap Start in Shizuku."
            )
        }
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) {
            return ShizukuStatus(
                appInstalled = true,
                serviceRunning = true,
                permissionGranted = false,
                summary = "Shizuku version too old (pre-v11)",
                guidance = "Update Shizuku to v11+ to use elevated commands."
            )
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrElse { err ->
            lastListenerError = err.message.orEmpty()
            false
        }
        return ShizukuStatus(
            appInstalled = true,
            serviceRunning = true,
            permissionGranted = granted,
            summary = if (granted) "Shizuku ready (elevated ADB active)" else "Shizuku running — permission needed",
            guidance = if (granted) {
                "Elevated tap/input, IME switch, and safe shell commands are active."
            } else {
                "Tap Grant Permission or allow Vayu inside the Shizuku app."
            }
        )
    }

    fun requestPermission(requestCode: Int = DEFAULT_PERMISSION_REQ_CODE): Pair<Boolean, String> {
        return runCatching {
            if (!Shizuku.pingBinder()) {
                return false to "Shizuku service is not running. Start it via Wireless Debugging first."
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                return true to "Shizuku permission already granted."
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                return false to "Permission previously denied. Open Shizuku → Authorized apps → enable Vayu."
            }
            Shizuku.requestPermission(requestCode)
            true to "Requested Shizuku permission popup."
        }.getOrElse { err ->
            false to "Shizuku permission request failed: ${err.message}"
        }
    }

    fun openShizukuApp(context: Context): Pair<Boolean, String> {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            ?: return false to "Shizuku app is not installed."
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true to "Opened Shizuku app"
        }.getOrElse { err ->
            false to "Could not open Shizuku: ${err.message}"
        }
    }

    /**
     * Executes an elevated shell command via Shizuku's RemoteProcess when permitted.
     * Guarded by ShellSafetyPolicy; returns honest actionable errors on failure.
     */
    fun runElevated(context: Context, command: String): ShellCommandResult {
        val safety = ShellSafetyPolicy.evaluateCommand(command)
        if (safety.blocked) {
            return ShellCommandResult("", "", -1, error = "Blocked by ShellSafetyPolicy: ${safety.reason}")
        }
        val st = checkStatus(context)
        if (!st.appInstalled || !st.serviceRunning || !st.permissionGranted) {
            return ShellCommandResult("", "", -1, error = "${st.summary}. ${st.guidance}".trim())
        }
        return try {
            val newProcess = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val proc = newProcess.invoke(null, arrayOf("sh", "-c", command), null, null) as? Process
                ?: return ShellCommandResult("", "", -1, error = "Shizuku returned null process")
            val out = proc.inputStream.bufferedReader().readText()
            val err = proc.errorStream.bufferedReader().readText()
            val code = proc.waitFor()
            ShellCommandResult(out, err, code)
        } catch (e: IOException) {
            ShellCommandResult("", "", -1, error = "Shizuku I/O error: ${e.message}")
        } catch (t: Throwable) {
            val cause = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            ShellCommandResult("", "", -1, error = "Shizuku exec failed: $cause")
        }
    }

    /**
     * Self-grants WRITE_SECURE_SETTINGS when Shizuku is ready so Vayu can auto-switch IMEs cleanly.
     */
    fun selfGrantWriteSecureSettings(context: Context): ShellCommandResult {
        return runElevated(
            context,
            buildGrantPermissionCommand(context.packageName, "android.permission.WRITE_SECURE_SETTINGS")
        )
    }

    fun getCurrentDefaultIme(context: Context): String {
        val res = runElevated(context, "settings get secure default_input_method")
        return if (res.ok) res.stdout.trim() else ""
    }

    fun switchIme(context: Context, imeComponent: String): ShellCommandResult {
        val clean = imeComponent.trim()
        if (clean.isBlank() || !clean.contains("/")) {
            return ShellCommandResult("", "", -1, error = "Invalid IME component '$imeComponent'")
        }
        return runElevated(context, "ime enable $clean && ime set $clean")
    }

    fun inputTap(context: Context, xPx: Int, yPx: Int): ShellCommandResult =
        runElevated(context, "input tap $xPx $yPx")

    fun inputSwipe(context: Context, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 300): ShellCommandResult =
        runElevated(context, "input swipe $x1 $y1 $x2 $y2 ${durationMs.coerceIn(50, 5000)}")

    fun inputKeyEvent(context: Context, keyCode: Int): ShellCommandResult =
        runElevated(context, "input keyevent $keyCode")

    fun inputText(context: Context, text: String): ShellCommandResult {
        // Safe shell escaping using %s for spaces per Android `input text` convention
        val safe = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`")
            .replace(" ", "%s")
        return runElevated(context, "input text \"$safe\"")
    }

    // Helper builders for common elevated tasks
    fun buildInstallApkCommand(apkPath: String): String = "pm install -r \"$apkPath\""
    fun buildGrantPermissionCommand(pkg: String, permission: String): String = "pm grant $pkg $permission"
    fun buildWifiToggleCommand(enable: Boolean): String = "svc wifi ${if (enable) "enable" else "disable"}"
    fun buildBluetoothToggleCommand(enable: Boolean): String = "svc bluetooth ${if (enable) "enable" else "disable"}"
}
