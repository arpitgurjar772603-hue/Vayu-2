package com.example.features

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.VayuApplication
import com.example.core.SafetyPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Reads incoming notifications to keep a permanent message digest for Jarvis summaries.
 * STRICT SAFETY: Skips OTP, password, UPI PIN, verification code, and card messages.
 * Never auto-replies unless explicitly asked by the user.
 */
class MessageNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val pkg = n.packageName ?: return
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return

        val extras = n.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        if (text.isBlank()) return

        if (isSensitiveNotification(title, text)) return

        com.example.tools.NotificationTriggerEngine.captureReplyAction(n, title.ifBlank { pkg }, text)

        val app = applicationContext as? VayuApplication ?: return
        scope.launch {
            val s = app.settingsRepository.settingsFlow.first()
            if (!s.messagesListenerEnabled) return@launch
            app.memoryStore.saveMessageDigest(pkg, title.ifBlank { pkg }, text)
            val unread = app.memoryStore.getUnreadMessages(99).size
            app.stateHolder.update { it.copy(unreadMessagesCount = unread) }

            val matchedRules = com.example.tools.NotificationTriggerEngine.evaluate(pkg, title, text)
            matchedRules.forEach { rule ->
                when (rule.action) {
                    com.example.tools.NotificationTriggerAction.ANNOUNCE -> {
                        app.stateHolder.pushAnnouncement("${rule.name}: ${title.take(24)} - ${text.take(40)}")
                    }
                    com.example.tools.NotificationTriggerAction.RUN_COMMAND -> {
                        if (rule.commandTemplate.isNotBlank()) {
                            app.stateHolder.recordUserCommand("[Trigger:${rule.name}] ${rule.commandTemplate}")
                        }
                    }
                    com.example.tools.NotificationTriggerAction.LOG_ONLY -> {
                        app.memoryStore.log("INFO", "TRIGGER", "Matched '${rule.name}' on $pkg", enabled = true)
                    }
                }
            }
        }
    }

    companion object {
        fun isSensitiveNotification(sender: String, body: String): Boolean {
            if (SafetyPolicy.looksLikeCardNumber(body)) return true
            val combined = "$sender $body".lowercase()
            val sensitive = listOf(
                "otp", "one time password", "one-time password", "verification code",
                "security code", "upi pin", "mpin", "cvv", "cvc", "password", "passcode",
                "do not share this code", "never share", "login code", "2fa"
            )
            return sensitive.any { combined.contains(it) }
        }
    }
}
