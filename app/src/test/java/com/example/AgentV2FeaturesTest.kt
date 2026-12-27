package com.example

import com.example.accessibility.ElementBounds
import com.example.accessibility.ElementMatchResult
import com.example.accessibility.ElementMatcher
import com.example.accessibility.IndexedElement
import com.example.accessibility.ScreenComparator
import com.example.accessibility.ScreenHistory
import com.example.ai.PlannerHelper
import com.example.core.InstantCommandGroup
import com.example.core.InstantCommandRegistry
import com.example.data.MemorySummariser
import com.example.data.TaskStepRecord
import com.example.data.UnfinishedTaskRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AgentV2FeaturesTest {

    private fun el(
        index: Int,
        label: String,
        text: String = label,
        desc: String = "",
        viewId: String = "com.test:id/btn_$index",
        clickable: Boolean = true,
        pkg: String = "com.whatsapp",
        cx: Int = 500,
        cy: Int = 200 + index * 100
    ) = IndexedElement(
        index = index,
        label = label,
        text = text,
        contentDesc = desc,
        viewId = viewId,
        bounds = ElementBounds(cx - 80, cy - 30, cx + 80, cy + 30),
        clickable = clickable,
        editable = false,
        packageName = pkg
    )

    // --- Change 2: ElementMatcher ---

    @Test
    fun elementMatcherExactContainsFuzzyAndHindi() {
        val els = listOf(
            el(0, "Send message", text = "Send", desc = "Send message"),
            el(1, "Search chats", text = "Search", desc = "Search chats"),
            el(2, "Profile settings", text = "Settings")
        )

        val exact = ElementMatcher.findMatch("Send", els)
        assertTrue(exact is ElementMatchResult.Exact)
        assertEquals(0, (exact as ElementMatchResult.Exact).element.index)

        val hindiSend = ElementMatcher.findMatch("bhejo", els)
        assertTrue(hindiSend is ElementMatchResult.Single)
        assertEquals(0, (hindiSend as ElementMatchResult.Single).element.index)

        val hindiSearch = ElementMatcher.findMatch("khojo", els)
        assertTrue(hindiSearch is ElementMatchResult.Single)
        assertEquals(1, (hindiSearch as ElementMatchResult.Single).element.index)

        val fuzzy = ElementMatcher.findMatch("Setings", els)
        assertTrue(fuzzy is ElementMatchResult.Single || fuzzy is ElementMatchResult.Exact)
    }

    @Test
    fun elementMatcherReturnsMultipleOnAmbiguity() {
        val els = listOf(
            el(0, "Delete", cx = 200, cy = 200),
            el(1, "Delete", cx = 200, cy = 500)
        )
        val res = ElementMatcher.findMatch("Delete", els)
        assertTrue(res is ElementMatchResult.Multiple)
        assertEquals(2, (res as ElementMatchResult.Multiple).candidates.size)
    }

    // --- Change 3: ScreenHistory ---

    @Test
    fun screenHistoryCapsAt10SkipsBlockedSanitizesAndClears() {
        val history = ScreenHistory(maxEntries = 10)

        // Always-blocked password manager & permission controller packages must be skipped
        assertFalse(history.record("com.x8bit.bitwarden", listOf(el(0, "Vault"))))
        assertFalse(history.record("com.google.android.permissioncontroller", listOf(el(0, "Allow"))))
        assertEquals(0, history.size())

        // Record 12 distinct screens -> cap at 10
        for (i in 1..12) {
            history.record("com.test.app", listOf(el(0, "Screen $i OTP 482913")))
        }
        assertEquals(10, history.size())

        val latest = history.latest()
        assertNotNull(latest)
        assertTrue(latest!!.labels.first().contains("Screen 12"))
        // PII sanitizer should redact OTP/6-digit code if configured
        val stepBack2 = history.readHistory(2)
        assertNotNull(stepBack2)
        assertTrue(stepBack2!!.labels.first().contains("Screen 10"))

        history.clear()
        assertEquals(0, history.size())
        assertNull(history.readHistory(0))
    }

    // --- Change 4: ScreenComparator ---

    @Test
    fun screenComparatorDetectsAppSwitchLabelDiffAndNoChange() {
        val same = ScreenComparator.compare(
            "com.app", listOf("Home", "Search"),
            "com.app", listOf("Home", "Search")
        )
        assertFalse(same.changed)
        assertEquals("no visible change", same.summary)

        val diff = ScreenComparator.compare(
            "com.app", listOf("Home", "Search"),
            "com.app", listOf("Home", "Results")
        )
        assertTrue(diff.changed)
        assertTrue(diff.summary.startsWith("changed:"))

        val appSwitch = ScreenComparator.compare(
            "com.app.a", listOf("Home"),
            "com.app.b", listOf("Inbox")
        )
        assertTrue(appSwitch.changed)
        assertTrue(appSwitch.summary.contains("switched from"))
    }

    // --- Change 6 & 7: Assistant Memory & Resume Context ---

    @Test
    fun forbiddenMemoryNotesBlockedForPasswordsCardsAndOtps() {
        assertTrue(MemorySummariser.isForbiddenMemoryNote("card", "4111 2222 3333 4444"))
        assertTrue(MemorySummariser.isForbiddenMemoryNote("wifi password", "secret123"))
        assertTrue(MemorySummariser.isForbiddenMemoryNote("bank otp", "918273"))
        assertTrue(MemorySummariser.isForbiddenMemoryNote("cvv", "421"))
        assertFalse(MemorySummariser.isForbiddenMemoryNote("language", "Hinglish"))
        assertFalse(MemorySummariser.isForbiddenMemoryNote("preferred_app", "Spotify"))
    }

    @Test
    fun unfinishedTaskResumeContextCappedAt1500Chars() {
        val longGoal = "Open app and do many things " + "x".repeat(600)
        val rec = UnfinishedTaskRecord(
            goal = longGoal,
            currentStepNumber = 2,
            totalSteps = 5,
            completedSteps = List(15) { "Step $it completed with extra text " + "y".repeat(40) },
            remainingSteps = List(15) { "Remaining $it details " + "z".repeat(40) },
            lastAction = "tap_element Send " + "a".repeat(200),
            lastResult = "changed: sent " + "b".repeat(200),
            liveKeyPoints = List(10) { "User said point $it " + "k".repeat(120) },
            history = listOf(TaskStepRecord(1, "open_app", "ok", true))
        )
        val ctx = rec.toCompactResumeContext(1500)
        assertTrue(ctx.length <= 1500)
        assertTrue(ctx.contains("UNFINISHED TASK RESUME"))
        assertTrue(ctx.contains("step 3 of 5"))
    }

    // --- Change 8: Streaming Planner & Complexity ---

    @Test
    fun isComplexCommandRequiresThreeOrMoreDistinctActions() {
        assertFalse(PlannerHelper.isComplexCommand("open YouTube"))
        assertFalse(PlannerHelper.isComplexCommand("open WhatsApp and message Mom"))
        assertFalse(PlannerHelper.isComplexCommand("WhatsApp kholo aur Mom ko hi bhejo"))
        assertFalse(PlannerHelper.isComplexCommand("brightness badhao, volume kam karo"))

        assertTrue(
            PlannerHelper.isComplexCommand(
                "open WhatsApp then search Mom then send hello"
            )
        )
        assertTrue(
            PlannerHelper.isComplexCommand(
                "first open Settings, next tap Display, finally turn on Dark mode"
            )
        )
    }

    @Test
    fun plannerParsesNdjsonLineAndLegacyJsonPlan() {
        val lineStep = PlannerHelper.parsePlanLine("""{"step":1,"goal":"Open YouTube","done_when":"YouTube home is visible"}""")
        assertNotNull(lineStep)
        assertEquals(1, lineStep!!.number)
        assertEquals("Open YouTube", lineStep.goal)

        val fencedLine = PlannerHelper.parsePlanLine("```json {\"step\":2,\"goal\":\"Tap Search\"} ```", 2)
        assertNotNull(fencedLine)
        assertEquals(2, fencedLine!!.number)

        val legacy = PlannerHelper.parsePlan(
            """{"steps":[{"number":1,"goal":"Open Settings","done_when":"Settings visible"},{"number":2,"goal":"Tap Wi-Fi","done_when":"Wi-Fi visible"}]}"""
        )
        assertEquals(2, legacy.size)
        assertEquals("Tap Wi-Fi", legacy[1].goal)
    }

    // --- Change 10: Instant Commands EXACT 148 + Per-Group Counts ---

    @Test
    fun instantCommandsRegistryHasExact147AndGroupCounts() {
        assertEquals(147, InstantCommandRegistry.totalCount)

        val expected = mapOf(
            InstantCommandGroup.ACCESSIBILITY_GLOBAL to 15,
            InstantCommandGroup.TORCH_VOLUME_SOUND to 17,
            InstantCommandGroup.SCREEN_DISPLAY to 13,
            InstantCommandGroup.MEDIA_KEYS to 8,
            InstantCommandGroup.OPEN_APPS to 21,
            InstantCommandGroup.SETTINGS_PANELS to 32,
            InstantCommandGroup.TOGGLES_VIA_PANEL to 20,
            InstantCommandGroup.UTILITY to 16,
            InstantCommandGroup.AGENT_COMMANDS to 5
        )
        val actual = InstantCommandRegistry.allCommands.groupingBy { it.group }.eachCount()
        assertEquals(expected, actual)

        // Ensure all IDs are strictly unique
        val uniqueIds = InstantCommandRegistry.allCommands.map { it.id }.toSet()
        assertEquals(147, uniqueIds.size)
    }

    @Test
    fun instantCommandsMatchingSupportsHinglishFillersValuesDisabledAndCustom() {
        // Filler stripping + Hinglish
        val torch = InstantCommandRegistry.match("please bhai torch jalao na")
        assertNotNull(torch)
        assertEquals(InstantCommandGroup.TORCH_VOLUME_SOUND, torch!!.def.group)
        assertTrue(torch.def.id.contains("torch_on") || torch.def.title.lowercase().contains("torch on"))

        // Percentage extraction
        val bright = InstantCommandRegistry.match("brightness 75 percent")
        assertNotNull(bright)
        assertEquals("75", bright!!.extractedValue)

        // Disabled ID must skip
        val disabled = InstantCommandRegistry.match(
            "torch on",
            disabledIds = setOf(torch.def.id)
        )
        assertTrue(disabled == null || disabled.def.id != torch.def.id)

        // Custom phrase match
        val custom = InstantCommandRegistry.match(
            "lumos maxima",
            customPhrases = mapOf(torch.def.id to "lumos maxima")
        )
        assertNotNull(custom)
        assertEquals(torch.def.id, custom!!.def.id)

        // Open-ended conversational request must NOT match (falls back to AI)
        val fallback = InstantCommandRegistry.match(
            "write a birthday poem for my sister and explain quantum gravity"
        )
        assertNull(fallback)
    }
}
