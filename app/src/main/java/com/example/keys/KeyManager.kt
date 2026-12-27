package com.example.keys

import com.example.core.PiiSanitizer
import com.example.data.KeystoreSecretStorage
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import javax.net.ssl.SSLException

enum class RateLimitKind {
    NONE,
    PER_MINUTE,
    DAILY,
    AUTH_ERROR,
    MODEL_NOT_FOUND
}

/**
 * Central error taxonomy shared by Live WebSocket sessions and REST generateContent calls.
 */
sealed class ErrorKind(val label: String) {
    data object ModelNotFound : ErrorKind("Model not found")
    data object BadRequest : ErrorKind("Bad request")
    data object AuthError : ErrorKind("Auth error")
    data class RateLimitPerMinute(val retryDelayMs: Long? = null) : ErrorKind("Rate limit (RPM)")
    data object DailyQuota : ErrorKind("Daily quota")
    data object ServerOverloaded : ErrorKind("Server overloaded")
    data object Timeout : ErrorKind("Timeout")
    data object NoInternet : ErrorKind("No internet")
    data object ConnectionDropped : ErrorKind("Connection dropped")
    data class ServerGoAway(val timeLeftMs: Long = 5_000L) : ErrorKind("Server goAway")
    data object SessionEndedEarly : ErrorKind("Session ended early")
    data object ContentBlocked : ErrorKind("Content blocked")
    data object MalformedJson : ErrorKind("Malformed JSON")
    data object FrameTooLarge : ErrorKind("Frame too large")
    data object MicProblem : ErrorKind("Microphone problem")
    data object SilentModel : ErrorKind("Silent model")
    data object Unknown : ErrorKind("Unknown error")
}

/**
 * Sliding-window circuit breaker: caps recovery attempts to [maxAttempts] within [windowMs].
 */
class RecoveryCircuitBreaker(
    private val maxAttempts: Int = 8,
    private val windowMs: Long = 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val timestamps = ArrayDeque<Long>()

    @Synchronized
    fun allowNextAttempt(): Boolean {
        val now = clock()
        while (timestamps.isNotEmpty() && now - timestamps.first() > windowMs) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= maxAttempts) return false
        timestamps.addLast(now)
        return true
    }

    @Synchronized
    fun attemptsInWindow(): Int {
        val now = clock()
        while (timestamps.isNotEmpty() && now - timestamps.first() > windowMs) {
            timestamps.removeFirst()
        }
        return timestamps.size
    }

    @Synchronized
    fun reset() {
        timestamps.clear()
    }
}

