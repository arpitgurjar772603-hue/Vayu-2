package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.example.core.WakeWordSensitivity
import java.util.Locale
import kotlin.math.min

enum class WakeWordState {
    OFF,
    LISTENING,
    WAKE_DETECTED,
    HANDED_OVER,
    RESUMING
}

data class WakeWordMatch(
    val matched: Boolean,
    val trailingCommand: String = "",
    val matchedVariant: String = "",
    val distance: Int = Int.MAX_VALUE,
    val rejectedReason: String = ""
)

/**
 * Clean abstraction so a dedicated offline KWS engine (e.g. Vosk / Sherpa-ONNX)
 * can drop in later without changing WakeWordEngine callers.
 */
interface WakeWordDetector {
    fun start()
    fun stop()
    fun isRunning(): Boolean
}

/**
 * Pure wake-word matcher separated for JVM unit testing.
 * Supports Devanagari, transliterations, common mis-hearings, user custom variants,
 * extended greetings, Levenshtein edit distance & phonetic normalization, and trailing command capture.
 */
object WakeWordMatcher {
    private val greetings = listOf(
        "hello", "hey", "hi", "ok", "okay", "suno", "arey", "arre", "oyo", "ae", "ai",
        "हे", "हेलो", "हाय", "ओके", "सुनो", "अरे"
    )

    private val defaultVayuVariants = listOf(
        "vayu", "वायु", "bayu", "wayu", "vaayu", "vayo", "vaayo",
        "why you", "buy you", "value", "baju", "mayu", "hayu", "aayu", "vayoo", "vau"
    )

    fun normalize(text: String): String {
        return text.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}\s\u0900-\u097F]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun phoneticKey(word: String): String {
        return word.lowercase(Locale.ROOT)
            .replace("वायु", "vayu")
            .replace("aa", "a")
            .replace("oo", "u")
            .replace("ee", "i")
            .replace("w", "v")
            .replace("b", "v")
            .replace("ph", "f")
            .replace("bh", "v")
            .replace("y", "i")
            .replace(Regex("(.)\\1+"), "$1")
    }

    fun generateVariants(wakeWord: String, extraVariants: List<String> = emptyList()): List<String> {
        val base = normalize(wakeWord).ifBlank { "vayu" }
        return buildSet {
            add(base)
            if (base == "vayu" || base == "वायु") {
                addAll(defaultVayuVariants)
            } else {
                add(base.replace("v", "w"))
                add(base.replace("w", "v"))
                add(base.replace("v", "b"))
                add(base.replace("aa", "a"))
                add(base.replace("a", "aa"))
            }
            extraVariants.map { normalize(it) }.filter { it.isNotBlank() }.forEach { add(it) }
        }.toList().sortedByDescending { it.length }
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            curr.copyInto(prev)
        }
        return prev[b.length]
    }

    fun match(
        utterance: String,
        wakeWord: String,
        extraVariants: List<String> = emptyList(),
        sensitivity: WakeWordSensitivity = WakeWordSensitivity.NORMAL
    ): WakeWordMatch {
        val cleanText = normalize(utterance)
        if (cleanText.isEmpty()) return WakeWordMatch(false, rejectedReason = "empty")

        val variants = generateVariants(wakeWord, extraVariants)
        val candidates = buildList {
            for (v in variants) {
                greetings.forEach { g -> add("$g $v" to v) }
                add(v to v)
            }
        }.sortedByDescending { it.first.length }

        // 1. Exact prefix / greeting-prefixed match
        for ((prefix, baseVar) in candidates) {
            if (cleanText == prefix) {
                return WakeWordMatch(true, "", baseVar, distance = 0)
            }
            if (cleanText.startsWith("$prefix ")) {
                return WakeWordMatch(true, cleanText.removePrefix("$prefix ").trim(), baseVar, distance = 0)
            }
        }

        if (sensitivity == WakeWordSensitivity.STRICT) {
            return WakeWordMatch(false, rejectedReason = "strict_no_exact_match:$cleanText")
        }

        // 2. Fuzzy + phonetic matching on the first 1..2 tokens (skip optional greeting token)
        val tokens = cleanText.split(" ")
        val startIdx = if (tokens.size >= 2 && tokens[0] in greetings) 1 else 0
        val head1 = tokens.getOrNull(startIdx).orEmpty()
        val head2 = if (tokens.size > startIdx + 1) "$head1 ${tokens[startIdx + 1]}" else head1
        val maxRatio = sensitivity.maxEditRatio

        var bestDist = Int.MAX_VALUE
        var bestVar = ""
        for (v in variants) {
            val probe = if (v.contains(" ")) head2 else head1
            if (probe.length < 3) continue
            val d = levenshtein(probe, v)
            val ratio = d.toFloat() / maxOf(v.length, probe.length).coerceAtLeast(1)
            val phonSame = phoneticKey(probe) == phoneticKey(v) && probe.length >= 3
            if (d < bestDist) {
                bestDist = d
                bestVar = v
            }
            if (ratio <= maxRatio || phonSame) {
                val consumed = if (v.contains(" ")) startIdx + 2 else startIdx + 1
                val trailing = tokens.drop(consumed).joinToString(" ").trim()
                return WakeWordMatch(true, trailing, v, distance = if (phonSame && d > 1) 1 else d)
            }
        }
        return WakeWordMatch(
            matched = false,
            distance = bestDist,
            rejectedReason = "near_miss:$cleanText best=$bestVar dist=$bestDist"
        )
    }
}

