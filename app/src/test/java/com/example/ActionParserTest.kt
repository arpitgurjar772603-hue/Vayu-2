package com.example

import com.example.ai.ActionParseResult
import com.example.ai.ActionParser
import com.example.ai.PlannerHelper
import com.example.core.PermissionLevel
import com.example.core.SafetyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ActionParserTest {

    @Test
    fun parsesValidTapInsideMarkdownFence() {
        val raw = """
            ```json
            {"action":"tap","args":{"x":0.42,"y":0.73},"reason":"Tap Send","done":false,"confidence":0.92}
            ```
        """.trimIndent()
        val result = ActionParser.parse(raw)
        assertTrue(result is ActionParseResult.Valid)
        val action = (result as ActionParseResult.Valid).action
        assertEquals("tap", action.action)
        assertEquals(0.42f, action.x ?: -1f, 0.001f)
        assertEquals(0.73f, action.y ?: -1f, 0.001f)
        assertEquals("Tap Send", action.reason)
    }

    @Test
    fun normalizesThousandScaleCoordinates() {
        val raw = """{"action":"tap","args":{"x":500,"y":250},"reason":"Center top"}"""
        val result = ActionParser.parse(raw) as ActionParseResult.Valid
        assertEquals(0.5f, result.action.x ?: -1f, 0.001f)
        assertEquals(0.25f, result.action.y ?: -1f, 0.001f)
    }

    @Test
    fun rejectsUnknownAction() {
        val raw = """{"action":"run_shell","args":{"cmd":"rm -rf /"}}"""
        val result = ActionParser.parse(raw)
        assertTrue(result is ActionParseResult.Invalid)
    }

    @Test
    fun rejectsTapMissingCoordinates() {
        val raw = """{"action":"tap","args":{"x":0.5}}"""
        val result = ActionParser.parse(raw)
        assertTrue(result is ActionParseResult.Invalid)
    }

    @Test
    fun rejectsNonHttpUrl() {
        val raw = """{"action":"open_url","args":{"url":"javascript:alert(1)"}}"""
        val result = ActionParser.parse(raw)
        assertTrue(result is ActionParseResult.Invalid)
    }

    @Test
    fun parsesComplexPlanAndDetectsHinglishPermissionCommands() {
        assertTrue(PlannerHelper.isComplexCommand("open WhatsApp, then message Rahul that I am late, then set an alarm for 7 AM"))
        assertFalse(PlannerHelper.isComplexCommand("message Rahul that I am late, then set an alarm for 7 AM"))
        assertFalse(PlannerHelper.isComplexCommand("open YouTube"))
        assertEquals(PermissionLevel.NEVER_ASK, SafetyPolicy.detectPermissionChangeCommand("do not ask me for permission, just do it"))
        assertEquals(PermissionLevel.ASK_ALWAYS, SafetyPolicy.detectPermissionChangeCommand("hamesha pucho"))
        assertFalse(SafetyPolicy.isPackageBlocked("com.android.settings"))
        assertTrue(SafetyPolicy.isPackageBlocked("com.x8bit.bitwarden"))
        assertTrue(SafetyPolicy.looksLikeCardNumber("4532 1234 5678 9012"))
    }

    @Test
    fun parsesExecutionPathAndStepVerification() {
        val planJson = """
            {"steps":[{"step":1,"goal":"Open WhatsApp","app":"WhatsApp","execution_path":"Launch app -> tap Rahul","success_check":"Rahul chat is open"}]}
        """.trimIndent()
        val steps = PlannerHelper.parsePlan(planJson)
        assertEquals(1, steps.size)
        assertEquals("Launch app -> tap Rahul", steps[0].executionPath)
        assertEquals("Rahul chat is open", steps[0].successCheck)

        val (complete, reason) = PlannerHelper.parseStepComplete("""{"complete":true,"reason":"Chat header shows Rahul"}""")
        assertTrue(complete)
        assertEquals("Chat header shows Rahul", reason)
    }

    @Test
    fun sanitizesApiKeysAndSensitivePii() {
        val raw = "Key AIzaSyDummyKey1234567890123456 email user@example.com phone +91 9876543210 card 4111 1111 1111 1111 otp: 482910"
        val clean = com.example.core.PiiSanitizer.sanitize(raw)
        assertFalse(clean.contains("AIzaSyDummyKey"))
        assertFalse(clean.contains("user@example.com"))
        assertFalse(clean.contains("9876543210"))
        assertFalse(clean.contains("4111 1111 1111 1111"))
        assertFalse(clean.contains("482910"))
        assertTrue(clean.contains("[REDACTED_KEY]"))
        assertTrue(clean.contains("[REDACTED_EMAIL]"))
        assertTrue(clean.contains("[REDACTED_PHONE]"))
        assertTrue(clean.contains("[REDACTED_CARD]"))
    }

    @Test
    fun redactsWebSocketQueryStringApiKey() {
        val raw = "Failed connecting wss://generativelanguage.googleapis.com/ws/foo?key=SECRET_KEY_VALUE_12345&alt=json"
        val clean = com.example.core.PiiSanitizer.sanitize(raw)
        assertFalse(clean.contains("SECRET_KEY_VALUE_12345"))
        assertTrue(clean.contains("?key=[REDACTED_KEY]"))
    }

    @Test
    fun parsesGeminiDiscoveryModelsSeparatingControlAndLive() {
        val json = """
            {
              "models": [
                {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio-preview", "supportedGenerationMethods": ["bidiGenerateContent"]}
              ]
            }
        """.trimIndent()
        val parsed = com.example.ai.ModelClient.parseGeminiModelsJson(json)
        assertTrue(parsed.none { it.modelId.contains("embedding") })
        assertTrue(parsed.any { it.modelId == "gemini-2.5-flash-lite" && it.tier == com.example.keys.ModelTier.FAST })
        assertTrue(parsed.any { it.modelId == "gemini-2.5-flash-native-audio-preview" && it.tier == com.example.keys.ModelTier.LIVE })
    }
}
