package com.example.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MicPauseReason(val label: String) {
    NONE(""),
    CALL("call in progress"),
    MEDIA("media playing")
}

enum class PauseForMediaMode(val label: String) {
    ALWAYS("Always"),
    SCREEN_ON_ONLY("Only when screen is on"),
    NEVER("Never")
}

data class MicGuardState(
    val inCall: Boolean = false,
    val mediaPlaying: Boolean = false,
    val pauseForMediaMode: PauseForMediaMode = PauseForMediaMode.ALWAYS,
    val autoResumeEnabled: Boolean = true,
    val screenInteractive: Boolean = true,
    val manualSessionOverride: Boolean = false,
    val incomingRinging: Boolean = false,
    val incomingNumber: String = "",
    val paused: Boolean = false,
    val reason: MicPauseReason = MicPauseReason.NONE,
    val orbTouchEnabled: Boolean = true
) {
    val notificationPauseText: String?
        get() = when {
            !paused -> null
            reason == MicPauseReason.CALL -> "Paused: call in progress"
            reason == MicPauseReason.MEDIA -> "Paused: media playing"
            else -> null
        }

    val homeStatusLabel: String
        get() = when {
            paused && reason == MicPauseReason.CALL -> "Paused for call"
            paused && reason == MicPauseReason.MEDIA -> "Paused for media"
            else -> "Ready / Listening"
        }
}

/**
 * Pure policy evaluation for [MicGuard] — easy to unit test on the JVM.
 */
object MicGuardPolicy {
    fun evaluate(
        inCall: Boolean,
        mediaPlaying: Boolean,
        pauseForMediaMode: PauseForMediaMode,
        screenInteractive: Boolean,
        manualSessionOverride: Boolean
    ): MicGuardState {
        val shouldPauseForMedia = mediaPlaying && when (pauseForMediaMode) {
            PauseForMediaMode.ALWAYS -> true
            PauseForMediaMode.SCREEN_ON_ONLY -> screenInteractive
            PauseForMediaMode.NEVER -> false
        }
        // Call ALWAYS wins over media and manual override
        val paused = inCall || (shouldPauseForMedia && !manualSessionOverride)
        val reason = when {
            inCall -> MicPauseReason.CALL
            paused -> MicPauseReason.MEDIA
            else -> MicPauseReason.NONE
        }
        // Floating capsule/orb MUST always remain touchable so the user can open the menu,
        // drag the pill, toggle Vayu on/off, or manually override at any time.
        val orbTouch = true
        return MicGuardState(
            inCall = inCall,
            mediaPlaying = mediaPlaying,
            pauseForMediaMode = pauseForMediaMode,
            screenInteractive = screenInteractive,
            manualSessionOverride = manualSessionOverride,
            paused = paused,
            reason = reason,
            orbTouchEnabled = orbTouch
        )
    }

    fun isMediaAudioUsage(usage: Int): Boolean {
        return usage == AudioAttributes.USAGE_MEDIA ||
            usage == AudioAttributes.USAGE_GAME ||
            usage == AudioAttributes.USAGE_UNKNOWN
    }
}

/**
 * Single source of truth for auto-pausing Vayu's microphone during calls, VoIP, video, and music,
 * and gating orb/bubble touch strictly via [state].value.orbTouchEnabled.
 */
