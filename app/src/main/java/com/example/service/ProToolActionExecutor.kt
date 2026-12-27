package com.example.service

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.accessibility.ScreenSnapshot
import com.example.ai.AgentAction
import com.example.core.PiiSanitizer
import com.example.data.KeystoreSecretStorage
import com.example.display.VirtualDisplayManager
import com.example.ime.VayuImeBridge
import com.example.terminal.GitHubBuildClient
import com.example.terminal.ProjectFileTools
import com.example.terminal.ShellSafetyPolicy
import com.example.terminal.ShizukuBridge
import com.example.terminal.TermuxExecutor
import com.example.tools.CustomToolRegistry
import com.example.tools.DeepLinkHelper
import com.example.tools.FilteredTreeBuilder
import com.example.tools.LocalVisionTools
import com.example.tools.MediaControlHelper
import com.example.tools.NotificationTriggerEngine
import com.example.tools.PhoneStateProvider
import com.example.video.VideoEditorTools
import kotlinx.coroutines.delay
import java.io.File

/**
 * Executes all Phase 1–7 Pro Tool actions from [AgentLoop], enforcing [ShellSafetyPolicy],
 * [PiiSanitizer], Keystore secret storage, and explicit user approval before destructive calls.
 */
object ProToolActionExecutor {
    const val KEYSTORE_GITHUB_TOKEN = "vayu_github_pat_token"

    val HANDLED_ACTIONS: Set<String> = setOf(
        "run_shell",
        "read_file",
        "write_file",
        "list_dir",
        "delete_file",
        "build_loop",
        "shizuku_cmd",
        "termux_api",
        "setup_check",
        "type_ime",
        "check_ime",
        "checkpoint_status",
        "checkpoint_resume",
        "extract_frames",
        "zoom_timeline",
        "reply_notification",
        "open_deeplink",
        "list_shortcuts",
        "launch_shortcut",
        "share_file",
        "ocr_screen",
        "read_qr",
        "call_custom_tool",
        "get_full_tree",
        "get_phone_state",
        "toggle_debug_overlay",
        "virtual_display_probe"
    )

