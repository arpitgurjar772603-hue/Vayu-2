package com.example

import com.example.assistant.TaughtStep
import com.example.assistant.TeachingRecorder
import com.example.core.GestureShortcutMatch
import com.example.core.GestureShortcutRegistry
import com.example.core.WakeWordSensitivity
import com.example.voice.GenderedHindiConstants
import com.example.voice.VoiceCatalog
import com.example.voice.VoiceGenderKind
import com.example.voice.WakeWordMatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VayuTeachingAndVoiceTest {

    @Test
    fun `teaching recorder captures swipe long press pinch and round trips json`() {
        TeachingRecorder.start()
        TeachingRecorder.recordAppSwitch("com.example.demo")
        TeachingRecorder.recordSwipe("com.example.demo", 0.2f, 0.7f, 0.8f, 0.3f, durationMs = 420L)
        TeachingRecorder.recordLongPress("com.example.demo", "Item", 0.5f, 0.5f, durationMs = 900L)
        TeachingRecorder.recordPinch("com.example.demo", 0.5f, 0.5f, scale = 1.4f, angle = 30f, durationMs = 500L)
        TeachingRecorder.recordBack("com.example.demo")
        val recorded = TeachingRecorder.stop()

        val json = TeachingRecorder.toStepsJson(recorded)
        val restored = TeachingRecorder.fromStepsJson(json)
        assertEquals(recorded.size, restored.size)
        val swipe = restored.first { it.action == "swipe" }
        assertEquals(0.2f, swipe.x, 0.01f)
        assertEquals(0.8f, swipe.endX ?: -1f, 0.01f)
        assertEquals(420L, swipe.durationMs)
    }

    @Test
    fun `teaching recorder turns password field into ask_user_for_secret and enforces 300 step limit`() {
        TeachingRecorder.start()
        TeachingRecorder.recordSafeText("com.example.login", "superSecret123", isPassword = true, hint = "password", contentDescription = null, viewId = "pwd")
        val steps = TeachingRecorder.stop()
        assertTrue(steps.any { it.action == "ask_user_for_secret" })
        assertFalse(steps.any { it.text.contains("superSecret123") })

        TeachingRecorder.start()
        repeat(320) { i ->
            TeachingRecorder.recordTap("com.example.app", "Btn$i", 0.5f, 0.5f, isSensitiveField = false)
        }
        val capped = TeachingRecorder.stop()
        assertEquals(TeachingRecorder.MAX_STEPS, capped.size)
        assertTrue(TeachingRecorder.limitWarning.isNotBlank())
    }

    @Test
    fun `teaching recorder replay respects speed and stops on first failure`() = runBlocking {
        val steps = listOf(
            TaughtStep(action = "tap", label = "One", x = 0.2f, y = 0.2f, durationMs = 200L),
            TaughtStep(action = "ask_user_for_secret", label = "Enter OTP"),
            TaughtStep(action = "swipe", x = 0.2f, y = 0.7f, endX = 0.8f, endY = 0.7f, durationMs = 300L),
            TaughtStep(action = "tap", label = "NeverReached")
        )
        var secretAsked = false
        val res = TeachingRecorder.replaySteps(
            stepList = steps,
            speedMultiplier = 2.0f,
            onAskSecret = { secretAsked = true }
        ) { step, speed ->
            assertEquals(2.0f, speed, 0.001f)
            if (step.action == "swipe") false to "No screen change" else true to "ok"
        }
        assertTrue(secretAsked)
        assertFalse(res.success)
        assertEquals(2, res.failedAtStep)
        assertTrue(res.message.contains("Stopped at step 3"))
    }

    @Test
    fun `voice catalog has 30 voices derives gender and handles unknown neutral rule`() {
        assertEquals(30, VoiceCatalog.ALL_VOICES.size)
        assertEquals(VoiceGenderKind.MALE, VoiceCatalog.genderOf("Puck"))
        assertEquals(VoiceGenderKind.FEMALE, VoiceCatalog.genderOf("Kore"))
        assertEquals(VoiceGenderKind.UNKNOWN, VoiceCatalog.genderOf("FutureCustomVoiceX"))
        assertEquals(
            VoiceGenderKind.FEMALE,
            VoiceCatalog.genderOf("FutureCustomVoiceX", mapOf("FutureCustomVoiceX" to "FEMALE"))
        )

        assertEquals("Kore", VoiceCatalog.migrateLegacyGender("FEMALE"))
        assertEquals("Puck", VoiceCatalog.migrateLegacyGender("MALE"))
        assertEquals("Kore", VoiceCatalog.resolveVoiceRequest("female voice"))
        assertEquals("Puck", VoiceCatalog.resolveVoiceRequest("ladke ki awaaz"))
        assertEquals("Zephyr", VoiceCatalog.resolveVoiceRequest("switch to Zephyr"))

        val maleRule = VoiceCatalog.profileFor("Puck").selfReferenceStyle("hinglish")
        val femaleRule = VoiceCatalog.profileFor("Kore").selfReferenceStyle("hinglish")
        val neutralRule = VoiceCatalog.profileFor("FutureCustomVoiceX").selfReferenceStyle("hinglish")
        assertTrue(maleRule.contains("male", ignoreCase = true))
        assertTrue(femaleRule.contains("female", ignoreCase = true))
        assertTrue(neutralRule.contains("neutral", ignoreCase = true))

        assertEquals("karunga", GenderedHindiConstants.g("karunga", "karungi", VoiceGenderKind.MALE))
        assertEquals("karungi", GenderedHindiConstants.g("karunga", "karungi", VoiceGenderKind.FEMALE))
    }

    @Test
    fun `wake word matcher handles devanagari mishearings greetings fuzzy strict and trailing command`() {
        assertTrue(WakeWordMatcher.match("Vayu", "Vayu").matched)
        assertTrue(WakeWordMatcher.match("वायु", "Vayu").matched)
        assertTrue(WakeWordMatcher.match("bayu open youtube", "Vayu").matched)
        assertEquals("open youtube", WakeWordMatcher.match("bayu open youtube", "Vayu").trailingCommand)
        assertTrue(WakeWordMatcher.match("suno vayu torch on", "Vayu").matched)
        assertEquals("torch on", WakeWordMatcher.match("suno vayu torch on", "Vayu").trailingCommand)
        assertTrue(WakeWordMatcher.match("vaayu", "Vayu").matched)
        assertTrue(WakeWordMatcher.match("wayu", "Vayu").matched)
        assertTrue(WakeWordMatcher.match("vayo", "Vayu").matched)
        assertFalse(WakeWordMatcher.match("vayx", "Vayu", sensitivity = WakeWordSensitivity.STRICT).matched)
        assertFalse(WakeWordMatcher.match("completely unrelated sentence", "Vayu").matched)
        assertFalse(WakeWordMatcher.match("", "Vayu").matched)
    }

    @Test
    fun `gesture shortcut registry matches english hindi and hinglish shortcuts`() {
        assertTrue(GestureShortcutRegistry.match("scroll to top") is GestureShortcutMatch.ScrollToTop)
        assertTrue(GestureShortcutRegistry.match("zoom in") is GestureShortcutMatch.Zoom)
        assertTrue(GestureShortcutRegistry.match("double tap") is GestureShortcutMatch.DoubleTapCenter)
        assertTrue(GestureShortcutRegistry.match("long press") is GestureShortcutMatch.LongPressCenter)
        assertTrue(GestureShortcutRegistry.match("fling down") is GestureShortcutMatch.Fling)
        assertTrue(GestureShortcutRegistry.match("edge se back") is GestureShortcutMatch.EdgeSwipe)
        assertTrue(GestureShortcutRegistry.match("aur bada") is GestureShortcutMatch.ScaleLast)
        assertTrue(GestureShortcutRegistry.match("undo last") is GestureShortcutMatch.UndoLast)
        assertTrue(GestureShortcutRegistry.match("female voice") is GestureShortcutMatch.ChangeVoice)
        assertTrue(GestureShortcutRegistry.match("repeat last") is GestureShortcutMatch.RepeatLast)
        assertTrue(GestureShortcutRegistry.match("what did i say") is GestureShortcutMatch.WhatDidISay)
        assertNotNull(GestureShortcutRegistry.match("sabse neeche"))
    }

    @Test
    fun `no hardcoded gendered hindi strings added in new overlay or shortcut files`() {
        val checkedFiles = listOf(
            "src/main/java/com/example/overlay/FloatingLeadPanel.kt",
            "src/main/java/com/example/overlay/FloatingLeadTabs.kt",
            "src/main/java/com/example/core/GestureShortcutRegistry.kt"
        )
        val forbidden = listOf("karunga", "karungi", "raha hoon", "rahi hoon", "bata dunga", "bata dungi")
        checkedFiles.forEach { rel ->
            val f = File(rel)
            if (f.exists()) {
                val text = f.readText().lowercase()
                forbidden.forEach { token ->
                    assertFalse("Forbidden gendered token '$token' found in $rel", text.contains(token))
                }
            }
        }
    }
}
