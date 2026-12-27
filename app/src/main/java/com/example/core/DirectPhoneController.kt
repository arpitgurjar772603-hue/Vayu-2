package com.example.core

import android.Manifest
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import java.util.TimeZone

data class DirectActionResult(
    val ok: Boolean,
    val message: String,
    val usedFallback: Boolean = false
)

/**
 * Direct non-root phone control powers (Phase 5).
 * Every sensitive/risky operation checks Android runtime permissions cleanly,
 * passes through SafetyPolicy, NEVER bypasses blocked packages, and NEVER reads OTP SMS.
 */
object DirectPhoneController {

    private val riskyDirectActions = setOf(
        "call_phone", "call_contact", "sms_send", "uninstall_app", "calendar_create", "contact_add", "contact_edit"
    )

    fun isRiskyDirectAction(actionName: String): Boolean = actionName.lowercase() in riskyDirectActions

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Pure helper for testing whether a call needs user confirmation.
     * Emergency numbers (112/100/101/102/108) NEVER require confirmation.
     * International (non-+91) and premium numbers ALWAYS require confirmation.
     */
    fun needsCallConfirmation(number: String, isKnownContact: Boolean, confirmMode: String): Boolean {
        if (ContactMatcher.isEmergencyNumber(number)) return false
        if (ContactMatcher.isInternationalOrPremium(number)) return true
        return when (confirmMode.uppercase()) {
            "ALWAYS" -> true
            "NEVER" -> false
            else -> !isKnownContact // UNKNOWN_ONLY
        }
    }

    fun callPhone(
        context: Context,
        target: String,
        preferredType: String? = null,
        simHint: String? = null,
        confirmMode: String = "UNKNOWN_ONLY",
        alreadyConfirmed: Boolean = false
    ): DirectActionResult {
        val cleaned = target.trim()
        if (cleaned.isBlank()) return DirectActionResult(false, "Phone number or contact missing")

        val spokenNum = ContactMatcher.parseSpokenPhoneNumber(cleaned)
        var resolvedName = cleaned
        var resolvedType = ""
        var isKnown = false
        val rawNumber: String

        if (spokenNum != null) {
            rawNumber = spokenNum
            isKnown = ContactMatcher.isEmergencyNumber(rawNumber)
        } else {
            if (!hasPermission(context, Manifest.permission.READ_CONTACTS)) {
                return DirectActionResult(
                    ok = false,
                    message = "Contacts permission missing. Open Setup Checklist → Contacts to enable calling by name."
                )
            }
            when (val m = ContactResolver.resolve(context, cleaned, preferredType)) {
                is ContactMatchResult.Exact -> {
                    rawNumber = m.contact.number
                    resolvedName = PiiSanitizer.sanitize(m.contact.name)
                    resolvedType = m.contact.typeLabel
                    isKnown = true
                }
                is ContactMatchResult.Ambiguous -> {
                    val opts = m.candidates.joinToString(", ") { "${it.name} (${it.typeLabel})" }
                    return DirectActionResult(
                        ok = false,
                        message = "Multiple contacts match '$cleaned': $opts. Which one should I call?"
                    )
                }
                is ContactMatchResult.NotFound -> {
                    return DirectActionResult(
                        ok = false,
                        message = "No contact found for '$cleaned'. Please say the full name or number."
                    )
                }
            }
        }

        val isEmergency = ContactMatcher.isEmergencyNumber(rawNumber)
        if (!isEmergency && !alreadyConfirmed && needsCallConfirmation(rawNumber, isKnown, confirmMode)) {
            val kind = if (ContactMatcher.isInternationalOrPremium(rawNumber)) "international/premium number" else "call"
            val label = if (resolvedType.isNotBlank()) "$resolvedName ($resolvedType)" else resolvedName
            return DirectActionResult(
                ok = false,
                message = "Confirmation required before placing $kind to $label."
            )
        }

        if (!hasPermission(context, Manifest.permission.CALL_PHONE)) {
            return DirectActionResult(
                ok = false,
                message = "Phone call permission missing. Grant CALL_PHONE in Setup Checklist → Phone and calls."
            )
        }

        val uri = Uri.parse("tel:${Uri.encode(rawNumber.filter { it.isDigit() || it == '+' || it == ',' || it == ';' })}")
        return runCatching {
            val callIntent = Intent(Intent.ACTION_CALL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val simHandle = ContactResolver.pickSimHandle(context, simHint)
                if (simHandle != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    putExtra(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, simHandle)
                }
            }
            context.startActivity(callIntent)
            val display = if (resolvedType.isNotBlank()) "$resolvedName on $resolvedType" else resolvedName
            DirectActionResult(true, "Calling $display")
        }.getOrElse {
            DirectActionResult(false, "Call failed: ${it.message}")
        }
    }