    suspend fun execute(
        context: Context,
        action: AgentAction,
        snapshot: ScreenSnapshot,
        longTask: LongTaskCoordinator,
        confirmUser: suspend (title: String, detail: String) -> Boolean,
        onFullTreeRequested: () -> Unit,
        onDebugOverlayToggled: (Boolean) -> Unit,
        keyboardOpen: Boolean = false
    ): String {
        val fileTools = ProjectFileTools.defaultFor(context)
        return when (action.action) {
            "run_shell" -> {
                val cmd = action.text.orEmpty().trim()
                val safety = ShellSafetyPolicy.evaluateCommand(cmd)
                if (safety.blocked) return "Shell blocked: ${safety.reason}"
                val needsInstallApproval = TermuxExecutor.requiresPkgInstallApproval(cmd)
                if (safety.requiresApproval || needsInstallApproval) {
                    val promptReason = if (needsInstallApproval) {
                        "Package installation requires your approval.\n\n${PiiSanitizer.sanitize(cmd)}"
                    } else {
                        "${safety.reason}\n\n${PiiSanitizer.sanitize(cmd)}"
                    }
                    val ok = confirmUser(
                        if (needsInstallApproval) "Approve package install" else "Approve shell command",
                        promptReason
                    )
                    if (!ok) return "User denied shell command."
                }
                val timeout = action.durationMs ?: TermuxExecutor.DEFAULT_TIMEOUT_MS
                val workdir = action.path?.takeIf { it.isNotBlank() } ?: "/data/data/com.termux/files/home"
                val res = TermuxExecutor.runShell(context, cmd, workdir = workdir, timeoutMs = timeout)
                res.toAgentText()
            }
            "termux_api" -> {
                val tool = action.tool ?: action.text.orEmpty()
                val cmd = TermuxExecutor.buildTermuxApiCommand(tool, action.label.orEmpty())
                    ?: return "Unknown Termux:API tool '$tool'. Supported: torch_on, torch_off, location, battery, clipboard_get, clipboard_set, sensors, wifi_info."
                val safety = ShellSafetyPolicy.evaluateCommand(cmd)
                if (safety.blocked) return "Termux:API blocked: ${safety.reason}"
                if (safety.requiresApproval) {
                    val ok = confirmUser("Approve Termux:API", "${safety.reason}\n$cmd")
                    if (!ok) return "User denied Termux:API call."
                }
                TermuxExecutor.runShell(context, cmd, timeoutMs = 20_000L).toAgentText()
            }
            "shizuku_cmd" -> {
                val cmd = action.text.orEmpty().trim()
                val safety = ShellSafetyPolicy.evaluateCommand(cmd)
                if (safety.blocked) return "Shizuku blocked: ${safety.reason}"
                if (safety.requiresApproval) {
                    val ok = confirmUser("Approve elevated Shizuku command", "${safety.reason}\n\n${PiiSanitizer.sanitize(cmd)}")
                    if (!ok) return "User denied elevated Shizuku command."
                }
                ShizukuBridge.runElevated(context, cmd).toAgentText()
            }
            "read_file" -> {
                val rel = action.path ?: action.text.orEmpty()
                val res = fileTools.readFile(rel, maxChars = (action.count ?: 12) * 1000)
                if (res.ok) PiiSanitizer.sanitize(res.content).take(4000) else "read_file error: ${res.error}"
            }
            "write_file" -> {
                val rel = action.path ?: action.label.orEmpty()
                val content = action.text.orEmpty()
                val res = fileTools.writeFile(rel, content, append = action.enabled == true)
                if (res.ok) res.content else "write_file error: ${res.error}"
            }
            "list_dir" -> {
                val rel = action.path ?: action.text.orEmpty().ifBlank { "." }
                val res = fileTools.listDir(rel)
                if (res.ok) res.content else "list_dir error: ${res.error}"
            }
            "delete_file" -> {
                val rel = action.path ?: action.text.orEmpty()
                val ok = confirmUser("Approve file delete", "Delete project file: $rel")
                if (!ok) return "User denied file deletion."
                val res = fileTools.deleteFile(rel)
                if (res.ok) res.content else "delete_file error: ${res.error}"
            }
            "build_loop" -> runBuildLoop(context, action, fileTools, longTask, confirmUser)
            "setup_check" -> {
                val t = TermuxExecutor.checkSetup(context)
                val s = ShizukuBridge.checkStatus(context)
                val (imeEn, imeSel) = VayuImeBridge.checkSystemStatus(context)
                buildString {
                    appendLine("Termux: ${t.message}")
                    if (t.fixSteps.isNotEmpty()) appendLine("Fix: ${t.fixSteps.joinToString(" | ")}")
                    appendLine("Shizuku: ${s.summary}")
                    appendLine("Vayu Keyboard: enabled=$imeEn selected=$imeSel active=${VayuImeBridge.isActive()}")
                    appendLine("ML Kit OCR=${LocalVisionTools.isMlKitOcrAvailable()} QR=${LocalVisionTools.isMlKitBarcodeAvailable()}")
                }.trim()
            }
            "type_ime" -> {
                if (!VayuImeBridge.isActive()) {
                    return "Vayu Keyboard is not active. Call check_ime to guide the user to enable/select it."
                }
                val mode = (action.filter ?: "commit").lowercase()
                val ok = when (mode) {
                    "base64" -> VayuImeBridge.commitBase64(action.text.orEmpty())
                    "clear" -> VayuImeBridge.clearField()
                    "key" -> VayuImeBridge.sendKey(action.text ?: action.label.orEmpty())
                    "paste" -> VayuImeBridge.pasteFromClipboard()
                    else -> VayuImeBridge.commitText(action.text.orEmpty())
                }
                if (ok) "IME $mode succeeded" else "IME $mode failed (no active input connection?)"
            }
            "check_ime" -> {
                val (enabled, selected) = VayuImeBridge.checkSystemStatus(context)
                if (enabled && selected) {
                    "Vayu Keyboard is enabled and selected (active=${VayuImeBridge.isActive()})."
                } else {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    "Opened Keyboard Settings. Step 1: Enable 'Vayu Keyboard'. Step 2: Switch input method to 'Vayu Keyboard'."
                }
            }
            "checkpoint_status" -> longTask.statusSummary()
            "checkpoint_resume" -> {
                val cp = longTask.loadCheckpoint() ?: return "No unfinished checkpoint to resume."
                longTask.resetStopFlag()
                longTask.awakeWatchdog.acquire(10 * 60_000L)
                "Resuming task '${cp.goal}' from step ${cp.currentStepIndex + 1}/${cp.steps.size}."
            }
            "extract_frames" -> {
                val path = action.path ?: action.text.orEmpty()
                val count = (action.count ?: 4).coerceIn(1, 8)
                val res = VideoEditorTools.extractKeyFrames(context, path, frameCount = count)
                res.fold(
                    onSuccess = { summary ->
                        "Extracted ${summary.frames.size} frames from ${summary.durationMs}ms video (${summary.width}x${summary.height})."
                    },
                    onFailure = { e -> "extract_frames failed: ${PiiSanitizer.sanitize(e.message.orEmpty())}" }
                )
            }
            "zoom_timeline" -> {
                val visibleMs = (action.durationMs ?: 10_000L).coerceAtLeast(1_000L)
                val targetMs = ((action.percent ?: 10) * 100L)
                val delta = VideoEditorTools.computeTimelineTrimDelta(targetMs, visibleMs)
                "Timeline zoom delta computed: ${(delta * 100).toInt()}% (visibleWindow=${visibleMs}ms). Use pinch to zoom in, then small drag steps and inspect preview."
            }
            "reply_notification" -> {
                val target = action.label ?: action.appName.orEmpty()
                val reply = action.text.orEmpty()
                val okConfirm = confirmUser("Send notification reply", "Reply to '$target': \"$reply\"")
                if (!okConfirm) return "User denied notification reply."
                val sent = NotificationTriggerEngine.sendInlineReply(context, target, reply)
                if (sent) "Sent inline reply to '$target'." else "No active replyable notification matched '$target'."
            }
            "open_deeplink" -> {
                val target = action.label ?: action.filter.orEmpty()
                val q = action.query ?: action.text.orEmpty()
                val rawUrl = action.url.orEmpty()
                val (ok, msg) = if (rawUrl.isNotBlank() && target.isBlank()) {
                    DeepLinkHelper.openUri(context, rawUrl)
                } else {
                    DeepLinkHelper.launchDirectIntent(context, target.ifBlank { "web" }, q.ifBlank { rawUrl })
                }
                if (ok) msg else "open_deeplink failed: $msg"
            }
            "list_shortcuts" -> {
                val pkg = action.appName ?: snapshot.packageName
                val list = DeepLinkHelper.discoverAppShortcuts(context, pkg)
                if (list.isEmpty()) "No published shortcuts found for $pkg (host permission may be required)."
                else list.joinToString("\n") { "${it.id}: ${it.label}" }
            }
            "launch_shortcut" -> {
                val pkg = action.appName ?: snapshot.packageName
                val id = action.text ?: action.label.orEmpty()
                val ok = DeepLinkHelper.launchAppShortcut(context, pkg, id)
                if (ok) "Launched shortcut '$id' on $pkg" else "Could not launch shortcut '$id' (requires launcher host permission)."
            }
            "share_file" -> {
                val rel = action.path ?: action.text.orEmpty()
                val safe = ShellSafetyPolicy.resolveSafeFile(fileTools.allowedRoot, rel)
                    ?: return "share_file blocked: path outside allowlisted project folder."
                if (!safe.exists() || !safe.isFile) return "share_file error: file not found ($rel)."
                runCatching {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", safe)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "*/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (!action.appName.isNullOrBlank()) `package` = action.appName
                    }
                    context.startActivity(Intent.createChooser(send, "Share file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Opened share sheet for ${safe.name}."
                }.getOrElse { e -> "share_file failed: ${e.message}" }
            }
            "ocr_screen" -> {
                val text = LocalVisionTools.extractLocalText(snapshot)
                val mlNote = if (LocalVisionTools.isMlKitOcrAvailable()) "ML Kit OCR active" else "Accessibility tree text (ML Kit not bundled)"
                "[$mlNote]\n${PiiSanitizer.sanitize(text).take(3000)}"
            }
            "read_qr" -> {
                val urls = LocalVisionTools.findVisibleUrlsOrCodes(snapshot)
                val mlNote = if (LocalVisionTools.isMlKitBarcodeAvailable()) "ML Kit Barcode active" else "Visible URL/code scan (ML Kit not bundled)"
                if (urls.isEmpty()) "[$mlNote] No URLs or QR links visible in current tree."
                else "[$mlNote]\n${urls.joinToString("\n")}"
            }
            "call_custom_tool" -> {
                val toolName = action.label ?: action.tool ?: action.name.orEmpty()
                val res = CustomToolRegistry.execute(context, toolName, action.text.orEmpty(), approvedByUser = false)
                if (res.requiresApproval) {
                    val approved = confirmUser("Approve custom tool '$toolName'", "${res.approvalReason}\n${PiiSanitizer.sanitize(res.approvalCommand)}")
                    if (!approved) return "User denied custom tool '$toolName'."
                    CustomToolRegistry.execute(context, toolName, action.text.orEmpty(), approvedByUser = true).output
                } else res.output
            }
            "get_full_tree" -> {
                onFullTreeRequested()
                FilteredTreeBuilder.toCompactText(snapshot, fullTree = true).take(4000)
            }
            "get_phone_state" -> {
                PhoneStateProvider.capture(context, snapshot, keyboardOpen = keyboardOpen, vayuImeActive = VayuImeBridge.isActive()).toPromptLine()
            }
            "toggle_debug_overlay" -> {
                val on = action.enabled ?: true
                onDebugOverlayToggled(on)
                "Element debug overlay ${if (on) "enabled" else "disabled"}."
            }
            "virtual_display_probe" -> {
                val st = VirtualDisplayManager(context).probeSupport()
                st.message
            }
            else -> "Unsupported pro tool action: ${action.action}"
        }
    }

    private suspend fun runBuildLoop(
        context: Context,
        action: AgentAction,
        fileTools: ProjectFileTools,
        longTask: LongTaskCoordinator,
        confirmUser: suspend (String, String) -> Boolean
    ): String {
        val token = KeystoreSecretStorage(context).getSecret(KEYSTORE_GITHUB_TOKEN).orEmpty()
        if (token.isBlank()) {
            return "GitHub token not set. Add it in Keystore settings (never in logs or plain prefs)."
        }
        val repoSpec = action.label ?: action.text.orEmpty()
        val owner = repoSpec.substringBefore('/').trim()
        val repo = repoSpec.substringAfter('/', "").trim()
        if (owner.isBlank() || repo.isBlank()) {
            return "build_loop requires repo as 'owner/repo' in label."
        }
        val workflow = action.filter?.ifBlank { "android.yml" } ?: "android.yml"
        val branch = action.sim?.ifBlank { "main" } ?: "main"
        val client = GitHubBuildClient()

        // Optional file push from allowlisted project folder
        val relPath = action.path.orEmpty().trim()
        if (relPath.isNotBlank()) {
            val read = fileTools.readFile(relPath, maxChars = 100_000)
            if (!read.ok) return "build_loop read failed: ${read.error}"
            val okPush = confirmUser("Push file to GitHub?", "Push '$relPath' to $owner/$repo ($branch)?")
            if (!okPush) return "User cancelled build loop push."
            val pushRes = client.pushFile(token, owner, repo, relPath, read.content, action.reason.ifBlank { "Update via Vayu" }, branch)
            if (pushRes.isFailure) return "GitHub push failed: ${PiiSanitizer.sanitize(pushRes.exceptionOrNull()?.message.orEmpty())}"
        }

        val trig = client.triggerWorkflow(token, owner, repo, workflow, branch)
        if (trig.isFailure) return "Workflow dispatch failed: ${PiiSanitizer.sanitize(trig.exceptionOrNull()?.message.orEmpty())}"

        // Poll up to 4 minutes, checking Stop flag each iteration
        var latestConclusion = ""
        var runId = 0L
        for (i in 0 until 24) {
            if (longTask.cancelRequested) return "Build loop stopped by user."
            delay(10_000L)
            val run = client.getLatestRun(token, owner, repo).getOrNull() ?: continue
            runId = run.id
            if (run.status == "completed") {
                latestConclusion = run.conclusion
                break
            }
        }
        if (latestConclusion.isBlank()) return "Build run $runId still in progress (timed out polling)."
        if (latestConclusion != "success") return "Build run $runId finished with conclusion: $latestConclusion"

        val artifacts = client.listArtifacts(token, owner, repo, runId).getOrNull().orEmpty()
        val first = artifacts.firstOrNull() ?: return "Build $runId succeeded, no artifacts uploaded."
        val outFile = File(context.cacheDir, "builds/${first.name}.zip")
        val dl = client.downloadArtifactZip(token, first.archiveDownloadUrl, outFile)
        return dl.fold(
            onSuccess = { f ->
                confirmUser("APK Artifact Ready", "Downloaded '${f.name}' (${f.length() / 1024} KB). Extract and install manually when ready.")
                "Build $runId succeeded! Downloaded artifact to ${f.name} (${f.length()} bytes)."
            },
            onFailure = { e -> "Artifact download failed: ${PiiSanitizer.sanitize(e.message.orEmpty())}" }
        )
    }

    /** Formats media now-playing summary for media_control action enrichment. */
    fun mediaNowPlayingSuffix(context: Context): String {
        val np = MediaControlHelper.getNowPlaying(context) ?: return ""
        val label = listOf(np.title, np.artist).filter { it.isNotBlank() }.joinToString(" — ")
        return if (label.isNotBlank()) " | Now playing: $label" else ""
    }
}
