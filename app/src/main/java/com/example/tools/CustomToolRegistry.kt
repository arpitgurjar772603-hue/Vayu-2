package com.example.tools

import android.content.Context
import com.example.core.PiiSanitizer
import com.example.service.AgentForegroundService
import com.example.terminal.ShellSafetyPolicy
import com.example.terminal.TermuxExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

enum class CustomToolKind {
    TERMUX_SHELL,
    DEEP_LINK,
    VAYU_COMMAND,
    WEBHOOK
}

data class CustomToolSpec(
    val name: String,
    val description: String,
    val kind: CustomToolKind,
    val target: String,
    val parameterHint: String = "",
    val userConfigured: Boolean = true
)

data class CustomToolExecResult(
    val ok: Boolean,
    val output: String,
    val requiresApproval: Boolean = false,
    val approvalReason: String = "",
    val approvalCommand: String = ""
)

/**
 * Mobilerun-style extensible custom tool registry allowing users to register and execute
 * extra tools (shell commands via Termux, deep links, user-configured webhooks, or Vayu commands).
 * Every shell command goes through [ShellSafetyPolicy]. Webhooks strictly block non-http(s)
 * and private/loopback addresses and NEVER transmit screen contents or secrets.
 */
object CustomToolRegistry {
    private val tools = ConcurrentHashMap<String, CustomToolSpec>()
    private val httpClient = OkHttpClient()

    fun register(spec: CustomToolSpec) {
        val key = spec.name.trim().lowercase().replace(Regex("[^a-z0-9_]"), "_")
        if (key.isBlank()) return
        tools[key] = spec.copy(name = key)
    }

    fun remove(name: String) {
        tools.remove(name.trim().lowercase())
    }

    fun get(name: String): CustomToolSpec? = tools[name.trim().lowercase()]

    fun list(): List<CustomToolSpec> = tools.values.sortedBy { it.name }

    fun isSafeWebhookUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank()) return false
        // Reject loopback/metadata/private ranges
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "169.254.169.254") return false
        if (host.startsWith("10.") || host.startsWith("192.168.") || Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host)) {
            return false
        }
        return true
    }

    suspend fun execute(
        context: Context,
        name: String,
        arg: String = "",
        approvedByUser: Boolean = false
    ): CustomToolExecResult {
        val spec = get(name) ?: return CustomToolExecResult(false, "Custom tool '$name' not found.")
        val safeArg = arg.trim()
        return when (spec.kind) {
            CustomToolKind.TERMUX_SHELL -> {
                val cmd = if (spec.target.contains("{arg}")) spec.target.replace("{arg}", safeArg) else {
                    if (safeArg.isNotBlank()) "${spec.target} $safeArg" else spec.target
                }
                val safety = ShellSafetyPolicy.evaluateCommand(cmd)
                if (safety.blocked) {
                    return CustomToolExecResult(false, "Blocked custom tool command: ${safety.reason}")
                }
                if (safety.requiresApproval && !approvedByUser) {
                    return CustomToolExecResult(
                        ok = false,
                        output = "Approval required: ${safety.reason}",
                        requiresApproval = true,
                        approvalReason = safety.reason,
                        approvalCommand = cmd
                    )
                }
                val res = TermuxExecutor.runShell(context, cmd)
                CustomToolExecResult(res.ok, res.toAgentText(1800))
            }
            CustomToolKind.DEEP_LINK -> {
                val uri = if (spec.target.contains("{arg}")) spec.target.replace("{arg}", safeArg) else spec.target
                val (ok, msg) = DeepLinkHelper.openUri(context, uri)
                CustomToolExecResult(ok, msg)
            }
            CustomToolKind.VAYU_COMMAND -> {
                val cmd = if (spec.target.contains("{arg}")) spec.target.replace("{arg}", safeArg) else spec.target
                val sanitized = PiiSanitizer.sanitizeForLivePrompt(cmd)
                AgentForegroundService.sendAction(context, AgentForegroundService.ACTION_COMMAND, sanitized)
                CustomToolExecResult(true, "Triggered Vayu command: $sanitized")
            }
            CustomToolKind.WEBHOOK -> {
                if (!spec.userConfigured) {
                    return CustomToolExecResult(false, "Webhook blocked: only user-configured URLs are allowed.")
                }
                if (!isSafeWebhookUrl(spec.target)) {
                    return CustomToolExecResult(false, "Webhook URL blocked (must be public http/https).")
                }
                withContext(Dispatchers.IO) {
                    runCatching {
                        // Never include screen contents or secrets — only sanitized short tool arg
                        val payload = JSONObject()
                            .put("tool", spec.name)
                            .put("arg", PiiSanitizer.sanitize(safeArg).take(300))
                            .toString()
                        val req = Request.Builder()
                            .url(spec.target)
                            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            val body = PiiSanitizer.sanitize(resp.body?.string().orEmpty()).take(400)
                            CustomToolExecResult(resp.isSuccessful, "Webhook HTTP ${resp.code}: $body")
                        }
                    }.getOrElse { e ->
                        CustomToolExecResult(false, "Webhook failed: ${PiiSanitizer.sanitize(e.message.orEmpty())}")
                    }
                }
            }
        }
    }

    fun toPromptBlock(): String {
        val all = list()
        if (all.isEmpty()) return ""
        return buildString {
            appendLine("CUSTOM TOOLS (${all.size}) — call via {\"action\":\"call_custom_tool\",\"name\":\"<tool>\",\"text\":\"<arg>\"}:")
            all.forEach { t ->
                appendLine("- ${t.name} [${t.kind.name}]: ${t.description}${if (t.parameterHint.isNotBlank()) " (params: ${t.parameterHint})" else ""}")
            }
        }.trim()
    }

    fun toJson(): String = JSONArray().apply {
        list().forEach { t ->
            put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", t.description)
                    .put("kind", t.kind.name)
                    .put("target", t.target)
                    .put("params", t.parameterHint)
                    .put("userConfigured", t.userConfigured)
            )
        }
    }.toString()

    fun loadFromJson(raw: String) {
        if (raw.isBlank()) return
        runCatching {
            val arr = JSONArray(raw)
            tools.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val kind = runCatching { CustomToolKind.valueOf(o.optString("kind")) }
                    .getOrDefault(CustomToolKind.VAYU_COMMAND)
                register(
                    CustomToolSpec(
                        name = o.optString("name"),
                        description = o.optString("description"),
                        kind = kind,
                        target = o.optString("target"),
                        parameterHint = o.optString("params"),
                        userConfigured = o.optBoolean("userConfigured", true)
                    )
                )
            }
        }
    }
}
