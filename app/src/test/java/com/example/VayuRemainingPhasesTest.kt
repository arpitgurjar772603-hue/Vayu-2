package com.example

import com.example.ai.ActionParseResult
import com.example.ai.ActionParser
import com.example.ai.LiveStandbyPool
import com.example.assistant.ReminderScheduler
import com.example.assistant.TeachingRecorder
import com.example.core.SafetyPolicy
import com.example.features.LifeLogTracker
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
class VayuRemainingPhasesTest {

    @Test
    fun otpException_allowsOnlyExplicitUserOrScreenOtpOnAllowlistedRideApps() {
        val allowlist = SafetyPolicy.defaultAllowedOtpApps

        // Allowed: Ola/Uber/Rapido/Porter OTP field with explicit user/on-screen flag
        assertFalse(
            SafetyPolicy.isSensitiveInputField(
                isPassword = false,
                hint = "Enter OTP",
                contentDescription = null,
                viewId = "otp_box",
                packageName = "com.olacabs.customer",
                allowedOtpApps = allowlist,
                allowExplicitUserOrScreenOtp = true
            )
        )
        assertFalse(
            SafetyPolicy.isSensitiveInputField(
                isPassword = false,
                hint = "Verification code",
                contentDescription = null,
                viewId = null,
                packageName = "com.ubercab",
                allowedOtpApps = allowlist,
                allowExplicitUserOrScreenOtp = true
            )
        )

        // Blocked: No explicit user/screen flag (e.g. SMS/notification auto-fill)
        assertTrue(
            SafetyPolicy.isSensitiveInputField(
                isPassword = false,
                hint = "Enter OTP",
                contentDescription = null,
                viewId = null,
                packageName = "com.olacabs.customer",
                allowedOtpApps = allowlist,
                allowExplicitUserOrScreenOtp = false
            )
        )

        // Blocked: Bank/payment apps even if someone puts them in allowlist
        assertTrue(
            SafetyPolicy.isSensitiveInputField(
                isPassword = false,
                hint = "Enter OTP",
                contentDescription = null,
                viewId = null,
                packageName = "com.phonepe.app",
                allowedOtpApps = allowlist + "phonepe",
                allowExplicitUserOrScreenOtp = true
            )
        )

        // Blocked: Password, UPI PIN, card fields even on ride apps
        assertTrue(
            SafetyPolicy.isSensitiveInputField(
                isPassword = true,
                hint = "OTP",
                contentDescription = null,
                viewId = null,
                packageName = "com.rapido.passenger",
                allowedOtpApps = allowlist,
                allowExplicitUserOrScreenOtp = true
            )
        )
        assertTrue(
            SafetyPolicy.isSensitiveInputField(
                isPassword = false,
                hint = "Enter UPI PIN",
                contentDescription = null,
                viewId = null,
                packageName = "in.theporter.android.customerapp",
                allowedOtpApps = allowlist,
                allowExplicitUserOrScreenOtp = true
            )
        )
    }

    @Test
    fun actionSchema_acceptsTerminalAndClipboardActions() {
        val term = ActionParser.parse("""{"action":"terminal","args":{"text":"dumpsys battery"},"reason":"check battery"}""")
        assertTrue(term is ActionParseResult.Valid)

        val clipCopy = ActionParser.parse("""{"action":"clipboard_copy","args":{"text":"screen"},"reason":"copy screen"}""")
        assertTrue(clipCopy is ActionParseResult.Valid)

        val clipPaste = ActionParser.parse("""{"action":"clipboard_paste","reason":"paste here"}""")
        assertTrue(clipPaste is ActionParseResult.Valid)

        val clipRead = ActionParser.parse("""{"action":"clipboard_read","reason":"inspect clip"}""")
        assertTrue(clipRead is ActionParseResult.Valid)

        val badTerm = ActionParser.parse("""{"action":"terminal","args":{}}""")
        assertTrue(badTerm is ActionParseResult.Invalid)
    }

    @Test
    fun teachingRecorder_normalizesCoordsAndBlocksSensitiveAndMessagingText() {
        TeachingRecorder.start()
        TeachingRecorder.recordAppSwitch("com.example.demo")
        TeachingRecorder.recordTap("com.example.demo", "Settings", 1.4f, -0.2f, isSensitiveField = false)
        // Sensitive password & OTP must be skipped
        TeachingRecorder.recordSafeText("com.example.demo", "mysecret123", isPassword = true, hint = "Password", contentDescription = null, viewId = null)
        TeachingRecorder.recordSafeText("com.example.demo", "482910", isPassword = false, hint = "OTP", contentDescription = null, viewId = null)
        // Messaging app body content must be skipped
        TeachingRecorder.recordSafeText("com.whatsapp", "private chat message", isPassword = false, hint = "Message", contentDescription = null, viewId = null)
        // Safe search text should be recorded
        TeachingRecorder.recordSafeText("com.example.demo", "weather delhi", isPassword = false, hint = "Search", contentDescription = null, viewId = null)
        val steps = TeachingRecorder.stop()

        assertEquals(4, steps.size) // open_app + tap_text + ask_user_for_secret placeholder + safe type
        assertTrue(steps.any { it.action == "ask_user_for_secret" })
        val tapStep = steps.first { it.action == "tap_text" }
        assertTrue(tapStep.x in 0f..1f && tapStep.y in 0f..1f)
        assertTrue(steps.none { it.text.contains("mysecret123") || it.text.contains("482910") || it.text.contains("private chat") })

        val roundTrip = TeachingRecorder.fromStepsJson(TeachingRecorder.toStepsJson(steps))
        assertEquals(steps.size, roundTrip.size)
    }

    @Test
    fun lifeLogActivityClassification_distinguishesStationaryWalkingAndVehicle() {
        assertEquals("Stationary", LifeLogTracker.classifyActivity(0f, 0f, hasPreviousFix = false))
        assertEquals("Stationary", LifeLogTracker.classifyActivity(0.2f, 12f, hasPreviousFix = true))
        assertEquals("Walking", LifeLogTracker.classifyActivity(1.4f, 80f, hasPreviousFix = true))
        assertEquals("In Vehicle", LifeLogTracker.classifyActivity(11.5f, 500f, hasPreviousFix = true))
    }

    @Test
    fun standbyPool_supportsConfigurableContextDepthAndSkipsSecrets() {
        val pool = LiveStandbyPool(OkHttpClient())
        pool.updateContextDepth(10)
        for (i in 1..14) {
            pool.recordContextLine("user: message number $i")
        }
        pool.recordContextLine("user: my OTP is 123456")
        assertEquals(10, pool.contextLineCount())
        val ctx = pool.buildCompactSwapContext(activeTaskSummary = "open settings")
        assertTrue(ctx.contains("open settings"))
        assertFalse(ctx.contains("123456"))

        pool.updateContextDepth(5)
        assertEquals(5, pool.contextLineCount())
    }

    @Test
    fun routineSuggestions_groupsMatchingHourAndSkipsSecrets() {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 8)
            set(Calendar.MINUTE, 15)
        }
        val t1 = cal.timeInMillis
        val t2 = t1 - 24 * 60 * 60 * 1000L
        val suggestions = ReminderScheduler.computeRoutineSuggestions(
            events = listOf(
                t1 to "open_app News",
                t2 to "open_app News",
                t1 to "type OTP 999999"
            ),
            currentHour = 8,
            limit = 3
        )
        assertEquals(1, suggestions.size)
        assertTrue(suggestions.first().contains("open_app News"))
        assertTrue(suggestions.none { it.contains("OTP") })
    }
}
