package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Fallback SpeechRecognizer + TTS controller.
 * In unified Live mode, continuous PCM AudioRecord in GeminiLiveClient is used
 * so there are zero start/end beeps. If SpeechRecognizer is ever invoked as a
 * fallback, system/notification/music streams are briefly muted in try/finally
 * and reliably restored so Android's recognition beep never chimes.
 */
class VoiceController(
    private val context: Context,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onAmplitude: (Float) -> Unit,
    private val onStateChange: (Boolean) -> Unit,
    private val isPausedByGuard: () -> Boolean = { false },
    private val silenceTimeoutProvider: () -> Long = { 1800L },
    private val onSilenceOutcome: (timeoutMs: Long, cutOffEarly: Boolean, waitedTooLong: Boolean) -> Unit = { _, _, _ -> }
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var handsFreeActive = false
    @Volatile private var activeListening = false
    private var currentLocaleTag = "en-IN"
    @Volatile private var lastChosenSilenceMs = 1800L
    @Volatile private var lastListenStartedAtMs = 0L

    fun isListening(): Boolean = activeListening

    private var savedVolumes: Map<Int, Int>? = null
    private val restoreVolumeRunnable = Runnable { restoreStreams() }

    init {
        tts = TextToSpeech(context) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.forLanguageTag("en-IN")
            }
        }
    }

    private fun muteBeepStreams() {
        val am = audioManager ?: return
        if (savedVolumes != null) return
        val streams = listOf(
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_MUSIC
        )
        val snapshot = mutableMapOf<Int, Int>()
        try {
            streams.forEach { stream ->
                snapshot[stream] = am.getStreamVolume(stream)
                runCatching { am.setStreamVolume(stream, 0, 0) }
            }
            savedVolumes = snapshot
            // Safety timer so volumes are never stuck muted
            mainHandler.removeCallbacks(restoreVolumeRunnable)
            mainHandler.postDelayed(restoreVolumeRunnable, 2200L)
        } catch (_: Throwable) {
            restoreStreams()
        }
    }

    private fun restoreStreams() {
        mainHandler.removeCallbacks(restoreVolumeRunnable)
        val am = audioManager ?: return
        val snapshot = savedVolumes ?: return
        savedVolumes = null
        try {
            snapshot.forEach { (stream, vol) ->
                runCatching { am.setStreamVolume(stream, vol, 0) }
            }
        } catch (_: Throwable) {
            // Best-effort restore
        }
    }

    fun startListening(handsFree: Boolean = false, languageTag: String = "en-IN") {
        if (isPausedByGuard()) {
            onStateChange(false)
            return
        }
        handsFreeActive = handsFree
        currentLocaleTag = languageTag
        mainHandler.post {
            if (isPausedByGuard() || !SpeechRecognizer.isRecognitionAvailable(context)) {
                onStateChange(false)
                return@post
            }
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                // Supports Hindi, English, and Hinglish code-mixed utterances
                putExtra(
                    RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES,
                    arrayListOf("en-IN", "hi-IN", "en-US")
                )
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                lastChosenSilenceMs = silenceTimeoutProvider().coerceIn(900L, 4000L)
                lastListenStartedAtMs = System.currentTimeMillis()
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, lastChosenSilenceMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, (lastChosenSilenceMs * 0.8f).toLong())
            }
            muteBeepStreams()
            try {
                recognizer?.startListening(intent)
                activeListening = true
                onStateChange(true)
            } catch (_: Throwable) {
                restoreStreams()
                activeListening = false
                onStateChange(false)
            } finally {
                // Restore shortly after start chime window if callback hasn't fired
                mainHandler.postDelayed(restoreVolumeRunnable, 750L)
            }
        }
    }

    fun stopListening() {
        handsFreeActive = false
        activeListening = false
        mainHandler.post {
            try {
                recognizer?.stopListening()
            } finally {
                restoreStreams()
            }
            onAmplitude(0f)
            onStateChange(false)
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        if (text.isBlank()) return
        mainHandler.post {
            if (!ttsReady) return@post
            restoreStreams()
            val queue = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts?.speak(text, queue, null, "vayu_${System.nanoTime()}")
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            runCatching { tts?.stop() }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            mainHandler.postDelayed(restoreVolumeRunnable, 250L)
            activeListening = true
            onStateChange(true)
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            onAmplitude(normalized)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            restoreStreams()
            activeListening = false
            onAmplitude(0f)
            onStateChange(false)
        }

        override fun onError(error: Int) {
            restoreStreams()
            activeListening = false
            onAmplitude(0f)
            onStateChange(false)
            if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                onSilenceOutcome(lastChosenSilenceMs, false, true)
            } else if (error == SpeechRecognizer.ERROR_NO_MATCH) {
                onSilenceOutcome(lastChosenSilenceMs, true, false)
            }
            if (handsFreeActive) {
                mainHandler.postDelayed({
                    if (handsFreeActive && !isPausedByGuard()) startListening(true, currentLocaleTag)
                }, 900L)
            }
        }

        override fun onResults(results: Bundle?) {
            restoreStreams()
            activeListening = false
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            val waitedMs = if (lastListenStartedAtMs > 0L) System.currentTimeMillis() - lastListenStartedAtMs else 0L
            if (text.isNotBlank()) {
                onSilenceOutcome(lastChosenSilenceMs, false, waitedMs > lastChosenSilenceMs + 4500L)
                onFinalText(text)
            }
            onStateChange(false)
            if (handsFreeActive) {
                mainHandler.postDelayed({
                    if (handsFreeActive && !isPausedByGuard()) startListening(true, currentLocaleTag)
                }, 600L)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) onPartialText(text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    fun destroy() {
        handsFreeActive = false
        activeListening = false
        mainHandler.post {
            restoreStreams()
            runCatching { recognizer?.destroy() }
            recognizer = null
            runCatching { tts?.stop(); tts?.shutdown() }
            tts = null
        }
    }
}
