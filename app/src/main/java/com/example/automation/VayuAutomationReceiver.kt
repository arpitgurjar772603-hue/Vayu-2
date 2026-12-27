package com.example.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.VayuApplication
import com.example.data.KeystoreSecretStorage
import com.example.service.AgentForegroundService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tasker / Automate broadcast integration receiver.
 * Opt-in only and protected by a Keystore-backed 24+ char random token compared in constant time,
 * with failure rate-limiting and delay. Commands from external automation cannot silently execute
 * shell/delete actions — AgentLoop still gates every destructive call with user approval.
 */
class VayuAutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        if (intent?.action != ACTION_VAYU_COMMAND) return
        val app = ctx.applicationContext as? VayuApplication ?: return

        val now = System.currentTimeMillis()
        if (!allowAttempt(now)) return

        val providedToken = intent.getStringExtra(EXTRA_TOKEN).orEmpty()
        val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty().trim()
        if (command.isBlank()) return

        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val expectedToken = readTokenFromKeystore(ctx)
        if (!isAuthorized(enabled, expectedToken, providedToken)) {
            android.util.Log.w("VayuAutomation", "Rejected unauthorized automation broadcast (enabled=$enabled, hasToken=${expectedToken.length >= MIN_TOKEN_LENGTH})")
            recordFailure(now)
            return
        }
        resetFailures()

        val settings = runBlocking { runCatching { app.settingsRepository.settingsFlow.first() }.getOrNull() }
        if (settings == null) return
        app.stateHolder.recordUserCommand("[Automation] $command")
        AgentForegroundService.sendAction(ctx, AgentForegroundService.ACTION_COMMAND, command)
    }

    companion object {
        const val ACTION_VAYU_COMMAND = "com.example.action.VAYU_AUTOMATION_COMMAND"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_COMMAND = "command"
        const val PREFS_NAME = "vayu_automation"
        const val KEY_ENABLED = "enabled"
        const val KEYSTORE_TOKEN_KEY = "vayu_automation_token_v2"
        const val MIN_TOKEN_LENGTH = 24
        private const val MAX_FAILURES_BEFORE_LOCKOUT = 5
        private const val LOCKOUT_MS = 60_000L
        private const val FAIL_BACKOFF_MS = 250L

        private val failureCount = AtomicInteger(0)
        private val lockoutUntilMs = AtomicLong(0L)
        private val secureRandom = SecureRandom()

        fun generateToken(): String {
            val bytes = ByteArray(32)
            secureRandom.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun readTokenFromKeystore(context: Context): String {
            return runCatching {
                KeystoreSecretStorage(context).getSecret(KEYSTORE_TOKEN_KEY).orEmpty()
            }.getOrDefault("")
        }

        fun saveTokenToKeystore(context: Context, token: String): Boolean {
            if (token.length < MIN_TOKEN_LENGTH) return false
            return KeystoreSecretStorage(context).putSecret(KEYSTORE_TOKEN_KEY, token).isSuccess
        }

        fun rotateToken(context: Context): String {
            val fresh = generateToken()
            saveTokenToKeystore(context, fresh)
            return fresh
        }

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }

        fun isAuthorized(enabled: Boolean, expectedToken: String, providedToken: String): Boolean {
            if (!enabled) return false
            if (expectedToken.length < MIN_TOKEN_LENGTH) return false
            if (providedToken.isEmpty()) return false
            return MessageDigest.isEqual(
                expectedToken.toByteArray(Charsets.UTF_8),
                providedToken.toByteArray(Charsets.UTF_8)
            )
        }

        fun allowAttempt(nowMs: Long): Boolean = nowMs >= lockoutUntilMs.get()

        fun recordFailure(nowMs: Long) {
            val count = failureCount.incrementAndGet()
            if (count >= MAX_FAILURES_BEFORE_LOCKOUT) {
                lockoutUntilMs.set(nowMs + LOCKOUT_MS)
                failureCount.set(0)
            } else {
                // Short delay against brute force
                runCatching { Thread.sleep(FAIL_BACKOFF_MS) }
            }
        }

        fun resetFailures() {
            failureCount.set(0)
            lockoutUntilMs.set(0L)
        }
    }
}