    fun openDialer(context: Context, number: String? = null): DirectActionResult = runCatching {
        val clean = number?.filter { it.isDigit() || it == '+' || it == ',' || it == ';' }.orEmpty()
        val uri = if (clean.isNotBlank()) Uri.parse("tel:$clean") else Uri.parse("tel:")
        context.startActivity(Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        DirectActionResult(true, "Opened dialer")
    }.getOrElse { DirectActionResult(false, "Dialer unavailable: ${it.message}") }

    fun redial(context: Context, simHint: String? = null): DirectActionResult {
        if (!hasPermission(context, Manifest.permission.READ_CALL_LOG)) {
            return DirectActionResult(false, "Call log permission missing. Grant READ_CALL_LOG to redial.")
        }
        val last = ContactResolver.readCallLog(context, limit = 1, filter = "outgoing").firstOrNull()
            ?: ContactResolver.readCallLog(context, limit = 1).firstOrNull()
            ?: return DirectActionResult(false, "No recent call found to redial.")
        return callPhone(context, last.number, simHint = simHint, confirmMode = "NEVER", alreadyConfirmed = true)
    }

    fun readCallLogSummary(context: Context, count: Int = 5, filter: String? = null): DirectActionResult {
        if (!hasPermission(context, Manifest.permission.READ_CALL_LOG)) {
            return DirectActionResult(false, "Call log permission missing. Grant READ_CALL_LOG in Setup Checklist.")
        }
        val entries = ContactResolver.readCallLog(context, count.coerceIn(1, 20), filter)
        if (entries.isEmpty()) return DirectActionResult(true, "No ${filter ?: "recent"} calls found.")
        val summary = entries.joinToString(" | ") { e ->
            val who = e.name.ifBlank { "Unknown" }
            "${e.typeLabel}: $who (${e.durationSec}s)"
        }
        return DirectActionResult(true, PiiSanitizer.sanitize("Calls: $summary"))
    }

    fun callBackLastMissed(context: Context, simHint: String? = null): DirectActionResult {
        if (!hasPermission(context, Manifest.permission.READ_CALL_LOG)) {
            return DirectActionResult(false, "Call log permission missing.")
        }
        val missed = ContactResolver.readCallLog(context, limit = 1, filter = "missed").firstOrNull()
            ?: return DirectActionResult(false, "No missed calls found.")
        return callPhone(context, missed.number, simHint = simHint, alreadyConfirmed = true)
    }

    fun acceptIncomingCall(context: Context): DirectActionResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return DirectActionResult(false, "Answering calls requires Android 8+")
        }
        if (!hasPermission(context, Manifest.permission.ANSWER_PHONE_CALLS)) {
            return DirectActionResult(false, "ANSWER_PHONE_CALLS permission missing.")
        }
        return runCatching {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
            @Suppress("DEPRECATION")
            tm.acceptRingingCall()
            DirectActionResult(true, "Answered call")
        }.getOrElse { DirectActionResult(false, "Could not answer call: ${it.message}") }
    }

    fun endActiveCall(context: Context): DirectActionResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return DirectActionResult(false, "Ending calls requires Android 9+")
        }
        if (!hasPermission(context, Manifest.permission.ANSWER_PHONE_CALLS)) {
            return DirectActionResult(false, "ANSWER_PHONE_CALLS permission missing.")
        }
        return runCatching {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
            @Suppress("DEPRECATION")
            val ended = tm.endCall()
            DirectActionResult(ended, if (ended) "Call ended" else "No active call to end")
        }.getOrElse { DirectActionResult(false, "Could not end call: ${it.message}") }
    }

    fun setSpeakerphone(context: Context, enabled: Boolean): DirectActionResult = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = enabled
        DirectActionResult(true, if (enabled) "Speaker ON" else "Speaker OFF")
    }.getOrElse { DirectActionResult(false, "Speaker toggle failed: ${it.message}") }

    fun setMute(context: Context, muted: Boolean): DirectActionResult = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isMicrophoneMute = muted
        DirectActionResult(true, if (muted) "Mic muted" else "Mic unmuted")
    }.getOrElse { DirectActionResult(false, "Mute toggle failed: ${it.message}") }

    fun searchContacts(context: Context, query: String, limit: Int = 6): DirectActionResult {
        if (!hasPermission(context, Manifest.permission.READ_CONTACTS)) {
            return DirectActionResult(false, "Contacts permission missing. Grant READ_CONTACTS in Setup Checklist.")
        }
        val q = query.trim()
        if (q.isBlank()) return DirectActionResult(false, "Contact query empty")
        val hits = ContactResolver.searchContacts(context, q, limit)
        return if (hits.isEmpty()) {
            DirectActionResult(true, "No contacts found for '$q'")
        } else {
            // Never leak full phone lists into prompts; send concise name + type only
            val text = hits.joinToString(" | ") { "${PiiSanitizer.sanitize(it.name)} (${it.typeLabel})" }
            DirectActionResult(true, "Contacts: $text")
        }
    }

    fun listFavoritesSummary(context: Context, limit: Int = 8): DirectActionResult {
        if (!hasPermission(context, Manifest.permission.READ_CONTACTS)) {
            return DirectActionResult(false, "Contacts permission missing.")
        }
        val favs = ContactResolver.listFavorites(context, limit)
        if (favs.isEmpty()) return DirectActionResult(true, "No favorite contacts saved.")
        return DirectActionResult(true, "Favorites: " + favs.joinToString(", ") { "${PiiSanitizer.sanitize(it.name)} (${it.typeLabel})" })
    }

    private fun resolveFirstContactNumber(context: Context, nameQuery: String): String? {
        if (!hasPermission(context, Manifest.permission.READ_CONTACTS)) return null
        return when (val m = ContactResolver.resolve(context, nameQuery)) {
            is ContactMatchResult.Exact -> m.contact.number
            else -> null
        }
    }

    fun sendSms(context: Context, numberOrName: String, body: String): DirectActionResult {
        if (body.isBlank()) return DirectActionResult(false, "SMS body empty")
        if (SafetyPolicy.looksLikeCardNumber(body) || SafetyPolicy.containsSensitiveOtpOrSecret(body)) {
            return DirectActionResult(false, "Blocked: refusing to send card number, PIN, password, or OTP via SMS")
        }
        val digits = ContactMatcher.parseSpokenPhoneNumber(numberOrName) ?: run {
            if (!hasPermission(context, Manifest.permission.READ_CONTACTS)) {
                return DirectActionResult(false, "Contacts permission missing to resolve '$numberOrName'.")
            }
            when (val m = ContactResolver.resolve(context, numberOrName)) {
                is ContactMatchResult.Exact -> m.contact.number
                is ContactMatchResult.Ambiguous -> return DirectActionResult(
                    false,
                    "Multiple contacts match '$numberOrName': ${m.candidates.joinToString(", ") { "${it.name} (${it.typeLabel})" }}"
                )
                is ContactMatchResult.NotFound -> return DirectActionResult(false, "No contact found for '$numberOrName'.")
            }
        }
        if (digits.length >= 3 && hasPermission(context, Manifest.permission.SEND_SMS)) {
            return runCatching {
                @Suppress("DEPRECATION")
                val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    SmsManager.getDefault()
                }
                sms.sendTextMessage(digits, null, body, null, null)
                DirectActionResult(true, "SMS sent to $numberOrName")
            }.getOrElse {
                DirectActionResult(false, "SMS send failed: ${it.message}")
            }
        }
        return DirectActionResult(
            ok = false,
            message = "SEND_SMS permission missing. Grant SMS permission in Setup Checklist."
        )
    }

    /**
     * Reads recent SMS while STRICTLY skipping OTP, verification codes, PIN, password, and card texts.
     */
    fun readRecentSmsSafe(context: Context, limit: Int = 5): DirectActionResult {
        if (!hasPermission(context, Manifest.permission.READ_SMS)) {
            return DirectActionResult(false, "READ_SMS permission required")
        }
        return runCatching {
            val out = mutableListOf<String>()
            val uri = Uri.parse("content://sms/inbox")
            context.contentResolver.query(uri, arrayOf("address", "body"), null, null, "date DESC")?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val sender = c.getString(0).orEmpty()
                    val body = c.getString(1).orEmpty()
                    if (SafetyPolicy.containsSensitiveOtpOrSecret(body) || SafetyPolicy.looksLikeCardNumber(body)) {
                        continue // HARD-LOCK: never auto-read OTP/PIN/card SMS!
                    }
                    out.add("$sender: ${PiiSanitizer.sanitize(body).take(80)}")
                }
            }
            if (out.isEmpty()) DirectActionResult(true, "No non-sensitive SMS found")
            else DirectActionResult(true, "Recent safe SMS: ${out.joinToString(" | ")}")
        }.getOrElse {
            DirectActionResult(false, "SMS read failed: ${it.message}")
        }
    }

    fun createCalendarEvent(
        context: Context,
        title: String,
        startAtMs: Long,
        durationMinutes: Int = 30
    ): DirectActionResult {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return DirectActionResult(false, "Event title missing")
        val endMs = startAtMs + durationMinutes.coerceIn(5, 720) * 60_000L
        if (hasPermission(context, Manifest.permission.WRITE_CALENDAR)) {
            val inserted = runCatching {
                val calId = findPrimaryCalendarId(context) ?: return@runCatching false
                val cv = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calId)
                    put(CalendarContract.Events.TITLE, cleanTitle)
                    put(CalendarContract.Events.DTSTART, startAtMs)
                    put(CalendarContract.Events.DTEND, endMs)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                }
                context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, cv) != null
            }.getOrDefault(false)
            if (inserted) return DirectActionResult(true, "Calendar event created: $cleanTitle")
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
                putExtra(CalendarContract.Events.TITLE, cleanTitle)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startAtMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            DirectActionResult(true, "Opened calendar editor for '$cleanTitle'", usedFallback = true)
        }.getOrElse {
            DirectActionResult(false, "Calendar unavailable: ${it.message}")
        }
    }

    private fun findPrimaryCalendarId(context: Context): Long? {
        return runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        }.getOrNull()
    }

    fun setAlarm(context: Context, hour: Int, minute: Int, label: String): DirectActionResult = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        DirectActionResult(true, "Alarm set for %02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
    }.getOrElse { DirectActionResult(false, "Alarm failed: ${it.message}") }

    fun setTimer(context: Context, seconds: Int, label: String): DirectActionResult = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceIn(1, 86400))
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        DirectActionResult(true, "Timer set for ${seconds}s")
    }.getOrElse { DirectActionResult(false, "Timer failed: ${it.message}") }

    fun setTorch(context: Context, on: Boolean): DirectActionResult = runCatching {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = cm.cameraIdList.firstOrNull() ?: return DirectActionResult(false, "No flashlight hardware found")
        cm.setTorchMode(camId, on)
        DirectActionResult(true, if (on) "Torch ON" else "Torch OFF")
    }.getOrElse { DirectActionResult(false, "Torch failed: ${it.message}") }

    fun setVolumePercent(context: Context, percent: Int, streamName: String = "music"): DirectActionResult = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = when (streamName.lowercase()) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val target = ((percent.coerceIn(0, 100) / 100f) * max).toInt()
        am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
        DirectActionResult(true, "$streamName volume set to ${percent.coerceIn(0, 100)}%")
    }.getOrElse { DirectActionResult(false, "Volume failed: ${it.message}") }

    fun setBrightnessPercent(context: Context, percent: Int): DirectActionResult {
        if (!Settings.System.canWrite(context)) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return DirectActionResult(false, "Grant Modify system settings permission first")
        }
        return runCatching {
            val target = ((percent.coerceIn(2, 100) / 100f) * 255).toInt().coerceIn(5, 255)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, target)
            DirectActionResult(true, "Brightness set to ${percent.coerceIn(2, 100)}%")
        }.getOrElse { DirectActionResult(false, "Brightness failed: ${it.message}") }
    }

    fun setDnd(context: Context, on: Boolean): DirectActionResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return DirectActionResult(false, "Grant Do Not Disturb access first")
        }
        val filter = if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        nm.setInterruptionFilter(filter)
        return DirectActionResult(true, if (on) "DND ON" else "DND OFF")
    }

    fun mediaControl(context: Context, command: String): DirectActionResult = runCatching {
        val code = when (command.lowercase().trim()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle", "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev", "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return DirectActionResult(false, "Unknown media control: $command")
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        DirectActionResult(true, "Media $command sent")
    }.getOrElse { DirectActionResult(false, "Media control failed: ${it.message}") }

    fun openSettingsPanel(context: Context, target: String): DirectActionResult {
        val action = when (target.lowercase().trim()) {
            "wifi", "wi-fi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            "internet", "data", "mobile_data" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "volume", "sound" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS
            "nfc" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_NFC else Settings.ACTION_NFC_SETTINGS
            "airplane", "flight" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            DirectActionResult(true, "Opened $target panel (Android non-root requires panel toggle)")
        }.getOrElse { DirectActionResult(false, "Could not open $target panel") }
    }

    fun shareText(context: Context, text: String, targetPkg: String? = null): DirectActionResult {
        if (text.isBlank()) return DirectActionResult(false, "Nothing to share")
        if (SafetyPolicy.looksLikeCardNumber(text) || SafetyPolicy.containsSensitiveOtpOrSecret(text)) {
            return DirectActionResult(false, "Blocked: refusing to share sensitive secret/OTP/card text")
        }
        return runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                if (!targetPkg.isNullOrBlank() && !SafetyPolicy.isPackageBlocked(targetPkg, context.packageName)) {
                    setPackage(targetPkg)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = if (targetPkg.isNullOrBlank()) {
                Intent.createChooser(send, "Share via Vayu").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else send
            context.startActivity(chooser)
            DirectActionResult(true, "Shared text")
        }.getOrElse { DirectActionResult(false, "Share failed: ${it.message}") }
    }

    fun openFilesPicker(context: Context): DirectActionResult = runCatching {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        DirectActionResult(true, "Opened zero-permission file picker")
    }.getOrElse {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_FILES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            DirectActionResult(true, "Opened Files app", usedFallback = true)
        }.getOrElse { DirectActionResult(false, "Files app unavailable") }
    }

    fun requestUninstallApp(context: Context, packageName: String): DirectActionResult {
        val pkg = packageName.trim()
        if (pkg.isBlank()) return DirectActionResult(false, "Package name missing")
        if (pkg == context.packageName || SafetyPolicy.isPackageBlocked(pkg, context.packageName)) {
            return DirectActionResult(false, "Blocked uninstall target: $pkg")
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            DirectActionResult(true, "Opened uninstall confirmation for $pkg")
        }.getOrElse { DirectActionResult(false, "Uninstall dialog failed: ${it.message}") }
    }
}
