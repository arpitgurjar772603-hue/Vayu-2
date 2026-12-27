package com.example.terminal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.example.core.PiiSanitizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ShellCommandResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
    val error: String = ""
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut && error.isBlank()

    fun toAgentText(maxChars: Int = 2500): String = buildString {
        if (timedOut) appendLine("[TIMEOUT]")
        if (error.isNotBlank()) appendLine("[ERROR] ${PiiSanitizer.sanitize(error).take(400)}")
        appendLine("EXIT_CODE: $exitCode")
        if (stdout.isNotBlank()) appendLine("STDOUT:\n${PiiSanitizer.sanitize(stdout).take(maxChars)}")
        if (stderr.isNotBlank()) appendLine("STDERR:\n${PiiSanitizer.sanitize(stderr).take((maxChars / 2).coerceAtLeast(300))}")
    }.trim()
}

data class TermuxSetupStatus(
    val installed: Boolean,
    val permissionGranted: Boolean,
    val termuxApiInstalled: Boolean,
    val message: String,
    val fixSteps: List<String>
) {
    val ready: Boolean get() = installed && permissionGranted
}

/**
 * Real Termux RUN_COMMAND integration with exit code, stdout, stderr, timeout,
 * PII redaction, receiver cleanup, cancellation, and a testable runner hook.
 */
object TermuxExecutor {
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_API_PACKAGE = "com.termux.api"
    const val TERMUX_RUN_PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val ACTION_COMMAND_RESULT = "com.example.action.TERMUX_RESULT"
    const val DEFAULT_TIMEOUT_MS = 30_000L
    const val MAX_TIMEOUT_MS = 120_000L

    private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    private const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
    private const val EXTRA_REQUEST_ID = "vayu_req_id"

    private const val RESULT_BUNDLE = "result"
    private const val RESULT_STDOUT = "stdout"
    private const val RESULT_STDERR = "stderr"
    private const val RESULT_EXIT_CODE = "exitCode"
    private const val RESULT_ERRMSG = "errmsg"

    private val pending = ConcurrentHashMap<String, CompletableDeferred<ShellCommandResult>>()
    @Volatile private var registeredReceiver: BroadcastReceiver? = null
    @Volatile private var registeredCtx: Context? = null

    /** Optional test hook for unit tests without a device. */
    @Volatile var testRunner: (suspend (command: String, workdir: String, timeoutMs: Long) -> ShellCommandResult)? = null

    fun isTermuxInstalled(context: Context): Boolean = isPackageInstalled(context, TERMUX_PACKAGE)

    fun isTermuxApiInstalled(context: Context): Boolean = isPackageInstalled(context, TERMUX_API_PACKAGE)