class KeyManager(
    private val storage: KeystoreSecretStorage? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val entriesType = Types.newParameterizedType(List::class.java, ApiKeyEntry::class.java)
    private val entriesAdapter = moshi.adapter<List<ApiKeyEntry>>(entriesType)
    private val usageType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        KeyModelUsage::class.java
    )
    private val usageAdapter = moshi.adapter<Map<String, KeyModelUsage>>(usageType)

    private val lock = Any()
    private val entriesInternal = mutableListOf<ApiKeyEntry>()
    private val usageByScope = mutableMapOf<String, KeyModelUsage>()
    private val roleStandbys = mutableMapOf<KeyRole, WarmStandbyCandidate>()

    private val _keysFlow = MutableStateFlow<List<ApiKeyEntry>>(emptyList())
    val keysFlow: StateFlow<List<ApiKeyEntry>> = _keysFlow.asStateFlow()

    private val _usageFlow = MutableStateFlow<Map<String, KeyModelUsage>>(emptyMap())
    val usageFlow: StateFlow<Map<String, KeyModelUsage>> = _usageFlow.asStateFlow()

    private val _lastSaveErrorFlow = MutableStateFlow<String?>(null)
    val lastSaveErrorFlow: StateFlow<String?> = _lastSaveErrorFlow.asStateFlow()

    init {
        loadFromStorage()
    }

    private fun loadFromStorage() {
        val store = storage ?: return
        synchronized(lock) {
            store.getSecret(STORAGE_KEY_ENTRIES)?.let { json ->
                runCatching { entriesAdapter.fromJson(json) }.getOrNull()?.let { loaded ->
                    entriesInternal.clear()
                    entriesInternal.addAll(loaded.map { sanitizeEntryModels(it) }.sortedBy { it.priority })
                }
            }
            store.getSecret(STORAGE_KEY_USAGE)?.let { json ->
                runCatching { usageAdapter.fromJson(json) }.getOrNull()?.let { loaded ->
                    usageByScope.clear()
                    usageByScope.putAll(loaded)
                }
            }
            autoAssignFourKeyDefaultsLocked()
            refreshDailyBucketsLocked()
            emitStateLocked()
        }
    }

    private fun sanitizeEntryModels(entry: ApiKeyEntry): ApiKeyEntry {
        val cleaned = entry.models.filterNot { ApiKeyEntry.isBlockedGemini20(it.modelId) }
        val finalModels = if (cleaned.isEmpty() && entry.provider == ProviderType.GEMINI) {
            ApiKeyEntry.defaultModelsFor(ProviderType.GEMINI)
        } else {
            cleaned
        }
        return if (finalModels.size == entry.models.size) entry else entry.copy(models = finalModels)
    }

    private fun persistLocked(): String? {
        val store = storage ?: return null
        val r1 = store.putSecret(STORAGE_KEY_ENTRIES, entriesAdapter.toJson(entriesInternal))
        val r2 = store.putSecret(STORAGE_KEY_USAGE, usageAdapter.toJson(usageByScope))
        val err = r1.exceptionOrNull()?.message ?: r2.exceptionOrNull()?.message
        _lastSaveErrorFlow.value = err?.let { PiiSanitizer.sanitize(it).take(140) }
        return _lastSaveErrorFlow.value
    }

    fun clearSaveError() {
        _lastSaveErrorFlow.value = null
    }

    private fun emitStateLocked() {
        _keysFlow.value = entriesInternal.sortedBy { it.priority }.toList()
        _usageFlow.value = usageByScope.toMap()
    }

    private fun refreshDailyBucketsLocked() {
        val today = PacificTimeUtil.todayBucket(clock())
        val updated = mutableMapOf<String, KeyModelUsage>()
        usageByScope.forEach { (scope, u) ->
            if (u.dayBucketPacific != today) {
                updated[scope] = KeyModelUsage(dayBucketPacific = today)
            } else {
                updated[scope] = u
            }
        }
        usageByScope.clear()
        usageByScope.putAll(updated)
    }

    fun addKeys(parsed: List<ParsedBulkKey>): KeyAddResult {
        synchronized(lock) {
            var nextPriority = (entriesInternal.maxOfOrNull { it.priority } ?: -1) + 1
            val existingFingerprints = entriesInternal.map { e ->
                if (e.provider == ProviderType.OLLAMA) "ollama:${e.baseUrl.trim().trimEnd('/').lowercase()}"
                else "key:${e.apiKey.trim()}"
            }.toMutableSet()
            var added = 0
            var skipped = 0
            val snapshotBefore = entriesInternal.toList()
            parsed.forEach { item ->
                val cleanKey = item.apiKey.trim()
                val fp = if (item.provider == ProviderType.OLLAMA) {
                    "ollama:${item.baseUrl.trim().trimEnd('/').lowercase()}"
                } else {
                    "key:$cleanKey"
                }
                if ((item.provider != ProviderType.OLLAMA && cleanKey.isBlank()) || !existingFingerprints.add(fp)) {
                    skipped++
                    return@forEach
                }
                val models = ApiKeyEntry.defaultModelsFor(item.provider).toMutableList()
                if (item.customModel.isNotBlank() && !ApiKeyEntry.isBlockedGemini20(item.customModel)) {
                    models.add(0, ModelQueueItem(item.customModel, isVision = true, tier = ModelTier.FAST))
                }
                entriesInternal.add(
                    ApiKeyEntry(
                        id = UUID.randomUUID().toString(),
                        provider = item.provider,
                        apiKey = cleanKey,
                        projectLabel = item.projectLabel.trim().ifBlank { "default" },
                        baseUrl = item.baseUrl.trim().ifBlank { item.provider.defaultBaseUrl },
                        priority = nextPriority++,
                        models = models,
                        enabled = true
                    )
                )
                added++
            }
            if (added == 0) {
                return KeyAddResult(added = 0, skippedDuplicates = skipped, saveError = null)
            }
            autoAssignFourKeyDefaultsLocked()
            val err = persistLocked()
            if (err != null) {
                // Revert in-memory state if encrypted storage write failed so UI never lies that key was saved
                entriesInternal.clear()
                entriesInternal.addAll(snapshotBefore)
                emitStateLocked()
                return KeyAddResult(added = 0, skippedDuplicates = skipped, saveError = err)
            }
            roleStandbys.clear()
            emitStateLocked()
            return KeyAddResult(added = added, skippedDuplicates = skipped, saveError = null)
        }
    }

    fun addSingleEntry(entry: ApiKeyEntry): KeyAddResult {
        synchronized(lock) {
            val cleanKey = entry.apiKey.trim()
            val dup = entriesInternal.any {
                if (entry.provider == ProviderType.OLLAMA) {
                    it.provider == ProviderType.OLLAMA && it.baseUrl.trim().trimEnd('/').equals(entry.baseUrl.trim().trimEnd('/'), ignoreCase = true)
                } else {
                    cleanKey.isNotBlank() && it.apiKey.trim() == cleanKey
                }
            }
            if (dup) return KeyAddResult(added = 0, skippedDuplicates = 1, saveError = null)
            val snapshotBefore = entriesInternal.toList()
            val priority = (entriesInternal.maxOfOrNull { it.priority } ?: -1) + 1
            entriesInternal.add(sanitizeEntryModels(entry).copy(apiKey = cleanKey, priority = priority))
            val err = persistLocked()
            if (err != null) {
                entriesInternal.clear()
                entriesInternal.addAll(snapshotBefore)
                emitStateLocked()
                return KeyAddResult(added = 0, skippedDuplicates = 0, saveError = err)
            }
            roleStandbys.clear()
            emitStateLocked()
            return KeyAddResult(added = 1, skippedDuplicates = 0, saveError = null)
        }
    }

    fun updateEntry(updated: ApiKeyEntry) {
        synchronized(lock) {
            val idx = entriesInternal.indexOfFirst { it.id == updated.id }
            if (idx >= 0) {
                entriesInternal[idx] = sanitizeEntryModels(updated)
                roleStandbys.clear()
                persistLocked()
                emitStateLocked()
            }
        }
    }

    fun updateKeyRole(entryId: String, role: KeyRole) {
        synchronized(lock) {
            val idx = entriesInternal.indexOfFirst { it.id == entryId }
            if (idx >= 0) {
                entriesInternal[idx] = entriesInternal[idx].copy(role = role)
                roleStandbys.clear()
                persistLocked()
                emitStateLocked()
            }
        }
    }

    /**
     * R9c.1: splits ANY 3 or more keys across Voice, Vision, Research, and Auto reserve.
     * Returns the number of keys updated.
     */
    fun suggestRoles(): Int {
        synchronized(lock) {
            if (entriesInternal.size < 3) return 0
            val sorted = entriesInternal.sortedBy { it.priority }
            val roles = if (sorted.size == 3) {
                listOf(KeyRole.VOICE, KeyRole.VISION, KeyRole.RESEARCH)
            } else {
                listOf(KeyRole.VOICE, KeyRole.VISION, KeyRole.RESEARCH, KeyRole.AUTO)
            }
            var changed = 0
            val updated = sorted.mapIndexed { idx, entry ->
                val target = roles[idx % roles.size]
                if (entry.role != target) changed++
                entry.copy(role = target)
            }
            entriesInternal.clear()
            entriesInternal.addAll(updated)
            roleStandbys.clear()
            persistLocked()
            emitStateLocked()
            return changed
        }
    }

    /**
     * Initial automatic split when exactly 4 keys are all AUTO (preserves legacy behavior on load).
     */
    private fun autoAssignFourKeyDefaultsLocked(): Boolean {
        if (entriesInternal.size != 4) return false
        if (entriesInternal.any { it.role != KeyRole.AUTO }) return false
        val sorted = entriesInternal.sortedBy { it.priority }
        val updated = sorted.mapIndexed { idx, entry ->
            entry.copy(role = if (idx < 2) KeyRole.VOICE else KeyRole.VISION)
        }
        entriesInternal.clear()
        entriesInternal.addAll(updated)
        return true
    }

    /**
     * R9c.1: per-request pool rank (never mutates stored role):
     * 0 = requested role, 1 = Auto reserve, 2 = other roles as last resort.
     */
    private fun rolePoolRank(entryRole: KeyRole, requestedRole: KeyRole): Int = when {
        requestedRole == KeyRole.AUTO -> if (entryRole == KeyRole.AUTO) 0 else 1
        entryRole == requestedRole -> 0
        entryRole == KeyRole.AUTO -> 1
        else -> 2
    }

    private fun selectEntriesForRoleLocked(
        entries: List<ApiKeyEntry>,
        role: KeyRole
    ): List<ApiKeyEntry> {
        return entries.sortedWith(compareBy({ rolePoolRank(it.role, role) }, { it.priority }))
    }

    fun updateTestResult(entryId: String, ok: Boolean, message: String) {
        synchronized(lock) {
            val idx = entriesInternal.indexOfFirst { it.id == entryId }
            if (idx >= 0) {
                entriesInternal[idx] = entriesInternal[idx].copy(
                    lastTestOk = ok,
                    lastTestMessage = PiiSanitizer.sanitize(message).take(160)
                )
                persistLocked()
                emitStateLocked()
            }
        }
    }

    fun updateDiscoveredModels(
        entryId: String,
        discovered: List<ModelQueueItem>,
        liveApiVersion: String = "v1beta"
    ) {
        val filtered = discovered.filterNot { ApiKeyEntry.isBlockedGemini20(it.modelId) }
        if (filtered.isEmpty()) return
        synchronized(lock) {
            val idx = entriesInternal.indexOfFirst { it.id == entryId }
            if (idx >= 0) {
                val entry = entriesInternal[idx]
                entriesInternal[idx] = entry.copy(
                    models = filtered,
                    lastDiscoveredModelsMs = clock(),
                    liveApiVersion = liveApiVersion
                )
                val discoveredIds = filtered.map { it.modelId }.toSet()
                val updated = usageByScope.toMutableMap()
                usageByScope.forEach { (scope, usage) ->
                    val scopeModel = scope.substringAfterLast('|')
                    if (usage.isModelUnavailable && scopeModel in discoveredIds) {
                        updated[scope] = usage.copy(isModelUnavailable = false, lastError = "")
                    }
                }
                usageByScope.clear()
                usageByScope.putAll(updated)
                persistLocked()
                emitStateLocked()
            }
        }
    }

    fun deleteEntry(entryId: String) {
        synchronized(lock) {
            entriesInternal.removeAll { it.id == entryId }
            reindexLocked()
            persistLocked()
            emitStateLocked()
        }
    }

    fun moveEntry(entryId: String, moveUp: Boolean) {
        synchronized(lock) {
            val sorted = entriesInternal.sortedBy { it.priority }.toMutableList()
            val idx = sorted.indexOfFirst { it.id == entryId }
            if (idx < 0) return
            val target = if (moveUp) idx - 1 else idx + 1
            if (target !in sorted.indices) return
            val item = sorted.removeAt(idx)
            sorted.add(target, item)
            entriesInternal.clear()
            entriesInternal.addAll(sorted)
            reindexLocked()
            persistLocked()
            emitStateLocked()
        }
    }

    private fun reindexLocked() {
        entriesInternal.forEachIndexed { index, entry ->
            entriesInternal[index] = entry.copy(priority = index)
        }
    }

    /**
     * Returns ordered available candidates matching vision & tier preferences.
     * - Pinned model (if available) is always placed first.
     * - Excludes unavailable models and entries cooling down for RPM/daily quota.
     * - Shares cooldowns across keys sharing the same project label.
     */
    fun getCandidates(
        requireVision: Boolean,
        preferredTier: ModelTier,
        pinnedModel: String = "",
        excludeScopes: Set<String> = emptySet(),
        liveOnly: Boolean = false,
        role: KeyRole = KeyRole.AUTO,
        preemptiveBuffer: Int = DEFAULT_PREEMPTIVE_SWITCH_BUFFER,
        preferGemini3Only: Boolean = false
    ): List<KeyCandidate> {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val today = PacificTimeUtil.todayBucket(now)
            val all = mutableListOf<KeyCandidate>()

            val enabledEntries = entriesInternal
                .filter { it.enabled && (!liveOnly || it.provider == ProviderType.GEMINI) }
                .sortedBy { it.priority }
            val roleEntries = selectEntriesForRoleLocked(enabledEntries, role)

            roleEntries.forEach { entry ->
                entry.models.forEach { model ->
                    if (ApiKeyEntry.isBlockedGemini20(model.modelId)) {
                        return@forEach
                    }
                    if (liveOnly && (entry.provider != ProviderType.GEMINI || model.tier != ModelTier.LIVE)) {
                        return@forEach
                    }
                    if (!liveOnly && model.tier == ModelTier.LIVE) {
                        return@forEach
                    }
                    if (requireVision && !model.isVision) {
                        return@forEach
                    }
                    val candidate = KeyCandidate(entry, model)
                    if (candidate.quotaScopeKey in excludeScopes) return@forEach
                    val usage = usageByScope[candidate.quotaScopeKey]
                    val inCooldown = usage != null &&
                        usage.dayBucketPacific == today &&
                        usage.cooldownUntilMs > now
                    val unavailable = usage?.isModelUnavailable == true
                    if (!inCooldown && !unavailable) {
                        all.add(candidate)
                    }
                }
            }

            // When Gemini 3.0+ only is enabled, restrict Gemini candidates to 3.x / modern Live
            // if at least one such candidate exists; otherwise gracefully fall back to non-2.0.
            val effective = if (preferGemini3Only) {
                val only3 = all.filter {
                    it.entry.provider != ProviderType.GEMINI ||
                        ApiKeyEntry.isGemini3OrModernLive(it.model.modelId)
                }
                if (only3.isNotEmpty()) only3 else all
            } else {
                all
            }

            val safeBuffer = preemptiveBuffer.coerceAtLeast(0)
            val roleEffective = if (role != KeyRole.AUTO) {
                val ownHealthy = effective.filter { cand ->
                    cand.entry.role == role && run {
                        val used = usageByScope[cand.quotaScopeKey]?.usedToday ?: 0
                        val remaining = (cand.model.dailyLimitEstimate - used).coerceAtLeast(0)
                        !(cand.model.dailyLimitEstimate > safeBuffer && remaining <= safeBuffer)
                    }
                }
                if (ownHealthy.isNotEmpty()) ownHealthy else effective
            } else {
                effective
            }
            return roleEffective.sortedWith(
                compareBy<KeyCandidate>(
                    // R9c.4: Proactive swap — always prefer candidates with > safeBuffer requests left
                    // (allows borrowing from Auto automatically when own pool is near its daily limit)
                    { cand ->
                        val used = usageByScope[cand.quotaScopeKey]?.usedToday ?: 0
                        val remaining = (cand.model.dailyLimitEstimate - used).coerceAtLeast(0)
                        val nearLimit = cand.model.dailyLimitEstimate > safeBuffer && remaining <= safeBuffer
                        if (nearLimit) 1 else 0
                    },
                    // R9c.1: Own role -> Auto reserve -> other roles (borrowing never changes stored role)
                    { cand -> rolePoolRank(cand.entry.role, role) },
                    { if (pinnedModel.isNotBlank() && it.model.modelId.equals(pinnedModel, ignoreCase = true)) 0 else 1 },
                    { if (ApiKeyEntry.isGemini3OrModernLive(it.model.modelId)) 0 else 1 },
                    { if (it.model.tier == preferredTier) 0 else 1 },
                    // R9c.2: Remaining quota fraction DESC spreads load across healthy keys of a role
                    { cand ->
                        val used = usageByScope[cand.quotaScopeKey]?.usedToday ?: 0
                        val limit = cand.model.dailyLimitEstimate.coerceAtLeast(1)
                        val remainingFrac = (limit - used).coerceAtLeast(0).toDouble() / limit.toDouble()
                        -remainingFrac
                    },
                    { it.entry.priority },
                    { usageByScope[it.quotaScopeKey]?.usedToday ?: 0 }
                )
            )
        }
    }

    /**
     * R9c.3: returns true if this specific (key, model) is marked daily-exhausted until next midnight PT.
     */
    fun isCandidateDailyExhausted(candidate: KeyCandidate): Boolean {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val usage = usageByScope[candidate.quotaScopeKey] ?: return false
            return usage.isDailyExhausted && usage.cooldownUntilMs > now
        }
    }

    /**
     * R9c.3: returns true when EVERY enabled matching candidate is out for today until midnight PT.
     */
    fun areAllCandidatesDailyExhausted(liveOnly: Boolean, role: KeyRole = KeyRole.AUTO): Boolean {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val matches = entriesInternal.filter { it.enabled && (!liveOnly || it.provider == ProviderType.GEMINI) }
                .sortedWith(compareBy({ rolePoolRank(it.role, role) }, { it.priority }))
                .flatMap { entry ->
                    entry.models.filter { m ->
                        !ApiKeyEntry.isBlockedGemini20(m.modelId) &&
                            (if (liveOnly) m.tier == ModelTier.LIVE else m.tier != ModelTier.LIVE)
                    }.map { KeyCandidate(entry, it) }
                }
            if (matches.isEmpty()) return false
            return matches.all { cand ->
                val u = usageByScope[cand.quotaScopeKey]
                u != null && u.isDailyExhausted && u.cooldownUntilMs > now
            }
        }
    }

    fun earliestDailyResetMs(liveOnly: Boolean, role: KeyRole = KeyRole.AUTO): Long {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val expiries = entriesInternal.filter { it.enabled && (!liveOnly || it.provider == ProviderType.GEMINI) }
                .flatMap { entry ->
                    entry.models.filter { m ->
                        !ApiKeyEntry.isBlockedGemini20(m.modelId) &&
                            (if (liveOnly) m.tier == ModelTier.LIVE else m.tier != ModelTier.LIVE)
                    }.map { KeyCandidate(entry, it) }
                }
                .mapNotNull { cand ->
                    val u = usageByScope[cand.quotaScopeKey]
                    if (u != null && u.isDailyExhausted && u.cooldownUntilMs > now) u.cooldownUntilMs else null
                }
            return expiries.minOrNull() ?: PacificTimeUtil.nextMidnightPacificMs(now)
        }
    }

    /**
     * R9c.5: warm standby registry for Vision & Research roles (no WebSocket needed; pre-validated key + model).
     * Runs health check at most once per 10 minutes unless keys change, counts it in usage, and skips near-limit/exhausted keys.
     */
    suspend fun warmRoleStandby(
        role: KeyRole,
        requireVision: Boolean = role == KeyRole.VISION,
        healthCheckFn: suspend (KeyCandidate) -> Boolean
    ): WarmStandbyCandidate? {
        if (role == KeyRole.VOICE || role == KeyRole.AUTO) return null
        val now = clock()
        val existing = synchronized(lock) { roleStandbys[role] }
        if (existing != null &&
            (now - existing.checkedAtMs) < 10 * 60_000L &&
            !isCandidateDailyExhausted(existing.candidate) &&
            !isNearLimit(existing.candidate)
        ) {
            return existing
        }
        val cand = getCandidates(
            requireVision = requireVision,
            preferredTier = if (role == KeyRole.RESEARCH) ModelTier.FAST else ModelTier.FAST,
            role = role
        ).firstOrNull { !isNearLimit(it) && !isCandidateDailyExhausted(it) } ?: return null

        recordRequestAttempt(cand)
        val ok = runCatching { healthCheckFn(cand) }.getOrDefault(false)
        synchronized(lock) {
            val today = PacificTimeUtil.todayBucket(clock())
            val prev = usageByScope[cand.quotaScopeKey] ?: KeyModelUsage(dayBucketPacific = today)
            usageByScope[cand.quotaScopeKey] = prev.copy(lastHealthCheckMs = clock())
            if (ok) {
                val warm = WarmStandbyCandidate(role, cand, clock())
                roleStandbys[role] = warm
                persistLocked()
                emitStateLocked()
                return warm
            }
            roleStandbys.remove(role)
            persistLocked()
            emitStateLocked()
            return null
        }
    }

    fun getRoleStandby(role: KeyRole): WarmStandbyCandidate? {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val warm = roleStandbys[role] ?: return null
            val now = clock()
            val u = usageByScope[warm.candidate.quotaScopeKey]
            val bad = u != null && (u.isModelUnavailable || (u.cooldownUntilMs > now))
            return if (bad) {
                roleStandbys.remove(role)
                null
            } else warm
        }
    }

    fun promoteStandbyAfterFailure(role: KeyRole, failed: KeyCandidate): KeyCandidate? {
        val warm = getRoleStandby(role)
        if (warm != null && warm.candidate.quotaScopeKey != failed.quotaScopeKey) {
            synchronized(lock) { roleStandbys.remove(role) }
            return warm.candidate
        }
        return getCandidates(
            requireVision = role == KeyRole.VISION,
            preferredTier = failed.model.tier,
            excludeScopes = setOf(failed.quotaScopeKey),
            role = role
        ).firstOrNull()
    }

    /**
     * R9c.6: summary counts of healthy non-exhausted keys per role + low-spare warnings.
     */
    fun getRolePoolSummary(): RolePoolSummary {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            fun healthyCount(role: KeyRole): Int = entriesInternal.count { entry ->
                entry.enabled && entry.role == role && entry.models.any { m ->
                    val u = usageByScope[KeyCandidate(entry, m).quotaScopeKey]
                    !ApiKeyEntry.isBlockedGemini20(m.modelId) &&
                        u?.isModelUnavailable != true &&
                        !(u != null && u.cooldownUntilMs > now)
                }
            }
            val voice = healthyCount(KeyRole.VOICE)
            val vision = healthyCount(KeyRole.VISION)
            val research = healthyCount(KeyRole.RESEARCH)
            val auto = healthyCount(KeyRole.AUTO)
            val warnings = buildList {
                if (voice + auto <= 1 && entriesInternal.any { it.role == KeyRole.VOICE }) add("Voice pool down to $voice healthy key")
                if (vision + auto <= 1 && entriesInternal.any { it.role == KeyRole.VISION }) add("Vision pool down to $vision healthy key")
                if (research + auto <= 1 && entriesInternal.any { it.role == KeyRole.RESEARCH }) add("Research pool down to $research healthy key")
            }
            return RolePoolSummary(voice, vision, research, auto, warnings)
        }
    }

    fun remainingEstimate(candidate: KeyCandidate): Int {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val used = usageByScope[candidate.quotaScopeKey]?.usedToday ?: 0
            return (candidate.model.dailyLimitEstimate - used).coerceAtLeast(0)
        }
    }

    fun isNearLimit(
        candidate: KeyCandidate,
        buffer: Int = DEFAULT_PREEMPTIVE_SWITCH_BUFFER
    ): Boolean {
        val safeBuffer = buffer.coerceAtLeast(0)
        if (candidate.model.dailyLimitEstimate <= safeBuffer) return false
        return remainingEstimate(candidate) <= safeBuffer
    }

    /**
     * Looks up a specific pinned model across enabled Gemini/control keys even if not returned
     * by discovery yet (used when autoFailoverEnabled is false or user explicitly selects a built-in name).
     * Gemini 2.0 models are permanently blocked.
     */
    fun findPinnedCandidate(
        pinnedModel: String,
        liveOnly: Boolean,
        role: KeyRole = KeyRole.AUTO
    ): KeyCandidate? {
        if (pinnedModel.isBlank() || ApiKeyEntry.isBlockedGemini20(pinnedModel)) return null
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val today = PacificTimeUtil.todayBucket(now)
            val baseEntries = entriesInternal
                .filter { it.enabled && (!liveOnly || it.provider == ProviderType.GEMINI) }
                .sortedBy { it.priority }
            val enabledEntries = selectEntriesForRoleLocked(baseEntries, role)

            // First check exact match in configured models (skipping unavailable/cooling)
            for (entry in enabledEntries) {
                val model = entry.models.firstOrNull {
                    it.modelId.equals(pinnedModel, ignoreCase = true) &&
                        (if (liveOnly) it.tier == ModelTier.LIVE else it.tier != ModelTier.LIVE)
                } ?: continue
                val cand = KeyCandidate(entry, model)
                val usage = usageByScope[cand.quotaScopeKey]
                val blocked = usage?.isModelUnavailable == true ||
                    (usage != null && usage.dayBucketPacific == today && usage.cooldownUntilMs > now)
                if (!blocked) return cand
            }

            // Fallback: synthesize candidate using top enabled entry so built-in dropdown names work directly
            val fallbackEntry = enabledEntries.firstOrNull() ?: return null
            val synthModel = ModelQueueItem(
                modelId = pinnedModel,
                isVision = true,
                tier = if (liveOnly) ModelTier.LIVE else ModelTier.FAST
            )
            val cand = KeyCandidate(fallbackEntry, synthModel)
            val usage = usageByScope[cand.quotaScopeKey]
            val blocked = usage?.isModelUnavailable == true ||
                (usage != null && usage.dayBucketPacific == today && usage.cooldownUntilMs > now)
            return if (!blocked) cand else null
        }
    }

    fun selectTextFallbackCandidates(
        excludeScopes: Set<String> = emptySet(),
        role: KeyRole = KeyRole.AUTO,
        preemptiveBuffer: Int = DEFAULT_PREEMPTIVE_SWITCH_BUFFER,
        preferGemini3Only: Boolean = false
    ): List<KeyCandidate> {
        return getCandidates(
            requireVision = false,
            preferredTier = ModelTier.FAST,
            excludeScopes = excludeScopes,
            role = role,
            preemptiveBuffer = preemptiveBuffer,
            preferGemini3Only = preferGemini3Only
        )
    }

    fun recordRequestAttempt(candidate: KeyCandidate) {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val today = PacificTimeUtil.todayBucket(clock())
            val current = usageByScope[candidate.quotaScopeKey] ?: KeyModelUsage(dayBucketPacific = today)
            usageByScope[candidate.quotaScopeKey] = current.copy(
                usedToday = current.usedToday + 1,
                dayBucketPacific = today
            )
            persistLocked()
            emitStateLocked()
        }
    }

    fun recordSuccess(candidate: KeyCandidate) {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val today = PacificTimeUtil.todayBucket(clock())
            val current = usageByScope[candidate.quotaScopeKey] ?: KeyModelUsage(dayBucketPacific = today)
            if (current.failureCount != 0 ||
                current.lastError.isNotEmpty() ||
                current.cooldownUntilMs != 0L ||
                current.isModelUnavailable
            ) {
                usageByScope[candidate.quotaScopeKey] = current.copy(
                    dayBucketPacific = today,
                    failureCount = 0,
                    cooldownUntilMs = 0L,
                    isDailyExhausted = false,
                    isModelUnavailable = false,
                    lastError = ""
                )
                persistLocked()
                emitStateLocked()
            }
        }
    }

    /**
     * Marks ONLY this specific (provider, project, model) as unavailable (e.g. HTTP 404).
     * Never puts the whole API key into cooldown so other models on the same key keep working.
     */
    fun markModelUnavailable(candidate: KeyCandidate, reason: String = "Model unavailable (404)") {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val today = PacificTimeUtil.todayBucket(clock())
            val current = usageByScope[candidate.quotaScopeKey] ?: KeyModelUsage(dayBucketPacific = today)
            usageByScope[candidate.quotaScopeKey] = current.copy(
                dayBucketPacific = today,
                isModelUnavailable = true,
                lastError = PiiSanitizer.sanitize(reason).take(140)
            )
            persistLocked()
            emitStateLocked()
        }
    }

    fun markRateLimited(
        candidate: KeyCandidate,
        kind: RateLimitKind,
        reason: String = "",
        explicitCooldownMs: Long? = null
    ): Long {
        if (kind == RateLimitKind.NONE) return 0L
        if (kind == RateLimitKind.MODEL_NOT_FOUND) {
            markModelUnavailable(candidate, reason.ifBlank { "Model unavailable (404)" })
            return 0L
        }
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val today = PacificTimeUtil.todayBucket(now)
            val current = usageByScope[candidate.quotaScopeKey] ?: KeyModelUsage(dayBucketPacific = today)
            val nextFailures = current.failureCount + 1
            val cooldownMs = when (kind) {
                RateLimitKind.PER_MINUTE -> {
                    explicitCooldownMs?.coerceIn(5_000L, 600_000L)
                        ?: (60_000L shl (nextFailures - 1).coerceAtMost(4)).coerceAtMost(600_000L)
                }
                RateLimitKind.AUTH_ERROR -> 300_000L // 5m cooldown for bad/expired key
                RateLimitKind.DAILY -> (PacificTimeUtil.nextMidnightPacificMs(now) - now).coerceAtLeast(60_000L)
                RateLimitKind.NONE, RateLimitKind.MODEL_NOT_FOUND -> 0L
            }
            val cooldownUntil = now + cooldownMs
            usageByScope[candidate.quotaScopeKey] = current.copy(
                dayBucketPacific = today,
                cooldownUntilMs = cooldownUntil,
                isDailyExhausted = kind == RateLimitKind.DAILY,
                failureCount = nextFailures,
                lastError = PiiSanitizer.sanitize(reason).take(140)
            )
            persistLocked()
            emitStateLocked()
            return cooldownMs
        }
    }

    fun applyErrorCooldown(candidate: KeyCandidate, kind: ErrorKind, reason: String): Long {
        return when (kind) {
            ErrorKind.ModelNotFound, ErrorKind.BadRequest -> {
                markRateLimited(candidate, RateLimitKind.MODEL_NOT_FOUND, reason)
            }
            ErrorKind.AuthError -> {
                markRateLimited(candidate, RateLimitKind.AUTH_ERROR, reason)
            }
            is ErrorKind.RateLimitPerMinute -> {
                markRateLimited(candidate, RateLimitKind.PER_MINUTE, reason, explicitCooldownMs = kind.retryDelayMs)
            }
            ErrorKind.DailyQuota -> {
                markRateLimited(candidate, RateLimitKind.DAILY, reason)
            }
            ErrorKind.ServerOverloaded,
            ErrorKind.Timeout,
            ErrorKind.ConnectionDropped,
            ErrorKind.SessionEndedEarly,
            ErrorKind.SilentModel,
            ErrorKind.Unknown -> {
                markRateLimited(candidate, RateLimitKind.PER_MINUTE, reason)
            }
            // Do NOT burn model cooldowns on these
            ErrorKind.NoInternet,
            is ErrorKind.ServerGoAway,
            ErrorKind.ContentBlocked,
            ErrorKind.MalformedJson,
            ErrorKind.FrameTooLarge,
            ErrorKind.MicProblem -> 0L
        }
    }

    fun unavailableReason(candidate: KeyCandidate): String? {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val usage = usageByScope[candidate.quotaScopeKey] ?: return null
            return when {
                usage.isModelUnavailable -> usage.lastError.ifBlank { "Model unavailable" }
                usage.cooldownUntilMs > now && usage.isDailyExhausted -> "Daily quota reached"
                usage.cooldownUntilMs > now -> "Cooling down (${((usage.cooldownUntilMs - now) / 1000L)}s left)"
                else -> null
            }
        }
    }

    fun getBestHealthForModelId(modelId: String, entries: List<ApiKeyEntry>): KeyHealth {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            var sawHealthy = false
            var sawUnavailableOrCooldown = false
            var sawError = false
            entries.forEach { entry ->
                val model = entry.models.firstOrNull { it.modelId.equals(modelId, ignoreCase = true) } ?: return@forEach
                val snap = getUsageSnapshot(entry, model)
                when (snap.health) {
                    KeyHealth.HEALTHY -> sawHealthy = true
                    KeyHealth.COOLING_RPM, KeyHealth.COOLING_DAILY, KeyHealth.MODEL_UNAVAILABLE -> sawUnavailableOrCooldown = true
                    KeyHealth.ERROR -> sawError = true
                    KeyHealth.UNTESTED -> Unit
                }
            }
            return when {
                sawHealthy -> KeyHealth.HEALTHY
                sawUnavailableOrCooldown -> KeyHealth.MODEL_UNAVAILABLE
                sawError -> KeyHealth.ERROR
                else -> if (now > 0L) KeyHealth.UNTESTED else KeyHealth.UNTESTED
            }
        }
    }

    fun getUsageSnapshot(
        entry: ApiKeyEntry,
        model: ModelQueueItem,
        preemptiveBuffer: Int = DEFAULT_PREEMPTIVE_SWITCH_BUFFER
    ): KeyUsageSnapshot {
        synchronized(lock) {
            refreshDailyBucketsLocked()
            val now = clock()
            val scope = KeyCandidate(entry, model).quotaScopeKey
            val usage = usageByScope[scope]
            val used = usage?.usedToday ?: 0
            val remaining = (model.dailyLimitEstimate - used).coerceAtLeast(0)
            val nearLimit = model.dailyLimitEstimate > preemptiveBuffer && remaining <= preemptiveBuffer
            val cooldownLeft = ((usage?.cooldownUntilMs ?: 0L) - now).coerceAtLeast(0L) / 1000L
            val health = when {
                usage?.isModelUnavailable == true -> KeyHealth.MODEL_UNAVAILABLE
                usage != null && usage.cooldownUntilMs > now && usage.isDailyExhausted -> KeyHealth.COOLING_DAILY
                usage != null && usage.cooldownUntilMs > now -> KeyHealth.COOLING_RPM
                entry.lastTestOk == false -> KeyHealth.ERROR
                entry.lastTestOk == true -> KeyHealth.HEALTHY
                else -> KeyHealth.UNTESTED
            }
            val resetFormatted = if (usage != null && usage.cooldownUntilMs > now && usage.isDailyExhausted) {
                val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                fmt.format(java.util.Date(usage.cooldownUntilMs))
            } else ""
            return KeyUsageSnapshot(
                entryId = entry.id,
                modelId = model.modelId,
                usedToday = used,
                remainingEstimate = remaining,
                health = health,
                cooldownSecondsLeft = cooldownLeft.toInt(),
                lastError = usage?.lastError ?: entry.lastTestMessage,
                isNearLimit = nearLimit,
                resetTimeFormatted = resetFormatted
            )
        }
    }

    fun resetCooldowns() {
        synchronized(lock) {
            val today = PacificTimeUtil.todayBucket(clock())
            usageByScope.replaceAll { _, u ->
                u.copy(
                    dayBucketPacific = today,
                    cooldownUntilMs = 0L,
                    isDailyExhausted = false,
                    isModelUnavailable = false,
                    failureCount = 0,
                    lastError = ""
                )
            }
            persistLocked()
            emitStateLocked()
        }
    }

    /**
     * Central error classifier shared across WebSocket (Live) and HTTP (generateContent) calls.
     */
    fun classifyError(
        httpCode: Int = 0,
        wsCloseCode: Int = 0,
        body: String = "",
        throwable: Throwable? = null
    ): ErrorKind {
        val lower = (body + " " + (throwable?.message.orEmpty())).lowercase()

        // 1. Throwable-based classification
        when (throwable) {
            is JSONException -> return ErrorKind.MalformedJson
            is UnknownHostException, is ConnectException, is SSLException -> return ErrorKind.NoInternet
            is SocketTimeoutException -> return ErrorKind.Timeout
        }

        // 2. WebSocket close codes
        when (wsCloseCode) {
            1009 -> return ErrorKind.FrameTooLarge
            1007, 1003 -> return ErrorKind.BadRequest
            1008 -> {
                return if (lower.contains("not found") ||
                    lower.contains("not supported") ||
                    lower.contains("not implemented") ||
                    lower.contains("not_found")
                ) {
                    ErrorKind.ModelNotFound
                } else {
                    ErrorKind.AuthError
                }
            }
            1011, 1012, 1013 -> return ErrorKind.ServerOverloaded
            1006, 1001 -> return ErrorKind.ConnectionDropped
        }

        // 3. HTTP status codes
        when (httpCode) {
            413 -> return ErrorKind.FrameTooLarge
            408 -> return ErrorKind.Timeout
            404 -> return ErrorKind.ModelNotFound
            400 -> return ErrorKind.BadRequest
            401, 403 -> return ErrorKind.AuthError
            429 -> {
                return if (isDailyQuotaHint(lower)) {
                    ErrorKind.DailyQuota
                } else {
                    ErrorKind.RateLimitPerMinute(extractRetryDelayMs(body))
                }
            }
            500, 502, 503, 504 -> return ErrorKind.ServerOverloaded
        }

        // 4. Body keyword fallbacks
        return when {
            lower.contains("not_found") || lower.contains("model not found") ||
                lower.contains("is not supported") || lower.contains("not implemented") -> ErrorKind.ModelNotFound
            lower.contains("invalid_argument") -> ErrorKind.BadRequest
            lower.contains("unauthenticated") || lower.contains("permission_denied") ||
                lower.contains("api_key_invalid") || lower.contains("invalid api key") -> ErrorKind.AuthError
            lower.contains("resource_exhausted") -> {
                if (isDailyQuotaHint(lower)) ErrorKind.DailyQuota
                else ErrorKind.RateLimitPerMinute(extractRetryDelayMs(body))
            }
            lower.contains("unavailable") || lower.contains("overloaded") -> ErrorKind.ServerOverloaded
            lower.contains("safety") || lower.contains("blockreason") || lower.contains("content blocked") -> ErrorKind.ContentBlocked
            lower.contains("goaway") -> ErrorKind.ServerGoAway()
            lower.contains("timeout") || lower.contains("timed out") -> ErrorKind.Timeout
            lower.contains("unable to resolve host") || lower.contains("failed to connect") ||
                lower.contains("no address associated") -> ErrorKind.NoInternet
            wsCloseCode == 1000 -> ErrorKind.SessionEndedEarly
            else -> ErrorKind.Unknown
        }
    }

    private fun isDailyQuotaHint(lower: String): Boolean {
        return lower.contains("perday") ||
            lower.contains("per_day") ||
            lower.contains("per day") ||
            lower.contains("daily") ||
            lower.contains("quota exceeded for day") ||
            Regex("\\brpd\\b").containsMatchIn(lower)
    }

    fun extractRetryDelayMs(body: String): Long? {
        if (body.isBlank()) return null
        val match = RETRY_DELAY_REGEX.find(body) ?: return null
        val seconds = match.groupValues.getOrNull(1)?.toDoubleOrNull() ?: return null
        return (seconds * 1000.0).toLong().coerceIn(5_000L, 600_000L)
    }

    /** Kept for backward compatibility with existing callers/tests. */
    fun classifyHttpRateLimit(statusCode: Int, responseBody: String): RateLimitKind {
        return when (classifyError(httpCode = statusCode, body = responseBody)) {
            ErrorKind.AuthError -> RateLimitKind.AUTH_ERROR
            ErrorKind.ModelNotFound -> RateLimitKind.MODEL_NOT_FOUND
            ErrorKind.DailyQuota -> RateLimitKind.DAILY
            is ErrorKind.RateLimitPerMinute -> RateLimitKind.PER_MINUTE
            ErrorKind.ServerOverloaded -> if (statusCode == 503) RateLimitKind.PER_MINUTE else RateLimitKind.NONE
            else -> RateLimitKind.NONE
        }
    }

    fun hasConfiguredKeys(): Boolean = synchronized(lock) { entriesInternal.any { it.enabled } }

    companion object {
        const val DEFAULT_PREEMPTIVE_SWITCH_BUFFER = 10
        private const val STORAGE_KEY_ENTRIES = "api_key_entries_v1"
        private const val STORAGE_KEY_USAGE = "api_key_usage_v1"
        private val RETRY_DELAY_REGEX = Regex("""retryDelay["'\s:]+([0-9]+(?:\.[0-9]+)?)s""", RegexOption.IGNORE_CASE)
    }
}
