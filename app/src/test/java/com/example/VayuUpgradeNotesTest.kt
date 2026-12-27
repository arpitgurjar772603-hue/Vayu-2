package com.example

import android.content.Context
import android.graphics.Rect
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.UiElement
import com.example.automation.VayuAutomationReceiver
import com.example.drawing.ShapeGeometry
import com.example.drawing.StrokeVerifyPolicy
import com.example.ime.VayuImeBridge
import com.example.server.LocalAgentServer
import com.example.terminal.ProjectFileTools
import com.example.terminal.ShellSafetyPolicy
import com.example.terminal.ShizukuBridge
import com.example.terminal.TermuxExecutor
import com.example.tools.AppMapPromptFormatter
import com.example.tools.CustomToolKind
import com.example.tools.CustomToolRegistry
import com.example.tools.CustomToolSpec
import com.example.tools.DebugElementOverlayBuilder
import com.example.tools.DeepLinkHelper
import com.example.tools.FilteredTreeBuilder
import com.example.tools.LocalVisionTools
import com.example.tools.LoopAndDuplicateDetector
import com.example.tools.NotificationTriggerAction
import com.example.tools.NotificationTriggerEngine
import com.example.tools.NotificationTriggerRule
import com.example.tools.PlanStepRecord
import com.example.tools.PlanStepStatus
import com.example.tools.TaskCheckpoint
import com.example.video.VideoEditorTools
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VayuUpgradeNotesTest {

    private fun sampleSnapshot(): ScreenSnapshot {
        val els = listOf(
            UiElement(index = 0, text = "Search", contentDesc = "", viewId = "", className = "android.widget.Button", bounds = Rect(100, 100, 400, 220), clickable = true, editable = false, password = false, focused = false),
            UiElement(index = 1, text = "Query", contentDesc = "", viewId = "", className = "android.widget.EditText", bounds = Rect(100, 250, 900, 350), clickable = true, editable = true, password = false, focused = true),
            UiElement(index = 2, text = "Tiny", contentDesc = "", viewId = "", className = "android.view.View", bounds = Rect(0, 0, 5, 5), clickable = false, editable = false, password = false, focused = false)
        )
        return ScreenSnapshot(
            packageName = "com.example.demo",
            widthPx = 1080,
            heightPx = 2400,
            elements = els,
            isBlockedApp = false,
            treeSignature = 42
        )
    }

    @Test
    fun portalTools_filteredTreeDebugOverlayAndLocalVision() {
        val snap = sampleSnapshot()
        val filtered = FilteredTreeBuilder.filter(snap, fullTree = false)
        assertEquals(2, filtered.elements.size)
        assertEquals(1, filtered.droppedCount)

        val full = FilteredTreeBuilder.filter(snap, fullTree = true)
        assertEquals(3, full.elements.size)

        val boxes = DebugElementOverlayBuilder.fromSnapshot(snap)
        assertEquals(2, boxes.size)
        assertEquals("click", boxes[0].kind)
        assertEquals("edit", boxes[1].kind)

        val text = LocalVisionTools.extractLocalText(snap)
        assertTrue(text.contains("Search"))
    }

    @Test
    fun imeBridge_base64AndKeyMappingWork() {
        val enc = VayuImeBridge.encodeBase64Utf8("नमस्ते Vayu!")
        assertEquals("नमस्ते Vayu!", VayuImeBridge.decodeBase64Utf8(enc))
        assertEquals(KeyEvent.KEYCODE_ENTER, VayuImeBridge.mapKeyNameToCode("enter"))
        assertEquals(KeyEvent.KEYCODE_DEL, VayuImeBridge.mapKeyNameToCode("backspace"))
        assertNull(VayuImeBridge.mapKeyNameToCode("nonexistent_key"))
    }

    @Test
    fun shellSafetyPolicy_gatesDestructiveCommandsAndBlocksRootWipe() {
        assertFalse(ShellSafetyPolicy.evaluateCommand("git status").requiresApproval)
        assertFalse(ShellSafetyPolicy.evaluateCommand("python3 --version").requiresApproval)

        val rm = ShellSafetyPolicy.evaluateCommand("rm -rf build/")
        assertTrue(rm.requiresApproval)
        assertFalse(rm.blocked)

        assertTrue(ShellSafetyPolicy.evaluateCommand("git push origin main --force").requiresApproval)
        assertTrue(ShellSafetyPolicy.evaluateCommand("pm uninstall com.example.foo").requiresApproval)
        assertTrue(ShellSafetyPolicy.evaluateCommand("rm -rf /").blocked)
    }

    @Test
    fun projectFileTools_enforcesSandboxAndPerformsCrud() {
        val root = Files.createTempDirectory("vayu_proj_test").toFile()
        try {
            val tools = ProjectFileTools(root)
            assertTrue(tools.writeFile("src/hello.py", "print('hi')").ok)
            assertEquals("print('hi')", tools.readFile("src/hello.py").content)
            assertTrue(tools.listDir("src").content.contains("hello.py"))
            // Path traversal MUST be blocked
            assertFalse(tools.readFile("../../etc/passwd").ok)
            assertFalse(tools.writeFile("../escape.txt", "bad").ok)
            assertTrue(tools.deleteFile("src/hello.py").ok)
            assertFalse(File(root, "src/hello.py").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun termuxAndShizuku_buildersAndStatusWork() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("termux-torch on", TermuxExecutor.buildTermuxApiCommand("torch_on"))
        assertEquals("pm install -r \"/tmp/app.apk\"", ShizukuBridge.buildInstallApkCommand("/tmp/app.apk"))
        assertEquals("svc wifi enable", ShizukuBridge.buildWifiToggleCommand(true))
        assertNotNull(ShizukuBridge.checkStatus(ctx).summary)
    }

    @Test
    fun longTask_checkpointRoundTripAndLoopDetector() {
        val cp = TaskCheckpoint(
            taskId = "t1",
            goal = "Build app",
            currentStepIndex = 1,
            steps = listOf(
                PlanStepRecord(0, "Write code", "write_file", "file exists", PlanStepStatus.VERIFIED),
                PlanStepRecord(1, "Run tests", "termux", "exit 0", PlanStepStatus.RUNNING, retries = 1)
            )
        )
        val decoded = TaskCheckpoint.fromJson(cp.toJson())
        assertNotNull(decoded)
        assertEquals("Build app", decoded!!.goal)
        assertEquals(PlanStepStatus.VERIFIED, decoded.steps[0].status)
        assertEquals(1, decoded.steps[1].retries)

        val det = LoopAndDuplicateDetector()
        assertFalse(det.recordAndCheck("tap|a").shouldIntervene)
        assertTrue(det.recordAndCheck("tap|a").isDuplicate)
        det.clear()
        assertFalse(det.recordAndCheck("A").shouldIntervene)
        assertFalse(det.recordAndCheck("B").shouldIntervene)
        assertFalse(det.recordAndCheck("A").shouldIntervene)
        assertTrue(det.recordAndCheck("B").isOscillating)
    }

    @Test
    fun drawingAndVideo_parametricShapesStrokePolicyAndTrimMath() {
        val circle = ShapeGeometry.generateShapePoints("circle", 0.5f, 0.5f, 0.2f)
        assertEquals(1, circle.size)
        assertTrue(circle[0].size >= 30)

        val arrow = ShapeGeometry.generateShapePoints("arrow", 0.2f, 0.5f, 0.3f, endX = 0.7f, endY = 0.5f)
        assertEquals(2, arrow.size)

        assertTrue(StrokeVerifyPolicy.shouldUndoStroke(changed = false, changePercent = 0f))
        assertTrue(StrokeVerifyPolicy.shouldUndoStroke(changed = true, changePercent = 0.01f))
        assertFalse(StrokeVerifyPolicy.shouldUndoStroke(changed = true, changePercent = 1.2f))

        val delta = VideoEditorTools.computeTimelineTrimDelta(targetDeltaMs = 1000L, visibleWindowMs = 10_000L)
        assertEquals(0.08f, delta, 0.001f)
    }

    @Test
    fun deepLinksNotificationTriggersCustomToolsAutomationAndLocalServerAuth() {
        assertTrue(DeepLinkHelper.buildUriForTarget("maps_nav", "Jaipur").startsWith("google.navigation:"))
        assertTrue(DeepLinkHelper.buildUriForTarget("youtube_search", "lofi").contains("youtube.com"))
        assertEquals("https://wa.me/919999999999", DeepLinkHelper.buildUriForTarget("whatsapp_chat", "+91 99999 99999"))

        NotificationTriggerEngine.setRules(
            listOf(NotificationTriggerRule("r1", "Urgent", keyword = "urgent", action = NotificationTriggerAction.ANNOUNCE, cooldownMs = 60_000L))
        )
        assertEquals(1, NotificationTriggerEngine.evaluate("com.whatsapp", "Mom", "Urgent call me", nowMs = 1000L).size)
        // Cooldown blocks rapid duplicate trigger
        assertEquals(0, NotificationTriggerEngine.evaluate("com.whatsapp", "Mom", "Urgent call me", nowMs = 2000L).size)

        CustomToolRegistry.register(CustomToolSpec("ping_host", "Ping server", CustomToolKind.TERMUX_SHELL, "ping -c 1 1.1.1.1"))
        val json = CustomToolRegistry.toJson()
        CustomToolRegistry.remove("ping_host")
        assertNull(CustomToolRegistry.get("ping_host"))
        CustomToolRegistry.loadFromJson(json)
        assertNotNull(CustomToolRegistry.get("ping_host"))

        val strongToken = "vayu_test_token_24chars_plus_0123"
        assertFalse(VayuAutomationReceiver.isAuthorized(enabled = false, expectedToken = strongToken, providedToken = strongToken))
        assertFalse(VayuAutomationReceiver.isAuthorized(enabled = true, expectedToken = "secret1234", providedToken = "secret1234"))
        assertFalse(VayuAutomationReceiver.isAuthorized(enabled = true, expectedToken = strongToken, providedToken = "wrong_token_value_1234567890"))
        assertTrue(VayuAutomationReceiver.isAuthorized(enabled = true, expectedToken = strongToken, providedToken = strongToken))

        val token = LocalAgentServer.generateToken()
        val server = LocalAgentServer(
            authTokenProvider = { token },
            statusProvider = { JSONObject().put("ok", true) },
            treeProvider = { JSONObject().put("full", it) },
            actionHandler = { JSONObject().put("ran", true) }
        )
        assertEquals(401, server.routeRequest("GET", "/status", "Bearer wrong", token, "").first)
        assertEquals(200, server.routeRequest("GET", "/status", "Bearer $token", token, "").first)
        assertEquals(true, server.routeRequest("GET", "/tree?full=true", "Bearer $token", token, "").second.getBoolean("full"))

        assertEquals("", AppMapPromptFormatter.formatForPackage(emptyList(), "com.example.foo"))
    }
}
