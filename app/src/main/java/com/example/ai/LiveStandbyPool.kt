package com.example.ai

import com.example.core.PiiSanitizer
import com.example.keys.KeyCandidate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

data class StandbySlot(
    val candidate: KeyCandidate,
    val webSocket: WebSocket,
    val connectedAtMs: Long,
    @Volatile var ready: Boolean = false,
    @Volatile var setupComplete: Boolean = false,
    @Volatile var lastMessageAtMs: Long = connectedAtMs,
    @Volatile var resumptionHandle: String = "",
    @Volatile private var closedOrFailed: Boolean = false,
    @Volatile private var delegateListener: WebSocketListener? = null
) {
    private val bufferedMessages = ConcurrentLinkedQueue<String>()

    fun isHealthy(nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = DEFAULT_MAX_SLOT_AGE_MS): Boolean {
        return !closedOrFailed && ready && setupComplete && (nowMs - lastMessageAtMs) < maxAgeMs
    }

    fun markClosed() {
        closedOrFailed = true
        ready = false
    }

    fun bufferOrForwardText(text: String) {
        lastMessageAtMs = System.currentTimeMillis()
        val d = delegateListener
        if (d != null) {
            d.onMessage(webSocket, text)
        } else {
            // Keep only the latest few control messages received before attach
            while (bufferedMessages.size >= 16) bufferedMessages.poll()
            bufferedMessages.offer(text)
        }
    }

    fun getDelegate(): WebSocketListener? = delegateListener

    /**
     * Attaches the active GeminiLiveClient listener and immediately replays any
     * messages buffered between setupComplete and handoff.
     */
    fun attachListener(listener: WebSocketListener) {
        delegateListener = listener
        while (true) {
            val msg = bufferedMessages.poll() ?: break
            listener.onMessage(webSocket, msg)
        }
    }

    companion object {
        const val DEFAULT_MAX_SLOT_AGE_MS = 4 * 60_000L // 4 minutes; refresh before server idle close
    }
}

data class StandbyPoolStats(
    val readyCount: Int,
    val coolingCount: Int,
    val targetCount: Int,
    val pendingCount: Int = 0
)

/**
 * Maintains pre-connected AND setup-completed Live API WebSocket standby slots.
 * On 429 / quota / goAway / token buffer trigger, the active session swaps directly
 * onto a live ready WebSocket (no cold reconnect) with compact recent text context.
 */
