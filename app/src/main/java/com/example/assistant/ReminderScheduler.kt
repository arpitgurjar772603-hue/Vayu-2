package com.example.assistant

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import com.example.VayuApplication
import com.example.data.MemoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

class ReminderScheduler(
    private val context: Context,
    private val memoryStore: MemoryStore
) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    suspend fun scheduleReminder(title: String, triggerAtMs: Long): Long {
        val id = memoryStore.saveReminder(title, triggerAtMs)
        if (id > 0) {
            scheduleAlarm(id, title, triggerAtMs)
        }
        return id
    }

    fun scheduleAlarm(id: Long, title: String, triggerAtMs: Long) {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_REMINDER
            putExtra(EXTRA_ID, id)
            putExtra(EXTRA_TITLE, title)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        }
    }

    suspend fun reschedulePendingReminders(): Int {
        val now = System.currentTimeMillis()
        val pending = memoryStore.getPendingReminders()
        var count = 0
        for (r in pending) {
            if (r.triggerAtMs > now) {
                scheduleAlarm(r.id, r.title, r.triggerAtMs)
                count++
            }
        }
        return count
    }

    suspend fun buildMorningBrief(): String {
        val reminders = memoryStore.getPendingReminders().take(5)
        val rawUnread = memoryStore.getUnreadMessages(15)
        // NEVER read OTP, PIN, or card messages aloud or in morning brief!
        val safeUnread = rawUnread.filter {
            !com.example.core.SafetyPolicy.containsSensitiveOtpOrSecret(it.body) &&
                !com.example.core.SafetyPolicy.containsSensitiveOtpOrSecret(it.sender)
        }.take(5)
        val meetings = readTodayCalendarMeetingsSafe(limit = 5)
        val routines = buildRoutineSuggestions(limit = 2)

        return buildString {
            append("Good morning! ")
            if (meetings.isNotEmpty()) {
                append("Aaj ${meetings.size} calendar meetings hain: ")
                append(meetings.joinToString(", "))
                append(". ")
            }
            if (reminders.isEmpty()) {
                append("Aaj koi pending reminder nahi hai. ")
            } else {
                append("Aaj ${reminders.size} reminders hain: ")
                append(reminders.joinToString(", ") { it.title })
                append(". ")
            }
            if (safeUnread.isNotEmpty()) {
                append("${safeUnread.size} pending messages hain: ")
                append(safeUnread.joinToString(", ") { it.sender })
                append(". ")
            }
            if (routines.isNotEmpty()) {
                append("Routine suggestion: ${routines.first()}")
            }
        }.trim()
    }

    suspend fun buildRoutineSuggestions(limit: Int = 3): List<String> {
        val cal = java.util.Calendar.getInstance()
        val curHour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val history = memoryStore.getRecentActionHistory(80)
        return computeRoutineSuggestions(history.map { it.timestampMs to "${it.actionName} ${it.targetLabel}".trim() }, curHour, limit)
    }

    private fun readTodayCalendarMeetingsSafe(limit: Int): List<String> {
        val hasPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.READ_CALENDAR
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return emptyList()
        return runCatching {
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
            cal.set(java.util.Calendar.MINUTE, 0)
            val start = cal.timeInMillis
            val end = start + 24 * 60 * 60 * 1000L
            val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(start.toString())
                .appendPath(end.toString())
                .build()
            val projection = arrayOf(
                android.provider.CalendarContract.Instances.TITLE,
                android.provider.CalendarContract.Instances.BEGIN
            )
            val out = mutableListOf<String>()
            context.contentResolver.query(uri, projection, null, null, "${android.provider.CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                val fmt = java.text.SimpleDateFormat("h:mm a", Locale.getDefault())
                while (c.moveToNext() && out.size < limit) {
                    val title = c.getString(0).orEmpty().trim()
                    val begin = c.getLong(1)
                    if (title.isNotBlank()) out.add("$title (${fmt.format(java.util.Date(begin))})")
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun showMorningBriefNotification(briefText: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Vayu Reminders",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Vayu Morning Brief")
            .setContentText(briefText.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(briefText))
            .setAutoCancel(true)
            .build()
        nm.notify(4290, notif)
    }

    fun scheduleMorningBriefAlarm(hour: Int, minute: Int) {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(java.util.Calendar.MINUTE, minute.coerceIn(0, 59))
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 5_000L) {
                add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
        }
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_MORNING_BRIEF
        }
        val pi = PendingIntent.getBroadcast(
            context,
            MORNING_BRIEF_REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        }
    }

    fun cancelMorningBriefAlarm() {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_MORNING_BRIEF
        }
        val pi = PendingIntent.getBroadcast(
            context,
            MORNING_BRIEF_REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { alarmManager.cancel(pi) }
    }

    companion object {
        const val ACTION_REMINDER = "com.example.action.VAYU_REMINDER"
        const val ACTION_MORNING_BRIEF = "com.example.action.VAYU_MORNING_BRIEF"
        const val MORNING_BRIEF_REQ_CODE = 4299
        const val EXTRA_ID = "reminder_id"
        const val EXTRA_TITLE = "reminder_title"
        const val CHANNEL_ID = "vayu_reminders"

        /**
         * Suggest-only routine detector: groups past actions by hour window and returns
         * concise Hinglish suggestions for frequently repeated tasks around currentHour.
         */
        fun computeRoutineSuggestions(
            events: List<Pair<Long, String>>,
            currentHour: Int,
            limit: Int = 3
        ): List<String> {
            val cal = java.util.Calendar.getInstance()
            val counts = mutableMapOf<String, Int>()
            for ((ts, label) in events) {
                val clean = label.trim()
                if (clean.length < 3 || com.example.core.SafetyPolicy.containsSensitiveOtpOrSecret(clean)) continue
                cal.timeInMillis = ts
                val hr = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val diff = kotlin.math.abs(hr - currentHour).let { minOf(it, 24 - it) }
                if (diff <= 1) {
                    counts[clean] = (counts[clean] ?: 0) + 1
                }
            }
            return counts.entries
                .filter { it.value >= 2 }
                .sortedByDescending { it.value }
                .take(limit)
                .map { "Is samay aap aksar '${it.key}' karte hain (${it.value}x). Chalaun?" }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ReminderScheduler.ACTION_MORNING_BRIEF) {
            val pendingResult = goAsync()
            val app = context.applicationContext as? VayuApplication
            if (app == null) {
                pendingResult.finish()
                return
            }
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val brief = app.reminderScheduler.buildMorningBrief()
                    val routines = app.reminderScheduler.buildRoutineSuggestions(3)
                    app.reminderScheduler.showMorningBriefNotification(brief)
                    val dayKey = com.example.data.MemorySummariser.dayKeyFor(System.currentTimeMillis())
                    app.memoryStore.saveLifeLog("morning_brief", "Morning Brief ($dayKey)", brief)
                    app.stateHolder.update { it.copy(routineSuggestions = routines) }
                    app.settingsRepository.update { s ->
                        if (s.morningBriefEnabled) {
                            app.reminderScheduler.scheduleMorningBriefAlarm(s.morningBriefHour, s.morningBriefMinute)
                        }
                        s.copy(lastMorningBriefDay = dayKey)
                    }
                    // Speak brief aloud even when Live session is NOT connected
                    if (!app.stateHolder.state.value.liveConnected && !app.stateHolder.state.value.assistantMuted) {
                        var tts: TextToSpeech? = null
                        tts = TextToSpeech(context.applicationContext) { status ->
                            if (status == TextToSpeech.SUCCESS) {
                                tts?.language = Locale("hi", "IN")
                                tts?.speak(brief, TextToSpeech.QUEUE_FLUSH, null, "brief_$dayKey")
                            }
                        }
                    }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        if (intent.action != ReminderScheduler.ACTION_REMINDER) return
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_ID, -1L)
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty().ifBlank { "Vayu Reminder" }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    ReminderScheduler.CHANNEL_ID,
                    "Vayu Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val notif = NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Vayu Reminder")
            .setContentText(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(id.toInt().coerceAtLeast(1001), notif)

        // Increment nudge count in DB
        val app = context.applicationContext as? VayuApplication
        if (app != null && id > 0) {
            CoroutineScope(Dispatchers.IO).launch {
                app.memoryStore.incrementReminderNudge(id)
                app.memoryStore.saveLifeLog("reminder", "Reminder triggered", title)
            }
        }

        // Speak short voice alert via TTS
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("hi", "IN")
                tts?.speak("Reminder: $title", TextToSpeech.QUEUE_FLUSH, null, "rem_$id")
            }
        }
    }
}
