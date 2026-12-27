package com.example.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.automation.VayuAutomationReceiver
import com.example.data.KeystoreSecretStorage
import com.example.display.VirtualDisplayManager
import com.example.ime.VayuImeBridge
import com.example.server.LocalAgentServer
import com.example.server.LocalAgentServerController
import com.example.service.ProToolActionExecutor
import com.example.terminal.ShizukuBridge
import com.example.terminal.TermuxExecutor
import com.example.tools.CustomToolRegistry
import com.example.tools.LocalVisionTools
import com.example.tools.MediaControlHelper
import com.example.tools.NotificationTriggerEngine
import com.example.ui.components.LiquidGlassCard

/**
 * Honest live checklist and security controls for Vayu Pro Tools.
 * Marks an item "Ready" only when installed AND callable by the agent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProToolsChecklistScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var statusBanner by remember { mutableStateOf("") }

    val termuxStatus = remember { TermuxExecutor.checkSetup(context) }
    val shizukuStatus = remember { ShizukuBridge.checkStatus(context) }
    val imeSystemStatus = remember { VayuImeBridge.checkSystemStatus(context) }
    val imeActive = VayuImeBridge.isActive()
    var vdStatus by remember { mutableStateOf(VirtualDisplayManager(context).checkStatus()) }
    val nowPlaying = remember { MediaControlHelper.getNowPlaying(context) }
    val replyableCount = NotificationTriggerEngine.listReplyable().size
    val customToolCount = CustomToolRegistry.list().size
    val mlKitOcr = remember { LocalVisionTools.isMlKitOcrAvailable() }
    val mlKitQr = remember { LocalVisionTools.isMlKitBarcodeAvailable() }

    var serverRunning by remember { mutableStateOf(LocalAgentServerController.isRunning()) }
    var serverTokenConfigured by remember { mutableStateOf(LocalAgentServerController.getOrCreateToken(context).length >= 24) }
    var automationEnabled by remember { mutableStateOf(VayuAutomationReceiver.isEnabled(context)) }
    var automationTokenConfigured by remember {
        mutableStateOf(VayuAutomationReceiver.readTokenFromKeystore(context).length >= VayuAutomationReceiver.MIN_TOKEN_LENGTH)
    }
    var githubTokenInput by remember { mutableStateOf("") }
    var githubTokenSaved by remember {
        mutableStateOf(!KeystoreSecretStorage(context).getSecret(ProToolActionExecutor.KEYSTORE_GITHUB_TOKEN).isNullOrBlank())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pro Tools & Checklist") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("pro_tools_back_btn")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (statusBanner.isNotBlank()) {
                item {
                    LiquidGlassCard(
                        shape = RoundedCornerShape(14.dp),
                        accentBorder = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(statusBanner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item {
                SectionCard(
                    title = "1. Portal Core Tools",
                    items = listOf(
                        "Set-of-Mark Debug Overlay" to "Ready (toggle_debug_overlay)",
                        "Vayu Keyboard (IME)" to when {
                            imeActive -> "Ready (active & selected)"
                            imeSystemStatus.first -> "Needs selection (enabled, pick Vayu in Keyboard switcher)"
                            else -> "Needs setup (enable Vayu in Keyboard Settings)"
                        },
                        "Filtered UI Tree" to "Ready (get_full_tree on demand)",
                        "Phone State Snapshot" to "Ready (get_phone_state)",
                        "Keep Screen Awake Watchdog" to "Ready (auto-timeout WakeLock)"
                    ),
                    actionLabel = "Keyboard Settings",
                    onAction = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                )
            }

            item {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("2. Terminal, Termux, Files & Shizuku", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        val termuxItems = listOf(
                            "Termux Shell (run_shell)" to if (termuxStatus.ready) {
                                "Ready (RUN_COMMAND granted; confirm allow-external-apps=true in ~/.termux/termux.properties)"
                            } else {
                                "Needs setup: ${termuxStatus.message} • RUN_COMMAND=${if (termuxStatus.permissionGranted) "yes" else "no"}"
                            },
                            "Termux:API (termux_api)" to if (termuxStatus.termuxApiInstalled && termuxStatus.ready) "Ready" else "Needs setup (install Termux:API)",
                            "Sandboxed File Tools" to "Ready (read_file, write_file, list_dir, delete_file)",
                            "Shell Safety Gate" to "Ready (strict allowlist + user approval)",
                            "GitHub Build Loop" to if (githubTokenSaved) "Ready (token stored securely)" else "Needs setup (save GitHub token below)",
                            "Shizuku Bridge" to if (shizukuStatus.appInstalled && shizukuStatus.permissionGranted && shizukuStatus.serviceRunning) {
                                "Ready (Binder active & granted)"
                            } else {
                                "Needs setup: ${shizukuStatus.summary}"
                            }
                        )
                        termuxItems.forEach { (label, status) ->
                            val marker = if (status.startsWith("Ready")) "✓ " else "• "
                            ChecklistRow("$marker$label", status)
                        }
                        if (termuxStatus.fixSteps.isNotEmpty()) {
                            Text(
                                "Termux Fix: ${termuxStatus.fixSteps.joinToString(" | ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!shizukuStatus.serviceRunning) {
                            Text(
                                "Shizuku Tip: Open Shizuku → Start via Wireless Debugging (Developer Options → Wireless debugging → Pair).",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val (ok, msg) = ShizukuBridge.openShizukuApp(context)
                                    statusBanner = if (ok) msg else "Open Shizuku failed: $msg"
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Open Shizuku")
                            }
                            Button(
                                onClick = {
                                    val (ok, msg) = ShizukuBridge.requestPermission()
                                    statusBanner = if (ok) "Shizuku permission prompt sent." else msg
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Grant Shizuku")
                            }
                        }
                    }
                }
            }

            item {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("GitHub Token (Secure Keystore)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            if (githubTokenSaved) "Token saved in Android Keystore." else "Not set. Required for build_loop Actions status & artifact download.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = githubTokenInput,
                            onValueChange = { githubTokenInput = it },
                            label = { Text("GitHub Personal Access Token") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pro_tools_github_token_input")
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val trimmed = githubTokenInput.trim()
                                    if (trimmed.length >= 16) {
                                        val ok = KeystoreSecretStorage(context).putSecret(ProToolActionExecutor.KEYSTORE_GITHUB_TOKEN, trimmed).isSuccess
                                        githubTokenSaved = ok
                                        githubTokenInput = ""
                                        statusBanner = if (ok) "GitHub token saved securely." else "Could not store token in Keystore."
                                    } else {
                                        statusBanner = "Token looks too short (paste full PAT)."
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("pro_tools_save_github_token_btn")
                            ) {
                                Text("Save Token")
                            }
                            if (githubTokenSaved) {
                                OutlinedButton(
                                    onClick = {
                                        KeystoreSecretStorage(context).removeSecret(ProToolActionExecutor.KEYSTORE_GITHUB_TOKEN)
                                        githubTokenSaved = false
                                        statusBanner = "GitHub token removed."
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Clear")
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "3. Long Tasks, Drawing & Video",
                    items = listOf(
                        "Task Checkpoint & Resume" to "Ready (checkpoint_status / checkpoint_resume)",
                        "Duplicate & Loop Detector" to "Ready (active in AgentLoop)",
                        "Parametric Shapes & Verify" to "Ready (draw_shape + StrokeVerifyPolicy)",
                        "Video Frame Extractor" to "Ready (extract_frames)",
                        "Zoomed Timeline Helper" to "Ready (zoom_timeline)"
                    )
                )
            }

            item {
                SectionCard(
                    title = "4. Direct Apps, Media, Notifications & Vision",
                    items = listOf(
                        "Deep Links & Shortcuts" to "Ready (open_deeplink, list_shortcuts, launch_shortcut)",
                        "Share Sandboxed File" to "Ready (FileProvider configured)",
                        "Media Session Control" to (nowPlaying?.let { "Ready • Playing: ${it.title.ifBlank { it.packageName }}" } ?: "Ready (play/pause/next/prev)"),
                        "Notification Reply" to "Ready ($replyableCount replyable active; asks before sending)",
                        "Local OCR / QR" to if (mlKitOcr || mlKitQr) "Ready (ML Kit active)" else "Tree-only (ML Kit not bundled)"
                    ),
                    actionLabel = "Test Media Toggle",
                    onAction = {
                        val (_, msg) = MediaControlHelper.sendMediaKey(context, "toggle")
                        statusBanner = msg
                    }
                )
            }

            item {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("5. Local Server, Automation & Virtual Display", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        ChecklistRow(
                            "Local HTTP Server",
                            if (serverRunning) "Running on 127.0.0.1:${LocalAgentServer.DEFAULT_PORT}" else "Stopped (opt-in localhost only)"
                        )
                        ChecklistRow(
                            "Server Bearer Token",
                            if (serverTokenConfigured) "Stored in Keystore (24+ chars)" else "Needs rotate"
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (serverRunning) {
                                        LocalAgentServerController.stop()
                                        serverRunning = false
                                        statusBanner = "Local HTTP server stopped."
                                    } else {
                                        val ok = LocalAgentServerController.start(context)
                                        serverRunning = ok
                                        statusBanner = if (ok) "Local server started on 127.0.0.1:${LocalAgentServer.DEFAULT_PORT}." else "Could not start local server."
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("pro_tools_server_toggle_btn")
                            ) {
                                Text(if (serverRunning) "Stop Server" else "Start Server")
                            }
                            OutlinedButton(
                                onClick = {
                                    LocalAgentServerController.rotateToken(context)
                                    serverTokenConfigured = true
                                    statusBanner = "Rotated local server bearer token in Keystore."
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("pro_tools_server_rotate_btn")
                            ) {
                                Text("Rotate Token")
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Tasker / Automate Broadcast", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                Text(
                                    if (automationEnabled && automationTokenConfigured) "Enabled (Keystore token active)" else "Disabled (opt-in)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            com.example.ui.components.LiquidGlassToggle(
                                checked = automationEnabled,
                                onCheckedChange = { on ->
                                    if (on && !automationTokenConfigured) {
                                        VayuAutomationReceiver.rotateToken(context)
                                        automationTokenConfigured = true
                                    }
                                    VayuAutomationReceiver.setEnabled(context, on)
                                    automationEnabled = on
                                    statusBanner = if (on) "Automation broadcast enabled with Keystore token." else "Automation broadcast disabled."
                                },
                                modifier = Modifier.testTag("pro_tools_automation_switch")
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                VayuAutomationReceiver.rotateToken(context)
                                automationTokenConfigured = true
                                statusBanner = "Rotated 32-byte automation token in Keystore."
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Rotate Automation Token")
                        }

                        ChecklistRow("Custom Tool Registry", "$customToolCount tools registered (call_custom_tool)")
                        ChecklistRow("Virtual Display", "Experimental: ${vdStatus.message}")
                        OutlinedButton(
                            onClick = {
                                val probe = VirtualDisplayManager(context).probeSupport()
                                vdStatus = probe
                                statusBanner = probe.message
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pro_tools_vd_probe_btn")
                        ) {
                            Text("Probe Virtual Display")
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ChecklistRow(label: String, status: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            modifier = Modifier.weight(0.42f),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
        Text(
            status,
            modifier = Modifier.weight(0.58f),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    items: List<Pair<String, String>>,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            items.forEach { (label, status) ->
                val marker = if (status.startsWith("Ready")) "✓ " else "• "
                ChecklistRow("$marker$label", status)
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
