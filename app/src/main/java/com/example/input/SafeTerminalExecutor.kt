package com.example.input

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class TerminalResult(
    val command: String,
    val allowed: Boolean,
    val exitCode: Int,
    val output: String,
    val error: String = ""
)

/**
 * Controlled, allowlisted shell executor strictly for safe read/diagnostic commands.
 * Blocks all destructive, network-download, root, and reset commands unconditionally.
 */
object SafeTerminalExecutor {

    private const val TIMEOUT_SECONDS = 4L
    private const val MAX_OUTPUT_CHARS = 4000

    private val allowedPrefixes = listOf(
        "getprop",
        "dumpsys battery",
        "dumpsys window",
        "dumpsys display",
        "dumpsys connectivity",
        "dumpsys meminfo",
        "dumpsys activity top",
        "df",
        "uname",
        "date",
        "uptime",
        "id",
        "whoami",
        "pm list packages",
        "pm path",
        "settings get",
        "ip addr",
        "ip route",
        "cat /proc/version",
        "cat /proc/meminfo",
        "cat /proc/cpuinfo",
        "ls /sdcard"
    )

    private val hardBlockedTokens = listOf(
        "rm ", "rm\t", "rmdir", "reboot", "shutdown", "poweroff",
        "pm clear", "pm uninstall", "pm disable", "pm reset",
        "wipe", "factory", "master_clear", "format", "mkfs", "dd ",
        "su ", "su\t", "sudo", "sh ", "bash", "curl", "wget", "nc ",
        "netcat", "chmod", "chown", "mount", "umount", "setprop",
        "settings put", "settings delete", "am force-stop", "kill ",
        "pkill", "fastboot", "recovery", ";", "&&", "||", "|", "`", "$(", ">"
    )

    fun isCommandAllowed(rawCommand: String): Pair<Boolean, String> {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return false to "Empty command"
        if (cmd.length > 200) return false to "Command too long (max 200 chars)"
        if (cmd.contains('\n') || cmd.contains('\r')) return false to "Multi-line commands blocked"
        val lower = cmd.lowercase()
        // Reject exact shell launchers
        if (lower == "su" || lower == "sh" || lower == "bash" || lower == "rm") {
            return false to "Blocked command: '$cmd'"
        }
        val blockedHit = hardBlockedTokens.firstOrNull { lower.contains(it) }
        if (blockedHit != null) {
            return false to "Blocked unsafe token: '${blockedHit.trim()}'"
        }
        val prefixMatched = allowedPrefixes.any { prefix ->
            lower == prefix || lower.startsWith("$prefix ")
        }
        if (!prefixMatched) {
            return false to "Command not in safe read-only allowlist"
        }
        return true to "Allowed"
    }

    suspend fun execute(rawCommand: String): TerminalResult = withContext(Dispatchers.IO) {
        val cmd = rawCommand.trim()
        val (allowed, reason) = isCommandAllowed(cmd)
        if (!allowed) {
            return@withContext TerminalResult(
                command = cmd,
                allowed = false,
                exitCode = -1,
                output = "",
                error = reason
            )
        }
        val tokens = cmd.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) {
            return@withContext TerminalResult(cmd, false, -1, "", "Empty command tokens")
        }
        runCatching {
            val process = ProcessBuilder(tokens)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@runCatching TerminalResult(
                    command = cmd,
                    allowed = true,
                    exitCode = -2,
                    output = "",
                    error = "Timed out after ${TIMEOUT_SECONDS}s"
                )
            }
            val text = BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                val sb = StringBuilder()
                var line: String?
                while (reader.readLine().also { line = it } != null && sb.length < MAX_OUTPUT_CHARS) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                sb.toString().take(MAX_OUTPUT_CHARS)
            }
            TerminalResult(
                command = cmd,
                allowed = true,
                exitCode = process.exitValue(),
                output = text
            )
        }.getOrElse { err ->
            TerminalResult(
                command = cmd,
                allowed = true,
                exitCode = -3,
                output = "",
                error = err.message ?: "Execution failed"
            )
        }
    }
}