    private fun isPackageInstalled(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    fun hasRunCommandPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, TERMUX_RUN_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun checkSetup(context: Context): TermuxSetupStatus {
        val installed = isTermuxInstalled(context)
        val perm = hasRunCommandPermission(context)
        val apiInstalled = isTermuxApiInstalled(context)
        val fixes = mutableListOf<String>()
        if (!installed) {
            fixes.add("Install Termux (com.termux) from F-Droid or GitHub Releases.")
        }
        if (installed && !perm) {
            fixes.add("Open Android App Info → Vayu → Permissions → grant 'Run commands in Termux'.")
        }
        if (installed) {
            fixes.add("In Termux run: mkdir -p ~/.termux && echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings")
        }
        if (!apiInstalled) {
            fixes.add("Optional: install Termux:API for torch, SMS, location, clipboard, and sensors.")
        }
        val msg = when {
            !installed -> "Termux is not installed."
            !perm -> "Termux RUN_COMMAND permission is not granted."
            else -> "Termux ready (verify allow-external-apps=true inside Termux). Termux:API=${if (apiInstalled) "yes" else "no"}."
        }
        return TermuxSetupStatus(installed, perm, apiInstalled, msg, fixes)
    }

    fun buildRunIntent(
        context: Context,
        requestId: String,
        commandPath: String,
        args: Array<String>,
        workdir: String,
        background: Boolean
    ): Intent {
        val resultIntent = Intent(ACTION_COMMAND_RESULT).apply {
            `package` = context.packageName
            putExtra(EXTRA_REQUEST_ID, requestId)
        }
        val piFlags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, requestId.hashCode(), resultIntent, piFlags)

        return Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, "com.termux.app.RunCommandService")
            putExtra(EXTRA_COMMAND_PATH, commandPath)
            putExtra(EXTRA_ARGUMENTS, args)
            putExtra(EXTRA_WORKDIR, workdir)
            putExtra(EXTRA_BACKGROUND, background)
            putExtra(EXTRA_PENDING_INTENT, pi)
        }
    }

    @Synchronized
    private fun ensureReceiver(context: Context) {
        if (registeredReceiver != null) return
        val appCtx = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val id = intent?.getStringExtra(EXTRA_REQUEST_ID) ?: return
                val bundle: Bundle = intent.getBundleExtra(RESULT_BUNDLE) ?: Bundle()
                val res = ShellCommandResult(
                    stdout = bundle.getString(RESULT_STDOUT).orEmpty(),
                    stderr = bundle.getString(RESULT_STDERR).orEmpty(),
                    exitCode = bundle.getInt(RESULT_EXIT_CODE, -1),
                    error = bundle.getString(RESULT_ERRMSG).orEmpty()
                )
                pending.remove(id)?.complete(res)
            }
        }
        val filter = IntentFilter(ACTION_COMMAND_RESULT)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
            registeredReceiver = receiver
            registeredCtx = appCtx
        }
    }

    @Synchronized
    fun unregisterReceiver() {
        val r = registeredReceiver
        val c = registeredCtx
        if (r != null && c != null) {
            runCatching { c.unregisterReceiver(r) }
        }
        registeredReceiver = null
        registeredCtx = null
    }

    fun cancelAllPending(reason: String = "Cancelled by user Stop") {
        pending.entries.toList().forEach { (id, deferred) ->
            pending.remove(id)
            deferred.complete(ShellCommandResult("", "", -1, timedOut = false, error = reason))
        }
    }

    suspend fun runShell(
        context: Context,
        shellCommand: String,
        workdir: String = "/data/data/com.termux/files/home",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        background: Boolean = true
    ): ShellCommandResult {
        val safeTimeout = timeoutMs.coerceIn(2_000L, MAX_TIMEOUT_MS)
        testRunner?.let { runner ->
            val res = withTimeoutOrNull(safeTimeout) { runner(shellCommand, workdir, safeTimeout) }
            return res ?: ShellCommandResult("", "", -1, timedOut = true, error = "Timed out after ${safeTimeout}ms")
        }
        val setup = checkSetup(context)
        if (!setup.ready) {
            return ShellCommandResult("", "", -1, error = "${setup.message} ${setup.fixSteps.joinToString(" ")}")
        }
        ensureReceiver(context)
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<ShellCommandResult>()
        pending[reqId] = deferred

        val intent = buildRunIntent(
            context = context,
            requestId = reqId,
            commandPath = "/data/data/com.termux/files/usr/bin/bash",
            args = arrayOf("-lc", shellCommand),
            workdir = workdir,
            background = background
        )
        val started = runCatching {
            context.startService(intent)
            true
        }.getOrElse { e ->
            pending.remove(reqId)
            return ShellCommandResult("", "", -1, error = "Termux startService failed: ${e.message}")
        }
        if (!started) {
            pending.remove(reqId)
            return ShellCommandResult("", "", -1, error = "Unable to launch Termux service")
        }

        val result = withTimeoutOrNull(safeTimeout) { deferred.await() }
        pending.remove(reqId)
        return result ?: ShellCommandResult("", "", -1, timedOut = true, error = "Timed out after ${safeTimeout}ms")
    }

    // ---- Termux:API convenience command builders & package awareness (Part 13) ----
    fun requiresPkgInstallApproval(command: String): Boolean {
        val low = command.trim().lowercase()
        return Regex("""\b(pkg|apt|apt-get)\s+(install|upgrade|dist-upgrade|uninstall|remove)\b""").containsMatchIn(low) ||
            Regex("""\b(pip|pip3|npm)\s+install\b""").containsMatchIn(low)
    }

    suspend fun listInstalledPackages(context: Context): String {
        val setup = checkSetup(context)
        if (!setup.ready) return ""
        val probe = "for t in python node git ffmpeg curl jq termux-torch termux-location termux-sms-list termux-battery-status; do command -v \$t >/dev/null 2>&1 && echo \$t; done | tr '\\n' ' '"
        val res = runShell(context, probe, timeoutMs = 8_000L, background = true)
        return if (res.ok) res.stdout.trim() else ""
    }

    fun buildTermuxApiCommand(tool: String, arg: String = ""): String? {
        val escaped = arg.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("`", "\\`")
        return when (tool.lowercase().trim()) {
            "torch_on" -> "termux-torch on"
            "torch_off" -> "termux-torch off"
            "location" -> "termux-location -p gps -r once"
            "battery" -> "termux-battery-status"
            "clipboard_get" -> "termux-clipboard-get"
            "clipboard_set" -> "termux-clipboard-set \"$escaped\""
            "sensors" -> "termux-sensor -l"
            "wifi_info" -> "termux-wifi-connectioninfo"
            "sms_list" -> "termux-sms-list -l 10"
            "sms_send" -> {
                val parts = arg.split("|", limit = 2)
                val num = parts.getOrNull(0).orEmpty().filter { it.isDigit() || it == '+' }
                val body = parts.getOrNull(1).orEmpty().replace("\"", "\\\"")
                if (num.isBlank()) null else "termux-sms-send -n \"$num\" \"$body\""
            }
            "camera_photo" -> {
                val out = escaped.ifBlank { "~/vayu_photo.jpg" }
                "termux-camera-photo -c 0 \"$out\""
            }
            "call_log" -> "termux-call-log -l 10"
            "contacts" -> "termux-contact-list"
            "vibrate" -> "termux-vibrate -d ${arg.toIntOrNull()?.coerceIn(50, 2000) ?: 150}"
            "notification" -> "termux-notification --title \"Vayu\" --content \"$escaped\""
            "tts" -> "termux-tts-speak \"$escaped\""
            "brightness" -> "termux-brightness ${arg.toIntOrNull()?.coerceIn(0, 255) ?: 128}"
            "volume" -> "termux-volume music ${arg.toIntOrNull()?.coerceIn(0, 15) ?: 8}"
            else -> null
        }
    }
}
