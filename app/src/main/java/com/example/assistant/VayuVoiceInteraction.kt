package com.example.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.example.MainActivity
import com.example.VayuApplication
import com.example.core.SafetyPolicy
import com.example.service.AgentForegroundService
import com.example.voice.GenderedHindiConstants
import com.example.voice.VoiceGenderKind

/**
 * Pure policy helper for Default Digital Assistant session lifecycle & lock-screen mode (unit-testable).
 */
object AssistantSessionPolicy {

    enum class SessionMode { FULL, LOCK_SCREEN_LIMITED }

    fun resolveSessionMode(isKeyguardLocked: Boolean): SessionMode =
        if (isKeyguardLocked) SessionMode.LOCK_SCREEN_LIMITED else SessionMode.FULL

    fun isActionAllowedOnLockScreen(actionName: String): Boolean {
        val allowed = setOf(
            "ask_user", "done", "wait", "torch", "volume",
            "media_control", "set_alarm", "set_timer", "dnd"
        )
        return actionName.lowercase().trim() in allowed
    }

    fun sanitizeAssistContext(packageName: String?, screenText: String, ownPackageName: String = ""): String {
        if (SafetyPolicy.isPackageBlocked(packageName, ownPackageName)) return ""
        return SafetyPolicy.wrapUntrustedScreenText(screenText.take(2500))
    }
}

class VayuVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        (application as? VayuApplication)?.stateHolder?.pushAnnouncement("Vayu Assistant Ready")
    }
}

class VayuVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return VayuVoiceInteractionSession(this)
    }
}

class VayuVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private var lockedMode = false

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        lockedMode = AssistantSessionPolicy.resolveSessionMode(km?.isKeyguardLocked == true) ==
            AssistantSessionPolicy.SessionMode.LOCK_SCREEN_LIMITED
        val app = context.applicationContext as? VayuApplication
        app?.stateHolder?.update { it.copy(assistantLockScreenMode = lockedMode) }

        // Start Vayu listening directly when invoked via power button / assist gesture / BT assist
        runCatching {
            AgentForegroundService.sendAction(context, AgentForegroundService.ACTION_START_LIVE)
        }
    }

    override fun onCreateContentView(): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 36, 48, 48)
            setBackgroundColor(0xD80A1120.toInt())
        }
        val title = TextView(context).apply {
            text = if (lockedMode) "Vayu (Lock-Screen Safe Mode)" else "Vayu Assistant Listening..."
            setTextColor(0xFF00E5FF.toInt())
            textSize = 18f
        }
        val subtitle = TextView(context).apply {
            text = if (lockedMode) {
                "Sirf safe commands allowed (torch, volume, alarm, timer, media, chat)."
            } else {
                GenderedHindiConstants.phraseByKey("listening_prompt", "unknown_neutral").ifBlank { "Boliye — Vayu sunne ke liye taiyaar." }
            }
            setTextColor(0xFFE2E8F0.toInt())
            textSize = 13f
        }
        container.addView(title)
        container.addView(subtitle)
        return container
    }

    override fun onHide() {
        super.onHide()
        val app = context.applicationContext as? VayuApplication
        app?.stateHolder?.update { it.copy(assistantLockScreenMode = false) }
    }
}

/**
 * Fallback ACTION_ASSIST entry point for launchers/devices invoking standard assist intent.
 */
class VayuAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val locked = km?.isKeyguardLocked == true
        val app = application as? VayuApplication
        app?.stateHolder?.update { it.copy(assistantLockScreenMode = locked) }

        AgentForegroundService.sendAction(this, AgentForegroundService.ACTION_START_LIVE)
        if (!locked) {
            val openMain = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            runCatching { startActivity(openMain) }
        }
        finish()
    }
}
