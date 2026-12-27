package com.example

import com.example.core.ExplorerMode
import com.example.core.PermissionLevel
import com.example.core.SafetyPolicy
import com.example.data.AppMapEntity
import com.example.data.VaultCrypto
import com.example.explorer.AppMapSerializer
import com.example.explorer.NormalizedElement
import com.example.features.MessageNotificationListener
import com.example.input.SafeTerminalExecutor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VayuUltimateUpgradeTest {

    @Test
    fun safetyPolicy_unblocksSettingsAndBanking_keepsPasswordManagersBlocked() {
        assertFalse(SafetyPolicy.isPackageBlocked("com.android.settings"))
        assertFalse(SafetyPolicy.isPackageBlocked("com.samsung.android.settings"))
        assertFalse(SafetyPolicy.isPackageBlocked("com.phonepe.app"))
        assertFalse(SafetyPolicy.isPackageBlocked("net.one97.paytm"))
        assertFalse(SafetyPolicy.isPackageBlocked("com.google.android.apps.nbu.paisa.user"))
        assertFalse(SafetyPolicy.isPackageBlocked("com.hdfcbank.payzapp"))

        assertTrue(SafetyPolicy.isPackageBlocked("com.x8bit.bitwarden"))
        assertTrue(SafetyPolicy.isPackageBlocked("com.onepassword.android"))
        assertTrue(SafetyPolicy.isPackageBlocked("com.authy.authy"))
        assertTrue(SafetyPolicy.isPackageBlocked("com.google.android.apps.authenticator2"))
    }

    @Test
    fun safetyPolicy_permissionControllerGatedByToggle() {
        assertTrue(SafetyPolicy.isPackageBlocked("com.google.android.permissioncontroller", allowPermissionController = false))
        assertTrue(SafetyPolicy.isPackageBlocked("com.android.packageinstaller", allowPermissionController = false))

        assertFalse(SafetyPolicy.isPackageBlocked("com.google.android.permissioncontroller", allowPermissionController = true))
        assertFalse(SafetyPolicy.isPackageBlocked("com.android.packageinstaller", allowPermissionController = true))
    }

    @Test
    fun safetyPolicy_hardBansFactoryReset_inEveryMode() {
        assertTrue(SafetyPolicy.isFactoryResetAction("tap_text", "Factory data reset"))
        assertTrue(SafetyPolicy.isFactoryResetAction("tap", "Erase all data", "reset phone"))
        assertTrue(SafetyPolicy.isFactoryResetAction("tap", "Reset device", "factory reset karo"))
        assertFalse(SafetyPolicy.isFactoryResetAction("tap", "Wi-Fi", "open wifi settings"))
    }

    @Test
    fun safetyPolicy_hardLocksPaymentFinalConfirm_evenUnderNeverAskAndFull() {
        val isFinal = SafetyPolicy.isPaymentFinalConfirm("Pay ₹500", "confirm payment", "com.phonepe.app")
        assertTrue(isFinal)
        assertTrue(SafetyPolicy.requiresConfirmation(PermissionLevel.NEVER_ASK, isRisky = false, isPaymentFinalConfirm = isFinal))
        assertTrue(SafetyPolicy.requiresExplorerConfirmation(ExplorerMode.FULL, isRisky = false, isPaymentFinalConfirm = isFinal))
    }

    @Test
    fun safetyPolicy_detectsCaptchaAndCustomRiskyKeywords() {
        assertTrue(SafetyPolicy.isCaptchaScreen(listOf("Submit", "I'm not a robot", "Cancel")))
        assertFalse(SafetyPolicy.isCaptchaScreen(listOf("Home", "Search", "Profile")))

        assertTrue(SafetyPolicy.isRiskyAction("tap", "Archive", "archive chat", listOf("archive")))
        assertFalse(SafetyPolicy.isRiskyAction("tap", "Open", "open chat", listOf("archive")))
    }

    @Test
    fun safeTerminal_allowlistPassesAndDestructiveCommandsBlocked() {
        assertTrue(SafeTerminalExecutor.isCommandAllowed("getprop ro.product.model").first)
        assertTrue(SafeTerminalExecutor.isCommandAllowed("dumpsys battery").first)
        assertTrue(SafeTerminalExecutor.isCommandAllowed("uname -a").first)

        assertFalse(SafeTerminalExecutor.isCommandAllowed("rm -rf /sdcard/foo").first)
        assertFalse(SafeTerminalExecutor.isCommandAllowed("reboot").first)
        assertFalse(SafeTerminalExecutor.isCommandAllowed("pm clear com.example").first)
        assertFalse(SafeTerminalExecutor.isCommandAllowed("wipe data").first)
        assertFalse(SafeTerminalExecutor.isCommandAllowed("factory reset").first)
        assertFalse(SafeTerminalExecutor.isCommandAllowed("getprop; rm -rf /").first)
        assertFalse(SafeTerminalExecutor.isCommandAllowed("curl https://evil.example").first)
    }

    @Test
    fun vaultCrypto_encryptDecryptRoundTripAndWrongPasswordFails() {
        val crypto = VaultCrypto(context = null)
        val secretJson = """{"notes":["Vayu permanent note"],"lessons":["Check saved notes first"]}"""
        val encrypted = crypto.encryptBackup(secretJson, "Arpit@2026")
        assertFalse(encrypted.contains("permanent note"))

        val decrypted = crypto.decryptBackup(encrypted, "Arpit@2026")
        assertEquals(secretJson, decrypted)

        var failedWrongPassword = false
        try {
            crypto.decryptBackup(encrypted, "WrongPass")
        } catch (_: Throwable) {
            failedWrongPassword = true
        }
        assertTrue(failedWrongPassword)
    }

    @Test
    fun appMapSerializer_stripsPiiAndRejectsVersionMismatch() {
        val elems = listOf(
            NormalizedElement("Call +91 9876543210", "Button", 0.5f, 0.8f, 0.3f, 0.1f, true),
            NormalizedElement("Mail user@example.com", "Button", 0.2f, 0.4f, 0.2f, 0.1f, true)
        )
        val entity = AppMapEntity(
            packageName = "com.example.demo",
            appName = "DemoApp",
            versionName = "2.0",
            versionCode = 20L,
            screenName = "Home",
            elementsJson = AppMapSerializer.encodeElements(elems),
            backMethod = "system_back",
            updatedAtMs = 1L
        )
        val json = AppMapSerializer.exportToJson(listOf(entity))
        assertFalse(json.contains("9876543210"))
        assertFalse(json.contains("user@example.com"))
        assertTrue(json.contains("[") && json.contains("]"))

        // Version mismatch skips import
        val (skippedList, skipRes) = AppMapSerializer.importFromJson(json) { "2.1" to 21L }
        assertEquals(0, skippedList.size)
        assertEquals(1, skipRes.skippedVersionMismatchApps.size)

        // Matching version imports cleanly
        val (okList, okRes) = AppMapSerializer.importFromJson(json) { "2.0" to 20L }
        assertEquals(1, okList.size)
        assertEquals(1, okRes.importedScreens)
    }

    @Test
    fun messageNotificationListener_skipsOtpAndSensitiveMessages() {
        assertTrue(MessageNotificationListener.isSensitiveNotification("Bank", "Your OTP is 482913"))
        assertTrue(MessageNotificationListener.isSensitiveNotification("UPI", "Never share your UPI PIN"))
        assertFalse(MessageNotificationListener.isSensitiveNotification("Mummy", "Khana ban gaya, ghar aa jao"))
    }

    @Test
    fun standbyPool_buffersCompactContextAndTracksTargetSize() {
        val pool = com.example.ai.LiveStandbyPool(okhttp3.OkHttpClient())
        pool.updateTargetSize(3)
        assertEquals(3, pool.stats().targetCount)
        pool.recordContextLine("user: Open WhatsApp")
        pool.recordContextLine("vayu: Opening WhatsApp now")
        val ctx = pool.buildCompactSwapContext()
        assertTrue(ctx.contains("Open WhatsApp"))
        assertTrue(ctx.contains("Opening WhatsApp now"))
        pool.shutdown()
    }
}