/**
 * Lightweight local wake-word listener using Android SpeechRecognizer behind [WakeWordDetector].
 * Features:
 * - Explicit state machine (OFF, LISTENING, WAKE_DETECTED, HANDED_OVER, RESUMING)
 * - 1.5s cooldown & self-trigger guard
 * - Offline-preferring SpeechRecognizer (hi-IN/en-IN) with safe beep mute/restore in try/finally
 * - Partial & final trailing-command extraction
 * - Exponential backoff on errors
 */
class WakeWordEngine(
    private val context: Context,
    private val wakeWordProvider: () -> String,
    private val onWakeDetected: (trailingCommand: String) -> Unit,
    private val onLog: (String) -> Unit = {},
    private val onAmbientUtterance: (utterance: String) -> Unit = {},
    private val extraVariantsProvider: () -> List<String> = { emptyList() },
    private val sensitivityProvider: () -> WakeWordSensitivity = { WakeWordSensitivity.NORMAL },
    private val onStateChanged: (WakeWordState) -> Unit = {},
    private val onNearMiss: (String) -> Unit = {},
    private val isBlockedBySystem: () -> Boolean = { false }
) : WakeWordDetector {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var running = false
    @Volatile private var restarting = false
    @Volatile private var consecutiveErrors = 0
    @Volatile private var lastTriggerMs = 0L
    @Volatile private var ignoreUntilMs = 0L
    @Volatile var state: WakeWordState = WakeWordState.OFF
        private set

    override fun isRunning(): Boolean = running

    fun markSelfSpeakingCooldown(cooldownMs: Long = 1500L) {
        ignoreUntilMs = maxOf(ignoreUntilMs, System.currentTimeMillis() + cooldownMs)
    }

    fun markHandedOver() {
        updateState(WakeWordState.HANDED_OVER)
    }

    fun resumeAfterTurn(delayMs: Long = 600L) {
        updateState(WakeWordState.RESUMING)
        markSelfSpeakingCooldown(1200L)
        mainHandler.postDelayed({
            if (!isBlockedBySystem()) {
                start()
            } else {
                updateState(WakeWordState.OFF)
            }
        }, delayMs)
    }

    private fun updateState(next: WakeWordState) {
        if (state != next) {
            state = next
            onStateChanged(next)
        }
    }

    override fun start() {
        if (running) return
        if (isBlockedBySystem()) {
            updateState(WakeWordState.OFF)
            onLog("Wake word paused by system guard (call/battery/screen)")
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            onLog("Wake word skipped: RECORD_AUDIO not granted")
            updateState(WakeWordState.OFF)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onLog("Wake word unavailable: SpeechRecognizer not supported on device")
            updateState(WakeWordState.OFF)
            return
        }
        running = true
        consecutiveErrors = 0
        updateState(WakeWordState.LISTENING)
        mainHandler.post { createAndListen() }
    }

    override fun stop() {
        running = false
        restarting = false
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
        if (state != WakeWordState.HANDED_OVER) {
            updateState(WakeWordState.OFF)
        }
    }

    private fun createAndListen() {
        if (!running) return
        if (isBlockedBySystem()) {
            stop()
            return
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val prevMuted = runCatching {
            am?.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
        }.getOrNull()
        try {
            if (prevMuted != null && prevMuted > 0 && am != null) {
                runCatching { am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0) }
            }
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }
            recognizer?.startListening(intent)
        } catch (err: Exception) {
            onLog("Wake word start warning: ${err.message}")
            scheduleBackoffRestart()
        } finally {
            if (prevMuted != null && prevMuted > 0 && am != null) {
                mainHandler.postDelayed({
                    runCatching { am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0) }
                }, 420L)
            }
        }
    }

    private fun scheduleBackoffRestart(minDelayMs: Long = 220L) {
        if (!running || restarting || isBlockedBySystem()) return
        consecutiveErrors = (consecutiveErrors + 1).coerceAtMost(5)
        val delayMs = when (consecutiveErrors) {
            1 -> maxOf(minDelayMs, 300L)
            2 -> maxOf(minDelayMs, 800L)
            3 -> maxOf(minDelayMs, 1500L)
            else -> maxOf(minDelayMs, 3000L)
        }
        restarting = true
        mainHandler.postDelayed({
            restarting = false
            if (running && !isBlockedBySystem()) createAndListen()
        }, delayMs)
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running || restarting || isBlockedBySystem()) return
        restarting = true
        mainHandler.postDelayed({
            restarting = false
            if (running && !isBlockedBySystem()) createAndListen()
        }, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { consecutiveErrors = 0 }
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    stop()
                    return
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_AUDIO -> scheduleBackoffRestart(1200L)
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleRestart(220L)
                else -> scheduleBackoffRestart(450L)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            checkMatches(matches, isPartial = true)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            if (checkMatches(matches, isPartial = false)) return
            matches.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }?.let { ambient ->
                onAmbientUtterance(ambient)
            }
            scheduleRestart(220L)
        }
    }

    private fun checkMatches(matches: List<String>, isPartial: Boolean): Boolean {
        val now = System.currentTimeMillis()
        if (now < ignoreUntilMs || (now - lastTriggerMs) < 1500L) return false
        val wake = wakeWordProvider()
        val extras = extraVariantsProvider()
        val sens = sensitivityProvider()
        for (phrase in matches) {
            val res = WakeWordMatcher.match(phrase, wake, extras, sens)
            if (res.matched) {
                if (isPartial && res.trailingCommand.isNotEmpty() && res.trailingCommand.length < 3) continue
                handleWake(res.trailingCommand, res.matchedVariant)
                return true
            } else if (!isPartial && res.rejectedReason.startsWith("near_miss") && res.distance <= 3) {
                onNearMiss(res.rejectedReason)
            }
        }
        return false
    }

    private fun handleWake(trailingCommand: String, variant: String) {
        if (!running) return
        lastTriggerMs = System.currentTimeMillis()
        updateState(WakeWordState.WAKE_DETECTED)
        val wake = wakeWordProvider().ifBlank { "Vayu" }
        onLog("Wake word '$wake' detected (via '$variant')")
        updateState(WakeWordState.HANDED_OVER)
        stop()
        onWakeDetected(trailingCommand)
    }
}
