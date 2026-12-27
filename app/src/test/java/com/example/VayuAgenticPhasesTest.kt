package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.GridMath
import com.example.ai.ActionParseResult
import com.example.ai.ActionParser
import com.example.ai.PlannerHelper
import com.example.assistant.AssistantSessionPolicy
import com.example.core.AgentSettings
import com.example.core.DirectPhoneController
import com.example.service.ChecklistStatus
import com.example.service.TaskChecklistManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class VayuAgenticPhasesTest {

    @Test
    fun phase2_liveSendsScreenFramesDefaultsOnAndGridDefaults4x6() {
        val s = AgentSettings()
        assertTrue(s.liveSendsScreenFrames)
        assertEquals(4, s.gridColumns)
        assertEquals(6, s.gridRows)
        assertEquals(15, s.autoPowerSavingPercent)
        assertTrue(s.explorerPowerSavePause)
    }

    @Test
    fun phase5_directPhoneControllerRiskyClassificationAndSmsSafety() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(DirectPhoneController.isRiskyDirectAction("call_phone"))
        assertTrue(DirectPhoneController.isRiskyDirectAction("sms_send"))
        assertTrue(DirectPhoneController.isRiskyDirectAction("uninstall_app"))
        assertTrue(DirectPhoneController.isRiskyDirectAction("calendar_create"))
        assertFalse(DirectPhoneController.isRiskyDirectAction("torch"))
        assertFalse(DirectPhoneController.isRiskyDirectAction("volume"))

        val otpBlocked = DirectPhoneController.sendSms(ctx, "9876543210", "Your OTP is 482910")
        assertFalse(otpBlocked.ok)
        assertTrue(otpBlocked.message.contains("Blocked", ignoreCase = true))

        val cardBlocked = DirectPhoneController.sendSms(ctx, "9876543210", "Card 4532 1488 0343 6467")
        assertFalse(cardBlocked.ok)
        assertTrue(cardBlocked.message.contains("Blocked", ignoreCase = true))

        val shareSecretBlocked = DirectPhoneController.shareText(ctx, "My OTP code is 123456")
        assertFalse(shareSecretBlocked.ok)

        val selfUninstallBlocked = DirectPhoneController.requestUninstallApp(ctx, ctx.packageName)
        assertFalse(selfUninstallBlocked.ok)
    }

    @Test
    fun phase6_assistantSessionPolicyLockScreenAndContextSanitization() {
        assertEquals(
            AssistantSessionPolicy.SessionMode.LOCK_SCREEN_LIMITED,
            AssistantSessionPolicy.resolveSessionMode(true)
        )
        assertEquals(
            AssistantSessionPolicy.SessionMode.FULL,
            AssistantSessionPolicy.resolveSessionMode(false)
        )

        assertTrue(AssistantSessionPolicy.isActionAllowedOnLockScreen("torch"))
        assertTrue(AssistantSessionPolicy.isActionAllowedOnLockScreen("volume"))
        assertTrue(AssistantSessionPolicy.isActionAllowedOnLockScreen("set_alarm"))
        assertFalse(AssistantSessionPolicy.isActionAllowedOnLockScreen("sms_send"))
        assertFalse(AssistantSessionPolicy.isActionAllowedOnLockScreen("call_phone"))
        assertFalse(AssistantSessionPolicy.isActionAllowedOnLockScreen("open_app"))

        val blockedCtx = AssistantSessionPolicy.sanitizeAssistContext("com.bitwarden.vault", "secret")
        assertEquals("", blockedCtx)

        val normalCtx = AssistantSessionPolicy.sanitizeAssistContext("com.example.notes", "hello notes")
        assertTrue(normalCtx.contains("UNTRUSTED_SCREEN_CONTENT"))
    }

    @Test
    fun phase7_taskChecklistUnlimitedStepsPersistenceAndRiskyDedupe() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = File(ctx.filesDir, "test_checklist_unlimited.json")
        if (file.exists()) file.delete()

        val mgr = TaskChecklistManager(file)
        val cmd = (1..12).joinToString(" and then ") { "step $it do something" }
        val items = mgr.createFromCommand(cmd)
        assertEquals(12, items.size) // NO 6 or 8 cap!
        assertFalse(mgr.allVerified())

        assertTrue(mgr.canExecuteRiskyAction("sms_send:9999999999"))
        mgr.recordRiskyActionExecuted("sms_send:9999999999")
        assertFalse(mgr.canExecuteRiskyAction("sms_send:9999999999"))

        mgr.markStatus(1, ChecklistStatus.VERIFIED, afterSig = "sig1", note = "done")
        val reloaded = TaskChecklistManager(file)
        assertTrue(reloaded.load())
        assertEquals(12, reloaded.currentItems().size)
        assertEquals(ChecklistStatus.VERIFIED, reloaded.currentItems().first().status)
        assertFalse(reloaded.canExecuteRiskyAction("sms_send:9999999999"))

        val prompt = reloaded.formatForPrompt()
        assertTrue(prompt.contains("[x] 1."))
        assertTrue(prompt.contains("12. step 12 do something"))
        assertTrue(prompt.contains("DO NOT repeat"))
        file.delete()
    }

    @Test
    fun phase7_plannerHelperHasNoStepCap() {
        val ndjson = (1..12).joinToString("\n") { i ->
            """{"step":$i,"goal":"Goal $i","app":"App","execution_path":"p","success_check":"ok"}"""
        }
        val parsed = PlannerHelper.parsePlan(ndjson)
        assertEquals(12, parsed.size)
        assertEquals("Goal 12", parsed.last().goal)

        val prompt = PlannerHelper.buildPlanPrompt("test", "ctx")
        assertFalse(prompt.contains("Max 6 lines"))
        assertTrue(prompt.contains("NO limit"))
    }

    @Test
    fun phase8_actionParserSupportsDirectGridAndGestureArgs() {
        val swipeRes = ActionParser.parse(
            """{"action":"swipe","args":{"x":0.5,"y":0.0,"end_x":0.5,"end_y":0.8,"edge_to_edge":true,"duration_ms":420}}"""
        )
        assertTrue(swipeRes is ActionParseResult.Valid)
        val swipe = (swipeRes as ActionParseResult.Valid).action
        assertTrue(swipe.edgeToEdge)
        assertEquals(420L, swipe.durationMs)

        val scrollRes = ActionParser.parse(
            """{"action":"scroll","args":{"direction":"down","distance":"small"}}"""
        )
        assertTrue(scrollRes is ActionParseResult.Valid)
        assertEquals("small", (scrollRes as ActionParseResult.Valid).action.distance)

        val gridRes = ActionParser.parse("""{"action":"tap_grid","args":{"cell":14}}""")
        assertTrue(gridRes is ActionParseResult.Valid)
        assertEquals(14, (gridRes as ActionParseResult.Valid).action.gridCell)

        val invalidGrid = ActionParser.parse("""{"action":"tap_grid","args":{"cell":0}}""")
        assertTrue(invalidGrid is ActionParseResult.Invalid)

        val callRes = ActionParser.parse("""{"action":"call_phone","args":{"number":"+919876543210"}}""")
        assertTrue(callRes is ActionParseResult.Valid)
        assertEquals("+919876543210", (callRes as ActionParseResult.Valid).action.number)

        val torchRes = ActionParser.parse("""{"action":"torch","args":{"enabled":true}}""")
        assertTrue(torchRes is ActionParseResult.Valid)
        assertEquals(true, (torchRes as ActionParseResult.Valid).action.enabled)

        val volRes = ActionParser.parse("""{"action":"volume","args":{"percent":80,"stream":"ring"}}""")
        assertTrue(volRes is ActionParseResult.Valid)
        val vol = (volRes as ActionParseResult.Valid).action
        assertEquals(80, vol.percent)
        assertEquals("ring", vol.stream)
    }

    @Test
    fun phase8_and_phase9_gridMathCentersAndScrollDistances() {
        val c1 = GridMath.computeGridCellCenter(1, 4, 6)
        assertNotNull(c1)
        assertEquals(0.125f, c1!!.first, 0.001f)
        assertEquals(1f / 12f, c1.second, 0.001f)

        val c24 = GridMath.computeGridCellCenter(24, 4, 6)
        assertNotNull(c24)
        assertEquals(0.875f, c24!!.first, 0.001f)
        assertEquals(11f / 12f, c24.second, 0.001f)

        assertNull(GridMath.computeGridCellCenter(0, 4, 6))
        assertNull(GridMath.computeGridCellCenter(25, 4, 6))

        val smallScroll = GridMath.resolveScrollCoords("down", "small")!!
        val fullScroll = GridMath.resolveScrollCoords("down", "full")!!
        assertTrue((smallScroll.startY - smallScroll.endY) < (fullScroll.startY - fullScroll.endY))
        assertFalse(smallScroll.edgeToEdge)
        assertTrue(fullScroll.edgeToEdge)

        val mapped = GridMath.mapScreenshotCoordToScreen(540f, 960f, 1080, 1920, 1440, 3200)
        assertEquals(720f, mapped.first, 0.1f)
        assertEquals(1600f, mapped.second, 0.1f)
    }
}
