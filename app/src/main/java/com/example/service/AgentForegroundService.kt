package com.example.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.VayuApplication
import com.example.accessibility.GridMath
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.VayuAccessibilityService
import com.example.ai.GeminiLiveClient
import com.example.core.AgentMode
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import android.graphics.Bitmap
import com.example.core.InstantCommandCallbacks
import com.example.core.GestureShortcutMatch
import com.example.core.GestureShortcutRegistry
import com.example.core.InstantCommandRegistry
import com.example.voice.GenderedHindiConstants
import com.example.voice.VoiceCatalog
import com.example.core.PiiSanitizer
import com.example.core.SafetyPolicy
import com.example.keys.ErrorKind
import com.example.keys.KeyCandidate
import com.example.keys.KeyRole
import com.example.keys.ModelTier
import com.example.keys.RecoveryCircuitBreaker
import android.app.KeyguardManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.overlay.CallOverlay
import com.example.overlay.OverlayService
import com.example.ui.customization.DeviceEffectSafety
import com.example.voice.BluetoothAudioRouter
import com.example.voice.VoiceController
import com.example.voice.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class AgentForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val liveMutex = Mutex()
    private val liveCircuitBreaker = RecoveryCircuitBreaker(maxAttempts = 8, windowMs = 60_000L)

    private lateinit var app: VayuApplication
    private lateinit var voiceController: VoiceController
    private lateinit var agentLoop: AgentLoop
    private lateinit var liveClient: GeminiLiveClient
    private lateinit var bluetoothRouter: BluetoothAudioRouter
    private lateinit var wakeWordEngine: WakeWordEngine
    private var connectivityManager: ConnectivityManager? = null

    private var activeTaskJob: Job? = null
    private var liveTransitionJob: Job? = null
    private var stateCollectorJob: Job? = null
    private var settingsCollectorJob: Job? = null
    private var micGuardCollectorJob: Job? = null
    private var stableResetJob: Job? = null
    private var reconnectJob: Job? = null
    private var callOverlay: CallOverlay? = null
    @Volatile private var lastInCallState: Boolean = false
    @Volatile private var lastAnnouncedIncoming: String = ""

    @Volatile private var cachedSettings: AgentSettings = AgentSettings()
    @Volatile private var currentFgsType: Int = 0
    @Volatile private var currentLiveCandidate: KeyCandidate? = null
    @Volatile private var liveUserStarted: Boolean = false
    @Volatile private var waitingForNetwork: Boolean = false
    @Volatile private var networkCallbackRegistered: Boolean = false
    @Volatile private var triedMicSilentRestart: Boolean = false
    @Volatile private var triedMinimalSetup: Boolean = false
    @Volatile private var triedV1Alpha: Boolean = false
    @Volatile private var liveOverloadedRetries: Int = 0
    @Volatile private var liveSessionAttemptsThisRun: Int = 0
    @Volatile private var liveFrameMaxPxOverride: Int? = null
    @Volatile private var liveFrameQualityOverride: Int? = null
    @Volatile private var assistantContextCache: String = ""
    @Volatile private var lastUnavailableFrameNoteAtMs: Long = 0L
    @Volatile private var lastContextPackage: String = ""
    @Volatile private var lastSentLiveTreeSignature: Int = 0
    @Volatile private var lastSentLiveContextAtMs: Long = 0L
    @Volatile private var pendingLiveContextSinceMs: Long = 0L
    @Volatile private var lastLiveCaptureWidth: Int = 0
    @Volatile private var lastLiveCaptureHeight: Int = 0
    @Volatile private var lastLiveCaptureSource: String = "none"
    @Volatile private var lastLiveSpokenGoal: String = ""
    @Volatile private var lastLivePackage: String = ""
    @Volatile private var lastLiveActionAtMs: Long = 0L
    @Volatile private var lastLiveStepSucceeded: Boolean = false
    @Volatile private var lastLiveStepVerified: Boolean = false
    @Volatile private var lastCorrectedOriginalText: String = ""
    private var liveIdleWatchJob: Job? = null
    private val liveUiToolMutex = kotlinx.coroutines.sync.Mutex()
    private val triedLiveScopes = mutableSetOf<String>()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (waitingForNetwork && liveUserStarted) {
                waitingForNetwork = false
                logEvent("INFO", "LIVE", "Network restored; reconnecting Live session")
                scope.launch {
                    delay(600L)
                    if (liveUserStarted && !liveClient.isLiveConnected() && !liveClient.isLiveConnecting()) {
                        startUnifiedLiveSession(isUserInitiated = false)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as VayuApplication
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        createNotificationChannel()
        registerNetworkWatcher()

        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        bluetoothRouter = BluetoothAudioRouter(
            context = this,
            audioManager = am,
            onLog = { msg -> logEvent("INFO", "BT", msg) },
            onRouteChanged = { route, reason ->
                app.stateHolder.update { it.copy(activeMicRoute = route) }
                logEvent("INFO", "BT", "Active mic route: ${route.label} ($reason)")
            }
        )
        wakeWordEngine = WakeWordEngine(
            context = this,
            wakeWordProvider = { cachedSettings.wakeWord.ifBlank { "Vayu" } },
            onWakeDetected = { trailingCommand ->
                app.stateHolder.update { it.copy(wakeWordActive = false) }
                if (!liveClient.isLiveConnected() && !liveClient.isLiveConnecting()) {
                    logEvent("INFO", "WAKE", "Wake word triggered Live mode")
                    scope.launch {
                        startUnifiedLiveSession(isUserInitiated = true)
                        if (trailingCommand.isNotBlank()) {
                            delay(1500L)
                            if (liveClient.isLiveConnected()) {
                                liveClient.sendTextPrompt(trailingCommand)
                            }
                        }
                    }
                }
            },
            onLog = { msg -> logEvent("INFO", "WAKE", msg) },
            onAmbientUtterance = { utterance ->
                // Never trigger tasks from ambient speech; store only permanently when not paused.
                if (cachedSettings.wakeWordEnabled && !app.stateHolder.state.value.recordingPaused) {
                    scope.launch(Dispatchers.IO) {
                        app.memoryStore.saveTranscript(
                            speaker = "ambient",
                            rawText = utterance,
                            applyPiiFilter = cachedSettings.transcriptPiiFilterEnabled
                        )
                    }
                }
            },
            isBlockedBySystem = { app.micGuard.isPaused() },
            sensitivityProvider = {
                if (cachedSettings.rlLearningEnabled) {
                    app.rlEngine.markFeatureUsed("wake_bandit")
                    when (app.rlEngine.voiceBandits.chooseWakeSensitivity()) {
                        "strict" -> com.example.core.WakeWordSensitivity.STRICT
                        "loose" -> com.example.core.WakeWordSensitivity.LOOSE
                        else -> com.example.core.WakeWordSensitivity.NORMAL
                    }
                } else cachedSettings.wakeWordSensitivity
            },
            onNearMiss = { _ ->
                if (cachedSettings.rlLearningEnabled) {
                    app.rlEngine.markFeatureUsed("wake_bandit")
                    app.rlEngine.voiceBandits.recordWakeFeedback(
                        app.rlEngine.voiceBandits.chooseWakeSensitivity(),
                        falseWake = false,
                        missedWake = true
                    )
                }
            }
        )

        settingsCollectorJob = scope.launch {
            app.settingsRepository.settingsFlow.collect { s ->
                cachedSettings = s
                app.standbyPool.updateTargetSize(s.standbyPoolCount)
                val safety = DeviceEffectSafety.evaluate(this@AgentForegroundService)
                app.stateHolder.update {
                    it.copy(
                        assistantMuted = s.assistantMuted,
                        safetyAutoDisabledHeavy = safety.disableHeavy,
                        safetyAutoDisabledReason = safety.reason
                    )
                }
                if (s.batteryMode == com.example.core.BatteryMode.POWER_SAVING) {
                    app.lifeLogTracker.paused = true
                    app.phoneWatcher.stop()
                } else {
                    app.lifeLogTracker.paused = app.stateHolder.state.value.recordingPaused
                }
                app.standbyPool.updateContextDepth(s.standbyContextDepth)
                syncWakeWordState()
                maybeTriggerMorningBrief(s)
                maybeTriggerEveningSummary(s)
            }
        }

        voiceController = VoiceController(
            context = this,
            onPartialText = { partial ->
                if (!liveClient.isLiveConnected() && !liveClient.isLiveConnecting()) {
                    app.stateHolder.update { it.copy(captionText = partial) }
                }
            },
            onFinalText = { finalText ->
                handleIncomingCommand(finalText)
            },
            onAmplitude = { amp ->
                if (!liveClient.isLiveConnected() && !liveClient.isLiveConnecting()) {
                    app.stateHolder.updateMicAmplitude(amp)
                }
            },
            onStateChange = { listening ->
                val cur = app.stateHolder.state.value.status
                if (listening && cur != AgentStatus.ACTING && cur != AgentStatus.THINKING) {
                    app.stateHolder.setStatus(AgentStatus.LISTENING, "Listening...")
                } else if (!listening && cur == AgentStatus.LISTENING && !liveClient.isLiveConnected()) {
                    app.stateHolder.setStatus(AgentStatus.IDLE, "Ready")
                }
            },
            isPausedByGuard = { app.micGuard.isPaused() },
            silenceTimeoutProvider = {
                if (cachedSettings.rlLearningEnabled) {
                    app.rlEngine.markFeatureUsed("silence_bandit")
                    app.rlEngine.voiceBandits.chooseSilenceTimeoutMs()
                } else 1800L
            },
            onSilenceOutcome = { timeoutMs, cutOffEarly, waitedTooLong ->
                if (cachedSettings.rlLearningEnabled) {
                    app.rlEngine.markFeatureUsed("silence_bandit")
                    app.rlEngine.voiceBandits.recordSilenceOutcome(timeoutMs, cutOffEarly, waitedTooLong)
                }
            }
        )

        agentLoop = AgentLoop(
            context = this,
            keyManager = app.keyManager,
            modelClient = app.modelClient,
            captureManager = app.screenCaptureManager,
            memoryStore = app.memoryStore,
            stateHolder = app.stateHolder,
            settingsProvider = { app.settingsRepository.settingsFlow.first() },
            speak = { msg ->
                if (!cachedSettings.assistantMuted && !liveClient.isLiveConnected() && !liveClient.isLiveConnecting()) {
                    voiceController.speak(msg)
                }
            },
            instantCallbacksProvider = { buildInstantCallbacks() },
            onTaskFinished = { summary, success ->
                val reportPrompt = if (success) {
                    "Task finished successfully. Result: $summary. Tell the user briefly what was done and ask what they want next."
                } else {
                    "Task did not complete. Reason: $summary. Briefly explain why to the user and suggest what to do next."
                }
                val deliveredToLive = liveClient.sendToolResultText(reportPrompt)
                if (!deliveredToLive && !liveClient.isLiveConnecting() && !cachedSettings.assistantMuted) {
                    voiceController.speak(summary)
                }
            },
            onProgress = { _ ->
                // Quiet mode: suppress repetitive spoken/Live progress updates during normal retries.
            },
            appMapHintProvider = { pkg ->
                if (pkg.isNotBlank()) app.explorerEngine.formatAppMapHint(pkg, maxScreens = 6) else ""
            },
            rlEngine = app.rlEngine
        )

        liveClient = GeminiLiveClient(
            httpClient = app.modelClient.httpClient,
            stateHolder = app.stateHolder,
            onHandoffCommand = { task ->
                val trimmed = task.trim()
                val lower = trimmed.lowercase()
                if (lower == "stop" || lower == "cancel" || lower == "ruko" || lower == "stop everything") {
                    activeTaskJob?.cancel()
                    activeTaskJob = null
                    agentLoop.cancelAll()
                    VayuAccessibilityService.instance?.clearScreenHistory()
                    logEvent("INFO", "LIVE", "Task cancelled by voice command; keeping Live session open")
                    app.stateHolder.update {
                        it.copy(
                            status = if (liveClient.isLiveConnected()) AgentStatus.LISTENING else AgentStatus.IDLE,
                            statusMessage = if (liveClient.isLiveConnected()) "Task stopped • Listening..." else "Stopped",
                            captionText = "Task stopped"
                        )
                    }
                } else if (trimmed.isNotBlank()) {
                    runControlCommand(trimmed, keepLiveOpen = true)
                }
            },
            onLog = { msg ->
                scope.launch {
                    app.memoryStore.log("INFO", "LIVE", PiiSanitizer.sanitize(msg), enabled = cachedSettings.debugLoggingEnabled)
                }
            },
            onDirectToolCall = { name, args ->
                val result = executeDirectLiveTool(name, args)
                val ok = result.optBoolean("success", false)
                val msg = result.optString("message", "")
                com.example.ai.SelfAwarenessToolRegistry.recordOutcome(name, ok, msg)
                val fgPkg = VayuAccessibilityService.instance?.readScreenSnapshot()?.packageName.orEmpty()
                if (cachedSettings.rlLearningEnabled && fgPkg.isNotBlank() &&
                    !SafetyPolicy.isPackageBlocked(fgPkg, packageName, cachedSettings.permissionControllerUnlocked)
                ) {
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            app.rlEngine.markFeatureUsed("live_tool_outcome")
                            val actionKey = com.example.rl.RlStateEncoder.normalizeActionKey(
                                actionName = name,
                                targetLabel = args?.optString("label", "")?.ifBlank { args.optString("name", "") }.orEmpty()
                            )
                            val state = com.example.rl.RlState(
                                packageName = fgPkg,
                                goalIntent = "live_direct",
                                screenType = "live_voice",
                                keyboardOpen = VayuAccessibilityService.instance?.isKeyboardOpen() == true,
                                stuckBucket = "0",
                                elementCountBucket = "live",
                                screenFingerprint = fgPkg
                            )
                            app.rlEngine.recordStep(
                                state = state,
                                actionKey = actionKey,
                                reward = if (ok) 0.5 else -0.4,
                                nextState = state,
                                succeeded = ok,
                                terminal = false,
                                ownPackageName = packageName
                            )
                        }
                    }
                }
                result
            },
            assistantContextProvider = { assistantContextCache },
            isAssistantMuted = { cachedSettings.assistantMuted },
            voiceNameProvider = { cachedSettings.voiceName },
            unknownVoiceOverridesProvider = { cachedSettings.unknownVoiceGenderOverrides },
            interruptSensitivityProvider = { cachedSettings.interruptSensitivity },
            talkBackLengthProvider = {
                if (cachedSettings.rlLearningEnabled) {
                    app.rlEngine.markFeatureUsed("talkback_bandit")
                    app.rlEngine.voiceBandits.chooseTalkBackLength()
                } else "short"
            },
            onTalkBackOutcome = { len, wasInterrupted ->
                if (cachedSettings.rlLearningEnabled) {
                    app.rlEngine.markFeatureUsed("talkback_bandit")
                    app.rlEngine.voiceBandits.recordTalkBackFeedback(len, wasInterrupted)
                }
            },
            onFinalTranscript = { speaker, text ->
                app.standbyPool.recordContextLine("$speaker: $text")
                if (speaker.equals("user", ignoreCase = true) && text.isNotBlank()) {
                    val cleanGoal = PiiSanitizer.sanitize(text).trim().take(120)
                    val low = cleanGoal.lowercase()
                    val recentActionWindow = lastLiveActionAtMs > 0L && (System.currentTimeMillis() - lastLiveActionAtMs) <= 15_000L
                    val finishTokenRegex = Regex("""\b(done|thanks|thank you|ho gaya|shukriya|bas ho gaya|theek hai ho gaya)\b""")
                    val continuationRegex = Regex("""\b(now|next|then|open|search|send|call|play|ab|phir|ke baad|bhejo|kholo|chalao)\b""")
                    val isFinishUtterance = recentActionWindow &&
                        low.split(Regex("\\s+")).size <= 6 &&
                        finishTokenRegex.containsMatchIn(low) &&
                        !continuationRegex.containsMatchIn(low)
                    if (isFinishUtterance && lastLivePackage.isNotBlank() && cachedSettings.rlLearningEnabled) {
                        val pkgToClose = lastLivePackage
                        val goalToClose = lastLiveSpokenGoal.ifBlank { cleanGoal }
                        val isVerifiedDone = lastLiveStepSucceeded && lastLiveStepVerified
                        lastLivePackage = ""
                        lastLiveSpokenGoal = ""
                        lastLiveActionAtMs = 0L
                        lastLiveStepSucceeded = false
                        lastLiveStepVerified = false
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                if (isVerifiedDone) {
                                    app.rlEngine.markLastTransitionTerminal(finalRewardBonus = 0.25)
                                    app.rlEngine.finishEpisode(
                                        packageName = pkgToClose,
                                        goal = goalToClose,
                                        succeeded = true,
                                        ownPackageName = packageName,
                                        verified = true
                                    )
                                    val pendingGoal = app.rlEngine.consumePendingActiveFeedback()
                                    if (!pendingGoal.isNullOrBlank() && app.rlEngine.shouldAskActiveFeedback(pendingGoal, true)) {
                                        app.rlEngine.markFeatureUsed("active_feedback")
                                        val lastApp = app.rlEngine.getLastActionPackage().ifBlank { pkgToClose }
                                        app.stateHolder.update {
                                            it.copy(rlActiveFeedbackPrompt = "Kya '${goalToClose.take(36)}' (${lastApp.substringAfterLast('.')}) sahi hua?")
                                        }
                                    }
                                } else {
                                    app.rlEngine.finishEpisode(
                                        packageName = pkgToClose,
                                        goal = goalToClose,
                                        succeeded = false,
                                        ownPackageName = packageName,
                                        verified = false,
                                        isUnknownOutcome = true
                                    )
                                }
                            }
                        }
                    } else if (cleanGoal.length >= 3) {
                        val prevGoal = lastLiveSpokenGoal
                        lastLiveSpokenGoal = cleanGoal
                        val curPkg = lastContextPackage
                        if (curPkg.isNotBlank() && cachedSettings.rlLearningEnabled) {
                            val intent = com.example.rl.RlStateEncoder.classifyGoalIntent(cleanGoal)
                            val prevIntent = if (prevGoal.isNotBlank()) com.example.rl.RlStateEncoder.classifyGoalIntent(prevGoal) else intent
                            if (lastLivePackage.isNotBlank() && prevGoal.isNotBlank() && prevIntent != intent) {
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        app.rlEngine.startLiveEpisodeIfNeeded(curPkg, cleanGoal, ownPackageName = packageName)
                                    }
                                }
                            }
                            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                            app.rlEngine.habitLearner.recordAppHabit(intent, curPkg)
                            app.rlEngine.habitLearner.recordTimeOfDayIntent(hour, intent, curPkg)
                        }
                    }
                }
                if (cachedSettings.wakeWordEnabled || cachedSettings.debugLoggingEnabled) {
                    scope.launch(Dispatchers.IO) {
                        app.memoryStore.saveTranscript(
                            speaker = speaker,
                            rawText = text,
                            applyPiiFilter = cachedSettings.transcriptPiiFilterEnabled
                        )
                    }
                }
            },
            onKeyPoint = { pt ->
                app.standbyPool.recordContextLine(pt)
                scope.launch(Dispatchers.IO) {
                    runCatching { app.memoryStore.recordLiveKeyPoint(pt) }
                }
            },
            onSetupComplete = {
                wakeWordEngine.stop()
                app.stateHolder.update { it.copy(wakeWordActive = false) }
                liveIdleWatchJob?.cancel()
                liveIdleWatchJob = scope.launch(Dispatchers.IO) {
                    while (liveClient.isLiveConnected()) {
                        delay(10_000L)
                        runCatching {
                            app.rlEngine.tickLiveIdleAndMaybeFinish(30_000L, ownPackageName = packageName)
                        }
                        if (!liveClient.isModelSpeakingNow() &&
                            app.standbyPool.shouldProactivelySwap(
                                sessionAgeMs = liveClient.getSessionAgeMs(),
                                totalTokensReported = liveClient.getLastTotalTokenCount()
                            ) &&
                            app.standbyPool.stats().readyCount > 0
                        ) {
                            scope.launch {
                                recoverLive(
                                    kind = ErrorKind.ServerGoAway(1_000L),
                                    reason = "Proactive limit swap between turns",
                                    httpCode = 0,
                                    wsCloseCode = 0,
                                    earlyAfterSetup = false
                                )
                            }
                            break
                        }
                    }
                }
                triedLiveScopes.clear()
                triedMicSilentRestart = false
                liveOverloadedRetries = 0
                waitingForNetwork = false
                liveSessionAttemptsThisRun = 0
                // Warm up standby Live WebSocket slots in background with real Live setup handshake
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        app.standbyPool.setSetupPayloadProvider { modelId ->
                            liveClient.buildSetupJson(modelId, minimalSetup = false)
                        }
                        app.standbyPool.updateTargetSize(cachedSettings.standbyPoolCount)
                        val candidatesFn = {
                            app.keyManager.getCandidates(
                                requireVision = true,
                                preferredTier = com.example.keys.ModelTier.LIVE,
                                liveOnly = true,
                                role = com.example.keys.KeyRole.VOICE,
                                preferGemini3Only = true
                            )
                        }
                        val activeKeyFn = { currentLiveCandidate?.let { "${it.entry.id}|${it.model.modelId}" } }
                        val exhaustedFn: (com.example.keys.KeyCandidate) -> Boolean = { app.keyManager.isCandidateDailyExhausted(it) }
                        app.standbyPool.warmUp(scope, candidatesFn(), activeKeyModel = activeKeyFn(), isDailyExhaustedFn = exhaustedFn)
                        app.standbyPool.startMaintenanceLoop(
                            scope = scope,
                            candidatesProvider = candidatesFn,
                            activeKeyModelProvider = activeKeyFn,
                            powerSavingProvider = {
                                cachedSettings.batteryMode == com.example.core.BatteryMode.POWER_SAVING
                            },
                            isDailyExhaustedFn = exhaustedFn,
                            intervalMs = 30_000L
                        )
                    }
                }
                // Keep microphone FGS type anchored after setupComplete
                ensureForegroundType(
                    includeMic = true,
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                if (cachedSettings.customization.statusBubblesEnabled && cachedSettings.customization.allAnimations) {
                    app.stateHolder.pushAnnouncement("Live connected • ${app.stateHolder.state.value.activeMicRoute.label}")
                }
                // Immediately push a fresh full-display frame & silent screen context snapshot
                scope.launch(Dispatchers.IO) {
                    sendLiveScreenContextSnapshot(reason = "setup_complete", pushFrameToo = true)
                }
                // Reset circuit breaker after 30 seconds of stable connection past setupComplete
                stableResetJob?.cancel()
                stableResetJob = scope.launch {
                    delay(30_000L)
                    if (liveClient.isLiveConnected()) {
                        liveCircuitBreaker.reset()
                        logEvent("INFO", "LIVE", "Live session stable for 30s; recovery counter reset")
                    }
                }
            },
            onGoAway = { timeLeftMs ->
                scope.launch {
                    recoverLive(
                        kind = ErrorKind.ServerGoAway(timeLeftMs),
                        reason = "Server goAway (${timeLeftMs}ms)",
                        httpCode = 0,
                        wsCloseCode = 0,
                        earlyAfterSetup = false
                    )
                }
            },
            onMicProblem = { reason ->
                scope.launch {
                    recoverLive(
                        kind = ErrorKind.MicProblem,
                        reason = reason,
                        httpCode = 0,
                        wsCloseCode = 0,
                        earlyAfterSetup = false
                    )
                }
            },
            onMicSilent = { reason ->
                scope.launch {
                    handleMicSilent(reason)
                }
            },
            onMicRecovered = {
                if (triedMicSilentRestart) {
                    triedMicSilentRestart = false
                    logEvent("INFO", "MIC", "Microphone audio recovered")
                    app.stateHolder.update {
                        if (it.statusMessage.contains("Microphone", ignoreCase = true) ||
                            it.statusMessage.contains("call", ignoreCase = true) ||
                            it.statusMessage.contains("mic", ignoreCase = true)
                        ) {
                            it.copy(captionText = "", statusMessage = "Listening...")
                        } else it
                    }
                }
            },
            audioManager = am,
            bluetoothRouter = bluetoothRouter,
            micInputModeProvider = { cachedSettings.micInputMode },
            spectrumEnabledProvider = { true },
            onBluetoothHeadsetEvent = { _ ->
                if (cachedSettings.customization.bluetoothAnimEnabled &&
                    cachedSettings.customization.bluetoothAnimHaptic &&
                    cachedSettings.customization.allAnimations
                ) {
                    triggerShortHapticTick()
                }
            },
            onSilentModel = {
                scope.launch {
                    recoverLive(
                        kind = ErrorKind.SilentModel,
                        reason = "Model silent for 20s after speech",
                        httpCode = 0,
                        wsCloseCode = 0,
                        earlyAfterSetup = false
                    )
                }
            },
            onTurnComplete = {
                scope.launch {
                    maybePreemptivelySwitchLive()
                }
            },
            isActiveTaskOrSpeechProvider = {
                activeTaskJob?.isActive == true
            },
            forceFramesDuringTaskProvider = {
                activeTaskJob?.isActive == true
            },
            isPowerSavingProvider = {
                cachedSettings.batteryMode == com.example.core.BatteryMode.POWER_SAVING
            },
            isMicPausedByGuard = {
                app.micGuard.isPaused()
            },
            onConnectionFailed = { reason, httpCode, wsCloseCode, throwable, earlyAfterSetup ->
                stableResetJob?.cancel()
                val kind = if (earlyAfterSetup && wsCloseCode == 1000) {
                    ErrorKind.SessionEndedEarly
                } else {
                    app.keyManager.classifyError(
                        httpCode = httpCode,
                        wsCloseCode = wsCloseCode,
                        body = reason,
                        throwable = throwable
                    )
                }
                scope.launch {
                    recoverLive(kind, reason, httpCode, wsCloseCode, earlyAfterSetup)
                }
            }
        )

        app.serviceBridge = object : AgentServiceBridge {
            override fun submitCommand(text: String) = handleIncomingCommand(text)
            override fun startListening(handsFree: Boolean) {
                if (liveClient.isLiveConnected() || liveClient.isLiveConnecting()) {
                    // Never grab SpeechRecognizer while Gemini Live owns the microphone
                    return
                }
                if (hasRecordAudioPermission()) {
                    val ok = ensureForegroundType(
                        includeMic = true,
                        includeProjection = app.screenCaptureManager.hasMediaProjection()
                    )
                    if (ok) {
                        voiceController.startListening(handsFree)
                    } else {
                        app.stateHolder.setStatus(
                            AgentStatus.ERROR,
                            "Could not start microphone service. Open the Vayu app once and try again"
                        )
                    }
                } else {
                    app.stateHolder.setStatus(AgentStatus.ERROR, "Microphone permission required")
                }
            }
            override fun stopListening() = voiceController.stopListening()
            override fun pause() = agentLoop.pause()
            override fun resume() = agentLoop.resume()
            override fun skipStep() = agentLoop.skipCurrentStep()
            override fun stopAll() = stopEverything(droppingService = false)
            override fun resolveConfirmation(approved: Boolean) = agentLoop.resolveConfirmation(approved)
            override fun setMode(mode: AgentMode) {
                if (mode == AgentMode.LIVE) {
                    scope.launch { startUnifiedLiveSession(isUserInitiated = true) }
                } else {
                    app.stateHolder.update { it.copy(mode = AgentMode.CONTROL) }
                }
            }
            override fun interruptLive() = liveClient.interrupt()
            override fun toggleAssistant() = toggleUnifiedAssistant()
        }

        // Deduplicate notifications so mic amplitude, tap visuals, and annotations never spam updates
        stateCollectorJob = scope.launch {
            app.stateHolder.state
                .map { Triple(it.status, it.statusMessage, it.activeModelLabel) }
                .distinctUntilChanged()
                .collect { (status, message, modelLabel) ->
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(status, message, modelLabel))
                }
        }

        callOverlay = CallOverlay(this)
        var lastMicPausedState = false
        micGuardCollectorJob = scope.launch {
            app.micGuard.state.collect { ms ->
                val justResumed = lastMicPausedState && !ms.paused
                val justPaused = !lastMicPausedState && ms.paused
                lastMicPausedState = ms.paused

                if (justPaused && (voiceController.isListening() || wakeWordEngine.isRunning())) {
                    voiceController.stopListening()
                    wakeWordEngine.stop()
                }
                if (justResumed && ms.autoResumeEnabled) {
                    app.stateHolder.pushAnnouncement("Auto-resumed listening")
                    if (app.stateHolder.state.value.status == AgentStatus.PAUSED) {
                        app.stateHolder.setStatus(AgentStatus.IDLE, "Ready")
                    }
                    syncWakeWordState()
                } else {
                    syncWakeWordState()
                }

                val st = app.stateHolder.state.value
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotification(st.status, st.statusMessage, st.activeModelLabel))

                if (ms.inCall && !lastInCallState) {
                    lastInCallState = true
                    val label = ms.incomingNumber.ifBlank { "Active Call" }
                    callOverlay?.show(label)
                } else if (!ms.inCall && lastInCallState) {
                    lastInCallState = false
                    lastAnnouncedIncoming = ""
                    callOverlay?.hide()
                }

                if (ms.incomingRinging && cachedSettings.incomingCallAnnounceEnabled && !cachedSettings.assistantMuted) {
                    val key = ms.incomingNumber.ifBlank { "unknown_incoming" }
                    if (key != lastAnnouncedIncoming) {
                        lastAnnouncedIncoming = key
                        val spokenName = if (ms.incomingNumber.isNotBlank()) {
                            ms.incomingNumber
                        } else {
                            "Incoming call"
                        }
                        voiceController.speak("Call from $spokenName")
                    }
                } else if (!ms.incomingRinging) {
                    lastAnnouncedIncoming = ""
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action.orEmpty()
        when (action) {
            ACTION_START_PROJECTION -> {
                val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
                @Suppress("DEPRECATION")
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent?.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val includeMic = shouldKeepMicForCommand()
                if (resultCode == Activity.RESULT_OK && data != null) {
                    // Upgrade running FGS to include MEDIA_PROJECTION while preserving MICROPHONE if active/connecting
                    val okFgs = ensureForegroundType(
                        includeMic = includeMic,
                        includeProjection = true
                    )
                    if (okFgs) {
                        val (started, msg) = app.screenCaptureManager.startProjection(
                            resultCode = resultCode,
                            data = data,
                            onStopped = {
                                app.stateHolder.update {
                                    it.copy(
                                        mediaProjectionReady = false,
                                        statusMessage = "Screen capture stopped"
                                    )
                                }
                                ensureForegroundType(
                                    includeMic = shouldKeepMicForCommand(),
                                    includeProjection = false
                                )
                            }
                        )
                        app.stateHolder.update {
                            it.copy(
                                mediaProjectionReady = started,
                                statusMessage = msg
                            )
                        }
                        logEvent(if (started) "INFO" else "ERROR", "CAPTURE", msg)
                    } else {
                        app.stateHolder.update {
                            it.copy(
                                mediaProjectionReady = false,
                                statusMessage = "Could not start screen capture service"
                            )
                        }
                    }
                } else {
                    ensureForegroundType(includeMic = includeMic, includeProjection = false)
                    app.stateHolder.update {
                        it.copy(mediaProjectionReady = false, statusMessage = "Screen capture permission denied")
                    }
                }
            }

            ACTION_STOP -> {
                stopEverything(droppingService = false)
            }

            ACTION_PAUSE -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                agentLoop.pause()
            }

            ACTION_RESUME -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                agentLoop.resume()
            }

            ACTION_SKIP_STEP -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                agentLoop.skipCurrentStep()
            }

            ACTION_RETRY_STEP -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                val last = app.stateHolder.state.value.currentCommand.ifBlank {
                    app.stateHolder.state.value.recentUserCommands.firstOrNull().orEmpty()
                }
                if (last.isNotBlank()) {
                    app.stateHolder.setErrorCard(null)
                    runControlCommand(last, keepLiveOpen = liveClient.isLiveConnected())
                }
            }

            ACTION_RUN_SKILL -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                val skillName = intent?.getStringExtra("name") ?: intent?.getStringExtra(EXTRA_COMMAND).orEmpty()
                if (skillName.isNotBlank()) {
                    scope.launch { runSkillByName(skillName) }
                }
            }

            ACTION_INTERRUPT_LIVE -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                liveClient.interrupt()
            }

            ACTION_TOGGLE_ASSISTANT -> {
                val ms = app.micGuard.state.value
                if (ms.inCall) {
                    logEvent("INFO", "MICGUARD", "Ignored ACTION_TOGGLE_ASSISTANT during active phone call")
                } else {
                    if (ms.mediaPlaying) {
                        app.micGuard.startManualSessionOverride()
                    }
                    val hasMic = hasRecordAudioPermission()
                    ensureForegroundType(
                        includeMic = hasMic,
                        includeProjection = app.screenCaptureManager.hasMediaProjection()
                    )
                    toggleUnifiedAssistant()
                }
            }

            ACTION_START_MIC, ACTION_START_HANDS_FREE -> {
                val hasMic = hasRecordAudioPermission()
                val ok = ensureForegroundType(
                    includeMic = hasMic,
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                if (!hasMic) {
                    app.stateHolder.setStatus(AgentStatus.ERROR, "Grant microphone permission first")
                } else if (!ok) {
                    app.stateHolder.setStatus(
                        AgentStatus.ERROR,
                        "Could not start microphone service. Open the Vayu app once and try again"
                    )
                } else if (!liveClient.isLiveConnected() && !liveClient.isLiveConnecting()) {
                    scope.launch { startUnifiedLiveSession(isUserInitiated = true) }
                }
            }

            ACTION_COMMAND -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                val cmd = intent?.getStringExtra(EXTRA_COMMAND).orEmpty()
                if (cmd.isNotBlank()) handleIncomingCommand(cmd)
            }

            ACTION_START_LIVE -> {
                val hasMic = hasRecordAudioPermission()
                ensureForegroundType(
                    includeMic = hasMic,
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                scope.launch { startUnifiedLiveSession(isUserInitiated = true) }
            }

            ACTION_SWITCH_CONTROL -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                app.stateHolder.update { it.copy(mode = AgentMode.CONTROL) }
            }

            ACTION_CONFIRM_YES -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                agentLoop.resolveConfirmation(true)
            }

            ACTION_CONFIRM_NO -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                agentLoop.resolveConfirmation(false)
            }

            ACTION_SHOW_OVERLAY -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
                OverlayService.start(this)
            }

            ACTION_TOGGLE_MUTE -> {
                scope.launch {
                    val nextMute = !cachedSettings.assistantMuted
                    app.settingsRepository.update { it.copy(assistantMuted = nextMute) }
                    if (nextMute) {
                        voiceController.stopSpeaking()
                        liveClient.interrupt()
                    }
                }
            }

            else -> {
                ensureForegroundType(
                    includeMic = shouldKeepMicForCommand(),
                    includeProjection = app.screenCaptureManager.hasMediaProjection()
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun isLiveActiveOrStarting(): Boolean {
        return liveClient.isLiveConnected() ||
            liveClient.isLiveConnecting() ||
            app.stateHolder.state.value.liveConnecting ||
            liveUserStarted
    }

    private fun shouldKeepMicForCommand(): Boolean {
        return hasRecordAudioPermission() && isLiveActiveOrStarting()
    }

    private fun shouldKeepMicOnStop(): Boolean {
        val st = app.stateHolder.state.value
        return hasRecordAudioPermission() && (st.overlayRunning || st.accessibilityConnected)
    }

    private fun formatFgsTypeNames(type: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "LEGACY"
        val names = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
        ) {
            names.add("MICROPHONE")
        }
        if ((type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0) {
            names.add("MEDIA_PROJECTION")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) != 0
        ) {
            names.add("SPECIAL_USE")
        }
        return if (names.isEmpty()) "NONE" else names.joinToString("|")
    }

    /**
     * Computes explicit FGS type for Android 10+/14+ without losing MICROPHONE while Live
     * is connected, connecting, or starting. On SecurityException retries MICROPHONE|SPECIAL_USE
     * before falling back to SPECIAL_USE as the very last resort.
     */
    private fun ensureForegroundType(
        includeMic: Boolean,
        includeProjection: Boolean,
        allowDropMic: Boolean = false
    ): Boolean {
        val state = app.stateHolder.state.value
        val notif = buildNotification(state.status, state.statusMessage, state.activeModelLabel)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return runCatching {
                startForeground(NOTIF_ID, notif)
                logEvent("INFO", "FGS", "FGS type now: LEGACY")
                true
            }.getOrDefault(false)
        }

        val micAlreadyActive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
        val effectiveIncludeMic = hasRecordAudioPermission() && (
            includeMic ||
                isLiveActiveOrStarting() ||
                (!allowDropMic && micAlreadyActive && liveClient.isLiveConnected())
            )

        val specialUseFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val micFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }

        // Never downgrade a running service that already has MICROPHONE while Live is connected
        if (!allowDropMic && micAlreadyActive && !effectiveIncludeMic && liveClient.isLiveConnected()) {
            logEvent("INFO", "FGS", "Keeping existing FGS type: ${formatFgsTypeNames(currentFgsType)}")
            return true
        }

        var primaryType = specialUseFlag
        if (effectiveIncludeMic) primaryType = primaryType or micFlag
        if (includeProjection) primaryType = primaryType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION

        return try {
            if (primaryType == 0) {
                startForeground(NOTIF_ID, notif)
            } else {
                startForeground(NOTIF_ID, notif, primaryType)
            }
            currentFgsType = primaryType
            logEvent("INFO", "FGS", "FGS type now: ${formatFgsTypeNames(primaryType)}")
            true
        } catch (e: SecurityException) {
            logEvent("ERROR", "FGS", "SecurityException for ${formatFgsTypeNames(primaryType)}: ${PiiSanitizer.sanitize(e.message.orEmpty())}")

            // Retry 1: MICROPHONE | SPECIAL_USE (drop MEDIA_PROJECTION if that caused the SecurityException)
            if (effectiveIncludeMic && includeProjection) {
                val micFallback = specialUseFlag or micFlag
                val micOk = runCatching {
                    startForeground(NOTIF_ID, notif, micFallback)
                    currentFgsType = micFallback
                    logEvent("INFO", "FGS", "FGS type now: ${formatFgsTypeNames(micFallback)}")
                }.isSuccess
                if (micOk) return true
            }

            // Retry 2 (last resort): SPECIAL_USE only
            if (specialUseFlag != 0) {
                runCatching {
                    startForeground(NOTIF_ID, notif, specialUseFlag)
                    currentFgsType = specialUseFlag
                    logEvent("WARN", "FGS", "FGS type now: ${formatFgsTypeNames(specialUseFlag)}")
                }
            }
            false
        } catch (e: IllegalStateException) {
            logEvent("ERROR", "FGS", "IllegalStateException starting foreground service: ${PiiSanitizer.sanitize(e.message.orEmpty())}")
            false
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun handleMicSilent(reason: String = "") {
        if (!liveClient.isLiveConnected()) return
        val hasMicFgs = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            (currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
        val cleanReason = when {
            !hasMicFgs -> "Foreground service missing microphone type"
            reason.isNotBlank() -> reason
            else -> "No audio received from microphone"
        }

        if (!triedMicSilentRestart) {
            triedMicSilentRestart = true
            app.stateHolder.update { it.copy(captionText = "Mic silent — retrying…") }
            logEvent("WARN", "MIC", "$cleanReason; refreshing FGS type and restarting AudioRecord")
            ensureForegroundType(
                includeMic = true,
                includeProjection = app.screenCaptureManager.hasMediaProjection()
            )
            liveClient.restartAudioCapture(forceNextSource = hasMicFgs)
        } else {
            val msg = when {
                !hasMicFgs -> "Microphone blocked by Android. Open Vayu and try again."
                cleanReason.contains("call", ignoreCase = true) ||
                    cleanReason.contains("Another app", ignoreCase = true) ||
                    cleanReason.contains("priority", ignoreCase = true) ->
                    "$cleanReason. End the call or close the other app to talk to Vayu."
                cleanReason.contains("muted", ignoreCase = true) ->
                    "Phone microphone is muted. Unmute it so Vayu can hear you."
                else -> "Microphone silent ($cleanReason). Open Vayu and try again."
            }
            logEvent("ERROR", "MIC", msg)
            app.stateHolder.update {
                it.copy(
                    captionText = msg,
                    statusMessage = msg
                )
            }
        }
    }

    private fun toggleUnifiedAssistant() {
        val st = app.stateHolder.state.value
        when {
            st.liveConnecting -> Unit // Ignore accidental double taps while connecting
            st.liveSpeaking -> liveClient.interrupt()
            st.liveConnected || activeTaskJob?.isActive == true -> stopEverything(droppingService = false)
            else -> scope.launch { startUnifiedLiveSession(isUserInitiated = true) }
        }
    }

    private fun handleIncomingCommand(rawText: String) {
        val text = rawText.trim()
        if (text.isBlank()) return

        // Intercept bubble menu sentinel commands before sending to Live or AgentLoop
        when (text) {
            "dismiss_caption_noop" -> return
            "__rl_feedback_pos__" -> {
                app.stateHolder.update { it.copy(rlActiveFeedbackPrompt = null) }
                app.rlEngine.markFeatureUsed("active_feedback")
                scope.launch(Dispatchers.IO) {
                    runCatching { app.rlEngine.recordUserFeedback(true) }
                }
                return
            }
            "__rl_feedback_neg__" -> {
                app.stateHolder.update { it.copy(rlActiveFeedbackPrompt = null) }
                app.rlEngine.markFeatureUsed("active_feedback")
                scope.launch(Dispatchers.IO) {
                    runCatching { app.rlEngine.recordUserFeedback(false) }
                }
                return
            }
            "__rl_feedback_dismiss__" -> {
                app.stateHolder.update { it.copy(rlActiveFeedbackPrompt = null) }
                return
            }
            "__toggle_listen__" -> {
                if (liveClient.isLiveConnected() || liveClient.isLiveConnecting()) {
                    liveIdleWatchJob?.cancel()
                    liveIdleWatchJob = null
                    scope.launch(Dispatchers.IO) {
                        runCatching { app.rlEngine.tickLiveIdleAndMaybeFinish(0L, ownPackageName = packageName) }
                    }
                    liveClient.stop()
                    app.stateHolder.setStatus(AgentStatus.IDLE, "Listening paused")
                } else {
                    scope.launch { startUnifiedLiveSession(isUserInitiated = true) }
                }
                return
            }
            "__toggle_rec_pause__" -> {
                val nowPaused = !app.stateHolder.state.value.recordingPaused
                app.stateHolder.update { it.copy(recordingPaused = nowPaused) }
                app.lifeLogTracker.paused = nowPaused
                app.stateHolder.pushAnnouncement(if (nowPaused) "Recording paused" else "Recording resumed")
                return
            }
            "__cycle_mode__" -> {
                scope.launch {
                    val cur = cachedSettings.explorerMode
                    val next = when (cur) {
                        com.example.core.ExplorerMode.CAREFUL -> com.example.core.ExplorerMode.MEDIUM
                        com.example.core.ExplorerMode.MEDIUM -> com.example.core.ExplorerMode.FULL
                        com.example.core.ExplorerMode.FULL -> com.example.core.ExplorerMode.CAREFUL
                    }
                    app.settingsRepository.update { it.copy(explorerMode = next) }
                    app.stateHolder.pushAnnouncement("Mode: ${next.label}")
                }
                return
            }
            "__show_model_status__" -> {
                val stats = app.standbyPool.stats()
                val st = app.stateHolder.state.value
                val msg = "Model: ${st.activeModelLabel.ifBlank { "Standby" }} • Ready: ${stats.readyCount} • Cooling: ${stats.coolingCount}"
                app.stateHolder.pushAnnouncement(msg)
                return
            }
            "__open_explorer__" -> { openMainScreen("explorer"); return }
            "__open_reminders__" -> { openMainScreen("assistant_hub"); return }
            "__open_history__" -> { openMainScreen("assistant_hub"); return }
            "__open_research__" -> { openMainScreen("research"); return }
            "__open_memory__" -> { openMainScreen("memory_manager"); return }
            "__open_dialer__" -> { openMainScreen("dialer"); return }
            "__browser_show__" -> { scope.launch { app.agentBrowser.show(useOverlay = false) }; return }
            "__browser_hide__" -> { scope.launch { app.agentBrowser.hide() }; return }
            "__toggle_teach__" -> {
                if (com.example.assistant.TeachingRecorder.isRecording) {
                    val recorded = com.example.assistant.TeachingRecorder.stop()
                    val rootPkg = com.example.assistant.TeachingRecorder.rootPackageName
                    app.stateHolder.update { it.copy(teachingModeActive = false, teachingStepCount = recorded.size) }
                    if (recorded.isNotEmpty()) {
                        scope.launch(Dispatchers.IO) {
                            val json = com.example.assistant.TeachingRecorder.toStepsJson(recorded)
                            val label = "Taught ${rootPkg.substringAfterLast('.').ifBlank { "Skill" }} (${recorded.size} steps)"
                            app.memoryStore.saveSkill(label, rootPkg, json)
                            val seededActions = recorded.map { step ->
                                com.example.rl.RlStateEncoder.normalizeActionKey(
                                    actionName = step.action,
                                    targetLabel = step.label
                                )
                            }
                            runCatching {
                                app.rlEngine.seedFromTeaching(
                                    packageName = rootPkg,
                                    screenType = "general_ui",
                                    actionKeys = seededActions,
                                    ownPackageName = packageName
                                )
                            }
                            app.stateHolder.pushAnnouncement("Skill saved: $label")
                        }
                    } else {
                        app.stateHolder.pushAnnouncement("Teach Mode stopped (0 steps)")
                    }
                } else {
                    com.example.assistant.TeachingRecorder.start { count ->
                        app.stateHolder.update { it.copy(teachingStepCount = count) }
                    }
                    app.stateHolder.update { it.copy(teachingModeActive = true, teachingStepCount = 0) }
                    app.stateHolder.pushAnnouncement("Teach Mode ON — perform task, then tap Stop Teach")
                }
                return
            }
            "__copy_screen__" -> {
                scope.launch(Dispatchers.IO) {
                    val acc = VayuAccessibilityService.instance
                    if (acc == null) {
                        app.stateHolder.pushAnnouncement("Enable Accessibility to copy screen")
                        return@launch
                    }
                    val (ok, txt) = acc.readVisibleScreenTextForCopy()
                    if (!ok) {
                        app.stateHolder.pushAnnouncement(txt)
                        return@launch
                    }
                    val s = cachedSettings
                    val (cOk, cMsg) = app.clipboardManager.writeSafe(
                        text = txt,
                        label = "Vayu Screen",
                        saveToCatalog = s.clipboardCatalogAutoSave,
                        source = "floating_screen_copy"
                    )
                    app.stateHolder.update {
                        it.copy(lastClipboardPreview = if (cOk) app.clipboardManager.previewSafe(70) else it.lastClipboardPreview)
                    }
                    app.stateHolder.pushAnnouncement(cMsg)
                }
                return
            }
            "__paste_clip__" -> {
                scope.launch(Dispatchers.IO) {
                    val acc = VayuAccessibilityService.instance
                    if (acc == null) {
                        app.stateHolder.pushAnnouncement("Enable Accessibility to paste")
                        return@launch
                    }
                    val read = app.clipboardManager.readSafe()
                    if (!read.success) {
                        app.stateHolder.pushAnnouncement(read.message)
                        return@launch
                    }
                    val (_, msg) = acc.pasteClipboardSafely(
                        clipboardText = read.text,
                        allowedOtpApps = cachedSettings.allowedOtpApps,
                        allowExplicitUserOrScreenOtp = false
                    )
                    app.stateHolder.pushAnnouncement(msg)
                }
                return
            }
            "__clear_clip__" -> {
                app.clipboardManager.clear()
                app.stateHolder.update { it.copy(lastClipboardPreview = "") }
                app.stateHolder.pushAnnouncement("Clipboard cleared")
                return
            }
            "__skip_step__" -> {
                agentLoop.skipCurrentStep()
                return
            }
            "__retry_step__" -> {
                val last = app.stateHolder.state.value.currentCommand.ifBlank {
                    app.stateHolder.state.value.recentUserCommands.firstOrNull().orEmpty()
                }
                app.stateHolder.setErrorCard(null)
                if (last.isNotBlank()) runControlCommand(last, keepLiveOpen = liveClient.isLiveConnected())
                return
            }
        }
        if (text.startsWith("__run_skill__:")) {
            val sName = text.removePrefix("__run_skill__:").trim()
            if (sName.isNotBlank()) scope.launch { runSkillByName(sName) }
            return
        }
        if (text.startsWith("__gesture__:")) {
            val spec = text.removePrefix("__gesture__:").trim()
            scope.launch {
                val msg = runManualGestureSpec(spec)
                app.stateHolder.update { it.copy(captionText = msg, statusMessage = msg) }
                app.stateHolder.pushAnnouncement(msg)
            }
            return
        }

        val lower = text.lowercase()
        if (lower == "stop" || lower == "cancel" || lower == "ruko" || lower == "stop everything") {
            val lastActAt = app.rlEngine.getLastActionCompletedAtMs()
            if (lastActAt > 0L && (System.currentTimeMillis() - lastActAt) <= 10_000L) {
                scope.launch(Dispatchers.IO) {
                    runCatching { app.rlEngine.recordImplicitFeedback(undidLastAction = true) }
                }
            }
            stopEverything(droppingService = false)
            return
        }
        val correctedText = app.rlEngine.habitLearner.applyLearnedCorrection(text).trim()
        if (correctedText.isNotBlank() && correctedText != text) {
            app.rlEngine.markFeatureUsed("habit_correction")
        }
        val cmdText = correctedText.ifBlank { text }
        if (lastCorrectedOriginalText.isNotBlank() && cmdText.startsWith("nahi ", ignoreCase = true)) {
            val fixed = cmdText.removePrefix("nahi ").trim()
            if (fixed.length >= 3) {
                app.rlEngine.markFeatureUsed("habit_correction")
                app.rlEngine.habitLearner.recordVoiceCorrection(lastCorrectedOriginalText, fixed)
            }
        }
        lastCorrectedOriginalText = PiiSanitizer.sanitize(text)

        // Phase 9: Tolerant Hindi/Hinglish/English voice triggers for numbered Grid Overlay
        // (without altering the 148-command registry count)
        val gridVoice = GridMath.matchesGridVoiceTrigger(text)
        val confirmGridYes = app.stateHolder.state.value.gridAskPromptActive &&
            lower in setOf("yes", "haan", "ha", "हाँ", "हां", "ok", "dikhao", "दिखाओ", "chalao", "chala do")
        if (gridVoice == true || confirmGridYes) {
            app.stateHolder.update { it.copy(gridOverlayVisible = true, gridAskPromptActive = false, questionPrompt = null) }
            val msg = "Grid on (${cachedSettings.gridColumns}×${cachedSettings.gridRows})"
            app.stateHolder.pushAnnouncement(msg)
            if (!liveClient.isLiveConnected() && !cachedSettings.assistantMuted) voiceController.speak(msg)
            return
        }
        if (gridVoice == false) {
            app.stateHolder.update { it.copy(gridOverlayVisible = false, gridAskPromptActive = false) }
            val msg = "Grid off"
            app.stateHolder.pushAnnouncement(msg)
            if (!liveClient.isLiveConnected() && !cachedSettings.assistantMuted) voiceController.speak(msg)
            return
        }

        val permChange = SafetyPolicy.detectPermissionChangeCommand(text)
        if (permChange != null) {
            scope.launch {
                app.settingsRepository.update { it.copy(permissionLevel = permChange) }
                val readback = "Permission mode changed to ${permChange.label}. Stop, step limit, blocklist, and password protection stay active."
                app.stateHolder.update { it.copy(captionText = readback, statusMessage = "Mode: ${permChange.label}") }
                if (!liveClient.sendToolResultText("Tell the user: $readback")) {
                    voiceController.speak(readback)
                }
            }
            return
        }

        val prefHint = run {
            val intent = com.example.rl.RlStateEncoder.classifyGoalIntent(cmdText)
            val lowCmd = cmdText.lowercase()
            if (lowCmd.contains("my music") || lowCmd.contains("my video") || lowCmd.contains("mera app") || lowCmd.contains("my app")) {
                app.rlEngine.markFeatureUsed("preferred_app")
                app.rlEngine.habitLearner.preferredAppForIntent(intent)?.let { pkg -> " [preferred_app=$pkg]" }.orEmpty()
            } else ""
        }
        val finalCmd = cmdText + prefHint
        app.stateHolder.recordUserCommand(PiiSanitizer.sanitize(cmdText))

        if (liveClient.isLiveConnected()) {
            scope.launch(Dispatchers.IO) {
                val curPkg = VayuAccessibilityService.instance?.readScreenSnapshot()?.packageName.orEmpty()
                if (curPkg != lastContextPackage) {
                    sendLiveScreenContextSnapshot(reason = "before_prompt", pushFrameToo = true)
                }
            }
            liveClient.sendTextPrompt(finalCmd)
        } else {
            runControlCommand(finalCmd, keepLiveOpen = false)
        }
    }

    private fun runControlCommand(command: String, keepLiveOpen: Boolean) {
        val shortcut = GestureShortcutRegistry.match(command)
        if (shortcut != null) {
            scope.launch {
                val msg = executeGestureShortcut(shortcut)
                app.stateHolder.update { it.copy(captionText = msg, statusMessage = msg) }
                logEvent("INFO", "SHORTCUT", "Executed '$command' -> $msg")
            }
            return
        }
        val previousJob = activeTaskJob
        activeTaskJob = scope.launch {
            agentLoop.cancelAll()
            previousJob?.cancelAndJoin()
            if (!keepLiveOpen && !liveClient.isLiveConnected()) {
                app.stateHolder.update { it.copy(mode = AgentMode.CONTROL) }
            }
            agentLoop.runCommand(this, command)
        }
    }

    private suspend fun executeGestureShortcut(match: GestureShortcutMatch): String {
        val acc = VayuAccessibilityService.instance
        return when (match) {
            is GestureShortcutMatch.ChangeVoice -> switchVoiceByQuery(match.query)
            is GestureShortcutMatch.RepeatLast -> {
                val last = app.stateHolder.state.value.currentCommand.ifBlank {
                    app.stateHolder.state.value.recentUserCommands.firstOrNull().orEmpty()
                }.trim()
                if (last.isBlank()) {
                    GenderedHindiConstants.phraseByKey("no_last_command", cachedSettings.voiceName, cachedSettings.unknownVoiceGenderOverrides)
                        .ifBlank { "Pichla command nahi mila." }
                } else {
                    runControlCommand(last, keepLiveOpen = liveClient.isLiveConnected())
                    "Repeating: $last"
                }
            }
            is GestureShortcutMatch.WhatDidISay -> {
                val last = app.stateHolder.state.value.recentUserCommands.firstOrNull()
                    ?: app.stateHolder.state.value.currentCommand.trim()
                if (last.isBlank()) "Abhi tak koi command nahi mila." else "Aapne kaha tha: $last"
            }
            is GestureShortcutMatch.Scroll -> if (acc?.scrollDirection(match.direction, match.distance) == true) "Scrolled ${match.direction} (${match.distance})" else "Scroll failed"
            is GestureShortcutMatch.ScrollToTop -> if (acc?.scrollToTop() == true) "Scrolled to top" else "Already at top or failed"
            is GestureShortcutMatch.ScrollToBottom -> if (acc?.scrollDirection("down", "full") == true) "Scrolled down" else "Scroll failed"
            is GestureShortcutMatch.Zoom -> if (acc?.pinchNormalized(0.5f, 0.5f, match.zoomIn, scale = match.scale) == true) "Zoomed ${if (match.zoomIn) "in" else "out"}" else "Zoom failed"
            is GestureShortcutMatch.DoubleTapCenter -> if (acc?.doubleTapNormalized(0.5f, 0.5f) == true) "Double tapped center" else "Double tap failed"
            is GestureShortcutMatch.LongPressCenter -> if (acc?.longPressNormalized(0.5f, 0.5f) == true) "Long pressed center" else "Long press failed"
            is GestureShortcutMatch.Swipe -> if (acc?.directionalSwipe(match.direction, 0.52f)?.completed == true) "Swiped ${match.direction}" else "Swipe failed"
            is GestureShortcutMatch.Fling -> if (acc?.fling(match.direction)?.completed == true) "Flung ${match.direction}" else "Fling failed"
            is GestureShortcutMatch.EdgeSwipe -> if (acc?.edgeSwipe(match.edge)?.completed == true) "Edge swiped ${match.edge}" else "Edge swipe failed"
            is GestureShortcutMatch.ScaleLast -> {
                val last = app.stateHolder.state.value.lastGestureRecord ?: return "No previous gesture"
                val newDist = GridMath.scaleLastDistance(if (last.distanceNorm > 0f) last.distanceNorm else 0.35f, match.factor)
                val ok = acc?.directionalSwipe(last.direction ?: "down", newDist)?.completed == true
                if (ok) "Repeated scaled (${(newDist * 100).toInt()}%)" else "Scale failed"
            }
            is GestureShortcutMatch.UndoLast -> {
                val last = app.stateHolder.state.value.lastGestureRecord ?: return "No previous gesture"
                val opp = GridMath.oppositeDirection(last.direction)
                val ok = acc?.directionalSwipe(opp, last.distanceNorm.coerceIn(0.1f, 0.9f))?.completed == true
                if (ok) "Undid last gesture ($opp)" else "Undo failed"
            }
        }
    }

    private suspend fun runSkillByName(skillName: String): String {
        val allSkills = app.memoryStore.skillsFlow?.first() ?: emptyList()
        val match = allSkills.firstOrNull { it.name.equals(skillName, ignoreCase = true) }
            ?: allSkills.firstOrNull { it.name.contains(skillName, ignoreCase = true) }
        if (match == null) {
            val msg = "Skill '$skillName' nahi mili."
            app.stateHolder.pushAnnouncement(msg)
            return msg
        }
        val acc = VayuAccessibilityService.instance
        if (acc == null) {
            val msg = "Enable Accessibility to run skill '${match.name}'."
            app.stateHolder.pushAnnouncement(msg)
            return msg
        }
        val steps = com.example.assistant.TeachingRecorder.fromStepsJson(match.stepsJson)
        val res = com.example.assistant.TeachingRecorder.replaySteps(
            stepList = steps,
            speedMultiplier = cachedSettings.skillReplaySpeed,
            onAskSecret = { prompt -> app.stateHolder.pushAnnouncement(prompt) }
        ) { step, speed ->
            val dur = (step.durationMs.coerceAtLeast(180L) / speed).toLong().coerceIn(60L, 8000L)
            when (step.action) {
                "open_app" -> acc.launchAppByName(step.packageName.ifBlank { step.label })
                "tap_text" -> {
                    val snap = acc.readScreenSnapshot()
                    val byText = if (step.label.isNotBlank()) acc.tapByText(step.label, snap).success else false
                    val ok = byText || acc.tapNormalized(step.x, step.y, snap).success
                    ok to if (ok) "Tapped ${step.label}" else "Tap failed"
                }
                "tap" -> {
                    val snap = acc.readScreenSnapshot()
                    val r = acc.tapNormalized(step.x, step.y, snap)
                    r.success to (if (r.success) "Tapped" else "Tap failed")
                }
                "long_press" -> {
                    val ok = acc.longPressNormalized(step.x, step.y, dur)
                    ok to if (ok) "Long pressed" else "Long press failed"
                }
                "swipe" -> {
                    val ex = step.endX ?: step.x
                    val ey = step.endY ?: (step.y - 0.3f).coerceIn(0.05f, 0.95f)
                    val out = acc.swipeNormalizedWithOutcome(step.x, step.y, ex, ey, dur)
                    out.completed to out.screenChange.ifBlank { if (out.completed) "Swiped" else "Swipe failed" }
                }
                "scroll" -> {
                    val ok = acc.scrollDirection(step.direction.ifBlank { "down" }, "medium", if (step.distance > 0f) step.distance else null)
                    ok to if (ok) "Scrolled ${step.direction}" else "Scroll failed"
                }
                "pinch" -> {
                    val ok = acc.pinchNormalized(step.x, step.y, step.scale >= 1f, step.angle, step.scale, dur)
                    ok to if (ok) "Pinched" else "Pinch failed"
                }
                "back" -> {
                    val ok = acc.performGlobal("back")
                    ok to if (ok) "Back" else "Back failed"
                }
                else -> true to "Skipped ${step.action}"
            }
        }
        app.stateHolder.pushAnnouncement(res.message)
        return res.message
    }

    private suspend fun runManualGestureSpec(spec: String): String {
        val acc = VayuAccessibilityService.instance ?: return "Accessibility not connected"
        val parts = spec.split("|")
        val kind = parts.getOrNull(0).orEmpty().lowercase()
        val dist = parts.getOrNull(1)?.toFloatOrNull()?.coerceIn(0.05f, 0.9f) ?: 0.38f
        val dur = parts.getOrNull(2)?.toLongOrNull()?.coerceIn(60L, 5000L) ?: 360L
        return when (kind) {
            "tap" -> {
                val snap = acc.readScreenSnapshot()
                if (acc.tapNormalized(0.5f, 0.5f, snap).success) "Tapped center" else "Tap failed"
            }
            "double_tap" -> if (acc.doubleTapNormalized(0.5f, 0.5f)) "Double tapped" else "Double tap failed"
            "long_press" -> if (acc.longPressNormalized(0.5f, 0.5f, dur.coerceAtLeast(350L))) "Long pressed (${dur}ms)" else "Long press failed"
            "swipe_up" -> if (acc.directionalSwipe("up", dist, durationMs = dur).completed) "Swiped up" else "Swipe failed"
            "swipe_down" -> if (acc.directionalSwipe("down", dist, durationMs = dur).completed) "Swiped down" else "Swipe failed"
            "swipe_left" -> if (acc.directionalSwipe("left", dist, durationMs = dur).completed) "Swiped left" else "Swipe failed"
            "swipe_right" -> if (acc.directionalSwipe("right", dist, durationMs = dur).completed) "Swiped right" else "Swipe failed"
            "scroll_down" -> if (acc.scrollDirection("down", "medium", dist)) "Scrolled down" else "Scroll failed"
            "fling_down" -> if (acc.fling("down").completed) "Flung down" else "Fling failed"
            "edge_left" -> if (acc.edgeSwipe("left").completed) "Edge swipe left" else "Edge swipe failed"
            "pinch_in" -> if (acc.pinchNormalized(0.5f, 0.5f, false, scale = dist.coerceIn(0.4f, 1.5f), durationMs = dur)) "Pinched in" else "Pinch failed"
            "pinch_out" -> if (acc.pinchNormalized(0.5f, 0.5f, true, scale = dist.coerceIn(0.4f, 1.5f), durationMs = dur)) "Pinched out" else "Pinch failed"
            "circle" -> if (acc.drawCircle(0.5f, 0.5f, dist.coerceIn(0.08f, 0.35f), dur.coerceAtLeast(450L)).completed) "Drew circle" else "Circle failed"
            "two_finger_scroll" -> if (acc.twoFingerScroll("down", dist).completed) "2-finger scroll" else "2-finger scroll failed"
            "three_finger_swipe" -> if (acc.threeFingerSwipe("down").completed) "3-finger swipe" else "3-finger swipe failed"
            "rotate" -> if (acc.rotateGesture(0.5f, 0.5f, 90f, true).completed) "Rotated 90°" else "Rotate failed"
            "scale_last" -> executeGestureShortcut(GestureShortcutMatch.ScaleLast(1.5f))
            "undo_last" -> executeGestureShortcut(GestureShortcutMatch.UndoLast())
            else -> "Unknown gesture: $kind"
        }
    }

    private suspend fun switchVoiceByQuery(query: String): String {
        val resolvedName = VoiceCatalog.resolveVoiceRequest(query)
            ?: return "Voice '$query' catalog mein nahi mili. Options: Puck, Kore, Zephyr, Charon, Aoede, Fenrir."
        val profile = VoiceCatalog.profileFor(resolvedName, cachedSettings.unknownVoiceGenderOverrides)
        app.settingsRepository.update { it.copy(voiceName = profile.voiceName) }
        cachedSettings = cachedSettings.copy(voiceName = profile.voiceName)
        if (liveClient.isLiveConnected()) {
            // Reconnect cleanly so new prebuiltVoiceConfig.voiceName + matching gender style take effect
            runCatching { liveClient.stop() }
            delay(250L)
            startUnifiedLiveSession(isUserInitiated = true)
        }
        return GenderedHindiConstants.gForVoice(
            voiceName = profile.voiceName,
            maleForm = "Awaaz ${profile.displayName} par set hai — main taiyaar hoon.",
            femaleForm = "Awaaz ${profile.displayName} par set hai — main taiyaar hoon.",
            neutralForm = "Voice changed to ${profile.displayName}.",
            overrides = cachedSettings.unknownVoiceGenderOverrides
        )
    }

    private fun notifyUnavailableFrameRateLimited(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastUnavailableFrameNoteAtMs >= 4_000L) {
            lastUnavailableFrameNoteAtMs = now
            liveClient.sendContextNote(message)
        }
    }

    private suspend fun sendLiveScreenContextSnapshot(reason: String, pushFrameToo: Boolean = true) {
        if (!liveClient.isLiveConnected()) return
        val acc = VayuAccessibilityService.instance
        if (acc == null) {
            notifyUnavailableFrameRateLimited("screen frame unavailable (accessibility not connected), do not describe the screen from memory, call read_screen")
            return
        }
        val snap = acc.readScreenSnapshot()
        lastContextPackage = snap.packageName
        if (snap.isBlockedApp) {
            lastSentLiveTreeSignature = snap.treeSignature
            liveClient.sendContextNote("screen is protected (${snap.packageName}); do not describe the screen from memory")
            return
        }

        val now = System.currentTimeMillis()
        val treeChanged = snap.treeSignature != lastSentLiveTreeSignature
        val isForcedReason = reason == "session_start" || reason == "app_switched" || reason == "user_turn"
        if (!pushFrameToo && !isForcedReason) {
            if (!treeChanged) return
            if (pendingLiveContextSinceMs == 0L) pendingLiveContextSinceMs = now
            val sinceLast = now - lastSentLiveContextAtMs
            val waitingFor = now - pendingLiveContextSinceMs
            if (sinceLast < 700L && waitingFor < 2000L) return
        }

        var frameMeta = "frame=none"
        if (pushFrameToo) {
            val maxPx = liveFrameMaxPxOverride ?: cachedSettings.maxScreenshotPx.coerceAtMost(1024)
            val quality = liveFrameQualityOverride ?: cachedSettings.screenshotQuality.coerceAtMost(60)
            val captured = app.screenCaptureManager.captureLiveJpeg(
                maxLongSidePx = maxPx,
                jpegQuality = quality,
                forceFresh = true,
                treeSignature = snap.treeSignature
            )
            val bytes = captured.jpegBytes
            if (bytes != null && !captured.isBlackFrame) {
                lastLiveCaptureWidth = captured.width
                lastLiveCaptureHeight = captured.height
                lastLiveCaptureSource = captured.source
                app.stateHolder.update {
                    it.copy(
                        lastGoodFrameTimestampMs = captured.timestampMs,
                        lastGoodFrameSource = captured.source
                    )
                }
                liveClient.pushImmediateFrame(bytes)
                frameMeta = "frame=fresh src=${captured.source} ts=${captured.timestampMs}"
            } else {
                notifyUnavailableFrameRateLimited("screen frame unavailable, do not describe the screen from memory, call read_screen")
                frameMeta = "frame=unavailable"
            }
        }

        if (treeChanged || isForcedReason || pushFrameToo) {
            lastSentLiveTreeSignature = snap.treeSignature
            lastSentLiveContextAtMs = now
            pendingLiveContextSinceMs = 0L
            val fullText = PiiSanitizer.sanitizeForLivePrompt(snap.toCompactPromptText())
            val rlHintLine = if (cachedSettings.rlLearningEnabled && snap.packageName.isNotBlank()) {
                val goalForHint = lastLiveSpokenGoal.ifBlank { "live" }
                val liveRlState = com.example.rl.RlStateEncoder.encodeState(
                    snapshot = snap,
                    goal = goalForHint,
                    keyboardOpen = acc.isKeyboardOpen(),
                    consecutiveStuck = 0
                )
                val targetScreen = com.example.rl.RlStateEncoder.inferTargetScreenType(liveRlState.goalIntent)
                val policyHint = runCatching {
                    app.rlEngine.formatPolicyHintForPrompt(liveRlState, snap.elements, targetScreenType = targetScreen)
                }.getOrDefault("")
                val likely = app.rlEngine.rankElementsForPrompt(snap.elements, liveRlState.goalIntent, limit = 5)
                val likelyLine = if (likely.isNotEmpty()) {
                    "LIKELY ELEMENTS: ${likely.joinToString(", ") { "${it.label}(${"%.2f".format(it.score)})" }}"
                } else ""
                listOf(policyHint, likelyLine).filter { it.isNotBlank() }.joinToString("\n")
            } else ""
            val header = buildString {
                append("reason=$reason pkg=${snap.packageName} snapshot=${snap.snapshotId} keyboard_open=${acc.isKeyboardOpen()} $frameMeta")
                if (rlHintLine.isNotBlank()) {
                    append("\n")
                    append(rlHintLine)
                }
            }
            val chunkSize = 3000
            if (fullText.length <= chunkSize) {
                liveClient.sendContextNote("$header\n$fullText")
            } else {
                val chunks = fullText.chunked(chunkSize)
                chunks.forEachIndexed { i, chunk ->
                    val prefix = if (i == 0) "$header [part ${i + 1}/${chunks.size}]\n" else "[part ${i + 1}/${chunks.size} snapshot=${snap.snapshotId}]\n"
                    liveClient.sendContextNote(prefix + chunk)
                }
            }
        }
    }

    private fun buildLiveFrameProvider(): suspend () -> ByteArray? {
        return {
            val acc = VayuAccessibilityService.instance
            val blocked = acc?.isForegroundPackageBlocked() == true
            if (blocked) {
                app.stateHolder.update {
                    it.copy(
                        screenSharePausedForSafety = true,
                        captionText = "Screen sharing paused for this app"
                    )
                }
                notifyUnavailableFrameRateLimited("screen is protected; do not describe the screen from memory")
                null
            } else {
                if (app.stateHolder.state.value.screenSharePausedForSafety) {
                    app.stateHolder.update { it.copy(screenSharePausedForSafety = false) }
                }
                val fgPkg = acc?.getForegroundPackage().orEmpty()
                if (fgPkg.isNotBlank() && fgPkg != lastContextPackage) {
                    sendLiveScreenContextSnapshot(reason = "app_switched", pushFrameToo = false)
                }
                val maxPx = liveFrameMaxPxOverride ?: cachedSettings.maxScreenshotPx.coerceAtMost(1024)
                val quality = liveFrameQualityOverride ?: cachedSettings.screenshotQuality.coerceAtMost(60)
                val captured = app.screenCaptureManager.captureLiveJpeg(
                    maxLongSidePx = maxPx,
                    jpegQuality = quality,
                    forceFresh = activeTaskJob?.isActive == true
                )
                val bytes = captured.jpegBytes
                if (bytes != null && !captured.isBlackFrame) {
                    lastLiveCaptureWidth = captured.width
                    lastLiveCaptureHeight = captured.height
                    lastLiveCaptureSource = captured.source
                    app.stateHolder.update {
                        it.copy(
                            lastGoodFrameTimestampMs = captured.timestampMs,
                            lastGoodFrameSource = captured.source
                        )
                    }
                    val snap = acc?.readScreenSnapshot()
                    if (snap != null && !snap.isBlockedApp && snap.elements.isNotEmpty()) {
                        com.example.tools.LocalVisionTools.annotateWithNumberedBoxes(bytes, snap, maxBoxes = 60, jpegQuality = 65)
                    } else {
                        bytes
                    }
                } else {
                    if (captured.isSecureScreen) {
                        notifyUnavailableFrameRateLimited(
                            captured.statusNote.ifBlank { "screen is protected (FLAG_SECURE); tell user honestly and rely on UI tree only" }
                        )
                    } else if (!captured.unchangedFromPrevious) {
                        notifyUnavailableFrameRateLimited("screen frame unavailable, do not describe the screen from memory, call read_screen")
                    }
                    null
                }
            }
        }
    }

    private fun pickNextLiveCandidate(settings: AgentSettings, excludeScopes: Set<String>): KeyCandidate? {
        val pinned = settings.pinnedLiveModel.trim()
        val autoSwitch = settings.autoFailoverEnabled
        val buffer = settings.preemptiveLimitBuffer
        val only3 = settings.gemini3OnlyEnabled

        if (pinned.isNotBlank() && !autoSwitch) {
            val pin = app.keyManager.findPinnedCandidate(pinned, liveOnly = true, role = KeyRole.VOICE)
            return if (pin != null && pin.quotaScopeKey !in excludeScopes) pin else null
        }

        val candidates = app.keyManager.getCandidates(
            requireVision = true,
            preferredTier = ModelTier.LIVE,
            pinnedModel = pinned,
            excludeScopes = excludeScopes,
            liveOnly = true,
            role = KeyRole.VOICE,
            preemptiveBuffer = buffer,
            preferGemini3Only = only3
        )
        if (pinned.isNotBlank() &&
            candidates.none { it.model.modelId.equals(pinned, ignoreCase = true) }
        ) {
            val synthetic = app.keyManager.findPinnedCandidate(pinned, liveOnly = true, role = KeyRole.VOICE)
            if (synthetic != null &&
                synthetic.quotaScopeKey !in excludeScopes &&
                !app.keyManager.isNearLimit(synthetic, buffer)
            ) {
                return synthetic
            }
        }
        return candidates.firstOrNull()
    }

    /**
     * Switches Live model proactively on a clean turn boundary when remaining quota drops
     * into the user's buffer (default 10), keeping the sessionResumption handle so voice
     * conversation continues without interruption.
     */
    private suspend fun maybePreemptivelySwitchLive() = liveMutex.withLock {
        if (!liveUserStarted || !cachedSettings.autoFailoverEnabled) return@withLock
        val current = currentLiveCandidate ?: return@withLock
        val buffer = cachedSettings.preemptiveLimitBuffer
        if (!app.keyManager.isNearLimit(current, buffer)) return@withLock
        val remaining = app.keyManager.remainingEstimate(current)
        val next = pickNextLiveCandidate(cachedSettings, setOf(current.quotaScopeKey)) ?: return@withLock
        if (app.keyManager.isNearLimit(next, buffer)) return@withLock

        logEvent(
            "INFO",
            "LIVE",
            "Proactive Live switch before limit: ${current.model.modelId} ($remaining left) -> ${next.model.modelId}"
        )
        refreshAssistantContextCache(fromModel = current.model.modelId, toModel = next.model.modelId)
        currentLiveCandidate = next
        triedLiveScopes.add(next.quotaScopeKey)
        app.stateHolder.update {
            it.copy(captionText = "Limit near, seamlessly switching to ${next.model.modelId}")
        }
        launchLiveCandidate(
            candidate = next,
            apiVersionOverride = null,
            minimalSetup = false,
            preserveResumptionHandle = true
        )
    }

    private suspend fun startUnifiedLiveSession(isUserInitiated: Boolean = true) = liveMutex.withLock {
        if (!hasRecordAudioPermission()) {
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    status = AgentStatus.ERROR,
                    statusMessage = "Grant microphone permission to start voice"
                )
            }
            return@withLock
        }
        if (!app.keyManager.hasConfiguredKeys()) {
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    status = AgentStatus.ERROR,
                    statusMessage = "Add a Gemini API key in Keys first"
                )
            }
            return@withLock
        }

        // Strict FGS check: MUST hold microphone type BEFORE launching AudioRecord inside GeminiLiveClient
        liveUserStarted = true
        val micFgsOk = ensureForegroundType(
            includeMic = true,
            includeProjection = app.screenCaptureManager.hasMediaProjection()
        )
        if (!micFgsOk) {
            liveUserStarted = false
            val err = "Could not start microphone service. Open the Vayu app once and try again"
            logEvent("ERROR", "FGS", err)
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    status = AgentStatus.ERROR,
                    statusMessage = err
                )
            }
            return@withLock
        }

        voiceController.stopListening()
        voiceController.stopSpeaking()

        if (isUserInitiated) {
            triedLiveScopes.clear()
            triedMicSilentRestart = false
            triedMinimalSetup = false
            triedV1Alpha = false
            liveOverloadedRetries = 0
            liveSessionAttemptsThisRun = 0
            liveFrameMaxPxOverride = null
            liveFrameQualityOverride = null
            waitingForNetwork = false
            liveCircuitBreaker.reset()
        }

        val settings = app.settingsRepository.settingsFlow.first()
        cachedSettings = settings

        val liveCandidate = pickNextLiveCandidate(settings, triedLiveScopes)
        if (liveCandidate == null) {
            liveUserStarted = false
            val msg = if (!settings.autoFailoverEnabled && settings.pinnedLiveModel.isNotBlank()) {
                "Pinned Live model ${settings.pinnedLiveModel} unavailable (auto-switch is off)"
            } else {
                "No Gemini Live model available. Tap Test All in Keys."
            }
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    status = AgentStatus.ERROR,
                    statusMessage = msg
                )
            }
            return@withLock
        }

        val pinned = settings.pinnedLiveModel.trim()
        val fallbackCaption = if (pinned.isNotBlank() &&
            !liveCandidate.model.modelId.equals(pinned, ignoreCase = true)
        ) {
            "Pinned model unavailable, using ${liveCandidate.model.modelId}"
        } else {
            ""
        }

        currentLiveCandidate = liveCandidate
        triedLiveScopes.add(liveCandidate.quotaScopeKey)
        liveSessionAttemptsThisRun++

        app.stateHolder.update {
            it.copy(
                mode = AgentMode.LIVE,
                liveConnecting = true,
                status = AgentStatus.LISTENING,
                statusMessage = "Connecting...",
                captionText = if (fallbackCaption.isNotBlank()) fallbackCaption else it.captionText,
                screenSharePausedForSafety = false
            )
        }

        liveTransitionJob?.cancelAndJoin()
        liveTransitionJob = scope.launch {
            launchLiveCandidate(
                candidate = liveCandidate,
                apiVersionOverride = if (triedV1Alpha) "v1alpha" else null,
                minimalSetup = triedMinimalSetup,
                preserveResumptionHandle = true
            )
        }
    }

    private fun launchLiveCandidate(
        candidate: KeyCandidate,
        apiVersionOverride: String?,
        minimalSetup: Boolean,
        preserveResumptionHandle: Boolean
    ) {
        val sendFrames = cachedSettings.liveSendsScreenFrames
        scope.launch(Dispatchers.IO) {
            refreshAssistantContextCache(fromModel = null, toModel = candidate.model.modelId)
            liveClient.start(
                scope = scope,
                candidate = candidate,
                captureFrameProvider = buildLiveFrameProvider(),
                screenCaptureEnabled = {
                    liveClient.isLiveConnected() &&
                        cachedSettings.liveScreenCaptureEnabled &&
                        cachedSettings.liveSendsScreenFrames
                },
                apiVersionOverride = apiVersionOverride,
                minimalSetup = minimalSetup,
                preserveResumptionHandle = preserveResumptionHandle,
                sendScreenFrames = sendFrames
            )
        }
    }

    private suspend fun refreshAssistantContextCache(fromModel: String?, toModel: String) {
        val notes = runCatching { app.memoryStore.formatNotesForPrompt(20) }.getOrDefault("")
        val resumeRec = if (cachedSettings.resumeAfterModelSwitch) {
            runCatching { app.memoryStore.loadUnfinishedTask() }.getOrNull()
        } else null
        val resumeText = resumeRec?.toCompactResumeContext(1500).orEmpty()
        if (resumeRec != null && fromModel != null && fromModel != toModel) {
            logEvent(
                "INFO",
                "RESUME",
                "resumed task from memory: model $fromModel to $toModel, step ${resumeRec.currentStepNumber} of ${resumeRec.totalSteps}"
            )
        }
        assistantContextCache = listOf(notes, resumeText).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    private fun buildInstantCallbacks(): InstantCommandCallbacks {
        return InstantCommandCallbacks(
            stopAgent = { stopEverything(droppingService = false) },
            pauseAgent = { agentLoop.pause() },
            resumeAgent = { agentLoop.resume() },
            muteAssistant = { muted ->
                scope.launch {
                    app.settingsRepository.update { it.copy(assistantMuted = muted) }
                    if (muted) {
                        voiceController.stopSpeaking()
                        liveClient.interrupt()
                    }
                }
            },
            readScreenAloud = {
                val snap = VayuAccessibilityService.instance?.readScreenSnapshot()
                val text = if (snap == null) {
                    "Accessibility service not connected"
                } else if (snap.isBlockedApp) {
                    "Screen reading blocked on protected app"
                } else {
                    PiiSanitizer.sanitize(snap.elements.map { it.label }.filter { it.isNotBlank() }.distinct().take(25).joinToString(", "))
                        .ifBlank { "Screen appears empty" }
                }
                if (!cachedSettings.assistantMuted && !liveClient.isLiveConnected()) {
                    voiceController.speak(text)
                }
                text
            },
            summariseScreen = {
                val snap = VayuAccessibilityService.instance?.readScreenSnapshot()
                val text = if (snap == null) {
                    "Accessibility service not connected"
                } else if (snap.isBlockedApp) {
                    "Screen summary blocked on protected app"
                } else {
                    val items = snap.elements.map { it.label }.filter { it.isNotBlank() }.distinct().take(12).joinToString(", ")
                    PiiSanitizer.sanitize("App ${snap.packageName} showing: $items")
                }
                if (!cachedSettings.assistantMuted && !liveClient.isLiveConnected()) {
                    voiceController.speak(text)
                }
                text
            },
            repeatLastAnswer = {
                val ans = app.stateHolder.state.value.lastAssistantAnswer.ifBlank { "No previous answer to repeat" }
                if (!cachedSettings.assistantMuted && !liveClient.isLiveConnected()) {
                    voiceController.speak(ans)
                }
                ans
            },
            editScreenshotWithImageModel = { bmp ->
                val geminiKey = app.keyManager.keysFlow.value.firstOrNull {
                    it.enabled && it.provider == com.example.keys.ProviderType.GEMINI
                }
                if (geminiKey == null) {
                    false to "Add a Gemini API key in Keys screen first"
                } else {
                    val bos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                    val (editedBytes, msg) = app.modelClient.editScreenshotWithImageModel(geminiKey, bos.toByteArray())
                    if (editedBytes != null) {
                        val decoded = android.graphics.BitmapFactory.decodeByteArray(editedBytes, 0, editedBytes.size)
                        if (decoded != null) {
                            val name = InstantCommandRegistry.saveBitmapToDownloads(
                                this, decoded, "vayu_edited_${System.currentTimeMillis()}.png"
                            )
                            decoded.recycle()
                            if (name != null) true to "Saved $name to Downloads"
                            else false to "Edited image could not be saved"
                        } else {
                            false to "Could not decode edited image"
                        }
                    } else {
                        false to msg
                    }
                }
            },
            requestConfirmation = { title, summary ->
                agentLoop.requestExternalConfirmation(title, summary)
            }
        )
    }

    /**
     * Post-action Live tool helper: waits for settle, pushes a fresh full-display frame
     * immediately to Gemini Live, and returns an HONEST JSON result requiring real screen change.
     */
    private suspend fun finishLiveUiTool(
        acc: VayuAccessibilityService,
        before: ScreenSnapshot,
        actionDesc: String,
        gestureOk: Boolean,
        hitLabel: String = "",
        explicitChangeSummary: String = "",
        allowUnchangedSuccess: Boolean = false,
        extra: JSONObject.() -> Unit = {}
    ): JSONObject {
        val (afterSnap, cmp) = acc.settleAndCompare(before)
        if (!afterSnap.isBlockedApp) {
            val maxPx = liveFrameMaxPxOverride ?: cachedSettings.maxScreenshotPx.coerceAtMost(1024)
            val quality = liveFrameQualityOverride ?: cachedSettings.screenshotQuality.coerceAtMost(60)
            val captured = app.screenCaptureManager.captureLiveJpeg(
                maxLongSidePx = maxPx,
                jpegQuality = quality,
                forceFresh = true,
                treeSignature = afterSnap.treeSignature
            )
            if (captured.jpegBytes != null && !captured.isBlackFrame) {
                lastLiveCaptureWidth = captured.width
                lastLiveCaptureHeight = captured.height
                lastLiveCaptureSource = captured.source
                app.stateHolder.update {
                    it.copy(
                        lastGoodFrameTimestampMs = captured.timestampMs,
                        lastGoodFrameSource = captured.source
                    )
                }
                liveClient.pushImmediateFrame(captured.jpegBytes)
            }
        }
        val screenChanged = cmp.changed
        val honestOk = gestureOk && (screenChanged || allowUnchangedSuccess)
        val changeText = explicitChangeSummary.ifBlank { cmp.summary }
        if (cachedSettings.rlLearningEnabled && !before.isBlockedApp && !afterSnap.isBlockedApp) {
            val kbOpen = acc.isKeyboardOpen()
            val liveState = com.example.rl.RlStateEncoder.encodeLiveState(
                packageName = before.packageName,
                elementCount = before.elements.size,
                editableCount = before.elements.count { it.editable },
                checkableCount = before.elements.count { it.checkable },
                keyboardOpen = kbOpen,
                treeSignature = before.treeSignature
            )
            val nextLiveState = com.example.rl.RlStateEncoder.encodeLiveState(
                packageName = afterSnap.packageName,
                elementCount = afterSnap.elements.size,
                editableCount = afterSnap.elements.count { it.editable },
                checkableCount = afterSnap.elements.count { it.checkable },
                keyboardOpen = kbOpen,
                treeSignature = afterSnap.treeSignature
            )
            val actionKey = com.example.rl.RlStateEncoder.normalizeActionKey(
                actionDesc.substringBefore(" ").ifBlank { "live_action" }
            )
            val stateVerified = changeText.contains("state", ignoreCase = true) ||
                changeText.contains("turned ", ignoreCase = true)
            val reward = com.example.rl.RlRewardModel.computeStepReward(
                actionSucceeded = gestureOk,
                screenChanged = screenChanged,
                expectsUiChange = !allowUnchangedSuccess,
                stateTransitionVerified = stateVerified,
                gamma = app.rlEngine.getConfig().gamma,
                weights = app.rlEngine.getRewardWeights()
            )
            runCatching {
                val safeGoal = lastLiveSpokenGoal.ifBlank { PiiSanitizer.sanitize(actionDesc) }.take(120)
                lastLivePackage = before.packageName
                lastLiveActionAtMs = System.currentTimeMillis()
                lastLiveStepSucceeded = honestOk
                lastLiveStepVerified = stateVerified || (honestOk && screenChanged)
                app.rlEngine.startLiveEpisodeIfNeeded(before.packageName, safeGoal, ownPackageName = packageName)
                app.rlEngine.recordStep(
                    state = liveState,
                    actionKey = actionKey,
                    reward = reward.totalReward,
                    nextState = nextLiveState,
                    succeeded = honestOk,
                    terminal = false,
                    ownPackageName = packageName,
                    recordInEpisode = true,
                    rewardBreakdown = reward
                )
                app.rlEngine.tickLiveIdleAndMaybeFinish(30_000L, ownPackageName = packageName)
            }
        }
        val msg = when {
            !gestureOk && explicitChangeSummary.isNotBlank() -> explicitChangeSummary
            !gestureOk -> if (hitLabel.isNotBlank()) hitLabel else "$actionDesc failed"
            !screenChanged && !allowUnchangedSuccess -> "gesture ran, screen did not change"
            else -> "$actionDesc ($changeText)"
        }
        val safeElements = if (afterSnap.isBlockedApp) "" else PiiSanitizer.sanitizeForLivePrompt(afterSnap.toCompactPromptText())
        val topLabels = afterSnap.elements.map { it.label }.filter { it.isNotBlank() }.distinct().take(10)
        lastContextPackage = afterSnap.packageName
        lastSentLiveTreeSignature = afterSnap.treeSignature
        lastSentLiveContextAtMs = System.currentTimeMillis()
        pendingLiveContextSinceMs = 0L
        return JSONObject()
            .put("success", honestOk)
            .put("gesture_ok", gestureOk)
            .put("screen_changed", screenChanged)
            .put("screen_change", changeText)
            .put("foreground_package", afterSnap.packageName)
            .put("snapshot_id", afterSnap.snapshotId)
            .put("element_count", afterSnap.elements.size)
            .put("elements", safeElements)
            .put("top_labels", JSONArray(topLabels))
            .put("keyboard_open", acc.isKeyboardOpen())
            .put("last_good_frame_ms", app.stateHolder.state.value.lastGoodFrameTimestampMs)
            .put("capture_source", lastLiveCaptureSource)
            .put("message", msg)
            .apply(extra)
    }

    private suspend fun rejectIfStaleSnapshot(
        acc: VayuAccessibilityService,
        args: JSONObject?,
        currentSnap: ScreenSnapshot
    ): JSONObject? {
        val reqSnapId = args?.optString("snapshot_id", "")?.trim()?.takeIf { it.isNotEmpty() }
        val reqTreeSig = if (args?.has("tree_signature") == true) args.optInt("tree_signature") else null
        if (com.example.accessibility.ScreenSnapshotHelpers.isSnapshotFresh(reqSnapId, reqTreeSig, currentSnap)) {
            return null
        }
        if (!currentSnap.isBlockedApp) {
            val maxPx = liveFrameMaxPxOverride ?: cachedSettings.maxScreenshotPx.coerceAtMost(1024)
            val quality = liveFrameQualityOverride ?: cachedSettings.screenshotQuality.coerceAtMost(60)
            val captured = app.screenCaptureManager.captureLiveJpeg(
                maxLongSidePx = maxPx,
                jpegQuality = quality,
                forceFresh = true,
                treeSignature = currentSnap.treeSignature
            )
            if (captured.jpegBytes != null && !captured.isBlackFrame) {
                lastLiveCaptureWidth = captured.width
                lastLiveCaptureHeight = captured.height
                lastLiveCaptureSource = captured.source
                liveClient.pushImmediateFrame(captured.jpegBytes)
            }
        }
        val safeElements = if (currentSnap.isBlockedApp) "" else PiiSanitizer.sanitizeForLivePrompt(currentSnap.toCompactPromptText())
        lastSentLiveTreeSignature = currentSnap.treeSignature
        lastSentLiveContextAtMs = System.currentTimeMillis()
        return JSONObject()
            .put("success", false)
            .put("stale_snapshot", true)
            .put("snapshot_id", currentSnap.snapshotId)
            .put("foreground_package", currentSnap.packageName)
            .put("elements", safeElements)
            .put("message", "the screen changed since your last look")
    }

    /**
     * Change 1: Executes direct Live assistant tools in a coroutine with NO second model call,
     * serialized by liveUiToolMutex so sequential commands never collide.
     */
    private suspend fun executeDirectLiveTool(name: String, args: JSONObject?): JSONObject = liveUiToolMutex.withLock {
        val acc = VayuAccessibilityService.instance
        when (name) {
            "tap_element" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val elementKey = args?.optString("element_key", "").orEmpty().trim()
                val label = args?.optString("label", "").orEmpty().trim()
                if (elementKey.isBlank() && label.isBlank()) return@withLock toolErr("Missing label or element_key")
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app: ${before.packageName}")
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val targetPreview = if (elementKey.isNotBlank()) acc.findByStableKey(elementKey, before) else before.elements.firstOrNull { it.label.lowercase().contains(label.lowercase()) }
                val safetyText = targetPreview?.label ?: label.ifBlank { elementKey }
                val isRisky = SafetyPolicy.isRiskyAction("tap", safetyText, safetyText)
                if (SafetyPolicy.requiresConfirmation(cachedSettings.permissionLevel, isRisky)) {
                    val ok = agentLoop.requestExternalConfirmation("Confirm tap", "Tap '$safetyText'?")
                    if (!ok) return@withLock toolErr("Cancelled by user")
                }
                val res = if (elementKey.isNotBlank()) acc.tapByKey(elementKey, before) else acc.tapElement(label)
                app.stateHolder.emitTapRipple(res.normX, res.normY)
                if (res.pixelX > 0f || res.pixelY > 0f) {
                    app.stateHolder.emitDebugTapMarker(res.normX, res.normY, res.pixelX, res.pixelY, res.hitLabel)
                }
                finishLiveUiTool(
                    acc = acc,
                    before = before,
                    actionDesc = "Tapped '${res.hitLabel}'",
                    gestureOk = res.success || res.usedNodeClick,
                    hitLabel = res.hitLabel,
                    explicitChangeSummary = res.screenChange,
                    allowUnchangedSuccess = res.usedNodeClick && res.success
                ) {
                    put("tapped", res.hitLabel)
                    put("used_node_click", res.usedNodeClick)
                    if (res.warning.isNotBlank()) put("warning", res.warning)
                    if (res.candidates.isNotEmpty()) put("candidates", JSONArray(res.candidates))
                }
            }
            "tap_xy" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val x = args?.optDouble("x", -1.0)?.toFloat() ?: -1f
                val y = args?.optDouble("y", -1.0)?.toFloat() ?: -1f
                if (x !in 0f..1f || y !in 0f..1f) return@withLock toolErr("x and y must be between 0.0 and 1.0")
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app: ${before.packageName}")
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val res = acc.tapNormalized(
                    x,
                    y,
                    before,
                    captureWidth = lastLiveCaptureWidth,
                    captureHeight = lastLiveCaptureHeight
                )
                app.stateHolder.emitTapRipple(res.normX, res.normY)
                app.stateHolder.emitDebugTapMarker(res.normX, res.normY, res.pixelX, res.pixelY, res.hitLabel)
                finishLiveUiTool(acc, before, "Tapped ${res.hitLabel}", res.success, res.hitLabel) {
                    put("tapped", res.hitLabel)
                    put("pixel_x", res.pixelX.toInt())
                    put("pixel_y", res.pixelY.toInt())
                }
            }
            "long_press" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val label = args?.optString("label", "").orEmpty().trim()
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app")
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                if (label.isNotBlank()) {
                    val res = acc.longPressElement(label)
                    app.stateHolder.emitTapRipple(res.normX, res.normY, isLongPress = true)
                    finishLiveUiTool(acc, before, "Long-pressed '${res.hitLabel}'", res.success, res.hitLabel) {
                        if (res.candidates.isNotEmpty()) put("candidates", JSONArray(res.candidates))
                    }
                } else {
                    val x = args?.optDouble("x", 0.5)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    val y = args?.optDouble("y", 0.5)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    val ok = acc.longPressNormalized(x, y)
                    app.stateHolder.emitTapRipple(x, y, isLongPress = true)
                    finishLiveUiTool(acc, before, "Long-pressed", ok)
                }
            }
            "double_tap" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app")
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val label = args?.optString("label", "").orEmpty().trim()
                if (label.isNotBlank()) {
                    val res = acc.doubleTapElement(label)
                    app.stateHolder.emitTapRipple(res.normX, res.normY, isDoubleTap = true)
                    finishLiveUiTool(acc, before, "Double-tapped '${res.hitLabel}'", res.success, res.hitLabel)
                } else {
                    val x = args?.optDouble("x", 0.5)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    val y = args?.optDouble("y", 0.5)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    val ok = acc.doubleTapNormalized(x, y)
                    app.stateHolder.emitTapRipple(x, y, isDoubleTap = true)
                    finishLiveUiTool(acc, before, "Double-tapped", ok)
                }
            }
            "hold" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val x = args?.optDouble("x", 0.5)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                val y = args?.optDouble("y", 0.5)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                val dur = args?.optLong("duration_ms", 900L)?.coerceIn(100L, 8000L) ?: 900L
                val ok = acc.holdNormalized(x, y, dur)
                app.stateHolder.emitTapRipple(x, y, isLongPress = true, holdDurationMs = dur)
                finishLiveUiTool(acc, before, "Held for ${dur}ms", ok)
            }
            "hold_and_drag" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val ok = acc.holdAndDragNormalized(
                    startX = args?.optDouble("x", 0.5)?.toFloat() ?: 0.5f,
                    startY = args?.optDouble("y", 0.5)?.toFloat() ?: 0.5f,
                    endX = args?.optDouble("end_x", 0.5)?.toFloat() ?: 0.5f,
                    endY = args?.optDouble("end_y", 0.3)?.toFloat() ?: 0.3f,
                    holdMs = args?.optLong("hold_ms", 450L) ?: 450L,
                    hoverBeforeReleaseMs = args?.optLong("hover_ms", 0L) ?: 0L,
                    targetLabel = args?.optString("target_label", "")?.takeIf { it.isNotBlank() }
                )
                finishLiveUiTool(acc, before, "Hold and drag", ok)
            }
            "pinch" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val zoomIn = args?.optBoolean("zoom_in", true) ?: true
                val cx = args?.optDouble("x", 0.5)?.toFloat() ?: 0.5f
                val cy = args?.optDouble("y", 0.5)?.toFloat() ?: 0.5f
                val angle = args?.optDouble("angle", 0.0)?.toFloat() ?: 0f
                val scale = args?.optDouble("scale", 1.0)?.toFloat() ?: 1.0f
                val rep = args?.optInt("repeat", 1)?.coerceIn(1, 5) ?: 1
                val ok = acc.pinchNormalized(cx, cy, zoomIn, angle, scale, repeat = rep)
                app.stateHolder.recordLastGesture(com.example.core.LastGestureRecord("pinch", cx, cy, cx, cy, zoomIn = zoomIn, scale = scale, angleDegrees = angle))
                finishLiveUiTool(acc, before, "Pinch ${if (zoomIn) "in" else "out"}", ok)
            }
            "fling" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val dir = args?.optString("direction", "down").orEmpty()
                val vel = args?.optString("velocity", "fast").orEmpty()
                val out = acc.fling(dir, vel)
                finishLiveUiTool(acc, before, "Fling $dir", out.completed)
            }
            "edge_swipe" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val edge = args?.optString("edge", "left").orEmpty()
                val len = args?.optDouble("distance", 0.28)?.toFloat() ?: 0.28f
                val out = acc.edgeSwipe(edge, len)
                finishLiveUiTool(acc, before, "Edge swipe $edge", out.completed)
            }
            "draw_shape" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val shape = args?.optString("shape", "circle").orEmpty()
                val cx = args?.optDouble("x", 0.5)?.toFloat() ?: 0.5f
                val cy = args?.optDouble("y", 0.5)?.toFloat() ?: 0.5f
                val r = args?.optDouble("radius", 0.18)?.toFloat() ?: 0.18f
                val out = acc.drawShape(shape, cx, cy, r)
                finishLiveUiTool(acc, before, "Draw $shape", out.completed)
            }
            "rotate" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val deg = args?.optDouble("degrees", 90.0)?.toFloat() ?: 90f
                val cw = args?.optBoolean("clockwise", true) ?: true
                val cx = args?.optDouble("x", 0.5)?.toFloat() ?: 0.5f
                val cy = args?.optDouble("y", 0.5)?.toFloat() ?: 0.5f
                val out = acc.rotateGesture(cx, cy, deg, cw)
                finishLiveUiTool(acc, before, "Rotate ${deg}°", out.completed)
            }
            "two_finger_scroll" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val dir = args?.optString("direction", "down").orEmpty()
                val out = acc.twoFingerScroll(dir)
                finishLiveUiTool(acc, before, "Two-finger scroll $dir", out.completed)
            }
            "two_finger_tap" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val out = acc.twoFingerTap(args?.optDouble("x", 0.5)?.toFloat() ?: 0.5f, args?.optDouble("y", 0.5)?.toFloat() ?: 0.5f)
                finishLiveUiTool(acc, before, "Two-finger tap", out.completed)
            }
            "three_finger_swipe" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val dir = args?.optString("direction", "down").orEmpty()
                val out = acc.threeFingerSwipe(dir)
                finishLiveUiTool(acc, before, "Three-finger swipe $dir", out.completed)
            }
            "set_slider" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val (ok, msg) = acc.setSlider(args?.optString("label", "")?.takeIf { it.isNotBlank() }, (args?.optInt("percent", 50) ?: 50).toFloat())
                finishLiveUiTool(acc, before, msg, ok, msg)
            }
            "grid_show" -> {
                val rawCols = args?.optInt("cols", cachedSettings.gridColumns) ?: cachedSettings.gridColumns
                val rawRows = args?.optInt("rows", cachedSettings.gridRows) ?: cachedSettings.gridRows
                val (cols, rows) = GridMath.normalizeGridDimensions(rawCols, rawRows)
                app.stateHolder.update { it.copy(gridOverlayVisible = true, gridAskPromptActive = false) }
                JSONObject().put("success", true).put("cols", cols).put("rows", rows).put("message", "Grid shown (${cachedSettings.gridColumns}x${cachedSettings.gridRows})")
            }
            "grid_hide" -> {
                app.stateHolder.update { it.copy(gridOverlayVisible = false, gridAskPromptActive = false) }
                JSONObject().put("success", true).put("message", "Grid hidden")
            }
            "tap_grid" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val cell = args?.optInt("cell", -1) ?: -1
                val rawCols = args?.optInt("cols", cachedSettings.gridColumns) ?: cachedSettings.gridColumns
                val rawRows = args?.optInt("rows", cachedSettings.gridRows) ?: cachedSettings.gridRows
                val (cols, rows) = GridMath.normalizeGridDimensions(rawCols, rawRows)
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app: ${before.packageName}")
                val res = acc.tapGridCell(
                    cellNumber = cell,
                    cols = cols,
                    rows = rows,
                    captureWidth = lastLiveCaptureWidth,
                    captureHeight = lastLiveCaptureHeight
                )
                app.stateHolder.emitTapRipple(res.normX, res.normY)
                finishLiveUiTool(acc, before, "Tapped grid cell $cell", res.success, res.hitLabel) {
                    put("cell", cell)
                    put("cols", cols)
                    put("rows", rows)
                }
            }
            "scale_last" -> {
                val factor = args?.optDouble("factor", 1.5)?.toFloat() ?: 1.5f
                val msg = executeGestureShortcut(GestureShortcutMatch.ScaleLast(factor))
                JSONObject().put("success", !msg.contains("No ") && !msg.contains("failed")).put("message", msg)
            }
            "undo_last" -> {
                val msg = executeGestureShortcut(GestureShortcutMatch.UndoLast())
                JSONObject().put("success", !msg.contains("No ") && !msg.contains("failed")).put("message", msg)
            }
            "run_skill" -> {
                val skillName = args?.optString("name", "").orEmpty().trim()
                if (skillName.isBlank()) toolErr("Skill name is empty")
                else {
                    sendBroadcast(Intent(ACTION_RUN_SKILL).setPackage(packageName).putExtra("name", skillName))
                    JSONObject().put("success", true).put("message", "Started skill '$skillName'")
                }
            }
            "change_voice" -> {
                val voiceReq = args?.optString("voice", "").orEmpty().trim()
                val msg = switchVoiceByQuery(voiceReq)
                JSONObject().put("success", !msg.contains("nahi mili")).put("message", msg)
            }
            "swipe", "scroll" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val dir = args?.optString("direction", "down")?.lowercase()?.trim().orEmpty()
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app")
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                scope.launch(Dispatchers.Main.immediate) {
                    val c = GridMath.resolveScrollCoords(dir, "medium")
                    if (c != null) app.stateHolder.emitGesture(c.startX, c.startY, c.endX, c.endY)
                }
                val out = acc.scrollDirectionWithOutcome(dir)
                app.stateHolder.recordLastGesture(com.example.core.LastGestureRecord(name, 0.5f, 0.5f, 0.5f, 0.5f, direction = dir, distanceNorm = 0.52f))
                val honestSummary = out.screenChange.ifBlank {
                    when {
                        out.cancelled -> "gesture cancelled"
                        out.completed -> "scrolled ($dir)"
                        else -> "did not move, probably at the end"
                    }
                }
                finishLiveUiTool(
                    acc = acc,
                    before = before,
                    actionDesc = "${name.replaceFirstChar { it.uppercase() }} $dir",
                    gestureOk = out.completed,
                    explicitChangeSummary = honestSummary
                )
            }
            "type_text" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                if (before.isBlockedApp) return@withLock toolErr("Blocked on protected app")
                rejectIfStaleSnapshot(acc, args, before)?.let { return@withLock it }
                val elementKey = args?.optString("element_key", "").orEmpty().trim()
                if (elementKey.isNotBlank()) {
                    acc.tapByKey(elementKey, before)
                    delay(180L)
                }
                val text = args?.optString("text", "").orEmpty()
                val (ok, msg) = acc.typeIntoFocused(text)
                finishLiveUiTool(acc, before, msg, ok, msg)
            }
            "press_global" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val action = args?.optString("action", "").orEmpty().lowercase().trim()
                val before = acc.readScreenSnapshot()
                val ok = acc.performGlobal(action)
                finishLiveUiTool(acc, before, "Pressed $action", ok)
            }
            "open_app" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val before = acc.readScreenSnapshot()
                val appName = args?.optString("name", "").orEmpty().trim()
                val (ok, msg) = acc.launchAppByName(appName)
                delay(400L)
                finishLiveUiTool(acc, before, msg, ok, msg)
            }
            "read_screen" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val snap = acc.readScreenSnapshot()
                if (snap.isBlockedApp) return@withLock toolErr("Protected app screen: ${snap.packageName}")
                val safeText = PiiSanitizer.sanitizeForLivePrompt(snap.toCompactPromptText())
                val topLabels = snap.elements.map { it.label }.filter { it.isNotBlank() }.distinct().take(10)
                lastContextPackage = snap.packageName
                lastSentLiveTreeSignature = snap.treeSignature
                lastSentLiveContextAtMs = System.currentTimeMillis()
                JSONObject()
                    .put("success", true)
                    .put("timestamp_ms", System.currentTimeMillis())
                    .put("foreground_package", snap.packageName)
                    .put("package", snap.packageName)
                    .put("snapshot_id", snap.snapshotId)
                    .put("top_labels", JSONArray(topLabels))
                    .put("keyboard_open", acc.isKeyboardOpen())
                    .put("last_good_frame_ms", app.stateHolder.state.value.lastGoodFrameTimestampMs)
                    .put("capture_source", lastLiveCaptureSource)
                    .put("element_count", snap.elements.size)
                    .put("elements", safeText)
                    .put("screen", safeText)
                    .put("message", if (snap.elements.isEmpty()) com.example.accessibility.ScreenSnapshotHelpers.EMPTY_ELEMENTS_NOTE else "Read ${snap.elements.size} elements from ${snap.packageName}")
            }
            "read_history" -> {
                if (acc == null) return@withLock toolErr("Accessibility service is not connected")
                val stepsBack = args?.optInt("steps_back", 1)?.coerceIn(0, 9) ?: 1
                val entry = acc.screenHistory.readHistory(stepsBack)
                if (entry == null) {
                    toolErr("No history entry at steps_back=$stepsBack (buffer=${acc.screenHistory.size()})")
                } else {
                    JSONObject()
                        .put("success", true)
                        .put("package", entry.packageName)
                        .put("summary", entry.toCompactSummary(24))
                        .put("message", "History[-$stepsBack]: ${entry.packageName}")
                }
            }
            "remember" -> {
                if (!cachedSettings.memoryLearningEnabled) {
                    return@withLock toolErr("Assistant memory learning is turned off in Settings")
                }
                val key = args?.optString("key", "").orEmpty().trim()
                val value = args?.optString("value", "").orEmpty().trim()
                if (cachedSettings.askBeforeSavingMemory) {
                    val approved = agentLoop.requestExternalConfirmation(
                        "Save note?",
                        "Remember '$key': ${PiiSanitizer.sanitize(value)}?"
                    )
                    if (!approved) return@withLock toolErr("User declined to save note")
                }
                val (ok, msg) = app.memoryStore.saveFact(key, value)
                refreshAssistantContextCache(null, currentLiveCandidate?.model?.modelId.orEmpty())
                JSONObject().put("success", ok).put("message", msg)
            }
            "recall" -> {
                val facts = app.memoryStore.recallFacts()
                val arr = JSONArray()
                facts.forEach { f ->
                    arr.put(JSONObject().put("key", f.key).put("value", f.value))
                }
                JSONObject()
                    .put("success", true)
                    .put("count", facts.size)
                    .put("notes", arr)
                    .put("message", if (facts.isEmpty()) "No saved notes yet" else "Found ${facts.size} saved note(s)")
            }
            "forget" -> {
                val key = args?.optString("key", "").orEmpty().trim()
                val deleted = app.memoryStore.forgetFactByKey(key)
                refreshAssistantContextCache(null, currentLiveCandidate?.model?.modelId.orEmpty())
                JSONObject()
                    .put("success", deleted)
                    .put("message", if (deleted) "Forgot note '$key'" else "No note found with key '$key'")
            }
            "run_instant_command" -> {
                val cmdName = args?.optString("name", "").orEmpty().trim()
                val cmdVal = args?.optString("value", "").orEmpty().trim()
                val combined = if (cmdVal.isNotBlank() && !cmdName.contains(cmdVal, ignoreCase = true)) {
                    "$cmdName $cmdVal"
                } else cmdName
                val match = InstantCommandRegistry.match(
                    rawCommand = combined,
                    disabledIds = cachedSettings.disabledInstantCommandIds,
                    customPhrases = cachedSettings.customInstantPhrases
                ) ?: InstantCommandRegistry.allCommands.firstOrNull {
                    it.id.equals(cmdName, ignoreCase = true) && it.id !in cachedSettings.disabledInstantCommandIds
                }?.let { com.example.core.InstantCommandMatch(it, cmdName, cmdVal.takeIf { v -> v.isNotBlank() }, "id") }
                    ?: return@withLock toolErr("No matching instant command for '$cmdName'")

                val res = InstantCommandRegistry.execute(this, match, buildInstantCallbacks())
                app.memoryStore.log(
                    level = if (res.ok) "INFO" else "WARN",
                    tag = "INSTANT",
                    message = "${match.def.title} (live) -> ${res.message}",
                    modelLabel = "instant",
                    enabled = cachedSettings.debugLoggingEnabled
                )
                JSONObject()
                    .put("success", res.ok)
                    .put("command_id", match.def.id)
                    .put("badge", "instant")
                    .put("message", res.message)
            }
            else -> toolErr("Unknown tool: $name")
        }
    }

    private fun toolErr(message: String): JSONObject =
        JSONObject().put("success", false).put("message", PiiSanitizer.sanitize(message))

    private suspend fun recoverLive(
        kind: ErrorKind,
        reason: String,
        httpCode: Int,
        wsCloseCode: Int,
        earlyAfterSetup: Boolean
    ) = liveMutex.withLock {
        if (!liveUserStarted) return@withLock

        val failed = currentLiveCandidate
        val failedModel = failed?.model?.modelId ?: "unknown"
        val codeDisplay = when {
            wsCloseCode > 0 -> "ws:$wsCloseCode"
            httpCode > 0 -> "http:$httpCode"
            else -> "0"
        }
        val settings = cachedSettings
        val autoSwitch = settings.autoFailoverEnabled

        // Non-fatal / non-reconnectable kinds
        if (kind is ErrorKind.ContentBlocked || kind is ErrorKind.MalformedJson) {
            logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry")
            return@withLock
        }
        if (kind is ErrorKind.MicProblem) {
            val msg = "Microphone busy or blocked. Close other recorders and try again."
            logEvent("ERROR", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: wait network")
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    liveSpeaking = false,
                    status = AgentStatus.ERROR,
                    statusMessage = msg,
                    captionText = msg
                )
            }
            return@withLock
        }

        // Wait for network instead of burning cooldowns
        if (kind is ErrorKind.NoInternet) {
            waitingForNetwork = true
            logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: wait network")
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    liveSpeaking = false,
                    status = AgentStatus.ERROR,
                    statusMessage = "No internet. Waiting for network...",
                    captionText = "Waiting for network..."
                )
            }
            return@withLock
        }

        // Check circuit breaker (max 8 attempts in 60s)
        if (!liveCircuitBreaker.allowNextAttempt()) {
            liveUserStarted = false
            val msg = "Too many Live reconnect attempts. Tap the mic to try again."
            logEvent("ERROR", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: wait network")
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    liveSpeaking = false,
                    status = AgentStatus.ERROR,
                    statusMessage = msg
                )
            }
            return@withLock
        }

        // Ensure microphone FGS type is still active before any reconnect
        if (!ensureForegroundType(includeMic = true, includeProjection = app.screenCaptureManager.hasMediaProjection())) {
            liveUserStarted = false
            val msg = "Could not start microphone service. Open the Vayu app once and try again"
            app.stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = false,
                    status = AgentStatus.ERROR,
                    statusMessage = msg
                )
            }
            return@withLock
        }

        // R9b.1: On goAway, immediately swap onto a ready warm standby socket (make-before-break).
        // Fall back to cold reconnect only when no healthy standby slot exists.
        if (kind is ErrorKind.ServerGoAway && failed != null) {
            val swapStartMs = System.currentTimeMillis()
            val activeHandle = liveClient.getResumptionHandle().orEmpty()
            if (activeHandle.isNotBlank()) app.standbyPool.saveResumptionHandle(activeHandle)
            val warmSlot = app.standbyPool.chooseRecoveryStrategy(
                isGoAway = true,
                isRetryableError = false,
                excludeKeyModel = "${failed.entry.id}|${failed.model.modelId}"
            )
            if (warmSlot != null) {
                val swapLatencyMs = (System.currentTimeMillis() - swapStartMs).coerceAtLeast(1L)
                val nextCand = warmSlot.candidate
                logEvent("INFO", "LIVE", "Live goAway on $failedModel, action: warm_standby_goaway swap_ms=$swapLatencyMs to ${nextCand.model.modelId}")
                currentLiveCandidate = nextCand
                liveOverloadedRetries = 0
                triedMinimalSetup = false
                triedV1Alpha = false
                val compactCtx = app.standbyPool.buildCompactSwapContext(activeTaskSummary = app.stateHolder.state.value.currentCommand)
                app.stateHolder.update {
                    it.copy(
                        liveConnecting = false,
                        liveConnected = true,
                        captionText = "Seamless swap (${swapLatencyMs}ms) → ${nextCand.model.modelId}",
                        statusMessage = "Listening...",
                        lastSwapLatencyMs = swapLatencyMs,
                        lastSwapSource = "warm_standby_goaway"
                    )
                }
                val sendFrames = cachedSettings.liveSendsScreenFrames
                liveClient.attachWarmSocket(
                    scope = scope,
                    slot = warmSlot,
                    captureFrameProvider = buildLiveFrameProvider(),
                    screenCaptureEnabled = {
                        liveClient.isLiveConnected() &&
                            cachedSettings.liveScreenCaptureEnabled &&
                            cachedSettings.liveSendsScreenFrames
                    },
                    sendScreenFrames = sendFrames,
                    initialContextMessage = compactCtx,
                    closeOldAfterFirstMessage = true
                )
                scope.launch(Dispatchers.IO) {
                    runCatching { refreshAssistantContextCache(fromModel = failedModel, toModel = nextCand.model.modelId) }
                }
                return@withLock
            }
            logEvent("INFO", "LIVE", "Live goAway ($codeDisplay) on $failedModel, no standby ready -> cold reconnect")
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                val waitMs = (kind.timeLeftMs - 1_500L).coerceIn(200L, 4_000L)
                delay(waitMs)
                if (liveUserStarted) {
                    launchLiveCandidate(
                        candidate = failed,
                        apiVersionOverride = if (triedV1Alpha) "v1alpha" else null,
                        minimalSetup = triedMinimalSetup,
                        preserveResumptionHandle = true
                    )
                }
            }
            return@withLock
        }

        // FrameTooLarge: shrink Live screenshot dimensions and quality, retry same candidate
        if (kind is ErrorKind.FrameTooLarge && failed != null) {
            liveFrameMaxPxOverride = 512
            liveFrameQualityOverride = 38
            logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry")
            app.stateHolder.update { it.copy(captionText = "Shrinking screen frame & reconnecting...") }
            delay(400L)
            launchLiveCandidate(
                candidate = failed,
                apiVersionOverride = if (triedV1Alpha) "v1alpha" else null,
                minimalSetup = triedMinimalSetup,
                preserveResumptionHandle = true
            )
            return@withLock
        }

        // BadRequest: try minimal setup once, then v1alpha once, then mark unavailable & switch
        if (kind is ErrorKind.BadRequest && failed != null) {
            if (!triedMinimalSetup) {
                triedMinimalSetup = true
                logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry")
                launchLiveCandidate(
                    candidate = failed,
                    apiVersionOverride = null,
                    minimalSetup = true,
                    preserveResumptionHandle = false
                )
                return@withLock
            }
            if (!triedV1Alpha) {
                triedV1Alpha = true
                logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry")
                launchLiveCandidate(
                    candidate = failed,
                    apiVersionOverride = "v1alpha",
                    minimalSetup = true,
                    preserveResumptionHandle = false
                )
                return@withLock
            }
        }

        // R9b.3: Prefer a healthy warm standby slot BEFORE retrying the same failed model.
        val isRetryableKind = kind is ErrorKind.ConnectionDropped ||
            kind is ErrorKind.ServerOverloaded ||
            kind is ErrorKind.Timeout ||
            kind is ErrorKind.SessionEndedEarly
        val hasWarmReady = isRetryableKind && app.standbyPool.stats().readyCount > 0 && failed != null

        // ConnectionDropped: reconnect same candidate with resumption handle once (only if no standby ready)
        if (!hasWarmReady && kind is ErrorKind.ConnectionDropped && failed != null && !earlyAfterSetup && liveOverloadedRetries < 1) {
            liveOverloadedRetries++
            logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry")
            delay(800L)
            launchLiveCandidate(
                candidate = failed,
                apiVersionOverride = if (triedV1Alpha) "v1alpha" else null,
                minimalSetup = triedMinimalSetup,
                preserveResumptionHandle = true
            )
            return@withLock
        }

        // ServerOverloaded: exponential backoff + jitter up to 3 retries on same model (only if no standby ready)
        if (!hasWarmReady && kind is ErrorKind.ServerOverloaded && failed != null && liveOverloadedRetries < 3) {
            val backoff = (1_000L shl liveOverloadedRetries) + Random.nextLong(0L, 350L)
            liveOverloadedRetries++
            logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry")
            delay(backoff)
            launchLiveCandidate(
                candidate = failed,
                apiVersionOverride = if (triedV1Alpha) "v1alpha" else null,
                minimalSetup = triedMinimalSetup,
                preserveResumptionHandle = true
            )
            return@withLock
        }

        // Timeout or SessionEndedEarly: retry same candidate once (only if no standby ready)
        if (!hasWarmReady && (kind is ErrorKind.Timeout || kind is ErrorKind.SessionEndedEarly) &&
            failed != null &&
            liveOverloadedRetries < 1
        ) {
            liveOverloadedRetries++
            logEvent("WARN", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: retry (preserve handle)")
            delay(450L)
            launchLiveCandidate(
                candidate = failed,
                apiVersionOverride = if (triedV1Alpha) "v1alpha" else null,
                minimalSetup = triedMinimalSetup,
                preserveResumptionHandle = true
            )
            return@withLock
        }

        // Otherwise apply cooldown/unavailability and switch candidate immediately via warm standby pool first
        if (failed != null) {
            app.standbyPool.markCooldown(failed)
            app.keyManager.applyErrorCooldown(failed, kind, PiiSanitizer.sanitize(reason))
        }

        if (autoSwitch) {
            val swapStartMs = System.currentTimeMillis()
            val activeHandle = liveClient.getResumptionHandle().orEmpty()
            if (activeHandle.isNotBlank()) app.standbyPool.saveResumptionHandle(activeHandle)

            val warmSlot = app.standbyPool.acquireNextReady(
                excludeKeyModel = failed?.let { "${it.entry.id}|${it.model.modelId}" }
            )
            var nextCandidate = warmSlot?.candidate ?: pickNextLiveCandidate(settings, triedLiveScopes)
            if (nextCandidate == null) {
                if (app.keyManager.areAllCandidatesDailyExhausted(liveOnly = true, role = com.example.keys.KeyRole.VOICE)) {
                    val resetMs = app.keyManager.earliestDailyResetMs(liveOnly = true, role = com.example.keys.KeyRole.VOICE)
                    val resetStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(resetMs))
                    val msg = "All Live keys out for today until $resetStr. Add/enable a key or use text mode."
                    liveUserStarted = false
                    logEvent("WARN", "LIVE", msg)
                    app.stateHolder.update {
                        it.copy(
                            liveConnecting = false,
                            liveConnected = false,
                            liveSpeaking = false,
                            status = AgentStatus.ERROR,
                            statusMessage = msg,
                            captionText = msg
                        )
                    }
                    return@withLock
                }
                // Unlimited switching: if all candidates are cooling down for RPM, wait for earliest expiry and retry.
                val waitMs = app.standbyPool.earliestCooldownExpiryMs().coerceIn(2_000L, 65_000L)
                logEvent("WARN", "LIVE", "All Live models in cooldown — waiting ${waitMs / 1000}s before retrying")
                app.stateHolder.update {
                    it.copy(
                        liveConnecting = true,
                        liveConnected = false,
                        statusMessage = "Models cooling — resuming in ${waitMs / 1000}s"
                    )
                }
                delay(waitMs)
                triedLiveScopes.clear()
                nextCandidate = pickNextLiveCandidate(settings, triedLiveScopes)
            }
            if (nextCandidate != null) {
                val swapLatencyMs = (System.currentTimeMillis() - swapStartMs).coerceAtLeast(1L)
                val swapTag = if (warmSlot != null) "warm_standby" else "cold_switch"
                logEvent(
                    "WARN",
                    "LIVE",
                    "Live error ${kind.label} ($codeDisplay) on $failedModel, action: $swapTag swap_ms=$swapLatencyMs to ${nextCandidate.model.modelId}"
                )
                currentLiveCandidate = nextCandidate
                triedLiveScopes.add(nextCandidate.quotaScopeKey)
                liveSessionAttemptsThisRun++
                liveOverloadedRetries = 0
                triedMinimalSetup = false
                triedV1Alpha = false
                val activeTask = app.stateHolder.state.value.currentCommand
                val compactCtx = app.standbyPool.buildCompactSwapContext(activeTaskSummary = activeTask)

                val pinned = settings.pinnedLiveModel.trim()
                val caption = if (pinned.isNotBlank() &&
                    !nextCandidate.model.modelId.equals(pinned, ignoreCase = true)
                ) {
                    "Pinned unavailable → ${nextCandidate.model.modelId} (${swapLatencyMs}ms)"
                } else {
                    "Switched ($swapTag ${swapLatencyMs}ms) → ${nextCandidate.model.modelId}"
                }
                app.stateHolder.update {
                    it.copy(
                        liveConnecting = warmSlot == null,
                        liveConnected = warmSlot != null,
                        captionText = caption,
                        statusMessage = if (warmSlot != null) "Listening..." else "Switching model...",
                        lastSwapLatencyMs = swapLatencyMs,
                        lastSwapSource = swapTag
                    )
                }
                if (warmSlot != null) {
                    val sendFrames = cachedSettings.liveSendsScreenFrames
                    liveClient.attachWarmSocket(
                        scope = scope,
                        slot = warmSlot,
                        captureFrameProvider = buildLiveFrameProvider(),
                        screenCaptureEnabled = {
                            liveClient.isLiveConnected() &&
                                cachedSettings.liveScreenCaptureEnabled &&
                                cachedSettings.liveSendsScreenFrames
                        },
                        sendScreenFrames = sendFrames,
                        initialContextMessage = compactCtx
                    )
                    // Refresh assistant context cache asynchronously without blocking the warm swap
                    scope.launch(Dispatchers.IO) {
                        runCatching { refreshAssistantContextCache(fromModel = failedModel, toModel = nextCandidate.model.modelId) }
                    }
                } else {
                    launchLiveCandidate(
                        candidate = nextCandidate,
                        apiVersionOverride = null,
                        minimalSetup = false,
                        preserveResumptionHandle = true
                    )
                    if (compactCtx.isNotBlank()) {
                        scope.launch {
                            // Poll briefly instead of hardcoded 700ms blind wait
                            repeat(12) {
                                delay(100L)
                                if (liveClient.isLiveConnected()) {
                                    liveClient.sendToolResultText(compactCtx)
                                    return@launch
                                }
                            }
                        }
                    }
                }
                // Respawn replacement warm standby slot in background
                scope.launch(Dispatchers.IO) {
                    app.standbyPool.setSetupPayloadProvider { modelId ->
                        liveClient.buildSetupJson(modelId, minimalSetup = false)
                    }
                    val cands = app.keyManager.getCandidates(
                        requireVision = true,
                        preferredTier = com.example.keys.ModelTier.LIVE,
                        liveOnly = true,
                        role = com.example.keys.KeyRole.VOICE,
                        preferGemini3Only = true
                    )
                    app.standbyPool.warmUp(scope, cands, "${nextCandidate.entry.id}|${nextCandidate.model.modelId}")
                }
                return@withLock
            }
        }

        liveUserStarted = false
        val cleanReason = PiiSanitizer.sanitize(reason).take(110)
        logEvent("ERROR", "LIVE", "Live error ${kind.label} ($codeDisplay) on $failedModel, action: wait network")
        app.stateHolder.update {
            it.copy(
                liveConnecting = false,
                liveConnected = false,
                liveSpeaking = false,
                screenSharePausedForSafety = false,
                status = AgentStatus.ERROR,
                statusMessage = cleanReason.ifBlank { "Live connection failed" }
            )
        }
    }

    private fun stopEverything(droppingService: Boolean) {
        liveUserStarted = false
        waitingForNetwork = false
        com.example.terminal.TermuxExecutor.cancelAllPending("Stopped by user")
        app.micGuard.endManualSessionOverride()
        stableResetJob?.cancel()
        stableResetJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        voiceController.stopListening()
        voiceController.stopSpeaking()
        val prevTask = activeTaskJob
        val prevLive = liveTransitionJob
        activeTaskJob = null
        liveTransitionJob = null
        liveIdleWatchJob?.cancel()
        liveIdleWatchJob = null
        scope.launch(Dispatchers.IO) {
            runCatching { app.rlEngine.tickLiveIdleAndMaybeFinish(0L, ownPackageName = packageName) }
        }
        agentLoop.cancelAll()
        liveClient.stop()
        VayuAccessibilityService.instance?.clearScreenHistory()
        app.screenCaptureManager.releaseProjection()
        scope.launch {
            prevTask?.cancelAndJoin()
            prevLive?.cancelAndJoin()
        }
        // Keep MICROPHONE FGS type while overlay is visible or assistant is enabled so
        // quick restarts on Android 14+ never lose mic access; only drop on onDestroy.
        val keepMic = !droppingService && shouldKeepMicOnStop()
        ensureForegroundType(
            includeMic = keepMic,
            includeProjection = false,
            allowDropMic = droppingService || !keepMic
        )
        val wasActiveSession = liveClient.isLiveConnected() || activeTaskJob != null
        app.stateHolder.update {
            it.copy(
                status = AgentStatus.IDLE,
                statusMessage = "Ready",
                pendingConfirmation = null,
                planSteps = emptyList(),
                annotations = emptyList(),
                liveConnected = false,
                liveConnecting = false,
                liveSpeaking = false,
                screenSharePausedForSafety = false,
                mediaProjectionReady = false,
                micAmplitude = 0f,
                userSpectrum = emptyList(),
                replySpectrum = emptyList()
            )
        }
        if (wasActiveSession && !droppingService) {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val unlocked = km?.isKeyguardLocked != true
            if (unlocked && cachedSettings.customization.sessionEndPillEnabled && cachedSettings.customization.allAnimations) {
                app.stateHolder.emitSessionEndPill("Session ended")
            }
        }
        if (!droppingService) {
            syncWakeWordState()
        }
    }

    private fun registerNetworkWatcher() {
        val cm = connectivityManager ?: return
        if (networkCallbackRegistered) return
        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkWatcher() {
        if (!networkCallbackRegistered) return
        runCatching {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        }
        networkCallbackRegistered = false
    }

    private fun logEvent(level: String, tag: String, msg: String) {
        scope.launch {
            app.memoryStore.log(level, tag, PiiSanitizer.sanitize(msg), enabled = cachedSettings.debugLoggingEnabled)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(status: AgentStatus, message: String, modelLabel: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AgentForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseOrResume = if (status == AgentStatus.PAUSED) {
            PendingIntent.getService(
                this, 2,
                Intent(this, AgentForegroundService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ) to getString(R.string.notification_action_resume)
        } else {
            PendingIntent.getService(
                this, 2,
                Intent(this, AgentForegroundService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ) to getString(R.string.notification_action_pause)
        }

        val pauseNote = app.micGuard.state.value.notificationPauseText
        val subtitle = buildString {
            if (!pauseNote.isNullOrBlank()) {
                append(pauseNote)
            } else {
                append(message.ifBlank { status.label })
            }
            if (modelLabel.isNotBlank()) append(" • $modelLabel")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_vayu)
            .setContentTitle("Vayu • ${status.label}")
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, pauseOrResume.second, pauseOrResume.first)
            .addAction(0, getString(R.string.notification_action_stop), stopIntent)
            .build()
    }

    private fun syncWakeWordState() {
        if (!::wakeWordEngine.isInitialized || !::liveClient.isInitialized) return
        val shouldListen = cachedSettings.wakeWordEnabled &&
            !liveClient.isLiveConnected() &&
            !liveClient.isLiveConnecting() &&
            !app.micGuard.isPaused()
        if (shouldListen) {
            if (!wakeWordEngine.isRunning()) {
                wakeWordEngine.start()
                app.stateHolder.update { it.copy(wakeWordActive = true) }
            }
        } else {
            if (wakeWordEngine.isRunning()) {
                wakeWordEngine.stop()
                app.stateHolder.update { it.copy(wakeWordActive = false) }
            }
        }
    }

    private fun triggerShortHapticTick() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(26L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(26L)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterNetworkWatcher()
        com.example.terminal.TermuxExecutor.unregisterReceiver()
        stopEverything(droppingService = true)
        if (::wakeWordEngine.isInitialized) wakeWordEngine.stop()
        if (::bluetoothRouter.isInitialized) {
            bluetoothRouter.stopWatchingHeadset()
            bluetoothRouter.release()
        }
        voiceController.destroy()
        app.standbyPool.shutdown()
        app.serviceBridge = null
        callOverlay?.hide()
        stateCollectorJob?.cancel()
        settingsCollectorJob?.cancel()
        micGuardCollectorJob?.cancel()
        scope.cancel()
    }

    private fun maybeTriggerMorningBrief(s: AgentSettings) {
        if (!s.morningBriefEnabled) return
        val cal = java.util.Calendar.getInstance()
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = cal.get(java.util.Calendar.MINUTE)
        val dayKey = com.example.data.MemorySummariser.dayKeyFor(cal.timeInMillis)
        if (s.lastMorningBriefDay == dayKey) return
        if (hour < s.morningBriefHour || (hour == s.morningBriefHour && minute < s.morningBriefMinute)) return
        scope.launch(Dispatchers.IO) {
            val brief = app.reminderScheduler.buildMorningBrief()
            val routines = app.reminderScheduler.buildRoutineSuggestions(3)
            app.reminderScheduler.showMorningBriefNotification(brief)
            app.memoryStore.saveLifeLog("morning_brief", "Morning Brief ($dayKey)", brief)
            app.settingsRepository.update { it.copy(lastMorningBriefDay = dayKey) }
            app.stateHolder.update { it.copy(routineSuggestions = routines) }
            app.stateHolder.pushAnnouncement("Morning brief ready")
            if (liveClient.isLiveConnected()) {
                liveClient.sendToolResultText("Morning brief to read briefly to the user: $brief")
            } else if (!cachedSettings.assistantMuted) {
                voiceController.speak(brief)
            }
        }
    }

    private fun maybeTriggerEveningSummary(s: AgentSettings) {
        if (!s.eveningSummaryEnabled) return
        val cal = java.util.Calendar.getInstance()
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = cal.get(java.util.Calendar.MINUTE)
        val dayKey = com.example.data.MemorySummariser.dayKeyFor(cal.timeInMillis)
        if (s.lastDailySummaryDay == dayKey) return
        if (hour < s.eveningSummaryHour || (hour == s.eveningSummaryHour && minute < s.eveningSummaryMinute)) return
        scope.launch(Dispatchers.IO) {
            val transcripts = app.memoryStore.getTranscriptsForDay(dayKey)
            val reminders = app.memoryStore.getPendingReminders()
            val locationLogs = app.memoryStore.getRecentLifeLogs(60).filter { it.eventType == "location" }
            val walkingCount = locationLogs.count { it.label.contains("Walking", ignoreCase = true) }
            val vehicleCount = locationLogs.count { it.label.contains("Vehicle", ignoreCase = true) }
            val stationaryCount = locationLogs.count { it.label.contains("Stationary", ignoreCase = true) }
            val summaryText = buildString {
                append("Evening Summary ($dayKey): ")
                append("${transcripts.size} voice lines saved")
                if (transcripts.isNotEmpty()) {
                    val sample = transcripts.takeLast(3).joinToString(" | ") { "${it.speaker}: ${it.text.take(60)}" }
                    append(" ($sample)")
                }
                if (locationLogs.isNotEmpty()) {
                    append(". Movement: walking=${walkingCount}, vehicle=${vehicleCount}, stops=${stationaryCount}")
                }
                if (reminders.isNotEmpty()) {
                    append(". Pending reminders: ${reminders.take(4).joinToString(", ") { it.title }}")
                }
            }
            app.memoryStore.saveLifeLog("evening_summary", "Daily Summary ($dayKey)", summaryText)
            app.settingsRepository.update { it.copy(lastDailySummaryDay = dayKey) }
            app.stateHolder.pushAnnouncement("Evening summary ready in Life Log")
        }
    }

    private fun openMainScreen(route: String) {
        app.openScreenRequest = route
        val intent = Intent(this, com.example.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_screen", route)
        }
        runCatching { startActivity(intent) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "vayu_agent_channel"
        const val NOTIF_ID = 4201
        const val ACTION_STOP = "com.example.action.STOP"
        const val ACTION_PAUSE = "com.example.action.PAUSE"
        const val ACTION_RESUME = "com.example.action.RESUME"
        const val ACTION_SKIP_STEP = "com.example.action.SKIP_STEP"
        const val ACTION_RETRY_STEP = "com.example.action.RETRY_STEP"
        const val ACTION_RUN_SKILL = "com.example.action.RUN_SKILL"
        const val ACTION_START_MIC = "com.example.action.START_MIC"
        const val ACTION_START_HANDS_FREE = "com.example.action.START_HANDS_FREE"
        const val ACTION_COMMAND = "com.example.action.COMMAND"
        const val ACTION_START_LIVE = "com.example.action.START_LIVE"
        const val ACTION_SWITCH_CONTROL = "com.example.action.SWITCH_CONTROL"
        const val ACTION_TOGGLE_ASSISTANT = "com.example.action.TOGGLE_ASSISTANT"
        const val ACTION_INTERRUPT_LIVE = "com.example.action.INTERRUPT_LIVE"
        const val ACTION_START_PROJECTION = "com.example.action.START_PROJECTION"
        const val ACTION_CONFIRM_YES = "com.example.action.CONFIRM_YES"
        const val ACTION_CONFIRM_NO = "com.example.action.CONFIRM_NO"
        const val ACTION_SHOW_OVERLAY = "com.example.action.SHOW_OVERLAY"
        const val ACTION_TOGGLE_MUTE = "com.example.action.TOGGLE_MUTE"
        const val EXTRA_COMMAND = "extra_command"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun sendAction(context: Context, action: String, command: String? = null) {
            val intent = Intent(context, AgentForegroundService::class.java).setAction(action)
            if (command != null) intent.putExtra(EXTRA_COMMAND, command)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

interface AgentServiceBridge {
    fun submitCommand(text: String)
    fun startListening(handsFree: Boolean)
    fun stopListening()
    fun pause()
    fun resume()
    fun skipStep()
    fun stopAll()
    fun resolveConfirmation(approved: Boolean)
    fun setMode(mode: AgentMode)
    fun interruptLive()
    fun toggleAssistant()
}
