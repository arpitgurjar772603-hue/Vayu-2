package com.example.server

import android.content.Context
import com.example.VayuApplication
import com.example.accessibility.VayuAccessibilityService
import com.example.data.KeystoreSecretStorage
import com.example.service.AgentForegroundService
import com.example.tools.FilteredTreeBuilder
import org.json.JSONObject

/**
 * Manages the opt-in localhost-only [LocalAgentServer] lifecycle and stores its Bearer
 * token securely in [KeystoreSecretStorage] (never in plain preferences or logs).
 */
object LocalAgentServerController {
    private const val KEYSTORE_TOKEN_KEY = "vayu_local_server_token_v1"

    @Volatile
    private var server: LocalAgentServer? = null

    fun isRunning(): Boolean = server?.isRunning() == true

    fun getOrCreateToken(context: Context): String {
        val store = KeystoreSecretStorage(context)
        val existing = store.getSecret(KEYSTORE_TOKEN_KEY).orEmpty()
        if (existing.length >= 24) return existing
        val fresh = LocalAgentServer.generateToken()
        store.putSecret(KEYSTORE_TOKEN_KEY, fresh)
        return fresh
    }

    fun rotateToken(context: Context): String {
        val fresh = LocalAgentServer.generateToken()
        KeystoreSecretStorage(context).putSecret(KEYSTORE_TOKEN_KEY, fresh)
        return fresh
    }

    fun start(context: Context): Boolean {
        val cur = server
        if (cur?.isRunning() == true) return true
        val appCtx = context.applicationContext
        val app = appCtx as? VayuApplication ?: return false
        val srv = LocalAgentServer(
            port = LocalAgentServer.DEFAULT_PORT,
            authTokenProvider = { getOrCreateToken(appCtx) },
            statusProvider = {
                val st = app.stateHolder.state.value
                JSONObject()
                    .put("running", true)
                    .put("status", st.status.name)
                    .put("accessibilityConnected", st.accessibilityConnected)
                    .put("foregroundPackage", st.currentForegroundPackage)
            },
            treeProvider = { full ->
                val snap = VayuAccessibilityService.instance?.readScreenSnapshot()
                if (snap == null) {
                    JSONObject().put("ok", false).put("error", "accessibility_unavailable")
                } else {
                    JSONObject()
                        .put("ok", true)
                        .put("package", snap.packageName)
                        .put("tree", FilteredTreeBuilder.toCompactText(snap, fullTree = full))
                }
            },
            actionHandler = { json ->
                val cmd = json.optString("command").trim()
                if (cmd.isBlank()) {
                    JSONObject().put("ok", false).put("error", "missing_command")
                } else {
                    app.stateHolder.recordUserCommand("[LocalAPI] $cmd")
                    AgentForegroundService.sendAction(appCtx, AgentForegroundService.ACTION_COMMAND, cmd)
                    JSONObject().put("ok", true).put("queued", true)
                }
            }
        )
        val ok = srv.start()
        if (ok) server = srv
        return ok
    }

    fun stop() {
        server?.stop()
        server = null
    }
}