class MicGuard(
    private val context: Context,
    private val vayuSetCommModeProvider: () -> Boolean = { false }
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val _state = MutableStateFlow(MicGuardState(orbTouchEnabled = true))
    val state: StateFlow<MicGuardState> = _state.asStateFlow()

    @Volatile private var telephonyCallActive = false
    @Volatile private var incomingRinging = false
    @Volatile private var incomingNumber = ""
    @Volatile private var mediaDebounced = false
    @Volatile private var pauseForMediaMode = PauseForMediaMode.ALWAYS
    @Volatile private var autoResumeEnabled = true
    @Volatile private var manualOverride = false
    @Volatile private var started = false

    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null

    private val startMediaRunnable = Runnable {
        mediaDebounced = true
        recompute()
    }
    private val stopMediaRunnable = Runnable {
        mediaDebounced = false
        recompute()
    }
    // Periodic watchdog poll while paused so Vayu ALWAYS auto-resumes when a call or media stops,
    // even on OEM ROMs where AudioPlaybackCallback or audioManager.mode lingers without a follow-up event.
    private val autoResumePollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            val rawMedia = isExternalMediaActiveNow()
            if (!rawMedia && mediaDebounced) {
                mediaDebounced = false
            } else if (rawMedia && !mediaDebounced) {
                onRawMediaState(true)
            }
            if (telephonyCallActive && telephonyManager != null) {
                val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                    PackageManager.PERMISSION_GRANTED
                if (hasPerm) {
                    @Suppress("DEPRECATION")
                    val st = runCatching { telephonyManager.callState }.getOrNull()
                    if (st == TelephonyManager.CALL_STATE_IDLE) {
                        telephonyCallActive = false
                        incomingRinging = false
                        incomingNumber = ""
                    }
                }
            }
            recompute()
            if (_state.value.paused || mediaDebounced || telephonyCallActive || isInCallAudioMode()) {
                mainHandler.postDelayed(this, AUTO_RESUME_POLL_MS)
            }
        }
    }

    private var callStateListener: ((inCall: Boolean, ringing: Boolean, number: String) -> Unit)? = null

    fun setCallStateListener(listener: ((inCall: Boolean, ringing: Boolean, number: String) -> Unit)?) {
        callStateListener = listener
    }

    fun updateSettings(mode: PauseForMediaMode, autoResume: Boolean) {
        pauseForMediaMode = mode
        autoResumeEnabled = autoResume
        recompute()
    }

    fun isPaused(): Boolean = _state.value.paused

    fun isOrbTouchEnabled(): Boolean = _state.value.orbTouchEnabled

    fun startManualSessionOverride() {
        manualOverride = true
        recompute()
    }

    fun endManualSessionOverride() {
        if (manualOverride) {
            manualOverride = false
            recompute()
        }
    }

    fun start() {
        if (started) return
        started = true
        registerTelephony()
        registerPlayback()
        recompute()
    }

    fun stop() {
        if (!started) return
        started = false
        mainHandler.removeCallbacks(startMediaRunnable)
        mainHandler.removeCallbacks(stopMediaRunnable)
        mainHandler.removeCallbacks(autoResumePollRunnable)
        unregisterTelephony()
        unregisterPlayback()
    }

    fun refreshNow() {
        recompute()
    }

    private fun isInCallAudioMode(): Boolean {
        val am = audioManager ?: return false
        val mode = runCatching { am.mode }.getOrNull() ?: return false
        if (mode == AudioManager.MODE_IN_CALL) return true
        if (mode == AudioManager.MODE_IN_COMMUNICATION && !vayuSetCommModeProvider()) return true
        return false
    }

    private fun isExternalMediaActiveNow(): Boolean {
        val am = audioManager ?: return false
        if (vayuSetCommModeProvider()) return false
        // Prefer actual music-active signal; on some OEM ROMs activePlaybackConfigurations retains
        // paused/idle players whose audio usage is still USAGE_MEDIA.
        val musicActive = runCatching { am.isMusicActive }.getOrDefault(false)
        if (musicActive) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val configs = runCatching { am.activePlaybackConfigurations }.getOrDefault(emptyList())
            return configs.any { cfg ->
                val attrs = cfg.audioAttributes
                MicGuardPolicy.isMediaAudioUsage(attrs.usage) &&
                    isOtherProcessStartedPlayback(cfg)
            }
        }
        return false
    }

    private fun isOtherProcessStartedPlayback(cfg: AudioPlaybackConfiguration): Boolean {
        return runCatching {
            val pidMethod = cfg.javaClass.getMethod("getClientPid")
            val pid = pidMethod.invoke(cfg) as? Int ?: -1
            if (pid == android.os.Process.myPid()) return false
            val stateMethod = cfg.javaClass.getMethod("getPlayerState")
            (stateMethod.invoke(cfg) as? Int) == 2
        }.getOrDefault(false)
    }

    private fun onRawMediaState(active: Boolean) {
        if (active) {
            mainHandler.removeCallbacks(stopMediaRunnable)
            if (!mediaDebounced) {
                mainHandler.postDelayed(startMediaRunnable, MEDIA_START_DEBOUNCE_MS)
            }
        } else {
            mainHandler.removeCallbacks(startMediaRunnable)
            if (mediaDebounced) {
                mainHandler.postDelayed(stopMediaRunnable, MEDIA_STOP_DEBOUNCE_MS)
            }
        }
    }

    private fun recompute() {
        val inCall = telephonyCallActive || isInCallAudioMode()
        val interactive = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
        val evaluated = MicGuardPolicy.evaluate(
            inCall = inCall,
            mediaPlaying = mediaDebounced,
            pauseForMediaMode = pauseForMediaMode,
            screenInteractive = interactive,
            manualSessionOverride = manualOverride
        ).copy(
            autoResumeEnabled = autoResumeEnabled,
            incomingRinging = incomingRinging,
            incomingNumber = incomingNumber
        )
        _state.update { evaluated }
        if (started && (evaluated.paused || mediaDebounced || telephonyCallActive || isInCallAudioMode())) {
            mainHandler.removeCallbacks(autoResumePollRunnable)
            mainHandler.postDelayed(autoResumePollRunnable, AUTO_RESUME_POLL_MS)
        }
        callStateListener?.invoke(inCall, incomingRinging, incomingNumber)
    }

    private fun handleTelephonyCallState(state: Int, number: String? = null) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                telephonyCallActive = true
                incomingRinging = true
                if (!number.isNullOrBlank()) incomingNumber = number
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                telephonyCallActive = true
                incomingRinging = false
            }
            else -> {
                telephonyCallActive = false
                incomingRinging = false
                incomingNumber = ""
            }
        }
        recompute()
    }

    private fun registerTelephony() {
        val tm = telephonyManager ?: return
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    handleTelephonyCallState(state, null)
                }
            }
            telephonyCallback = cb
            runCatching { tm.registerTelephonyCallback(context.mainExecutor, cb) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    handleTelephonyCallState(state, phoneNumber)
                }
            }
            legacyPhoneListener = listener
            @Suppress("DEPRECATION")
            runCatching { tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE) }
        }
    }

    private fun unregisterTelephony() {
        val tm = telephonyManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (telephonyCallback as? TelephonyCallback)?.let { cb ->
                runCatching { tm.unregisterTelephonyCallback(cb) }
            }
            telephonyCallback = null
        } else {
            @Suppress("DEPRECATION")
            legacyPhoneListener?.let { l ->
                runCatching { tm.listen(l, PhoneStateListener.LISTEN_NONE) }
            }
            legacyPhoneListener = null
        }
    }

    private fun registerPlayback() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val cb = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                    val musicActive = runCatching { am.isMusicActive }.getOrDefault(false)
                    val activeStarted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        configs.orEmpty().any { cfg ->
                            MicGuardPolicy.isMediaAudioUsage(cfg.audioAttributes.usage) &&
                                isOtherProcessStartedPlayback(cfg)
                        }
                    } else false
                    onRawMediaState((musicActive || activeStarted) && !vayuSetCommModeProvider())
                }
            }
            playbackCallback = cb
            runCatching { am.registerAudioPlaybackCallback(cb, mainHandler) }
        }
        onRawMediaState(isExternalMediaActiveNow())
    }

    private fun unregisterPlayback() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            playbackCallback?.let { runCatching { am.unregisterAudioPlaybackCallback(it) } }
            playbackCallback = null
        }
    }

    companion object {
        const val MEDIA_START_DEBOUNCE_MS = 1500L
        const val MEDIA_STOP_DEBOUNCE_MS = 1200L
        const val AUTO_RESUME_POLL_MS = 1500L
    }
}
