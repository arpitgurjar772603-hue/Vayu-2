package com.example.ai

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.util.Base64
import com.example.core.AgentStateHolder
import com.example.core.AnnotationShape
import com.example.core.PiiSanitizer
import com.example.core.ScreenAnnotation
import com.example.keys.KeyCandidate
import com.example.voice.ActiveMicRoute
import com.example.voice.BluetoothAudioRouter
import com.example.voice.BluetoothRouteLogic
import com.example.voice.MicInputMode
import com.example.voice.VoiceCatalog
import com.example.voice.VoiceSpectrum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Real-time Gemini Live API WebSocket client with:
 * - Non-deprecated realtimeInput.audio & realtimeInput.video payloads
 * - Mic & frame streaming started ONLY after server sends setupComplete
 * - inputAudioTranscription + outputAudioTranscription ("You: ..." captions & "Heard: ..." logs)
 * - First real audio confirmation log & 3-second silent-mic warning log
 * - AcousticEchoCanceler + silent PCM uplink while model speaks (resumes real audio right after turnComplete/interrupt)
 * - Minimal setup retry support (no transcription/compression/resumption) for BadRequest fallback
 * - goAway, open timeout (10s), early-close (<3s), mic retry x3, and silent-model (20s) watchdog
 * - Strict secret redaction: never logs WebSocket URL or API key
 */
