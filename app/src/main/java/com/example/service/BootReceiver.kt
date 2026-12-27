package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.VayuApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Restores scheduled Vayu reminders cleanly after device reboot.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? VayuApplication ?: return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { app.reminderScheduler.reschedulePendingReminders() }
                .onFailure { e -> android.util.Log.w("BootReceiver", "Failed to reschedule reminders: ${e.message}") }
            runCatching {
                val s = app.settingsRepository.settingsFlow.first()
                if (s.morningBriefEnabled) {
                    app.reminderScheduler.scheduleMorningBriefAlarm(s.morningBriefHour, s.morningBriefMinute)
                }
            }.onFailure { e -> android.util.Log.w("BootReceiver", "Failed to restore morning brief: ${e.message}") }
            runCatching { com.example.terminal.ShizukuBridge.checkStatus(context) }
                .onFailure { e -> android.util.Log.w("BootReceiver", "Shizuku boot check failed: ${e.message}") }
        }
    }
}
