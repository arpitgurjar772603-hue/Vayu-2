package com.example

import com.example.accessibility.verifyTypedTextMatch
import com.example.ai.LiveStandbyPool
import com.example.ai.SelfAwarenessToolRegistry
import com.example.terminal.TermuxExecutor
import com.example.tools.DeepLinkHelper
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhaseBUpgradesTest {

    @Test
    fun verifyTypedTextMatch_otpMaskedChecksLengthOnly() {
        assertTrue(verifyTypedTextMatch("••••••", "482910", isMaskedOrPassword = true, isOtpOnly = true))
        assertFalse(verifyTypedTextMatch("••••", "482910", isMaskedOrPassword = true, isOtpOnly = true))
        assertFalse(verifyTypedTextMatch("", "482910", isMaskedOrPassword = true, isOtpOnly = true))
    }

    @Test
    fun verifyTypedTextMatch_otpUnmaskedRequiresExactMatch() {
        assertTrue(verifyTypedTextMatch("482910", "482910", isMaskedOrPassword = false, isOtpOnly = true))
        assertFalse(verifyTypedTextMatch("482911", "482910", isMaskedOrPassword = false, isOtpOnly = true))
        assertFalse(verifyTypedTextMatch("OTP 482910", "482910", isMaskedOrPassword = false, isOtpOnly = true))
    }

    @Test
    fun verifyTypedTextMatch_normalTextRequiresFullMatchNotTruncatedPrefix() {
        val longExpected = "hello world this is a full search query string"
        assertTrue(verifyTypedTextMatch(longExpected, longExpected, isMaskedOrPassword = false, isOtpOnly = false))
        assertFalse(verifyTypedTextMatch("hello world this is", longExpected, isMaskedOrPassword = false, isOtpOnly = false))
        assertFalse(verifyTypedTextMatch("", "hi", isMaskedOrPassword = false, isOtpOnly = false))
    }

    @Test
    fun selfAwarenessToolRegistry_syncsAndTracksOutcomes() {
        SelfAwarenessToolRegistry.resetForTest()
        val decls = JSONArray()
            .put(JSONObject().put("name", "tap_element").put("description", "Tap visible UI element."))
            .put(JSONObject().put("name", "read_screen").put("description", "Read screen snapshot."))
        SelfAwarenessToolRegistry.syncFromDeclarations(decls)
        assertEquals(2, SelfAwarenessToolRegistry.count())

        SelfAwarenessToolRegistry.recordOutcome("tap_element", success = true, note = "tapped OK")
        SelfAwarenessToolRegistry.recordOutcome("tap_element", success = false, note = "not found")
        val tapStats = SelfAwarenessToolRegistry.listAll().first { it.name == "tap_element" }
        assertEquals(2, tapStats.runs)
        assertEquals(1, tapStats.successes)
        assertEquals(1, tapStats.failures)

        val summary = SelfAwarenessToolRegistry.buildPromptSummary()
        assertTrue(summary.contains("tap_element"))
        assertTrue(summary.contains("[ok=1/2]"))
    }

    @Test
    fun deepLinkHelper_supportsExpandedTargetsAndRejectsUnknown() {
        assertTrue(DeepLinkHelper.buildUriForTarget("instagram", "nasa").isNotBlank())
        assertTrue(DeepLinkHelper.buildUriForTarget("telegram", "durov").isNotBlank())
        assertTrue(DeepLinkHelper.buildUriForTarget("spotify", "lofi").isNotBlank())
        assertTrue(DeepLinkHelper.buildUriForTarget("amazon", "pixel").isNotBlank())
        assertTrue(DeepLinkHelper.buildUriForTarget("flipkart", "phone").isNotBlank())
        assertTrue(DeepLinkHelper.buildUriForTarget("gmail", "a@b.com").isNotBlank())
        assertTrue(DeepLinkHelper.buildUriForTarget("upi", "test@upi").isNotBlank())
        assertEquals("", DeepLinkHelper.buildUriForTarget("unknown_bogus_target", "foo://bar"))
    }

    @Test
    fun termuxExecutor_pkgInstallApprovalAndExpandedApiCommands() {
        assertTrue(TermuxExecutor.requiresPkgInstallApproval("pkg install python"))
        assertTrue(TermuxExecutor.requiresPkgInstallApproval("apt-get install git"))
        assertTrue(TermuxExecutor.requiresPkgInstallApproval("pip install requests"))
        assertTrue(TermuxExecutor.requiresPkgInstallApproval("npm install express"))
        assertFalse(TermuxExecutor.requiresPkgInstallApproval("ls -la"))
        assertFalse(TermuxExecutor.requiresPkgInstallApproval("python3 script.py"))

        assertNotNull(TermuxExecutor.buildTermuxApiCommand("sms_list", ""))
        assertNotNull(TermuxExecutor.buildTermuxApiCommand("camera_photo", "out.jpg"))
        assertNotNull(TermuxExecutor.buildTermuxApiCommand("call_log", ""))
        assertNotNull(TermuxExecutor.buildTermuxApiCommand("contacts", ""))
        assertNotNull(TermuxExecutor.buildTermuxApiCommand("vibrate", "200"))
        assertNotNull(TermuxExecutor.buildTermuxApiCommand("brightness", "120"))
        assertNotNull(TermuxExecutor.buildTermuxApiCommand("volume", "8"))
    }

    @Test
    fun liveStandbyPool_diagnosticsAndRefillTriggerExist() {
        val pool = LiveStandbyPool(OkHttpClient()) {}
        val summary = pool.diagnosticsSummary()
        assertNotNull(summary)
        assertTrue(summary.isNotBlank())
        pool.triggerImmediateRefill()
        pool.shutdown()
    }
}
