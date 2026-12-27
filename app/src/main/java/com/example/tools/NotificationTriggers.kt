package com.example.tools

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

enum class NotificationTriggerAction {
    ANNOUNCE,
    RUN_COMMAND,
    LOG_ONLY
}

data class NotificationTriggerRule(
    val id: String,
    val name: String,
    val packageFilter: String = "", // empty = any app
    val keyword: String,
    val action: NotificationTriggerAction = NotificationTriggerAction.ANNOUNCE,
    val commandTemplate: String = "",
    val cooldownMs: Long = 30_000L,
    val enabled: Boolean = true
)

data class ReplyableNotification(
    val key: String,
    val packageName: String,
    val sender: String,
    val preview: String,
    val pendingIntent: PendingIntent,
    val remoteInput: RemoteInput,
    val postedAtMs: Long
)

/**
 * Rule-based notification trigger engine + inline RemoteInput reply registry.
 * Strictly skips OTP/PIN/card notifications (checked by caller via MessageNotificationListener).
 */
object NotificationTriggerEngine {
    private val rules = mutableListOf<NotificationTriggerRule>()
    private val lastFiredMs = ConcurrentHashMap<String, Long>()
    private val replyable = ConcurrentHashMap<String, ReplyableNotification>()

    @Synchronized
    fun setRules(newRules: List<NotificationTriggerRule>) {
        rules.clear()
        rules.addAll(newRules)
        lastFiredMs.clear()
    }

    @Synchronized
    fun getRules(): List<NotificationTriggerRule> = rules.toList()

    @Synchronized
    fun upsertRule(rule: NotificationTriggerRule) {
        rules.removeAll { it.id == rule.id }
        rules.add(rule)
    }

    @Synchronized
    fun removeRule(id: String) {
        rules.removeAll { it.id == id }
    }

    fun evaluate(
        packageName: String,
        title: String,
        text: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<NotificationTriggerRule> {
        val combined = "$title $text".lowercase()
        val matched = mutableListOf<NotificationTriggerRule>()
        getRules().forEach { rule ->
            if (!rule.enabled) return@forEach
            if (rule.packageFilter.isNotBlank() && !packageName.contains(rule.packageFilter, ignoreCase = true)) {
                return@forEach
            }
            if (rule.keyword.isBlank() || !combined.contains(rule.keyword.lowercase())) {
                return@forEach
            }
            val prev = lastFiredMs[rule.id]
            if (prev != null && nowMs - prev < rule.cooldownMs) return@forEach
            lastFiredMs[rule.id] = nowMs
            matched.add(rule)
        }
        return matched
    }

    fun captureReplyAction(sbn: StatusBarNotification, sender: String, preview: String) {
        val actions = sbn.notification?.actions ?: return
        val replyAct = actions.firstOrNull { act ->
            act.remoteInputs?.any { it.allowFreeFormInput } == true && act.actionIntent != null
        } ?: return
        val ri = replyAct.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return
        val pi = replyAct.actionIntent ?: return
        replyable[sbn.key] = ReplyableNotification(
            key = sbn.key,
            packageName = sbn.packageName.orEmpty(),
            sender = sender,
            preview = preview.take(80),
            pendingIntent = pi,
            remoteInput = ri,
            postedAtMs = sbn.postTime
        )
        // Cap memory to most recent 25 replyable messages
        if (replyable.size > 25) {
            val oldest = replyable.values.minByOrNull { it.postedAtMs }?.key
            if (oldest != null) replyable.remove(oldest)
        }
    }

    fun listReplyable(): List<ReplyableNotification> =
        replyable.values.sortedByDescending { it.postedAtMs }

    fun sendInlineReply(context: Context, keyOrSender: String, replyText: String): Boolean {
        val target = replyable[keyOrSender]
            ?: replyable.values.sortedByDescending { it.postedAtMs }
                .firstOrNull { it.sender.contains(keyOrSender, ignoreCase = true) || it.packageName.contains(keyOrSender, ignoreCase = true) }
            ?: return false
        return runCatching {
            val intent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(target.remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), intent, bundle)
            target.pendingIntent.send(context, 0, intent)
            true
        }.getOrDefault(false)
    }

    fun hasInlineReply(notification: Notification?): Boolean =
        notification?.actions?.any { it.remoteInputs?.any { ri -> ri.allowFreeFormInput } == true } == true
}