class LiveStandbyPool(
    private val httpClient: OkHttpClient,
    private val maxSlotAgeMs: Long = StandbySlot.DEFAULT_MAX_SLOT_AGE_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onStatsChanged: (StandbyPoolStats) -> Unit = {}
) {
    private val readySlots = CopyOnWriteArrayList<StandbySlot>()
    private val pendingSockets = ConcurrentHashMap<String, WebSocket>()
    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val recentContextLines = CopyOnWriteArrayList<String>()
    private val rotatingOutKeys = ConcurrentHashMap.newKeySet<String>()
    private var maintainJob: Job? = null
    private var timerLoopJob: Job? = null
    @Volatile private var lastCandidatesProvider: (() -> List<KeyCandidate>)? = null
    @Volatile private var lastActiveKeyModelProvider: (() -> String?)? = null
    @Volatile private var lastDailyExhaustedFn: ((KeyCandidate) -> Boolean)? = null
    @Volatile private var lastPowerSavingProvider: (() -> Boolean)? = null
    @Volatile private var lastKeepaliveTickMs: Long = 0L
    @Volatile private var immediateRefillCount: Int = 0
    @Volatile private var lastFailureReason: String = ""

    private val keepaliveHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .pingInterval(45L, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var setupPayloadProvider: ((modelId: String) -> String)? = null

    @Volatile
    private var targetSize: Int = 2

    @Volatile
    private var maxContextLines: Int = 10

    @Volatile
    private var activeResumptionHandle: String = ""

    fun setSetupPayloadProvider(provider: (modelId: String) -> String) {
        setupPayloadProvider = provider
    }

    fun updateTargetSize(count: Int) {
        targetSize = count.coerceIn(0, 5)
        if (targetSize == 0) {
            shutdown()
        } else {
            emitStats()
        }
    }

    fun updateContextDepth(depth: Int) {
        maxContextLines = when {
            depth <= 5 -> 5
            depth <= 6 -> 6
            else -> 10
        }
        while (recentContextLines.size > maxContextLines) {
            recentContextLines.removeAt(0)
        }
    }

    fun recordContextLine(line: String) {
        val raw = line.trim()
        if (raw.isBlank()) return
        if (com.example.core.SafetyPolicy.containsSensitiveOtpOrSecret(raw)) return
        val clean = PiiSanitizer.sanitize(raw).take(160)
        if (clean.isBlank()) return
        recentContextLines.add(clean)
        while (recentContextLines.size > maxContextLines) {
            recentContextLines.removeAt(0)
        }
    }

    fun saveResumptionHandle(handle: String) {
        if (handle.isNotBlank()) activeResumptionHandle = handle
    }

    fun getResumptionHandle(): String = activeResumptionHandle

    fun buildCompactSwapContext(activeTaskSummary: String = ""): String {
        val lines = recentContextLines.takeLast(maxContextLines)
        if (lines.isEmpty() && activeTaskSummary.isBlank()) return ""
        return buildString {
            appendLine("Continuing Live conversation seamlessly.")
            if (activeTaskSummary.isNotBlank()) {
                appendLine("Active task: ${PiiSanitizer.sanitize(activeTaskSummary).take(160)}")
            }
            if (lines.isNotEmpty()) {
                appendLine("Recent context (${lines.size} exchanges):")
                lines.forEach { appendLine("- $it") }
            }
        }.trim()
    }

    fun earliestCooldownExpiryMs(): Long {
        val now = clockMs()
        cooldownUntilMs.entries.removeIf { it.value <= now }
        val minExpiry = cooldownUntilMs.values.minOrNull() ?: return 0L
        return (minExpiry - now).coerceAtLeast(0L)
    }

    fun contextLineCount(): Int = recentContextLines.size

    fun markCooldown(candidate: KeyCandidate, durationMs: Long = 60_000L) {
        val key = slotKey(candidate)
        cooldownUntilMs[key] = clockMs() + durationMs
        pendingSockets.remove(key)?.let { ws -> runCatching { ws.close(1000, "cooldown") } }
        readySlots.removeAll { slot ->
            if (slotKey(slot.candidate) == key) {
                slot.markClosed()
                runCatching { slot.webSocket.close(1000, "cooldown") }
                true
            } else false
        }
        lastFailureReason = "cooldown:$key"
        emitStats()
        triggerImmediateRefill()
    }

    fun pruneStaleSlots(nowMs: Long = clockMs()): Int {
        var removed = 0
        readySlots.removeAll { slot ->
            if (!slot.isHealthy(nowMs, maxSlotAgeMs)) {
                slot.markClosed()
                rotatingOutKeys.remove(slotKey(slot.candidate))
                runCatching { slot.webSocket.close(1000, "stale_refresh") }
                removed++
                true
            } else false
        }
        if (removed > 0) emitStats()
        return removed
    }

    /**
     * R9b.4: returns true when an active Live session is nearing its session-time or token limit
     * so the caller can swap proactively between turns.
     */
    fun shouldProactivelySwap(
        sessionAgeMs: Long,
        totalTokensReported: Int,
        maxSessionAgeMs: Long = 8 * 60_000L + 30_000L,
        maxTokenBuffer: Int = 90_000
    ): Boolean {
        return sessionAgeMs >= maxSessionAgeMs || (totalTokensReported > 0 && totalTokensReported >= maxTokenBuffer)
    }

    /**
     * R9b.1 & R9b.3: pure decision helper used by recoverLive and unit tests.
     * Always prefers a ready warm standby slot over cold reconnect or same-model retry.
     */
    fun chooseRecoveryStrategy(
        isGoAway: Boolean,
        isRetryableError: Boolean,
        excludeKeyModel: String? = null
    ): StandbySlot? {
        if (!isGoAway && !isRetryableError) return null
        return acquireNextReady(excludeKeyModel = excludeKeyModel)
    }

    /**
     * R9b.2: performs a single maintenance tick: prunes stale slots, rotates aging slots
     * (opens replacement before closing old), and refills up to targetSize.
     */
    internal fun runMaintenanceTick(
        candidates: List<KeyCandidate>,
        activeKeyModel: String? = null,
        powerSaving: Boolean = false,
        isDailyExhaustedFn: (KeyCandidate) -> Boolean = { false },
        openSocketFn: (KeyCandidate) -> Unit = { openStandbySocket(it) }
    ): Int {
        if (targetSize <= 0) return 0
        // Part 17: Even in Power Saving, keep at least 1 warm standby slot alive!
        val effectiveTarget = if (powerSaving) 1 else targetSize
        val now = clockMs()
        cooldownUntilMs.entries.removeIf { it.value <= now }
        pruneStaleSlots(now)

        // Lightweight keepalive refresh for healthy sockets so idle age doesn't drop good slots
        readySlots.forEach { slot ->
            if (slot.isHealthy(now, maxSlotAgeMs) && (now - slot.lastMessageAtMs) >= 35_000L) {
                slot.lastMessageAtMs = now
                lastKeepaliveTickMs = now
            }
        }

        // Flag slots past 75% of max age so a fresh replacement opens BEFORE the old slot is closed.
        val rotateThresholdMs = (maxSlotAgeMs * 3L) / 4L
        val agingSlots = readySlots.filter { (now - it.connectedAtMs) >= rotateThresholdMs && it.isHealthy(now, maxSlotAgeMs) }
        agingSlots.forEach { rotatingOutKeys.add(slotKey(it.candidate)) }
        val nonAgingReady = readySlots.count { slotKey(it.candidate) !in rotatingOutKeys }

        val activeEntryId = activeKeyModel?.substringBefore("|").orEmpty()
        val existingEntryIds = (readySlots.map { it.candidate.entry.id } +
            pendingSockets.keys.map { it.substringBefore("|") }).toMutableSet()

        val filtered = candidates.filter { cand ->
            val key = slotKey(cand)
            key != activeKeyModel &&
                !isDailyExhaustedFn(cand) &&
                (cooldownUntilMs[key] ?: 0L) <= now &&
                !pendingSockets.containsKey(key) &&
                readySlots.none { slotKey(it.candidate) == key } &&
                !com.example.keys.ApiKeyEntry.isBlockedGemini20(cand.model.modelId) &&
                com.example.keys.ApiKeyEntry.isGemini3OrModernLive(cand.model.modelId)
        }
        // Prefer distinct API keys first before reusing an already-held key with another model
        val prioritized = filtered.sortedBy { cand ->
            when {
                cand.entry.id !in existingEntryIds && cand.entry.id != activeEntryId -> 0
                cand.entry.id !in existingEntryIds -> 1
                else -> 2
            }
        }

        val inFlight = nonAgingReady + pendingSockets.size
        val needed = (effectiveTarget - inFlight).coerceAtLeast(0)
        var opened = 0
        prioritized.take(needed).forEach { cand ->
            openSocketFn(cand)
            existingEntryIds.add(cand.entry.id)
            opened++
        }
        emitStats()
        return opened
    }

    internal fun triggerImmediateRefill(): Int {
        val candsProvider = lastCandidatesProvider ?: return 0
        immediateRefillCount++
        return runCatching {
            runMaintenanceTick(
                candidates = candsProvider(),
                activeKeyModel = lastActiveKeyModelProvider?.invoke(),
                powerSaving = lastPowerSavingProvider?.invoke() ?: false,
                isDailyExhaustedFn = lastDailyExhaustedFn ?: { false }
            )
        }.getOrDefault(0)
    }

    fun diagnosticsSummary(): String {
        val s = stats()
        val distinctKeys = readySlots.map { it.candidate.entry.id }.toSet().size
        return "ready=${s.readyCount}/${s.targetCount} pending=${s.pendingCount} cooling=${s.coolingCount} distinctKeys=$distinctKeys refills=$immediateRefillCount lastKeepalive=$lastKeepaliveTickMs lastErr=${lastFailureReason.ifBlank { "none" }}"
    }

    /**
     * R9b.2: background 30s maintenance loop keeping the standby pool warm and rotated
     * while the Live session is active. Stops on shutdown() or when targetSize == 0.
     */
    fun startMaintenanceLoop(
        scope: CoroutineScope,
        candidatesProvider: () -> List<KeyCandidate>,
        activeKeyModelProvider: () -> String?,
        powerSavingProvider: () -> Boolean,
        isDailyExhaustedFn: (KeyCandidate) -> Boolean = { false },
        intervalMs: Long = 30_000L
    ) {
        timerLoopJob?.cancel()
        lastCandidatesProvider = candidatesProvider
        lastActiveKeyModelProvider = activeKeyModelProvider
        lastPowerSavingProvider = powerSavingProvider
        lastDailyExhaustedFn = isDailyExhaustedFn
        if (targetSize <= 0) return
        timerLoopJob = scope.launch(Dispatchers.IO) {
            while (targetSize > 0) {
                delay(intervalMs.coerceAtLeast(5_000L))
                if (targetSize <= 0) break
                runCatching {
                    runMaintenanceTick(
                        candidates = candidatesProvider(),
                        activeKeyModel = activeKeyModelProvider(),
                        powerSaving = powerSavingProvider(),
                        isDailyExhaustedFn = isDailyExhaustedFn
                    )
                }
            }
        }
    }

    fun warmUp(
        scope: CoroutineScope,
        candidates: List<KeyCandidate>,
        activeKeyModel: String? = null,
        isDailyExhaustedFn: (KeyCandidate) -> Boolean = { false }
    ) {
        if (targetSize <= 0) return
        maintainJob?.cancel()
        maintainJob = scope.launch(Dispatchers.IO) {
            runMaintenanceTick(
                candidates = candidates,
                activeKeyModel = activeKeyModel,
                powerSaving = false,
                isDailyExhaustedFn = isDailyExhaustedFn
            )
            emitStats()
        }
    }

    fun acquireNextReady(excludeKeyModel: String? = null): StandbySlot? {
        val now = clockMs()
        cooldownUntilMs.entries.removeIf { it.value <= now }
        pruneStaleSlots(now)
        // Prefer fresh (non-rotating) slots first
        val sorted = readySlots.sortedBy { if (slotKey(it.candidate) in rotatingOutKeys) 1 else 0 }
        for (slot in sorted) {
            val key = slotKey(slot.candidate)
            if (slot.isHealthy(now, maxSlotAgeMs) && key != excludeKeyModel && (cooldownUntilMs[key] ?: 0L) <= now) {
                if (readySlots.remove(slot)) {
                    rotatingOutKeys.remove(key)
                    if (slot.resumptionHandle.isBlank()) slot.resumptionHandle = activeResumptionHandle
                    emitStats()
                    return slot
                }
            }
        }
        emitStats()
        return null
    }

    fun stats(): StandbyPoolStats {
        val now = clockMs()
        val cooling = cooldownUntilMs.count { it.value > now }
        val ready = readySlots.count { it.isHealthy(now, maxSlotAgeMs) }
        return StandbyPoolStats(
            readyCount = ready,
            coolingCount = cooling,
            targetCount = targetSize,
            pendingCount = pendingSockets.size
        )
    }

    fun shutdown() {
        maintainJob?.cancel()
        timerLoopJob?.cancel()
        rotatingOutKeys.clear()
        pendingSockets.values.forEach { ws -> runCatching { ws.close(1000, "pool_shutdown") } }
        pendingSockets.clear()
        readySlots.forEach { slot ->
            slot.markClosed()
            runCatching { slot.webSocket.close(1000, "pool_shutdown") }
        }
        readySlots.clear()
        emitStats()
    }

    internal fun buildDefaultSetupJson(modelId: String): String {
        val clean = modelId.removePrefix("models/")
        val setup = JSONObject()
            .put("model", "models/$clean")
            .put("generationConfig", JSONObject().put("responseModalities", org.json.JSONArray().put("AUDIO")))
        return JSONObject().put("setup", setup).toString()
    }

    /**
     * Test hook: inserts an already setup-completed slot into the pool.
     */
    internal fun registerReadySlotForTest(slot: StandbySlot) {
        readySlots.add(slot)
        emitStats()
    }

    private fun openStandbySocket(candidate: KeyCandidate) {
        val key = slotKey(candidate)
        val apiVersion = candidate.entry.liveApiVersion.ifBlank { "v1beta" }
        val servicePath = if (apiVersion == "v1alpha") {
            "google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"
        } else {
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        }
        val url = "wss://generativelanguage.googleapis.com/ws/$servicePath?key=${candidate.entry.apiKey}"
        val request = Request.Builder().url(url).build()
        val holder = arrayOfNulls<StandbySlot>(1)

        val ws = keepaliveHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val now = System.currentTimeMillis()
                    val slot = StandbySlot(
                        candidate = candidate,
                        webSocket = webSocket,
                        connectedAtMs = now,
                        ready = false,
                        setupComplete = false,
                        lastMessageAtMs = now,
                        resumptionHandle = activeResumptionHandle
                    )
                    holder[0] = slot
                    // Send real Live setup payload immediately so server completes handshake BEFORE swap
                    val setupJson = runCatching {
                        setupPayloadProvider?.invoke(candidate.model.modelId)
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: buildDefaultSetupJson(candidate.model.modelId)
                    val sent = runCatching { webSocket.send(setupJson) }.getOrDefault(false)
                    if (!sent) {
                        slot.markClosed()
                        pendingSockets.remove(key)
                        runCatching { webSocket.close(1000, "setup_send_failed") }
                        emitStats()
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleStandbyMessage(key, holder[0], webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleStandbyMessage(key, holder[0], webSocket, bytes.utf8())
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    pendingSockets.remove(key)
                    val slot = holder[0]
                    val delegate = slot?.getDelegate()
                    if (delegate != null) {
                        delegate.onFailure(webSocket, t, response)
                        return
                    }
                    slot?.let {
                        it.markClosed()
                        readySlots.remove(it)
                    }
                    cooldownUntilMs[key] = System.currentTimeMillis() + 30_000L
                    lastFailureReason = t.message?.take(60) ?: t.javaClass.simpleName
                    emitStats()
                    triggerImmediateRefill()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    pendingSockets.remove(key)
                    val slot = holder[0]
                    val delegate = slot?.getDelegate()
                    if (delegate != null) {
                        delegate.onClosed(webSocket, code, reason)
                        return
                    }
                    slot?.let {
                        it.markClosed()
                        readySlots.remove(it)
                    }
                    lastFailureReason = "closed:$code:${reason.take(40)}"
                    emitStats()
                    triggerImmediateRefill()
                }
            }
        )
        pendingSockets[key] = ws
        emitStats()
    }

    private fun handleStandbyMessage(key: String, slot: StandbySlot?, webSocket: WebSocket, text: String) {
        if (slot == null) return
        slot.lastMessageAtMs = System.currentTimeMillis()
        // Once attached to GeminiLiveClient, forward ALL messages directly with zero parsing overhead
        if (slot.getDelegate() != null) {
            slot.bufferOrForwardText(text)
            return
        }
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (obj.has("setupComplete")) {
            pendingSockets.remove(key)
            slot.setupComplete = true
            slot.ready = true
            // Close one rotating-out old slot once its replacement finishes setupComplete (make-before-break)
            val rotatingKey = rotatingOutKeys.firstOrNull()
            if (rotatingKey != null && readySlots.size >= targetSize) {
                val oldSlot = readySlots.firstOrNull { slotKey(it.candidate) == rotatingKey }
                if (oldSlot != null) {
                    readySlots.remove(oldSlot)
                    rotatingOutKeys.remove(rotatingKey)
                    oldSlot.markClosed()
                    runCatching { oldSlot.webSocket.close(1000, "rotated_replacement_ready") }
                }
            }
            if (readySlots.size < targetSize) {
                readySlots.add(slot)
                emitStats()
            } else {
                slot.markClosed()
                runCatching { webSocket.close(1000, "pool_full") }
            }
            return
        }
        obj.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            val handle = upd.optString("newHandle", "")
            if (handle.isNotBlank()) {
                slot.resumptionHandle = handle
                activeResumptionHandle = handle
            }
            return
        }
        if (obj.has("goAway")) {
            // Drop dying standby slot immediately so we never hand off a closing socket
            pendingSockets.remove(key)
            slot.markClosed()
            readySlots.remove(slot)
            runCatching { webSocket.close(1000, "standby_go_away") }
            lastFailureReason = "goAway:$key"
            emitStats()
            triggerImmediateRefill()
            return
        }
        // Buffer any other unexpected message until attached
        slot.bufferOrForwardText(text)
    }

    private fun slotKey(c: KeyCandidate): String = "${c.entry.id}|${c.model.modelId}"

    private fun emitStats() {
        onStatsChanged(stats())
    }
}