class GeminiLiveClient(
    private val httpClient: OkHttpClient,
    private val stateHolder: AgentStateHolder,
    private val onHandoffCommand: (String) -> Unit,
    private val onLog: (String) -> Unit,
    private val onDirectToolCall: suspend (name: String, args: JSONObject?) -> JSONObject = { name, _ ->
        JSONObject().put("success", false).put("message", "Tool '$name' not wired")
    },
    private val assistantContextProvider: (() -> String)? = null,
    private val isAssistantMuted: () -> Boolean = { false },
    private val onKeyPoint: (String) -> Unit = {},
    private val onSetupComplete: () -> Unit = {},
    private val onGoAway: (timeLeftMs: Long) -> Unit = {},
    private val onMicProblem: (reason: String) -> Unit = {},
    private val onMicSilent: (reason: String) -> Unit = {},
    private val onMicRecovered: () -> Unit = {},
    private val onSilentModel: () -> Unit = {},
    private val onTurnComplete: () -> Unit = {},
    private val audioManager: AudioManager? = null,
    private val bluetoothRouter: BluetoothAudioRouter? = null,
    private val micInputModeProvider: () -> MicInputMode = { MicInputMode.AUTO },
    private val spectrumEnabledProvider: () -> Boolean = { true },
    private val voiceNameProvider: () -> String = { VoiceCatalog.DEFAULT_MALE_VOICE },
    private val unknownVoiceOverridesProvider: () -> Map<String, String> = { emptyMap() },
    private val interruptSensitivityProvider: () -> Float = { 0.65f },
    private val talkBackLengthProvider: () -> String = { "short" },
    private val onTalkBackOutcome: (length: String, interrupted: Boolean) -> Unit = { _, _ -> },
    private val onFinalTranscript: (speaker: String, text: String) -> Unit = { _, _ -> },
    private val onBluetoothHeadsetEvent: (connected: Boolean) -> Unit = {},
    private val isActiveTaskOrSpeechProvider: () -> Boolean = { false },
    private val forceFramesDuringTaskProvider: () -> Boolean = { false },
    private val isPowerSavingProvider: () -> Boolean = { false },
    private val isMicPausedByGuard: () -> Boolean = { false },
    private val onConnectionFailed: (
        reason: String,
        httpCode: Int,
        wsCloseCode: Int,
        throwable: Throwable?,
        earlyAfterSetup: Boolean
    ) -> Unit = { _, _, _, _, _ -> }
) {
    private var webSocket: WebSocket? = null
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var audioTrack: AudioTrack? = null
    private var micJob: Job? = null
    private var frameJob: Job? = null
    private var playbackJob: Job? = null
    private var openTimeoutJob: Job? = null
    private var watchdogJob: Job? = null

    private var sessionScope: CoroutineScope? = null
    private var frameProvider: (suspend () -> ByteArray?)? = null
    private var screenCaptureEnabledFn: (() -> Boolean)? = null

    private var resumptionHandle: String? = null
    private val pendingToolResults = ConcurrentLinkedQueue<String>()
    private val playbackQueue = ConcurrentLinkedQueue<ByteArray>()
    private val audioLock = Any()

    @Volatile private var isConnected = false
    @Volatile private var isConnecting = false
    @Volatile private var setupCompleted = false
    @Volatile private var setupCompleteAtMs = 0L
    @Volatile private var isModelSpeaking = false
    @Volatile private var modelTurnStartedAtMs = 0L
    @Volatile private var echoTailUntilMs = 0L
    @Volatile private var interrupted = false
    @Volatile private var currentApiVersion = "v1beta"
    @Volatile private var smoothedAmp = 0f
    @Volatile private var userRequestedStop = false
    @Volatile private var lastServerMsgAtMs = 0L
    @Volatile private var lastUserSpeechAtMs = 0L
    @Volatile private var userSpokeSinceLastReply = false
    @Volatile private var activeMinimalSetup = false
    @Volatile private var activeSendScreenFrames = true
    @Volatile private var lastSentFrameHash: Long = 0L
    @Volatile private var hasActiveAec = false
    @Volatile private var lastCompletedUserText = ""
    @Volatile private var lastCompletedUserAtMs = 0L
    private val turnEpoch = java.util.concurrent.atomic.AtomicLong(0L)

    private val sampleRateIn = 16000
    private val sampleRateOut = 24000
    private val inputTranscriptBuf = StringBuilder()
    private val outputTranscriptBuf = StringBuilder()

    private val audioSourceChain = listOf(
        MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION",
        MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
        MediaRecorder.AudioSource.MIC to "MIC"
    )
    @Volatile private var preferredAudioSourceIndex = 0
    @Volatile private var micRecoveryNotified = false

    fun isLiveConnected(): Boolean = isConnected && setupCompleted
    fun isLiveConnecting(): Boolean = isConnecting
    fun getResumptionHandle(): String? = resumptionHandle
    fun clearResumptionHandle() {
        resumptionHandle = null
    }

    /**
     * Cleanly restarts only the AudioRecord capture loop without dropping the WebSocket.
     */
    fun restartAudioCapture(forceNextSource: Boolean = false) {
        val sc = sessionScope ?: return
        if (!isConnected || !setupCompleted || userRequestedStop) return
        if (forceNextSource && preferredAudioSourceIndex + 1 < audioSourceChain.size) {
            preferredAudioSourceIndex += 1
        }
        val sourceName = audioSourceChain.getOrElse(preferredAudioSourceIndex) { audioSourceChain.last() }.second
        onLog("Restarting Live audio capture (source: $sourceName)")
        startMicStreaming(sc, startSourceIndex = preferredAudioSourceIndex)
    }

    fun start(
        scope: CoroutineScope,
        candidate: KeyCandidate,
        captureFrameProvider: (suspend () -> ByteArray?)? = null,
        screenCaptureEnabled: (() -> Boolean)? = null,
        apiVersionOverride: String? = null,
        minimalSetup: Boolean = false,
        preserveResumptionHandle: Boolean = true,
        sendScreenFrames: Boolean = false
    ) {
        stopInternal(resetConnecting = false, clearHandle = !preserveResumptionHandle)
        userRequestedStop = false
        sessionScope = scope
        frameProvider = captureFrameProvider
        screenCaptureEnabledFn = screenCaptureEnabled
        activeMinimalSetup = minimalSetup
        activeSendScreenFrames = sendScreenFrames
        setupCompleted = false
        setupCompleteAtMs = 0L
        preferredAudioSourceIndex = pickInitialAudioSourceIndex()
        micRecoveryNotified = false
        inputTranscriptBuf.clear()

        val apiKey = candidate.entry.apiKey
        if (apiKey.isBlank()) {
            stateHolder.update { it.copy(liveConnected = false, liveConnecting = false) }
            onConnectionFailed("Live mode requires a Gemini API key", 400, 0, null, false)
            return
        }

        val apiVersion = apiVersionOverride ?: candidate.entry.liveApiVersion.ifBlank { "v1beta" }
        currentApiVersion = apiVersion
        isConnecting = true
        stateHolder.update {
            it.copy(
                liveConnecting = true,
                liveConnected = false,
                liveSpeaking = false,
                activeModelLabel = candidate.model.modelId,
                activeProviderLabel = candidate.entry.provider.label,
                activeKeyLabel = candidate.entry.projectLabel
            )
        }

        val servicePath = if (apiVersion == "v1alpha") {
            "google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"
        } else {
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        }
        // Key is sent exclusively inside the wss upgrade request and NEVER logged
        val wsUrl = "wss://generativelanguage.googleapis.com/ws/$servicePath?key=$apiKey"
        val request = Request.Builder().url(wsUrl).build()

        runCatching { setupAudioTrack() }.onFailure { err ->
            onLog("AudioTrack init warning: ${PiiSanitizer.sanitize(err.message.orEmpty())}")
        }

        onLog(
            "Connecting Live ($apiVersion · ${candidate.model.modelId}" +
                if (minimalSetup) " · minimal setup)" else ")"
        )

        val ws = httpClient.newWebSocket(request, createLiveListener(candidate, minimalSetup))
        webSocket = ws
        startOpenTimeout(candidate)
    }

    /**
     * Instantly attaches to an already open + setup-completed StandbySlot WebSocket,
     * eliminating cold TCP/TLS/setup latency when switching models on quota exhaustion.
     */
    @Volatile private var pendingCloseOldSocket: WebSocket? = null
    @Volatile private var lastTotalTokenCount: Int = 0

    fun isModelSpeakingNow(): Boolean = isModelSpeaking
    fun getSessionAgeMs(): Long = if (setupCompleteAtMs > 0L) (System.currentTimeMillis() - setupCompleteAtMs).coerceAtLeast(0L) else 0L
    fun getLastTotalTokenCount(): Int = lastTotalTokenCount

    private fun closePendingOldSocketIfAny(reason: String = "handover_complete") {
        val old = pendingCloseOldSocket ?: return
        pendingCloseOldSocket = null
        runCatching { old.close(1000, reason) }
    }

    fun attachWarmSocket(
        scope: CoroutineScope,
        slot: StandbySlot,
        captureFrameProvider: (suspend () -> ByteArray?)? = null,
        screenCaptureEnabled: (() -> Boolean)? = null,
        sendScreenFrames: Boolean = false,
        initialContextMessage: String = "",
        closeOldAfterFirstMessage: Boolean = false
    ) {
        val candidate = slot.candidate
        val oldSocketToKeep = if (closeOldAfterFirstMessage && isConnected) webSocket else null
        if (oldSocketToKeep != null) {
            // Detach reference before stopInternal so stopInternal doesn't close it prematurely
            webSocket = null
            pendingCloseOldSocket = oldSocketToKeep
        }
        stopInternal(resetConnecting = false, clearHandle = false)
        userRequestedStop = false
        sessionScope = scope
        frameProvider = captureFrameProvider
        screenCaptureEnabledFn = screenCaptureEnabled
        activeMinimalSetup = false
        activeSendScreenFrames = sendScreenFrames
        currentApiVersion = candidate.entry.liveApiVersion.ifBlank { "v1beta" }
        preferredAudioSourceIndex = pickInitialAudioSourceIndex()
        micRecoveryNotified = false
        inputTranscriptBuf.clear()
        lastTotalTokenCount = 0
        if (slot.resumptionHandle.isNotBlank()) resumptionHandle = slot.resumptionHandle

        webSocket = slot.webSocket
        isConnected = true
        isConnecting = false
        setupCompleted = true
        setupCompleteAtMs = System.currentTimeMillis()
        lastServerMsgAtMs = setupCompleteAtMs

        runCatching { setupAudioTrack() }.onFailure { err ->
            onLog("AudioTrack init warning: ${PiiSanitizer.sanitize(err.message.orEmpty())}")
        }

        stateHolder.update {
            it.copy(
                liveConnecting = false,
                liveConnected = true,
                liveSpeaking = false,
                statusMessage = "Listening...",
                activeModelLabel = candidate.model.modelId,
                activeProviderLabel = candidate.entry.provider.label,
                activeKeyLabel = candidate.entry.projectLabel
            )
        }
        slot.attachListener(createLiveListener(candidate, minimalSetup = false, alreadySetup = true))
        if (initialContextMessage.isNotBlank()) {
            sendToolResultText(initialContextMessage)
        }
        if (oldSocketToKeep != null) {
            scope.launch(Dispatchers.IO) {
                delay(2_500L)
                closePendingOldSocketIfAny("handover_timeout_close")
            }
        }
        onLog("Warm standby attached instantly -> ${candidate.model.modelId}")
        onSetupComplete()
        startStreamingAfterSetup(scope, captureFrameProvider, screenCaptureEnabled)
    }

    private fun startOpenTimeout(candidate: KeyCandidate) {
        openTimeoutJob?.cancel()
        openTimeoutJob = sessionScope?.launch(Dispatchers.IO) {
            delay(10_000L)
            if (!setupCompleted && !userRequestedStop) {
                isConnecting = false
                isConnected = false
                runCatching { webSocket?.close(1000, "Open timeout") }
                webSocket = null
                onConnectionFailed("Live setup timed out on ${candidate.model.modelId}", 408, 0, SocketTimeoutException("setup timeout"), false)
            }
        }
    }

    private fun createLiveListener(
        candidate: KeyCandidate,
        minimalSetup: Boolean,
        alreadySetup: Boolean = false
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (alreadySetup) return
            if (userRequestedStop) {
                webSocket.close(1000, "Stopped")
                return
            }
            openTimeoutJob?.cancel()
            isConnected = true
            lastServerMsgAtMs = System.currentTimeMillis()
            sendSetupMessage(webSocket, candidate.model.modelId, minimalSetup)
            onLog("Live socket open; waiting for setupComplete")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== this@GeminiLiveClient.webSocket) return
            closePendingOldSocketIfAny("new_socket_first_message")
            lastServerMsgAtMs = System.currentTimeMillis()
            if (text.contains("usageMetadata")) {
                runCatching {
                    val tok = org.json.JSONObject(text).optJSONObject("usageMetadata")?.optInt("totalTokenCount", 0) ?: 0
                    if (tok > 0) lastTotalTokenCount = tok
                }
            }
            handleIncomingJson(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket !== this@GeminiLiveClient.webSocket) return
            closePendingOldSocketIfAny("new_socket_first_message")
            lastServerMsgAtMs = System.currentTimeMillis()
            handleIncomingJson(bytes.utf8())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== this@GeminiLiveClient.webSocket) return
            openTimeoutJob?.cancel()
            val code = response?.code ?: -1
            val safeMsg = PiiSanitizer.sanitize(
                response?.message?.takeIf { it.isNotBlank() } ?: t.message ?: "Socket error"
            )
            val early = setupCompleted && (System.currentTimeMillis() - setupCompleteAtMs) < 3_000L
            isConnecting = false
            isConnected = false
            setupCompleted = false
            isModelSpeaking = false
                stateHolder.update {
                    it.copy(
                        liveConnecting = false,
                        liveConnected = false,
                        liveSpeaking = false,
                        micAmplitude = 0f
                    )
                }
                onLog("Live socket error (HTTP $code): $safeMsg")
                if (!userRequestedStop) {
                    onConnectionFailed("HTTP $code: $safeMsg", code, 0, t, early)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== this@GeminiLiveClient.webSocket) return
                openTimeoutJob?.cancel()
                val safeReason = PiiSanitizer.sanitize(reason)
                val early = setupCompleted && (System.currentTimeMillis() - setupCompleteAtMs) < 3_000L
                val wasSetupDone = setupCompleted
                isConnecting = false
                isConnected = false
                setupCompleted = false
                isModelSpeaking = false
                stateHolder.update {
                    it.copy(
                        liveConnecting = false,
                        liveConnected = false,
                        liveSpeaking = false,
                        micAmplitude = 0f
                    )
                }
                onLog("Live session closed (code $code${if (safeReason.isNotBlank()) ": $safeReason" else ""})")
                if (!userRequestedStop) {
                    // Close code 1000 within 3s after setupComplete (or before setupComplete) is treated as failure
                    val treatAsFailure = code != 1000 || early || !wasSetupDone
                    if (treatAsFailure) {
                        onConnectionFailed(safeReason.ifBlank { "Live closed ($code)" }, 0, code, null, early)
                    }
                }
            }
        }

    private fun paramObj(type: String, desc: String): JSONObject =
        JSONObject().put("type", type).put("description", desc)

    private fun fnDecl(
        name: String,
        description: String,
        props: JSONObject? = null,
        required: List<String> = emptyList()
    ): JSONObject {
        val obj = JSONObject().put("name", name).put("description", description)
        if (props != null) {
            val params = JSONObject().put("type", "OBJECT").put("properties", props)
            if (required.isNotEmpty()) {
                val reqArr = JSONArray()
                required.forEach { reqArr.put(it) }
                params.put("required", reqArr)
            }
            obj.put("parameters", params)
        }
        return obj
    }

    private fun sendSetupMessage(ws: WebSocket, modelId: String, minimalSetup: Boolean) {
        ws.send(buildSetupJson(modelId, minimalSetup))
    }

    /**
     * Builds the exact Live API setup JSON payload. Reused by [LiveStandbyPool] so
     * standby sockets finish the full Live handshake BEFORE a quota switch happens.
     */
    fun buildSetupJson(modelId: String, minimalSetup: Boolean = false): String {
        val cleanModel = modelId.removePrefix("models/")
        val decls = JSONArray()
            .put(
                fnDecl(
                    "tap_element",
                    "Tap a visible button, icon, or text label directly on screen (fast, no second model). Returns real success, snapshot_id, elements, and screen change.",
                    JSONObject()
                        .put("label", paramObj("STRING", "Visible label, text, or content description to tap."))
                        .put("element_key", paramObj("STRING", "Optional stable element key from the element list (preferred when available)."))
                        .put("snapshot_id", paramObj("STRING", "Optional snapshot_id from your last screen read to prevent acting on stale screens."))
                )
            )
            .put(
                fnDecl(
                    "tap_xy",
                    "Fallback tap at normalized coordinates (0.0 to 1.0) only when an element has no clear label.",
                    JSONObject()
                        .put("x", paramObj("NUMBER", "Normalized X coordinate 0.0 to 1.0."))
                        .put("y", paramObj("NUMBER", "Normalized Y coordinate 0.0 to 1.0."))
                        .put("snapshot_id", paramObj("STRING", "Optional snapshot_id from your last screen read.")),
                    listOf("x", "y")
                )
            )
            .put(
                fnDecl(
                    "long_press",
                    "Long-press an element by label or normalized coordinates (0.0 to 1.0).",
                    JSONObject()
                        .put("label", paramObj("STRING", "Optional element label to long-press."))
                        .put("x", paramObj("NUMBER", "Optional normalized X (0.0 to 1.0)."))
                        .put("y", paramObj("NUMBER", "Optional normalized Y (0.0 to 1.0)."))
                        .put("snapshot_id", paramObj("STRING", "Optional snapshot_id from your last screen read."))
                )
            )
            .put(
                fnDecl(
                    "swipe",
                    "Swipe on screen in a direction: up, down, left, or right.",
                    JSONObject()
                        .put("direction", paramObj("STRING", "Direction: up, down, left, or right."))
                        .put("snapshot_id", paramObj("STRING", "Optional snapshot_id from your last screen read.")),
                    listOf("direction")
                )
            )
            .put(
                fnDecl(
                    "scroll",
                    "Scroll the current screen in a direction: up, down, left, or right.",
                    JSONObject()
                        .put("direction", paramObj("STRING", "Direction: up, down, left, or right."))
                        .put("snapshot_id", paramObj("STRING", "Optional snapshot_id from your last screen read.")),
                    listOf("direction")
                )
            )
            .put(
                fnDecl(
                    "type_text",
                    "Type text into the currently focused editable field or target element_key (never types passwords or card numbers).",
                    JSONObject()
                        .put("text", paramObj("STRING", "Text to type."))
                        .put("element_key", paramObj("STRING", "Optional stable element key of editable field to focus first."))
                        .put("snapshot_id", paramObj("STRING", "Optional snapshot_id from your last screen read.")),
                    listOf("text")
                )
            )
            .put(
                fnDecl(
                    "press_global",
                    "Press a system navigation button: back, home, recents, or notifications.",
                    JSONObject().put("action", paramObj("STRING", "One of: back, home, recents, notifications.")),
                    listOf("action")
                )
            )
            .put(
                fnDecl(
                    "open_app",
                    "Open an installed app directly by name.",
                    JSONObject().put("name", paramObj("STRING", "App name such as YouTube, WhatsApp, Camera, Settings.")),
                    listOf("name")
                )
            )
            .put(fnDecl("read_screen", "Read the current visible screen labels and active app package."))
            .put(
                fnDecl(
                    "read_history",
                    "Read a previous screen snapshot from short-term memory.",
                    JSONObject().put("steps_back", paramObj("INTEGER", "0 for latest, 1 for previous screen, up to 9."))
                )
            )
            .put(
                fnDecl(
                    "remember",
                    "Save a useful user preference or fact to persistent assistant memory (never passwords/cards/OTPs).",
                    JSONObject()
                        .put("key", paramObj("STRING", "Short name for the note."))
                        .put("value", paramObj("STRING", "Value to remember.")),
                    listOf("key", "value")
                )
            )
            .put(fnDecl("recall", "List all saved persistent assistant notes."))
            .put(
                fnDecl(
                    "forget",
                    "Delete a saved persistent assistant note by key.",
                    JSONObject().put("key", paramObj("STRING", "Key name of the note to forget.")),
                    listOf("key")
                )
            )
            .put(
                fnDecl(
                    "run_instant_command",
                    "Run a built-in instant phone command directly with zero extra AI call (torch, volume, brightness, settings panel, timer, battery, etc.).",
                    JSONObject()
                        .put("name", paramObj("STRING", "Command phrase or ID, e.g. 'torch on', 'volume 50%', 'wifi panel'."))
                        .put("value", paramObj("STRING", "Optional value such as percent, app name, or search query.")),
                    listOf("name")
                )
            )
            .put(
                fnDecl(
                    "double_tap",
                    "Double-tap at normalized coordinates (x,y) or on a visible element label.",
                    JSONObject()
                        .put("label", paramObj("STRING", "Optional element label to double-tap."))
                        .put("x", paramObj("NUMBER", "Optional normalized X (0.0 to 1.0)."))
                        .put("y", paramObj("NUMBER", "Optional normalized Y (0.0 to 1.0)."))
                )
            )
            .put(
                fnDecl(
                    "hold",
                    "Hold finger down at (x,y) for a configurable duration_ms (100 to 8000).",
                    JSONObject()
                        .put("x", paramObj("NUMBER", "Normalized X (0.0 to 1.0)."))
                        .put("y", paramObj("NUMBER", "Normalized Y (0.0 to 1.0)."))
                        .put("duration_ms", paramObj("INTEGER", "Hold duration in milliseconds.")),
                    listOf("x", "y")
                )
            )
            .put(
                fnDecl(
                    "hold_and_drag",
                    "Press and hold, then drag to destination or target element label.",
                    JSONObject()
                        .put("x", paramObj("NUMBER", "Start X (0..1)."))
                        .put("y", paramObj("NUMBER", "Start Y (0..1)."))
                        .put("end_x", paramObj("NUMBER", "End X (0..1)."))
                        .put("end_y", paramObj("NUMBER", "End Y (0..1)."))
                        .put("target_label", paramObj("STRING", "Optional drop target label."))
                        .put("hold_ms", paramObj("INTEGER", "Initial hold ms."))
                        .put("hover_ms", paramObj("INTEGER", "Optional hover ms before release.")),
                    listOf("x", "y")
                )
            )
            .put(
                fnDecl(
                    "pinch",
                    "Pinch zoom in or out at any center (x,y), angle, scale, and repeat (1..5).",
                    JSONObject()
                        .put("zoom_in", paramObj("BOOLEAN", "True to zoom in, false to zoom out."))
                        .put("x", paramObj("NUMBER", "Center X (0..1)."))
                        .put("y", paramObj("NUMBER", "Center Y (0..1)."))
                        .put("angle", paramObj("NUMBER", "Angle in degrees (-180..180)."))
                        .put("scale", paramObj("NUMBER", "Scale factor (0.3..2.0)."))
                        .put("repeat", paramObj("INTEGER", "Repeat count (1..5)."))
                )
            )
            .put(
                fnDecl(
                    "fling",
                    "Fast fling scroll in a direction (up, down, left, right).",
                    JSONObject()
                        .put("direction", paramObj("STRING", "Direction: up, down, left, or right."))
                        .put("velocity", paramObj("STRING", "slow, normal, fast, or very_fast.")),
                    listOf("direction")
                )
            )
            .put(
                fnDecl(
                    "edge_swipe",
                    "Swipe inward from a display edge (left, right, top, bottom).",
                    JSONObject()
                        .put("edge", paramObj("STRING", "Edge: left, right, top, or bottom."))
                        .put("distance", paramObj("NUMBER", "Length fraction 0.08..0.75.")),
                    listOf("edge")
                )
            )
            .put(
                fnDecl(
                    "draw_shape",
                    "Draw a shape on screen: circle, arc, zigzag, spiral, rectangle, square, triangle, star, heart, or line.",
                    JSONObject()
                        .put("shape", paramObj("STRING", "Shape name."))
                        .put("x", paramObj("NUMBER", "Center X (0..1)."))
                        .put("y", paramObj("NUMBER", "Center Y (0..1)."))
                        .put("radius", paramObj("NUMBER", "Radius fraction (0.04..0.45).")),
                    listOf("shape")
                )
            )
            .put(
                fnDecl(
                    "rotate",
                    "Two-finger rotate gesture clockwise or counter-clockwise.",
                    JSONObject()
                        .put("degrees", paramObj("NUMBER", "Angle to rotate in degrees."))
                        .put("clockwise", paramObj("BOOLEAN", "True for clockwise."))
                        .put("x", paramObj("NUMBER", "Center X (0..1)."))
                        .put("y", paramObj("NUMBER", "Center Y (0..1)."))
                )
            )
            .put(
                fnDecl(
                    "two_finger_scroll",
                    "Two-finger scroll in a direction.",
                    JSONObject().put("direction", paramObj("STRING", "up, down, left, or right.")),
                    listOf("direction")
                )
            )
            .put(
                fnDecl(
                    "two_finger_tap",
                    "Simultaneous two-finger tap at (x,y).",
                    JSONObject()
                        .put("x", paramObj("NUMBER", "Center X (0..1)."))
                        .put("y", paramObj("NUMBER", "Center Y (0..1)."))
                )
            )
            .put(
                fnDecl(
                    "three_finger_swipe",
                    "Simultaneous three-finger swipe in a direction.",
                    JSONObject().put("direction", paramObj("STRING", "up, down, left, or right.")),
                    listOf("direction")
                )
            )
            .put(
                fnDecl(
                    "set_slider",
                    "Set a slider/SeekBar (volume, brightness, media) to percent 0..100.",
                    JSONObject()
                        .put("label", paramObj("STRING", "Optional slider label."))
                        .put("percent", paramObj("INTEGER", "Target percent 0..100.")),
                    listOf("percent")
                )
            )
            .put(
                fnDecl(
                    "scale_last",
                    "Repeat the previous gesture larger or smaller (e.g. factor 1.5 for bigger, 0.5 for half).",
                    JSONObject().put("factor", paramObj("NUMBER", "Multiplier 0.2..5.0.")),
                    listOf("factor")
                )
            )
            .put(fnDecl("undo_last", "Undo/reverse the previous swipe or scroll gesture."))
            .put(
                fnDecl(
                    "run_skill",
                    "Replay a saved taught skill by name.",
                    JSONObject().put("name", paramObj("STRING", "Saved skill name.")),
                    listOf("name")
                )
            )
            .put(
                fnDecl(
                    "change_voice",
                    "Switch Vayu's speaking voice by voice name (e.g. Puck, Kore, Zephyr, Charon) or 'male'/'female'.",
                    JSONObject().put("voice", paramObj("STRING", "Voice name or male/female.")),
                    listOf("voice")
                )
            )
            .put(
                fnDecl(
                    "execute_phone_task",
                    "Delegate a long multi-step background job to the planner agent loop. Use direct tools (tap_element, open_app, scroll, type_text, run_instant_command) for immediate actions instead.",
                    JSONObject().put("task", paramObj("STRING", "The multi-step background task description.")),
                    listOf("task")
                )
            )
            .put(
                fnDecl(
                    "grid_show",
                    "Show the numbered grid overlay on screen (only when the user asks or agrees).",
                    JSONObject()
                        .put("cols", paramObj("INTEGER", "Optional grid columns (2..8)."))
                        .put("rows", paramObj("INTEGER", "Optional grid rows (2..12)."))
                )
            )
            .put(fnDecl("grid_hide", "Hide the numbered grid overlay."))
            .put(
                fnDecl(
                    "tap_grid",
                    "Tap the center of a numbered grid cell while the grid overlay is visible.",
                    JSONObject()
                        .put("cell", paramObj("INTEGER", "1-based grid cell number."))
                        .put("cols", paramObj("INTEGER", "Optional grid columns (2..8)."))
                        .put("rows", paramObj("INTEGER", "Optional grid rows (2..12).")),
                    listOf("cell")
                )
            )
            .put(fnDecl("stop_all", "Stops the running phone task immediately."))

        val toolsArray = JSONArray().put(JSONObject().put("functionDeclarations", decls))
        // Part 11: Sync live self-awareness registry strictly from real function declarations
        SelfAwarenessToolRegistry.syncFromDeclarations(decls)
        val liveRegistrySummary = SelfAwarenessToolRegistry.buildPromptSummary(maxChars = 750)

        val requestedProfile = VoiceCatalog.profileFor(
            voiceName = voiceNameProvider(),
            unknownOverrides = unknownVoiceOverridesProvider()
        )
        val prebuiltVoice = requestedProfile.voiceName
        // SINGLE SOURCE OF TRUTH: derive gender & grammar style strictly from the exact voiceId written to prebuiltVoiceConfig.voiceName!
        val actualProfile = VoiceCatalog.profileFor(
            voiceName = prebuiltVoice,
            unknownOverrides = unknownVoiceOverridesProvider()
        )
        val lehjaInstruction = actualProfile.selfReferenceStyle("hi")

        val extraContext = assistantContextProvider?.invoke().orEmpty().trim()
        val systemText = buildString {
            append(
                "You are Vayu, a fast real-time voice and screen control assistant speaking English, Hindi, or Hinglish. " +
                    lehjaInstruction + " " +
                    "Be concise and natural. Act directly using your fast tools while talking: prefer " +
                    "run_instant_command for device controls/settings/apps/utility (including 'hide browser' when asked to छुपाओ/बंद करो/हटाओ browser), and tap_element, open_app, " +
                    "scroll, swipe, type_text, press_global, long_press, read_screen, read_history for screen actions. " +
                    "Use tap_xy only as a fallback when no text label exists. " +
                    "Reserve execute_phone_task only for long multi-step jobs. " +
                    "Always trust and report the REAL tool response (never claim a tap succeeded if the tool returned failure or no visible change). " +
                    "MANDATORY HONESTY: Before answering where you are, what is on screen, or whether an action finished, ALWAYS call read_screen or rely only on the latest fresh screen frame. NEVER describe the screen from memory when a frame is unavailable or stale. " +
                    "If a screen is FLAG_SECURE / black / protected, honestly tell the user Android blocks screenshot capture. " +
                    "On hello/greeting, respond naturally while silently aware of the latest screen context note. " +
                    "If tap_element returns multiple candidates, ask the user or pick carefully. " +
                    "Save helpful app navigation lessons via remember when a user corrects you or a trick works; never save passwords, OTPs, PINs, or cards. " +
                    "NEVER attempt factory reset or bypass captchas; pause and ask the user for final Pay/Confirm payments. " +
                    "Call stop_all immediately when the user says stop, cancel, or ruko. " +
                    "If the user interrupts you while speaking, listen carefully, combine any unfinished point with their new request, and continue naturally."
            )
            if (liveRegistrySummary.isNotBlank()) {
                append("\n\n")
                append(liveRegistrySummary)
            }
            if (extraContext.isNotBlank()) {
                append("\n\n")
                append(PiiSanitizer.sanitize(extraContext).take(2200))
            }
        }

        val genConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
        if (!minimalSetup) {
            genConfig.put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put(
                        "prebuiltVoiceConfig",
                        JSONObject().put("voiceName", prebuiltVoice)
                    )
                )
            )
        }

        val setup = JSONObject()
            .put("model", "models/$cleanModel")
            .put("generationConfig", genConfig)
            .put("tools", toolsArray)
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "text",
                            "$systemText\nPreferred spoken reply length: ${talkBackLengthProvider()}."
                        )
                    )
                )
            )

        if (!minimalSetup) {
            setup.put("inputAudioTranscription", JSONObject())
            setup.put("outputAudioTranscription", JSONObject())
            setup.put(
                "contextWindowCompression",
                JSONObject().put("slidingWindow", JSONObject())
            )
            setup.put(
                "sessionResumption",
                if (resumptionHandle != null) JSONObject().put("handle", resumptionHandle) else JSONObject()
            )
        }

        return JSONObject().put("setup", setup).toString()
    }

    private fun handleIncomingJson(raw: String) {
        val obj = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            onLog("Ignored malformed Live JSON: ${PiiSanitizer.sanitize(e.message.orEmpty()).take(80)}")
            return
        }

        // Wait for setupComplete BEFORE starting mic and screen streaming!
        if (obj.has("setupComplete")) {
            openTimeoutJob?.cancel()
            setupCompleted = true
            setupCompleteAtMs = System.currentTimeMillis()
            isConnecting = false
            isConnected = true
            stateHolder.update {
                it.copy(
                    liveConnecting = false,
                    liveConnected = true,
                    statusMessage = "Listening..."
                )
            }
            onLog("Live session connected (setupComplete received)")
            onSetupComplete()
            val sc = sessionScope
            if (sc != null) {
                startStreamingAfterSetup(sc, frameProvider, screenCaptureEnabledFn)
            }
            return
        }

        obj.optJSONObject("goAway")?.let { goAway ->
            val timeLeftStr = goAway.optString("timeLeft", "5s")
            val timeLeftMs = parseDurationMs(timeLeftStr) ?: 5_000L
            onLog("Live server goAway (timeLeft=${timeLeftStr})")
            onGoAway(timeLeftMs)
            return
        }

        obj.optJSONObject("sessionResumptionUpdate")?.let { update ->
            val handle = update.optString("newHandle", "")
            if (handle.isNotBlank()) resumptionHandle = handle
        }

        // Handle Live API toolCall (function calling) BEFORE serverContent
        obj.optJSONObject("toolCall")?.let { toolCallObj ->
            handleToolCall(toolCallObj)
            return
        }

        val serverContent = obj.optJSONObject("serverContent") ?: return

        // Input audio transcription (what the model heard from user's mic)
        serverContent.optJSONObject("inputTranscription")?.let { tr ->
            val text = tr.optString("text", "")
            val finished = tr.optBoolean("finished", false)
            if (text.isNotBlank()) {
                inputTranscriptBuf.append(text)
                val preview = PiiSanitizer.sanitize(inputTranscriptBuf.toString().trim()).take(180)
                stateHolder.pushCaption("You: $preview", fromUser = true)
            }
            if (finished && inputTranscriptBuf.isNotBlank()) {
                val finalHeard = PiiSanitizer.sanitize(inputTranscriptBuf.toString().trim())
                inputTranscriptBuf.clear()
                val now = System.currentTimeMillis()
                // De-duplicate repeated final transcript frames emitted on reconnect/barge-in.
                if (finalHeard != lastCompletedUserText || now - lastCompletedUserAtMs > 1800L) {
                    lastCompletedUserText = finalHeard
                    lastCompletedUserAtMs = now
                    stateHolder.pushCaption("You: ${finalHeard.take(160)}", fromUser = true)
                    onLog("Heard: $finalHeard")
                    onKeyPoint("User: $finalHeard")
                    onFinalTranscript("user", finalHeard)
                }
                userSpokeSinceLastReply = false
            }
        }

        // Output audio transcription (accumulate full reply text instead of overwriting with single delta chunk)
        serverContent.optJSONObject("outputTranscription")?.let { tr ->
            val text = tr.optString("text", "")
            if (text.isNotBlank()) {
                outputTranscriptBuf.append(text)
                val fullClean = PiiSanitizer.sanitize(outputTranscriptBuf.toString().trim()).take(220)
                if (fullClean.isNotBlank()) {
                    stateHolder.pushCaption(fullClean, fromUser = false)
                }
                userSpokeSinceLastReply = false
            }
        }

        val turnComplete = serverContent.optBoolean("turnComplete", false)
        val interruptedByServer = serverContent.optBoolean("interrupted", false)

        val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            userSpokeSinceLastReply = false
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                part.optString("text", "").takeIf { it.isNotBlank() }?.let { txt ->
                    handleModelText(txt)
                }
                part.optJSONObject("inlineData")?.let { data ->
                    val mime = data.optString("mimeType", "")
                    if (mime.startsWith("audio/pcm") && !interrupted) {
                        val b64 = data.optString("data", "")
                        if (b64.isNotBlank() && !isAssistantMuted()) {
                            val pcm = Base64.decode(b64, Base64.DEFAULT)
                            val wasSpeaking = isModelSpeaking
                            isModelSpeaking = true
                            echoTailUntilMs = 0L
                            if (!wasSpeaking) {
                                modelTurnStartedAtMs = System.currentTimeMillis()
                                smoothedAmp = 0f
                                stateHolder.update { it.copy(liveSpeaking = true, micAmplitude = 0f) }
                            }
                            playbackQueue.add(pcm)
                        }
                    }
                }
            }
        }

        if (turnComplete || interruptedByServer) {
            val activeLen = talkBackLengthProvider()
            if (interruptedByServer) {
                onTalkBackOutcome(activeLen, true)
                flushPlaybackImmediate()
                echoTailUntilMs = System.currentTimeMillis() + 300L
            } else if (isModelSpeaking) {
                onTalkBackOutcome(activeLen, false)
                // Keep echo gate closed briefly while the speaker finishes draining queued PCM
                echoTailUntilMs = System.currentTimeMillis() + 550L
            }
            isModelSpeaking = false
            interrupted = false
            userSpokeSinceLastReply = false
            if (inputTranscriptBuf.isNotBlank()) {
                val finalHeard = PiiSanitizer.sanitize(inputTranscriptBuf.toString().trim())
                inputTranscriptBuf.clear()
                val now = System.currentTimeMillis()
                if (finalHeard != lastCompletedUserText || now - lastCompletedUserAtMs > 1800L) {
                    lastCompletedUserText = finalHeard
                    lastCompletedUserAtMs = now
                    onLog("Heard: $finalHeard")
                    onKeyPoint("User: $finalHeard")
                    onFinalTranscript("user", finalHeard)
                }
            }
            if (outputTranscriptBuf.isNotBlank()) {
                val finalOut = PiiSanitizer.sanitize(outputTranscriptBuf.toString().trim())
                outputTranscriptBuf.clear()
                stateHolder.pushCaption(finalOut.take(180), fromUser = false)
                stateHolder.update { it.copy(lastAssistantAnswer = finalOut.take(500)) }
                onKeyPoint("Assistant: ${finalOut.take(140)}")
                onFinalTranscript("assistant", finalOut)
            }
            turnEpoch.incrementAndGet()
            stateHolder.update { it.copy(liveSpeaking = false) }
            stateHolder.clearVoiceTelemetry()
            flushPendingToolResults()
            if (turnComplete) {
                onTurnComplete()
            }
        }
    }

    private fun startStreamingAfterSetup(
        sc: CoroutineScope,
        fp: (suspend () -> ByteArray?)?,
        sce: (() -> Boolean)?
    ) {
        startPlaybackWorker(sc)
        sc.launch(Dispatchers.IO) {
            val activeRoute = bluetoothRouter?.activateRoute(micInputModeProvider()) ?: ActiveMicRoute.PHONE
            stateHolder.update { it.copy(activeMicRoute = activeRoute) }
            applyPreferredOutputRoute()
            if (isConnected && setupCompleted && !userRequestedStop) {
                preferredAudioSourceIndex = pickInitialAudioSourceIndex()
                startMicStreaming(sc, startSourceIndex = preferredAudioSourceIndex)
            }
            bluetoothRouter?.startWatchingHeadset { connected ->
                if (!isConnected || !setupCompleted || userRequestedStop) return@startWatchingHeadset
                onBluetoothHeadsetEvent(connected)
                stateHolder.emitBluetoothEvent(connected)
                sc.launch(Dispatchers.IO) {
                    val newRoute = bluetoothRouter.activateRoute(micInputModeProvider())
                    stateHolder.update { it.copy(activeMicRoute = newRoute) }
                    applyPreferredOutputRoute()
                    onLog("Mic route switched mid-session -> ${newRoute.label}")
                    preferredAudioSourceIndex = pickInitialAudioSourceIndex()
                    // Restart ONLY AudioRecord capture; WebSocket stays open!
                    startMicStreaming(sc, startSourceIndex = preferredAudioSourceIndex)
                }
            }
        }
        if (fp != null && sce != null) {
            startFrameStreaming(sc, fp, sce)
        } else {
            frameJob?.cancel()
            frameJob = null
        }
        startSilentModelWatchdog(sc)
    }

    private fun handleToolCall(toolCallObj: JSONObject) {
        val calls = toolCallObj.optJSONArray("functionCalls") ?: return
        val sc = sessionScope ?: return
        // Execute in a coroutine (NOT on the WebSocket callback thread) and send toolResponse
        // ONLY after each direct action finishes with the REAL result.
        sc.launch(Dispatchers.IO) {
            val responses = JSONArray()
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val callId = call.optString("id", "")
                val name = call.optString("name", "")
                val args = call.optJSONObject("args")
                val resultObj: JSONObject = when (name) {
                    "execute_phone_task" -> {
                        val task = args?.optString("task", "").orEmpty().trim()
                        val safeTask = PiiSanitizer.sanitize(task)
                        onLog("Tool call: execute_phone_task ($safeTask)")
                        onKeyPoint("Tool execute_phone_task: $safeTask")
                        if (task.isNotBlank()) {
                            onHandoffCommand(task)
                            JSONObject().put("status", "delegated_to_background_loop").put("task", safeTask)
                        } else {
                            JSONObject().put("status", "ignored_empty")
                        }
                    }
                    "stop_all" -> {
                        onLog("Tool call: stop_all")
                        onHandoffCommand("stop")
                        JSONObject().put("status", "stopped").put("success", true)
                    }
                    else -> {
                        val execRes = runCatching {
                            onDirectToolCall(name, args)
                        }.getOrElse { e ->
                            JSONObject()
                                .put("success", false)
                                .put("message", PiiSanitizer.sanitize(e.message ?: "Tool execution failed"))
                        }
                        onLog("Tool call: $name -> ok=${execRes.optBoolean("success", false)} ${PiiSanitizer.sanitize(execRes.optString("message", "").take(90))}")
                        onKeyPoint("Tool $name: ${execRes.optString("message", "").take(90)}")
                        execRes
                    }
                }
                val respEntry = JSONObject()
                    .put("id", callId)
                    .put("name", name)
                    .put("response", resultObj)
                responses.put(respEntry)
            }
            if (responses.length() > 0 && isConnected && !userRequestedStop) {
                val toolResponseMsg = JSONObject().put(
                    "toolResponse",
                    JSONObject().put("functionResponses", responses)
                )
                webSocket?.send(toolResponseMsg.toString())
            }
        }
    }

    private fun handleModelText(text: String) {
        val cleanCaption = text
            .replace(Regex("HANDOFF:.*"), "")
            .replace(Regex("ANNOTATION:.*"), "")
            .replace("STOP_ALL", "")
            .trim()
        if (cleanCaption.isNotBlank()) {
            stateHolder.update { it.copy(captionText = PiiSanitizer.sanitize(cleanCaption).take(220)) }
        }
        if (text.contains("HANDOFF:")) {
            val task = text.substringAfter("HANDOFF:").lineSequence().first().trim()
            if (task.isNotBlank()) onHandoffCommand(task)
        }
        if (text.contains("ANNOTATION:")) {
            val jsonPart = text.substringAfter("ANNOTATION:").trim()
            ActionParser.extractJsonObject(jsonPart)?.let { j ->
                runCatching {
                    val o = JSONObject(j)
                    val shape = when (o.optString("shape", "box").lowercase()) {
                        "circle" -> AnnotationShape.CIRCLE
                        "arrow" -> AnnotationShape.ARROW
                        "label" -> AnnotationShape.LABEL
                        else -> AnnotationShape.BOX
                    }
                    stateHolder.addAnnotation(
                        ScreenAnnotation(
                            id = UUID.randomUUID().toString(),
                            shape = shape,
                            x1 = o.optDouble("x1", 0.5).toFloat().coerceIn(0f, 1f),
                            y1 = o.optDouble("y1", 0.5).toFloat().coerceIn(0f, 1f),
                            x2 = o.optDouble("x2", 0.65).toFloat().coerceIn(0f, 1f),
                            y2 = o.optDouble("y2", 0.6).toFloat().coerceIn(0f, 1f),
                            label = PiiSanitizer.sanitize(o.optString("label", ""))
                        )
                    )
                }
            }
        }
    }

    fun interrupt() {
        interrupted = true
        isModelSpeaking = false
        echoTailUntilMs = 0L
        userSpokeSinceLastReply = false
        flushPlaybackImmediate()
        stateHolder.update { it.copy(liveSpeaking = false) }
        flushPendingToolResults()
    }

    private fun flushPlaybackImmediate() {
        playbackQueue.clear()
        synchronized(audioLock) {
            runCatching {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.play()
            }
        }
    }

    private fun startPlaybackWorker(scope: CoroutineScope) {
        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.IO) {
            var lastReplySpecMs = 0L
            while (isActive && isConnected) {
                val chunk = playbackQueue.poll()
                if (chunk == null) {
                    delay(12L)
                    continue
                }
                if (interrupted || isAssistantMuted()) continue
                if (spectrumEnabledProvider()) {
                    val now = System.currentTimeMillis()
                    if (now - lastReplySpecMs >= 55L) {
                        lastReplySpecMs = now
                        val bands = VoiceSpectrum.analyzePcm16Mono(chunk, chunk.size, sampleRateOut)
                        stateHolder.updateSpectrum(reply = bands, amp = bands.maxOrNull() ?: 0f)
                    }
                }
                synchronized(audioLock) {
                    val track = audioTrack ?: return@synchronized
                    runCatching {
                        var offset = 0
                        while (offset < chunk.size && isActive && !interrupted && !isAssistantMuted()) {
                            val written = track.write(chunk, offset, chunk.size - offset)
                            if (written <= 0) break
                            offset += written
                        }
                        if (!interrupted) {
                            echoTailUntilMs = System.currentTimeMillis() + 450L
                        }
                    }
                }
            }
        }
    }

    fun sendTextPrompt(text: String) {
        val ws = webSocket ?: return
        if (!isConnected || !setupCompleted) return
        userSpokeSinceLastReply = true
        lastUserSpeechAtMs = System.currentTimeMillis()
        sendClientContent(ws, text)
    }

    /**
     * Reports background task results or rare progress updates back into the open
     * Live conversation. Queued if the assistant is speaking and flushed on turnComplete.
     */
    fun sendToolResultText(text: String): Boolean {
        val safeText = PiiSanitizer.sanitize(text)
        if (!isConnected || !setupCompleted || webSocket == null) return false
        if (isModelSpeaking) {
            pendingToolResults.add(safeText)
            return true
        }
        val ws = webSocket ?: return false
        return sendClientContent(ws, safeText)
    }

    private fun flushPendingToolResults() {
        if (!isConnected || !setupCompleted || isModelSpeaking) return
        val ws = webSocket ?: return
        while (true) {
            val next = pendingToolResults.poll() ?: break
            sendClientContent(ws, next)
        }
    }

    private fun sendClientContent(ws: WebSocket, text: String, turnComplete: Boolean = true): Boolean {
        val msg = JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
                )
                .put("turnComplete", turnComplete)
        )
        return ws.send(msg.toString())
    }

    /**
     * Sends a silent context update (e.g. current foreground app, top labels, keyboard state,
     * or stale-frame warning) without triggering an unnecessary spoken turn.
     */
    fun sendContextNote(text: String): Boolean {
        val ws = webSocket ?: return false
        if (!isConnected || !setupCompleted) return false
        val safeText = PiiSanitizer.sanitize(text)
        return sendClientContent(ws, "[SCREEN_CONTEXT] $safeText", turnComplete = false)
    }

    /**
     * Pushes a fresh JPEG frame immediately outside the periodic streaming timer
     * (e.g. right after setupComplete or after any UI action).
     */
    fun pushImmediateFrame(jpegBytes: ByteArray): Boolean {
        val ws = webSocket ?: return false
        if (!isConnected || !setupCompleted) return false
        if (ws.queueSize() > 512L * 1024L) return false
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val videoPayload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "video",
                JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", b64)
            )
        )
        return ws.send(videoPayload.toString())
    }

    private fun setupAudioTrack() {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateOut,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        // Use a generous ~6x jitter buffer so network bursts/delays never stutter playback
        val bufSize = if (minBuf > 0) (minBuf * 6).coerceAtLeast(24576) else 24576

        synchronized(audioLock) {
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateOut)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build().apply { play() }
        }
    }

    private fun applyPreferredOutputRoute() {
        val router = bluetoothRouter ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        synchronized(audioLock) {
            val track = audioTrack ?: return@synchronized
            runCatching {
                val outDev = if (router.isBluetoothRouteActive) router.findBluetoothOutputDevice() else null
                track.setPreferredDevice(outDev)
            }
        }
    }

    private fun pickInitialAudioSourceIndex(): Int {
        // Keep VOICE_COMMUNICATION first when Vayu is actively routing a Bluetooth headset mic.
        if (bluetoothRouter?.isBluetoothRouteActive == true) {
            return 0
        }
        val mode = runCatching { audioManager?.mode }.getOrNull()
        // If another app or call is already using call/VoIP audio mode, start with VOICE_RECOGNITION
        // so we don't collide with VOICE_COMMUNICATION and get silenced zeros.
        return if (mode == AudioManager.MODE_IN_CALL ||
            (mode == AudioManager.MODE_IN_COMMUNICATION && bluetoothRouter?.vayuSetCommunicationMode != true)
        ) {
            1 // VOICE_RECOGNITION
        } else {
            0 // VOICE_COMMUNICATION (best for AEC when no call is active)
        }
    }

    private fun diagnoseMicSilence(recorder: AudioRecord?, sourceName: String): Pair<String, Boolean> {
        val isMuted = runCatching { audioManager?.isMicrophoneMute == true }.getOrDefault(false)
        if (isMuted) {
            return "Microphone is muted on the device" to true
        }
        val mode = runCatching { audioManager?.mode }.getOrNull()
        if (mode == AudioManager.MODE_IN_CALL) {
            return "Phone call is active; microphone is held by the call" to true
        }
        val isSilencedByOs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && recorder != null) {
            runCatching { recorder.activeRecordingConfiguration?.isClientSilenced == true }.getOrDefault(false)
        } else {
            false
        }
        // Do NOT falsely flag Vayu's own MODE_IN_COMMUNICATION (set for Bluetooth headset routing).
        if (mode == AudioManager.MODE_IN_COMMUNICATION && bluetoothRouter?.vayuSetCommunicationMode != true) {
            return "Another app or call is using the microphone (communication mode)" to isSilencedByOs
        }
        if (isSilencedByOs) {
            return "Android silenced Vayu's mic (another app or call has priority)" to true
        }
        return "No audio from $sourceName" to false
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreaming(
        scope: CoroutineScope,
        startSourceIndex: Int = preferredAudioSourceIndex
    ) {
        val prevJob = micJob
        prevJob?.cancel()
        micJob = scope.launch(Dispatchers.IO) {
            // Wait for the previous AudioRecord to fully stop/release before acquiring hardware again.
            if (prevJob != null) {
                runCatching { prevJob.join() }
                delay(120L)
            }
            if (!isActive || !isConnected || !setupCompleted) return@launch

            val btActive = bluetoothRouter?.isBluetoothRouteActive == true
            val candidateRates = if (btActive) listOf(sampleRateIn, 8000) else listOf(sampleRateIn)

            var nextSourceIdx = startSourceIndex.coerceIn(0, audioSourceChain.lastIndex)
            var keepTryingSources = true

            while (keepTryingSources && isActive && isConnected && setupCompleted && !userRequestedStop) {
                keepTryingSources = false

                if (isMicPausedByGuard()) {
                    // Release mic hardware cleanly while MicGuard pauses listening (call/media)
                    onLog("MicGuard paused Live mic capture")
                    stateHolder.update { it.copy(micAmplitude = 0f, userSpectrum = emptyList()) }
                    while (isActive && isConnected && setupCompleted && !userRequestedStop && isMicPausedByGuard()) {
                        delay(200L)
                    }
                    if (!isActive || !isConnected || !setupCompleted || userRequestedStop) return@launch
                    onLog("MicGuard resumed Live mic capture")
                }

                // Try audio sources starting from nextSourceIdx, retrying up to 3 attempts total
                var recorder: AudioRecord? = null
                var activeSourceIdx = nextSourceIdx
                var activeSource = audioSourceChain[activeSourceIdx].first
                var activeSourceName = audioSourceChain[activeSourceIdx].second
                var actualSampleRate = sampleRateIn
                var lastErr = "AudioRecord unavailable"

                for (attempt in 1..3) {
                    if (!isActive || !isConnected || !setupCompleted) return@launch
                    val idx = (nextSourceIdx + attempt - 1).coerceAtMost(audioSourceChain.lastIndex)
                    val (source, sourceName) = audioSourceChain[idx]
                    for (rate in candidateRates) {
                        val minBuf = AudioRecord.getMinBufferSize(
                            rate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT
                        )
                        val bufSize = if (minBuf > 0) (minBuf * 2).coerceAtLeast(4096) else 4096
                        val candidate = runCatching {
                            AudioRecord(
                                source,
                                rate,
                                AudioFormat.CHANNEL_IN_MONO,
                                AudioFormat.ENCODING_PCM_16BIT,
                                bufSize
                            )
                        }.getOrNull()
                        if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                            bluetoothRouter?.applyPreferredInputDevice(candidate)
                            val started = runCatching { candidate.startRecording() }.isSuccess &&
                                candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING
                            if (started) {
                                recorder = candidate
                                activeSourceIdx = idx
                                activeSource = source
                                activeSourceName = sourceName
                                actualSampleRate = rate
                                preferredAudioSourceIndex = idx
                                if (rate != sampleRateIn) {
                                    onLog("Bluetooth SCO mic active at ${rate}Hz (resampling to ${sampleRateIn}Hz)")
                                }
                                break
                            } else {
                                lastErr = "AudioRecord busy on $sourceName@${rate}Hz (attempt $attempt/3)"
                                runCatching { candidate.release() }
                            }
                        } else {
                            lastErr = "AudioRecord failed to initialize on $sourceName@${rate}Hz (attempt $attempt/3)"
                            runCatching { candidate?.release() }
                        }
                    }
                    if (recorder != null) break
                    if (attempt < 3) delay(500L)
                }

                if (recorder == null) {
                    onLog("Mic error: $lastErr")
                    onMicProblem("Microphone busy or permission missing")
                    return@launch
                }

                val useAec = (activeSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION) &&
                    AcousticEchoCanceler.isAvailable()
                if (useAec) {
                    runCatching {
                        echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply {
                            enabled = true
                        }
                    }
                }
                hasActiveAec = (echoCanceler?.enabled == true)

                audioRecord = recorder
                val buffer = ByteArray(1024)
                var lastAmpEmitMs = 0L
                var loggedFirstRealAudio = false
                var zeroDurationStartMs = 0L
                var warnedSilentMic = false
                var speechStartMs = 0L
                var consecutiveReadErrors = 0
                var switchToNextSourceAfterLoop = false

                val hasEchoCanceler = echoCanceler != null
                var bargeInStartMs = 0L

                try {
                    while (isActive && isConnected && setupCompleted) {
                        if (isMicPausedByGuard()) {
                            keepTryingSources = true
                            break
                        }
                        val read = recorder.read(buffer, 0, buffer.size)
                        if (read < 0) {
                            consecutiveReadErrors++
                            if (consecutiveReadErrors >= 5) {
                                onLog("Mic read error ($read) on $activeSourceName")
                                if (activeSourceIdx + 1 < audioSourceChain.size) {
                                    switchToNextSourceAfterLoop = true
                                    break
                                }
                                onMicSilent("Microphone read error ($read) on $activeSourceName")
                                break
                            }
                            delay(80L)
                            continue
                        }
                        if (read > 0) {
                            consecutiveReadErrors = 0
                            // Check if buffer contains real (non-zero) PCM samples
                            var sum = 0L
                            var hasNonZero = false
                            for (i in 0 until read step 2) {
                                val s = ((buffer.getOrElse(i + 1) { 0 }.toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort()
                                val absSample = kotlin.math.abs(s.toInt())
                                if (absSample > 0) hasNonZero = true
                                sum += absSample
                            }

                            val now = System.currentTimeMillis()
                            val avg = ((sum / (read / 2).coerceAtLeast(1)) / 6500f).coerceIn(0f, 1f)
                            val inPlaybackTail = !isModelSpeaking &&
                                (playbackQueue.isNotEmpty() || now < echoTailUntilMs)
                            val gateForEcho = isModelSpeaking || inPlaybackTail

                            if (!gateForEcho) {
                                bargeInStartMs = 0L
                                if (hasNonZero) {
                                    zeroDurationStartMs = 0L
                                    if (warnedSilentMic || !micRecoveryNotified) {
                                        warnedSilentMic = false
                                        if (!micRecoveryNotified) {
                                            micRecoveryNotified = true
                                            onMicRecovered()
                                        }
                                    }
                                    if (!loggedFirstRealAudio) {
                                        loggedFirstRealAudio = true
                                        onLog("First real mic audio buffer sent ($read bytes, source: $activeSourceName)")
                                    }
                                } else {
                                    if (zeroDurationStartMs == 0L) zeroDurationStartMs = now
                                    if (!warnedSilentMic && now - zeroDurationStartMs >= 4_000L) {
                                        warnedSilentMic = true
                                        micRecoveryNotified = false
                                        val (reason, _) = diagnoseMicSilence(recorder, activeSourceName)
                                        onLog("Mic is silent ($activeSourceName): $reason")
                                        // If another fallback source exists and device isn't in a hard phone call / muted,
                                        // automatically switch to the next source without dropping the Live session.
                                        val canSwitchSource = activeSourceIdx + 1 < audioSourceChain.size
                                        val isHardMutedOrCall = runCatching {
                                            audioManager?.isMicrophoneMute == true ||
                                                audioManager?.mode == AudioManager.MODE_IN_CALL
                                        }.getOrDefault(false)
                                        if (canSwitchSource && !isHardMutedOrCall) {
                                            val nextName = audioSourceChain[activeSourceIdx + 1].second
                                            onLog("Switching mic source from $activeSourceName to $nextName")
                                            switchToNextSourceAfterLoop = true
                                            break
                                        }
                                        onMicSilent(reason)
                                    }
                                }

                                smoothedAmp = smoothedAmp * 0.62f + avg * 0.38f
                                if (smoothedAmp > 0.12f) {
                                    if (speechStartMs == 0L) speechStartMs = now
                                    if (now - speechStartMs >= 1_000L) {
                                        userSpokeSinceLastReply = true
                                        lastUserSpeechAtMs = now
                                    }
                                } else {
                                    speechStartMs = 0L
                                }
                                if (now - lastAmpEmitMs >= 50L) {
                                    lastAmpEmitMs = now
                                    if (spectrumEnabledProvider()) {
                                        val bands = VoiceSpectrum.analyzePcm16Mono(buffer, read, actualSampleRate)
                                        stateHolder.updateSpectrum(user = bands, amp = smoothedAmp)
                                    } else {
                                        stateHolder.updateMicAmplitude(smoothedAmp)
                                    }
                                }
                            } else {
                                zeroDurationStartMs = 0L
                                speechStartMs = 0L
                                // Adaptive barge-in guard using configurable sensitivity (0.15..1.0).
                                // With hardware AEC + VOICE_COMMUNICATION active, real audio flows cleanly
                                // to Gemini so natural interruptions work even with softer speech.
                                val sens = interruptSensitivityProvider().coerceIn(0.15f, 1.0f)
                                val minTurnAgeMs = if (hasActiveAec) 220L else 380L
                                val threshold = if (hasActiveAec) {
                                    (0.46f - sens * 0.28f).coerceIn(0.14f, 0.45f)
                                } else {
                                    (0.56f - sens * 0.28f).coerceIn(0.22f, 0.54f)
                                }
                                val holdMs = if (hasActiveAec) {
                                    (260L - (sens * 120L).toLong()).coerceIn(110L, 260L)
                                } else {
                                    (340L - (sens * 120L).toLong()).coerceIn(180L, 340L)
                                }
                                val canBargeIn = isModelSpeaking && (now - modelTurnStartedAtMs >= minTurnAgeMs)
                                if (canBargeIn && avg > threshold) {
                                    if (bargeInStartMs == 0L) bargeInStartMs = now
                                    if (now - bargeInStartMs >= holdMs) {
                                        bargeInStartMs = 0L
                                        onLog("User interruption detected (aec=$hasActiveAec, level=${"%.2f".format(avg)}); pausing AI playback")
                                        interrupted = true
                                        isModelSpeaking = false
                                        echoTailUntilMs = 0L
                                        turnEpoch.incrementAndGet()
                                        flushPlaybackImmediate()
                                        userSpokeSinceLastReply = true
                                        lastUserSpeechAtMs = now
                                        stateHolder.update { it.copy(liveSpeaking = false) }
                                    }
                                } else {
                                    bargeInStartMs = 0L
                                }
                            }

                            // Always send real mic audio (never silentFrame) so Gemini's native
                            // barge-in detects short/soft interruptions on both speakers and earphones.
                            val toSend = if (actualSampleRate != sampleRateIn) {
                                BluetoothRouteLogic.resamplePcm16Mono(buffer, read, actualSampleRate, sampleRateIn)
                            } else {
                                buffer.copyOf(read)
                            }
                            val b64 = Base64.encodeToString(toSend, Base64.NO_WRAP)
                            val audioPayload = JSONObject().put(
                                "realtimeInput",
                                JSONObject().put(
                                    "audio",
                                    JSONObject()
                                        .put("mimeType", "audio/pcm;rate=$sampleRateIn")
                                        .put("data", b64)
                                )
                            )
                            webSocket?.send(audioPayload.toString())
                        }
                    }
                } finally {
                    hasActiveAec = false
                    runCatching { echoCanceler?.release() }
                    echoCanceler = null
                    runCatching { recorder.stop(); recorder.release() }
                    if (audioRecord === recorder) audioRecord = null
                }

                if (switchToNextSourceAfterLoop && isActive && isConnected && setupCompleted && !userRequestedStop) {
                    nextSourceIdx = (activeSourceIdx + 1).coerceAtMost(audioSourceChain.lastIndex)
                    preferredAudioSourceIndex = nextSourceIdx
                    keepTryingSources = true
                    delay(120L)
                }
            }
        }
    }

    private fun startFrameStreaming(
        scope: CoroutineScope,
        captureFrameProvider: suspend () -> ByteArray?,
        screenCaptureEnabled: () -> Boolean
    ) {
        frameJob?.cancel()
        lastSentFrameHash = 0L
        frameJob = scope.launch(Dispatchers.IO) {
            while (isActive && isConnected && setupCompleted) {
                try {
                    val forceTaskFrames = forceFramesDuringTaskProvider()
                    val shouldSend = forceTaskFrames || screenCaptureEnabled() || activeSendScreenFrames
                    if (shouldSend) {
                        val frame = runCatching { captureFrameProvider() }.getOrNull()
                        if (frame != null && frame.isNotEmpty() && isConnected && setupCompleted) {
                            val hash = frame.contentHashCode().toLong() xor (frame.size.toLong() shl 32)
                            if (hash == lastSentFrameHash && !forceTaskFrames) {
                                // Skip duplicate unchanged frame to save bandwidth/quota
                            } else {
                                val ws = webSocket
                                if (ws == null) {
                                    delay(400L)
                                    continue
                                }
                                if (ws.queueSize() > 512L * 1024L) {
                                    delay(400L)
                                    continue
                                }
                                val b64 = Base64.encodeToString(frame, Base64.NO_WRAP)
                                val videoPayload = JSONObject().put(
                                    "realtimeInput",
                                    JSONObject().put(
                                        "video",
                                        JSONObject()
                                            .put("mimeType", "image/jpeg")
                                            .put("data", b64)
                                    )
                                )
                                if (ws.send(videoPayload.toString())) {
                                    lastSentFrameHash = hash
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    onLog("Frame loop warning (auto-continuing): ${t.message}")
                }
                val now = System.currentTimeMillis()
                val powerSaving = runCatching { isPowerSavingProvider() }.getOrDefault(false)
                val highRate = forceTaskFramesNow() ||
                    isActiveTaskOrSpeechProvider() ||
                    isModelSpeaking ||
                    (now - lastUserSpeechAtMs) < 3_000L
                val intervalMs = when {
                    powerSaving && highRate -> 1_000L
                    powerSaving -> 2_000L
                    highRate -> 500L
                    else -> 1_000L
                }
                delay(intervalMs)
            }
        }
    }

    private fun forceFramesDuringTaskProviderSafe(): Boolean =
        runCatching { forceFramesDuringTaskProvider() }.getOrDefault(false)

    private fun forceTaskFramesNow(): Boolean = forceFramesDuringTaskProviderSafe()

    private fun startSilentModelWatchdog(scope: CoroutineScope) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch(Dispatchers.Default) {
            while (isActive && isConnected && setupCompleted) {
                delay(2_000L)
                val now = System.currentTimeMillis()
                if (userSpokeSinceLastReply &&
                    !isModelSpeaking &&
                    lastUserSpeechAtMs > lastServerMsgAtMs &&
                    now - lastUserSpeechAtMs >= 20_000L
                ) {
                    userSpokeSinceLastReply = false
                    onLog("Silent model detected: no response 20s after speech")
                    onSilentModel()
                    break
                }
            }
        }
    }

    private fun parseDurationMs(raw: String): Long? {
        val m = Regex("""([0-9]+(?:\.[0-9]+)?)s""").find(raw) ?: return null
        val sec = m.groupValues.getOrNull(1)?.toDoubleOrNull() ?: return null
        return (sec * 1000.0).toLong().coerceIn(1_000L, 60_000L)
    }

    fun stop() {
        userRequestedStop = true
        stopInternal(resetConnecting = true, clearHandle = true)
    }

    private fun stopInternal(resetConnecting: Boolean, clearHandle: Boolean) {
        isConnected = false
        setupCompleted = false
        if (resetConnecting) isConnecting = false
        isModelSpeaking = false
        modelTurnStartedAtMs = 0L
        echoTailUntilMs = 0L
        interrupted = false
        smoothedAmp = 0f
        userSpokeSinceLastReply = false
        inputTranscriptBuf.clear()
        outputTranscriptBuf.clear()
        if (clearHandle) resumptionHandle = null
        pendingToolResults.clear()
        playbackQueue.clear()
        openTimeoutJob?.cancel()
        openTimeoutJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        micJob?.cancel()
        frameJob?.cancel()
        playbackJob?.cancel()
        micJob = null
        frameJob = null
        playbackJob = null
        runCatching { webSocket?.close(1000, "User stopped") }
        webSocket = null
        hasActiveAec = false
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { audioRecord?.stop(); audioRecord?.release() }
        audioRecord = null
        synchronized(audioLock) {
            runCatching { audioTrack?.stop(); audioTrack?.release() }
            audioTrack = null
        }
        bluetoothRouter?.stopWatchingHeadset()
        bluetoothRouter?.release()
        if (resetConnecting) {
            stateHolder.update {
                it.copy(
                    liveConnected = false,
                    liveConnecting = false,
                    liveSpeaking = false,
                    micAmplitude = 0f,
                    userSpectrum = emptyList(),
                    replySpectrum = emptyList(),
                    activeMicRoute = ActiveMicRoute.PHONE
                )
            }
        }
    }
}
