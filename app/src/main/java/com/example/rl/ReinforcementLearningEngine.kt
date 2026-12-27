package com.example.rl

import android.util.Log
import com.example.accessibility.UiElement
import com.example.core.PiiSanitizer
import com.example.core.SafetyPolicy
import com.example.data.RlAggregateEntity
import com.example.data.RlBanditArmEntity
import com.example.data.RlDao
import com.example.data.RlEpisodeEntity
import com.example.data.RlKvStateEntity
import com.example.data.RlQEntryEntity
import com.example.data.RlReplayEntity
import com.example.data.RlRoutineEntity
import com.example.data.RlSnapshotEntity
import com.example.data.RlWorldEdgeEntity
import com.example.keys.ModelTier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Full-featured on-device Reinforcement Learning engine for Vayu.
 *
 * Guarantees:
 * - SafetyPolicy ALWAYS wins: blocked apps never enter Q-table, bandits, replay, or episodes.
 * - All keys sanitized via PiiSanitizer. No raw user text or secrets saved.
 * - Permanent Room storage (v4): NEVER auto-deletes learned data (snapshots explicitly keep last 5).
 * - Room I/O NEVER runs while holding the in-memory mutex.
 * - Fast O(1) state-indexed Q lookup with cached Double-Q max values.
 */
class ReinforcementLearningEngine(
    private val rlDao: RlDao? = null,
    private val initialAlpha: Double = 0.35,
    private val gamma: Double = 0.85,
    private val ucbExplorationC: Double = 0.9,
    private val baseEpsilon: Double = 0.15,
    private val replayCapacity: Int = 500,
    private val random: Random = Random.Default
) {
    private val tag = "VayuRL"
    private val mutex = Mutex()
    private var loadedFromDb = false

    // Runtime configuration (updated from Settings)
    @Volatile
    private var config = RlConfig(gamma = gamma, learningRate = initialAlpha)

    // State-indexed Double Q-table + cached per-state max & argmax for O(1) Double-Q bootstrap (E3.5)
    private val qByState = HashMap<String, LinkedHashMap<String, RlQEntry>>()
    private val maxQByStateA = HashMap<String, Double>()
    private val maxQByStateB = HashMap<String, Double>()
    private val bestActionByStateA = HashMap<String, String>()
    private val bestActionByStateB = HashMap<String, String>()
    // E3.13: fast index from "package|screenType" -> stateKeys (no full table scan!)
    private val stateKeysByAppAndScreen = HashMap<String, HashSet<String>>()
    // B7: coarse layout hash tie-breaker (never part of RlState.key)
    private val lastLayoutHashByAction = HashMap<String, String>()
    private val recoveryQ = HashMap<String, LinkedHashMap<String, RlQEntry>>()

    // Bandits (persistent classic arms + sliding-window recent-weighted bandit)
    private val banditArms = HashMap<String, RlBanditArm>()
    private val modelSlidingBandit = SlidingWindowBandit(discount = 0.96, exploreC = ucbExplorationC)

    // Replay buffer with incremental per-episode grouping (E3.15)
    private val replayBuffer = ArrayDeque<RlTransition>()
    private val replayByEpisode = LinkedHashMap<String, MutableList<RlTransition>>()
    private val currentEpisodeTransitions = mutableListOf<RlTransition>()
    private var currentEpisodeRewardsBreakdown = mutableListOf<RlRewardBreakdown>()
    private var activeEpisodeId: String = ""
    private var episodeStartedAtMs: Long = 0L
    private var lastLiveStepAtMs: Long = 0L
    private var activeLivePackage: String = ""
    private var activeLiveGoal: String = ""
    private var activeRoutineUsed: Pair<String, String>? = null
    private var lastActionCompletedAtMs: Long = 0L
    private var lastActionPackage: String = ""
    private var pendingActiveFeedbackGoal: String? = null

    // Learned models & helpers
    val linearModel = FeatureLinearQModel()
    val elementBandit = ElementLinUcbBandit()
    val gestureBandits = GestureAndTapTuningBandits()
    val voiceBandits = VoiceBehaviorBandits()
    val worldModel = WorldModelAndPlanner()
    val habitLearner = HabitAndCorrectionLearner()
    val featureUsage = FeatureUsageRegistry()
    private val importedBatchHashes = HashSet<String>()
    private var rewardWeights = RlRewardWeights()
    private var rewardWeightDeltaToday = 0.0
    private var rewardWeightDayKey = todayKey()

    // E3.4: track cross-app prior visits per app so one busy app cannot dominate (>30%)
    private val priorVisitsByApp = HashMap<String, HashMap<String, Int>>()

    // Episode stats, persisted per-app metadata (E3.12), & regression guard (E3.11)
    private val recentEpisodes = ArrayDeque<RlEpisodeEntity>()
    private val appEpisodeHistory = HashMap<String, ArrayDeque<Boolean>>()
    private val appCompletedEpisodes = HashMap<String, Int>()
    private val appVerifiedSuccesses = HashMap<String, Int>()
    private val appConsecutiveRlFailures = HashMap<String, Int>()
    private val appSeededPackages = HashSet<String>()
    private val appRegressionGuarded = HashSet<String>()
    private val pendingRegressionNotifications = ArrayDeque<String>()
    private val activeFeedbackAskedTemplates = HashSet<String>()
    private val learnedRoutines = LinkedHashMap<String, RlRoutineEntity>()
    private val dailyAggregates = LinkedHashMap<String, RlAggregateEntity>()
    private val debugLogRing = ArrayDeque<String>()

    private var totalEpisodesCount = 0
    private var successfulEpisodesCount = 0
    private var cumulativeEpisodeReturn = 0.0
    private var cumulativeStepsToSuccess = 0.0
    private var episodesTodayCount = 0
    private var episodesDayKey = todayKey()
    private var totalStepsRecorded = 0
    private var explorationStepsCount = 0
    private var rlInfluenceCount = 0
    private var rlChangedGeminiCount = 0
    private var rlChangeHelpedCount = 0
    private var snapshotCountCached = 0
    private var lastProposedActionChanged = false
    private var lastExplanation: RlLastExplanation? = null
    private var lastStepRewardBreakdown: RlRewardBreakdown? = null
    private var lastSavedAtMs: Long = 0L
    private var lastKvPersistAtMs: Long = 0L

    private val _statsFlow = MutableStateFlow(RlStatsSnapshot())
    val statsFlow: StateFlow<RlStatsSnapshot> = _statsFlow.asStateFlow()

    val qEntriesFlow: Flow<List<RlQEntryEntity>> = rlDao?.observeQEntries() ?: flowOf(emptyList())
    val episodesFlow: Flow<List<RlEpisodeEntity>> = rlDao?.observeRecentEpisodes(50) ?: flowOf(emptyList())
    val banditArmsFlow: Flow<List<RlBanditArmEntity>> = rlDao?.observeBanditArms() ?: flowOf(emptyList())
    val snapshotsFlow: Flow<List<RlSnapshotEntity>> = rlDao?.observeSnapshots() ?: flowOf(emptyList())

    private fun armPairKey(contextKey: String, armKey: String) = "$contextKey||$armKey"
    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun updateConfig(newConfig: RlConfig) {
        config = newConfig.copy(
            gamma = newConfig.gamma.coerceIn(0.1, 0.99),
            learningRate = newConfig.learningRate.coerceIn(0.05, 0.6),
            nStep = newConfig.nStep.coerceIn(1, 5)
        )
    }

    fun getConfig(): RlConfig = config

    fun getRewardWeights(): RlRewardWeights = rewardWeights

    fun getLastExplanation(): RlLastExplanation? = lastExplanation

    fun consumeRegressionNotification(): String? = pendingRegressionNotifications.removeFirstOrNull()

    fun getLastActionCompletedAtMs(): Long = lastActionCompletedAtMs
    fun getLastActionPackage(): String = lastActionPackage
    fun consumePendingActiveFeedback(): String? {
        val g = pendingActiveFeedbackGoal
        pendingActiveFeedbackGoal = null
        return g
    }

    fun getRecentDebugLogs(limit: Int = 40): List<String> = synchronized(debugLogRing) {
        debugLogRing.takeLast(limit)
    }

    fun logEvent(msg: String) = debugLog(msg)

    fun markFeatureUsed(feature: String) {
        featureUsage.markUsed(feature)
    }

    fun getFeatureUsageSnapshot(): List<FeatureUsageEntry> = featureUsage.getSnapshot()

    suspend fun ensureLoaded() {
        val dao = rlDao ?: run {
            mutex.withLock { loadedFromDb = true }
            return
        }
        val needsLoad = mutex.withLock { !loadedFromDb }
        if (!needsLoad) return

        // Load from Room OUTSIDE the mutex!
        val loadedQ = runCatching {
            val recent = dao.getRecentQEntries(4000)
            val top = dao.getTopQEntries(2000)
            (recent + top).distinctBy { it.stateKey to it.actionKey }
        }.getOrDefault(emptyList())
        val loadedArms = runCatching { dao.getAllBanditArms() }.getOrDefault(emptyList())
        val loadedEpCount = runCatching { dao.getEpisodeCount() }.getOrDefault(0)
        val loadedSuccCount = runCatching { dao.getSuccessfulEpisodeCount() }.getOrDefault(0)
        val loadedSuccSteps = runCatching { dao.getTotalSuccessfulSteps() }.getOrNull()
        val loadedReturn = runCatching { dao.getTotalDiscountedReturn() ?: 0.0 }.getOrDefault(0.0)
        val loadedRecentEps = runCatching { dao.getRecentEpisodes(250) }.getOrDefault(emptyList())
        val loadedReplay = runCatching { dao.getRecentReplay(replayCapacity) }.getOrDefault(emptyList())
        val loadedRoutines = runCatching { dao.getAllRoutines() }.getOrDefault(emptyList())
        val loadedEdges = runCatching { dao.getAllWorldEdges() }.getOrDefault(emptyList())
        val loadedAggs = runCatching { dao.getAllAggregates() }.getOrDefault(emptyList())
        val loadedKvs = runCatching { dao.getAllKvStates() }.getOrDefault(emptyList())
        val loadedSnapshots = runCatching { dao.getAllSnapshots().size }.getOrDefault(0)

        mutex.withLock {
            if (loadedFromDb) return
            loadedFromDb = true
            qByState.clear()
            maxQByStateA.clear()
            maxQByStateB.clear()
            bestActionByStateA.clear()
            bestActionByStateB.clear()
            stateKeysByAppAndScreen.clear()
            appSeededPackages.clear()
            loadedQ.forEach { e ->
                val entry = RlQEntry(
                    stateKey = e.stateKey,
                    actionKey = e.actionKey,
                    packageName = e.packageName,
                    qValue = e.qValue,
                    qValueB = if (e.qValueB == 0.0 && e.visitCount > 0 && e.qValue != 0.0) e.qValue else e.qValueB,
                    visitCount = e.visitCount,
                    successCount = e.successCount,
                    lastReward = e.lastReward,
                    updatedAtMs = e.updatedAtMs,
                    appVersion = e.appVersion,
                    isWeakPrior = e.isWeakPrior,
                    lastDecayedAtMs = e.lastDecayedAtMs
                )
                putQEntryLocked(entry)
                if (e.isWeakPrior && e.packageName != "*") {
                    appSeededPackages.add(e.packageName)
                }
            }
            banditArms.clear()
            loadedArms.forEach { a ->
                banditArms[armPairKey(a.contextKey, a.armKey)] = RlBanditArm(
                    contextKey = a.contextKey,
                    armKey = a.armKey,
                    pullCount = a.pullCount,
                    totalReward = a.totalReward,
                    updatedAtMs = a.updatedAtMs
                )
            }
            totalEpisodesCount = loadedEpCount
            successfulEpisodesCount = loadedSuccCount
            cumulativeEpisodeReturn = loadedReturn

            recentEpisodes.clear()
            appEpisodeHistory.clear()
            var succStepsSum = 0.0
            var succStepsN = 0
            val today = todayKey()
            episodesDayKey = today
            episodesTodayCount = 0
            loadedRecentEps.asReversed().forEach { ep ->
                recentEpisodes.addLast(ep)
                val dq = appEpisodeHistory.getOrPut(ep.packageName) { ArrayDeque() }
                dq.addLast(ep.succeeded)
                while (dq.size > 40) dq.removeFirst()
                if (ep.succeeded) {
                    succStepsSum += ep.steps
                    succStepsN++
                }
                if (SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ep.createdAtMs)) == today) {
                    episodesTodayCount++
                }
            }
            // E3.6: use exact SQL SUM(steps) over ALL successful episodes rather than extrapolating from last 250.
            cumulativeStepsToSuccess = loadedSuccSteps?.toDouble() ?: if (succStepsN > 0) {
                (succStepsSum / succStepsN) * successfulEpisodesCount.coerceAtLeast(1)
            } else 0.0

            replayBuffer.clear()
            replayByEpisode.clear()
            loadedReplay.asReversed().forEach { r ->
                val tr = RlTransition(
                    episodeId = r.episodeId,
                    stepIndex = r.stepIndex,
                    stateKey = r.stateKey,
                    packageName = r.packageName,
                    screenType = r.screenType,
                    actionKey = r.actionKey,
                    reward = r.reward,
                    nextStateKey = r.nextStateKey,
                    terminal = r.terminal,
                    tdError = r.tdError,
                    appVersion = r.appVersion,
                    goalTemplate = r.goalTemplate,
                    subGoal = r.subGoal,
                    timestampMs = r.timestampMs
                )
                pushReplayLocked(tr)
            }
            learnedRoutines.clear()
            loadedRoutines.forEach { learnedRoutines["${it.packageName}||${it.goalTemplate}"] = it }
            worldModel.loadEdges(loadedEdges.map {
                WorldModelAndPlanner.EdgeStats(
                    packageName = it.packageName,
                    fromScreenType = it.fromScreenType,
                    actionKey = it.actionKey,
                    toScreenType = it.toScreenType,
                    count = it.count,
                    totalReward = it.totalReward,
                    updatedAtMs = it.updatedAtMs
                )
            })
            dailyAggregates.clear()
            loadedAggs.forEach { dailyAggregates["${it.packageName}||${it.dayKey}"] = it }
            snapshotCountCached = loadedSnapshots

            loadedKvs.forEach { kv ->
                runCatching {
                    val obj = JSONObject(kv.jsonValue)
                    when (kv.key) {
                        "linear_model" -> linearModel.fromJson(obj)
                        "element_bandit" -> elementBandit.fromJson(obj)
                        "gesture_bandits" -> gestureBandits.fromJson(obj)
                        "voice_bandits" -> voiceBandits.fromJson(obj)
                        "model_sliding" -> modelSlidingBandit.fromJson(obj)
                        "habit_learner" -> habitLearner.fromJson(obj)
                        "reward_weights" -> {
                            rewardWeights = RlRewardWeights(
                                screenChanged = obj.optDouble("sc", 0.35),
                                stateVerified = obj.optDouble("sv", 0.65),
                                milestoneVerified = obj.optDouble("mv", 1.6),
                                goalCompleted = obj.optDouble("gc", 4.0),
                                noChangePenalty = obj.optDouble("nc", -0.9),
                                failPenalty = obj.optDouble("fp", -1.5),
                                undoPenalty = obj.optDouble("up", -0.65),
                                loopPenalty = obj.optDouble("lp", -0.75),
                                stepCost = obj.optDouble("st", -0.12),
                                safetyViolation = obj.optDouble("sf", -10.0)
                            ).clamped()
                        }
                        "counters" -> {
                            rlInfluenceCount = obj.optInt("inf", 0)
                            rlChangedGeminiCount = obj.optInt("chg", 0)
                            rlChangeHelpedCount = obj.optInt("hlp", 0)
                            totalStepsRecorded = obj.optInt("steps", 0)
                            explorationStepsCount = obj.optInt("exp", 0)
                        }
                        "app_meta" -> {
                            obj.optJSONObject("eps")?.let { o -> o.keys().forEach { k -> appCompletedEpisodes[k] = o.optInt(k, 0) } }
                            obj.optJSONObject("vok")?.let { o -> o.keys().forEach { k -> appVerifiedSuccesses[k] = o.optInt(k, 0) } }
                            obj.optJSONObject("cfail")?.let { o -> o.keys().forEach { k -> appConsecutiveRlFailures[k] = o.optInt(k, 0) } }
                            obj.optJSONArray("seeded")?.let { arr ->
                                for (i in 0 until arr.length()) {
                                    val p = arr.optString(i)
                                    if (p.isNotBlank()) appSeededPackages.add(p)
                                }
                            }
                            obj.optJSONArray("guarded")?.let { arr ->
                                for (i in 0 until arr.length()) {
                                    val p = arr.optString(i)
                                    if (p.isNotBlank()) appRegressionGuarded.add(p)
                                }
                            }
                        }
                        "prior_apps" -> {
                            priorVisitsByApp.clear()
                            obj.keys().forEach { scrKey ->
                                val sub = obj.optJSONObject(scrKey) ?: return@forEach
                                val map = HashMap<String, Int>()
                                sub.keys().forEach { p -> map[p] = sub.optInt(p, 0) }
                                priorVisitsByApp[scrKey] = map
                            }
                        }
                        FeatureUsageRegistry.KV_KEY -> featureUsage.fromJson(obj)
                        "recent_decisions_v1" -> {
                            val arr = obj.optJSONArray("logs")
                            if (arr != null) {
                                synchronized(debugLogRing) {
                                    debugLogRing.clear()
                                    for (i in 0 until arr.length()) {
                                        val s = arr.optString(i)
                                        if (s.isNotBlank()) {
                                            if (debugLogRing.size >= 200) debugLogRing.removeFirst()
                                            debugLogRing.addLast(s)
                                        }
                                    }
                                }
                            }
                        }
                        "imported_hashes" -> {
                            val arr = obj.optJSONArray("h")
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val h = arr.optString(i)
                                    if (h.isNotBlank()) importedBatchHashes.add(h)
                                }
                            }
                        }
                    }
                }
            }
            recomputeRegressionGuardsLocked()
            publishStatsLocked()
        }
    }

    /**
     * Records a step using Double Q-learning + feature linear model + world model + n-step buffer.
     * Disk persistence executes OUTSIDE the mutex to avoid blocking readers/UI.
     */
    suspend fun recordStep(
        state: RlState,
        actionKey: String,
        reward: Double,
        nextState: RlState?,
        succeeded: Boolean,
        terminal: Boolean,
        ownPackageName: String = "",
        recordInEpisode: Boolean = true,
        rewardBreakdown: RlRewardBreakdown? = null,
        elementUsed: UiElement? = null,
        subGoal: String = "",
        untrustedScreenText: String = "",
        wasUserApproved: Boolean = true
    ): Double {
        ensureLoaded()
        if (!config.enabled || config.pauseLearningUseOnly) return 0.0
        val stepApprovalScale = if (config.learnOnlyApprovedResults && !wasUserApproved) 0.25 else 1.0
        if (isRlBlockedPackage(state.packageName, ownPackageName)) return 0.0
        if (nextState != null && isRlBlockedPackage(nextState.packageName, ownPackageName)) return 0.0

        // Poisoning guard: untrusted screen text NEVER alters reward, only logs warning
        if (untrustedScreenText.isNotBlank() && RlRewardModel.isSuspiciousRewardInjection(untrustedScreenText)) {
            debugLog("Poisoning guard ignored suspicious text in ${state.packageName}")
        }

        val safePkg = PiiSanitizer.sanitize(state.packageName).ifBlank { "unknown" }.take(64)
        val safeAction = PiiSanitizer.sanitize(actionKey).ifBlank { "unknown" }
        val nextKey = nextState?.key ?: ""
        val nowMs = System.currentTimeMillis()

        var entryToPersist: RlQEntryEntity? = null
        var edgeToPersist: RlWorldEdgeEntity? = null
        var updatedQ = 0.0

        mutex.withLock {
            if (activeEpisodeId.isBlank()) {
                // E3.16: always generate a unique episode ID (never reuse static "live")
                activeEpisodeId = UUID.randomUUID().toString().take(16)
                episodeStartedAtMs = nowMs
            }

            // World model update & mild curiosity bonus for rare transitions (capped, never unsafe)
            val surpriseBonus = if (nextState != null && safePkg == nextState.packageName) {
                val s = worldModel.recordTransition(
                    packageName = safePkg,
                    fromScreenType = state.screenType,
                    actionKey = safeAction,
                    toScreenType = nextState.screenType,
                    reward = reward,
                    nowMs = nowMs
                )
                worldModel.getAllEdges().lastOrNull {
                    it.packageName == safePkg && it.fromScreenType == state.screenType &&
                        it.actionKey == safeAction && it.toScreenType == nextState.screenType
                }?.let { e ->
                    edgeToPersist = RlWorldEdgeEntity(
                        packageName = e.packageName,
                        fromScreenType = e.fromScreenType,
                        actionKey = e.actionKey,
                        toScreenType = e.toScreenType,
                        count = e.count,
                        totalReward = e.totalReward,
                        updatedAtMs = e.updatedAtMs
                    )
                }
                if (!terminal && succeeded && RlStateEncoder.isSafeExplorationAction(safeAction, state.screenType)) {
                    s.coerceAtMost(0.25)
                } else 0.0
            } else 0.0

            val effectiveReward = ((reward + surpriseBonus) * stepApprovalScale).coerceIn(RlRewardModel.MIN_REWARD, RlRewardModel.MAX_REWARD)

            // Double Q update + confidence lowering on app version change
            val result = applyDoubleQUpdateLocked(
                stateKey = state.key,
                packageName = safePkg,
                actionKey = safeAction,
                reward = effectiveReward,
                nextStateKey = nextKey,
                terminal = terminal,
                countAsVisit = true,
                succeeded = succeeded,
                appVersion = state.appVersion,
                nowMs = nowMs
            )
            updatedQ = result.first
            val tdError = result.second

            // B7: record coarse layout hash as tie-breaker only (never inside RlState.key)
            if (state.coarseLayoutHash.isNotBlank()) {
                lastLayoutHashByAction["${state.key}|$safeAction"] = state.coarseLayoutHash
            }

            // E3.4: cross-app screen-type prior capped so no single app owns >=30% of visits after warmup
            if (!isRlBlockedPackage(safePkg, ownPackageName)) {
                val pMap = priorVisitsByApp.getOrPut(state.screenTypeOnlyKey) { HashMap() }
                val totalPrior = pMap.values.sum()
                val appPrior = pMap[safePkg] ?: 0
                if (totalPrior < 10 || appPrior.toDouble() / totalPrior.coerceAtLeast(1) < 0.30) {
                    applyDoubleQUpdateLocked(
                        stateKey = state.screenTypeOnlyKey,
                        packageName = "*",
                        actionKey = safeAction,
                        reward = effectiveReward,
                        nextStateKey = nextState?.screenTypeOnlyKey ?: "",
                        terminal = terminal,
                        countAsVisit = true,
                        succeeded = succeeded,
                        alphaMultiplier = 0.25,
                        isWeakPrior = true,
                        nowMs = nowMs
                    )
                    pMap[safePkg] = appPrior + 1
                }
            }

            // Separate recovery Q when stuck
            if (state.stuckBucket != "s0") {
                val recMap = recoveryQ.getOrPut(state.recoveryKey) { LinkedHashMap() }
                val prev = recMap[safeAction]
                val v = (prev?.visitCount ?: 0) + 1
                val alphaR = max(0.1, config.learningRate / sqrt(1.0 + v))
                val newQr = ((prev?.qValue ?: 0.0) + alphaR * (effectiveReward - (prev?.qValue ?: 0.0))).coerceIn(-10.0, 10.0)
                recMap[safeAction] = RlQEntry(
                    stateKey = state.recoveryKey,
                    actionKey = safeAction,
                    packageName = safePkg,
                    qValue = newQr,
                    qValueB = newQr,
                    visitCount = v,
                    successCount = (prev?.successCount ?: 0) + if (succeeded) 1 else 0,
                    lastReward = effectiveReward,
                    updatedAtMs = nowMs
                )
            }

            // Linear generalization model & element LinUCB update
            val linearTarget = effectiveReward + if (terminal || nextKey.isBlank()) 0.0 else config.gamma * getMaxMeanQLocked(nextKey)
            linearModel.update(state, safeAction, linearTarget)
            if (elementUsed != null) {
                elementBandit.update(elementUsed, state.goalIntent, effectiveReward)
            }

            val tr = RlTransition(
                episodeId = activeEpisodeId,
                stepIndex = currentEpisodeTransitions.size,
                stateKey = state.key,
                packageName = safePkg,
                screenType = state.screenType,
                actionKey = safeAction,
                reward = effectiveReward,
                nextStateKey = nextKey,
                terminal = terminal,
                tdError = abs(tdError),
                appVersion = state.appVersion,
                goalTemplate = state.goalTemplate,
                subGoal = subGoal,
                timestampMs = nowMs
            )
            pushReplayLocked(tr)
            // E3.9: ALWAYS capture breakdown for feedback weight calibration (including live mode!)
            val breakdownToSave = rewardBreakdown ?: RlRewardBreakdown(
                effectiveReward,
                listOf("step=${"%.2f".format(effectiveReward)}"),
                mapOf(if (succeeded) "screen_changed" to effectiveReward else "action_failed" to effectiveReward)
            )
            lastStepRewardBreakdown = breakdownToSave
            lastActionCompletedAtMs = nowMs
            lastActionPackage = safePkg
            if (recordInEpisode) {
                if (episodeStartedAtMs == 0L) episodeStartedAtMs = nowMs
                currentEpisodeTransitions.add(tr)
                currentEpisodeRewardsBreakdown.add(breakdownToSave)
            }

            totalStepsRecorded++
            entryToPersist = qByState[state.key]?.get(safeAction)?.toEntity()
            lastExplanation = RlLastExplanation(
                packageName = safePkg,
                actionKey = safeAction,
                qValue = updatedQ,
                winRate = entryToPersist?.let { if (it.visitCount > 0) it.successCount.toDouble() / it.visitCount else 0.0 } ?: 0.0,
                visits = entryToPersist?.visitCount ?: 1,
                lastReward = effectiveReward,
                reasons = (rewardBreakdown?.reasons ?: listOf("reward=${"%.2f".format(effectiveReward)}")) +
                    if (surpriseBonus > 0.01) listOf("novelty=+${"%.2f".format(surpriseBonus)}") else emptyList(),
                lookupLevel = RlLookupLevel.EXACT
            )
            debugLog("step $safePkg ${state.screenType} act=$safeAction r=${"%.2f".format(effectiveReward)} Q=${"%.2f".format(updatedQ)} td=${"%.2f".format(tdError)}")
            publishStatsLocked()
        }

        // Persist outside mutex!
        rlDao?.let { dao ->
            entryToPersist?.let { e -> runCatching { dao.upsertQEntry(e) } }
            edgeToPersist?.let { edge -> runCatching { dao.upsertWorldEdges(listOf(edge)) } }
        }
        return updatedQ
    }

    /**
     * Live mode episode lifecycle: starts/continues an episode keyed by app + goal and auto-closes
     * with UNKNOWN outcome (never fake failure!) on app switch or unrelated goal change (B3).
     */
    suspend fun startLiveEpisodeIfNeeded(packageName: String, goal: String, ownPackageName: String = "") {
        val safePkg = PiiSanitizer.sanitize(packageName).ifBlank { "unknown" }.take(64)
        val safeGoal = PiiSanitizer.sanitize(goal).ifBlank { "live_control" }.take(120)
        if (isRlBlockedPackage(safePkg, ownPackageName)) return
        val prevToClose: Pair<String, String>? = mutex.withLock {
            val prevIntent = RlStateEncoder.classifyGoalIntent(activeLiveGoal)
            val nextIntent = RlStateEncoder.classifyGoalIntent(safeGoal)
            val appChanged = activeLivePackage.isNotBlank() && activeLivePackage != safePkg
            val goalChanged = activeLiveGoal.isNotBlank() &&
                activeLiveGoal != "live_control" &&
                safeGoal != "live_control" &&
                prevIntent != nextIntent
            if ((appChanged || goalChanged) && currentEpisodeTransitions.isNotEmpty()) {
                activeLivePackage to activeLiveGoal
            } else {
                activeLivePackage = safePkg
                activeLiveGoal = safeGoal
                lastLiveStepAtMs = System.currentTimeMillis()
                null
            }
        }
        if (prevToClose != null) {
            finishEpisode(
                packageName = prevToClose.first,
                goal = prevToClose.second,
                succeeded = false,
                ownPackageName = ownPackageName,
                verified = false,
                isUnknownOutcome = true
            )
            mutex.withLock {
                activeLivePackage = safePkg
                activeLiveGoal = safeGoal
                lastLiveStepAtMs = System.currentTimeMillis()
            }
        }
    }

    /**
     * Closes an open Live episode after [idleThresholdMs] (default 30s) of inactivity as UNKNOWN outcome (B3).
     */
    suspend fun tickLiveIdleAndMaybeFinish(idleThresholdMs: Long = 30_000L, ownPackageName: String = ""): RlEpisodeEntity? {
        val snapshot = mutex.withLock {
            if (currentEpisodeTransitions.isNotEmpty() && lastLiveStepAtMs > 0L &&
                System.currentTimeMillis() - lastLiveStepAtMs >= idleThresholdMs
            ) {
                activeLivePackage to activeLiveGoal
            } else null
        } ?: return null
        val ep = finishEpisode(
            packageName = snapshot.first,
            goal = snapshot.second,
            succeeded = false,
            ownPackageName = ownPackageName,
            verified = false,
            isUnknownOutcome = true
        )
        mutex.withLock {
            activeLivePackage = ""
            activeLiveGoal = ""
            lastLiveStepAtMs = 0L
        }
        debugLog("RL_LIVE_IDLE closed ${snapshot.first} as unknown outcome")
        return ep
    }

    /**
     * R2: marks the last recorded transition in the active episode as terminal before finishEpisode runs
     * so n-step / Monte Carlo / Double-Q updates do not bootstrap past the end of a live episode.
     */
    suspend fun markLastTransitionTerminal(finalRewardBonus: Double = 0.0): Boolean {
        return mutex.withLock {
            if (currentEpisodeTransitions.isEmpty()) return@withLock false
            val lastIdx = currentEpisodeTransitions.lastIndex
            val last = currentEpisodeTransitions[lastIdx]
            if (last.terminal) return@withLock false
            currentEpisodeTransitions[lastIdx] = last.copy(
                terminal = true,
                nextStateKey = "",
                reward = (last.reward + finalRewardBonus).coerceIn(-3.0, 3.0)
            )
            true
        }
    }

    fun markRoutineUsed(packageName: String, goalTemplate: String) {
        activeRoutineUsed = packageName to goalTemplate
    }

    /**
     * A2: increments failCount for a routine that failed so bad routines stop being offered.
     */
    suspend fun incrementRoutineFailure(packageName: String, goalTemplate: String) {
        if (packageName.isBlank() || goalTemplate.isBlank()) return
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        val updated = mutex.withLock {
            val rKey = "$packageName||$goalTemplate"
            val prev = learnedRoutines[rKey] ?: return@withLock null
            val next = prev.copy(failCount = prev.failCount + 1, updatedAtMs = nowMs)
            learnedRoutines[rKey] = next
            debugLog("RL_ROUTINE_FAIL $rKey fail=${next.failCount}/${next.successCount}")
            next
        }
        updated?.let { runCatching { rlDao?.upsertRoutine(it) } }
    }

    /**
     * Finishes an episode with:
     * 1) Episode outcome back-propagation (reduced alpha if unverified per B2; reduced weight if unapproved per E3.1)
     * 2) n-step return updates
     * 3) Sub-goal hindsight credit applied directly to real state keys (E3.2)
     * 4) Proportional prioritized WHOLE-EPISODE replay with IS weights & tdError refresh (B6, E3.15)
     * 5) Routine saving ONLY on verified success; failCount increment on failed routine (A2, B2)
     * 6) Idle/switch closes recorded as UNKNOWN without harming regression guard or routines (B3)
     * 7) Fast regression guard (6 consecutive RL-changed failures -> guard ON) + persisted counters (E3.11, E3.12).
     */
    suspend fun finishEpisode(
        packageName: String,
        goal: String,
        succeeded: Boolean,
        ownPackageName: String = "",
        replayBatchSize: Int = 16,
        wasUserApproved: Boolean = true,
        verified: Boolean = true,
        isUnknownOutcome: Boolean = false
    ): RlEpisodeEntity? {
        ensureLoaded()
        if (!config.enabled || config.pauseLearningUseOnly) {
            mutex.withLock {
                currentEpisodeTransitions.clear()
                currentEpisodeRewardsBreakdown.clear()
                episodeStartedAtMs = 0L
                activeEpisodeId = ""
                activeRoutineUsed = null
            }
            return null
        }

        // E3.1: instead of dropping unapproved transitions when learnOnlyApprovedResults is on,
        // keep them with reduced learning weight and skip routine saving.
        val approvalScale = if (config.learnOnlyApprovedResults && !wasUserApproved) 0.25 else 1.0
        val effectiveSucceeded = succeeded && verified && !isUnknownOutcome && approvalScale >= 1.0

        val nowMs = System.currentTimeMillis()
        var episodeEntity: RlEpisodeEntity? = null
        var dirtyQEntities: List<RlQEntryEntity> = emptyList()
        var replayEntities: List<RlReplayEntity> = emptyList()
        var routineToPersist: RlRoutineEntity? = null
        var routineFailToPersist: Pair<String, String>? = null
        var aggregateToPersist: RlAggregateEntity? = null
        var kvToPersist: List<RlKvStateEntity> = emptyList()
        var createSnapshotNow = false

        mutex.withLock {
            val steps = currentEpisodeTransitions.toList()
            val startMs = if (episodeStartedAtMs > 0L) episodeStartedAtMs else nowMs
            val epId = activeEpisodeId.ifBlank { UUID.randomUUID().toString().take(16) }
            val hadRlChange = lastProposedActionChanged
            val usedRoutine = activeRoutineUsed
            currentEpisodeTransitions.clear()
            currentEpisodeRewardsBreakdown.clear()
            episodeStartedAtMs = 0L
            activeEpisodeId = ""
            lastProposedActionChanged = false
            activeRoutineUsed = null

            if (steps.isEmpty()) return null
            if (isRlBlockedPackage(packageName, ownPackageName)) return null

            val safePkg = PiiSanitizer.sanitize(packageName).ifBlank { "unknown" }.take(64)
            val intent = RlStateEncoder.classifyGoalIntent(goal)
            val rewards = steps.map { it.reward }
            val totalReward = rewards.sum()
            val mcReturns = RlRewardModel.computeDiscountedReturns(rewards, config.gamma)
            val discounted = mcReturns.firstOrNull() ?: 0.0
            val avgStepReward = totalReward / steps.size.toDouble()
            val dirtyKeys = HashSet<Pair<String, String>>()

            // Base backprop alpha: smaller for unverified (B2), unapproved (E3.1), or unknown-outcome closes (B3).
            val backpropAlpha = when {
                isUnknownOutcome -> 0.08
                !verified -> 0.12 * approvalScale
                else -> 0.35 * approvalScale
            }

            // 1) Outcome back-propagation & n-step updates
            val n = config.nStep.coerceIn(1, 5)
            for (i in steps.indices.reversed()) {
                val tr = steps[i]
                val endIdx = minOf(i + n, steps.size)
                val slice = rewards.subList(i, endIdx)
                val bootstrap = if (endIdx < steps.size && !steps[endIdx - 1].terminal) {
                    getMaxMeanQLocked(steps[endIdx].stateKey)
                } else 0.0
                val nStepRet = RlRewardModel.computeNStepReturn(slice, bootstrap, config.gamma, endIdx == steps.size)
                val mcRet = mcReturns[i]
                val blendedTarget = 0.65 * nStepRet + 0.35 * mcRet
                applyDirectTargetUpdateLocked(tr.stateKey, tr.packageName, tr.actionKey, blendedTarget, backpropAlpha, nowMs)
                dirtyKeys.add(tr.stateKey to tr.actionKey)

                // E3.2: apply sub-goal hindsight credit directly to real stateKey (no dead "sub_" key!)
                if (!effectiveSucceeded && !isUnknownOutcome && tr.subGoal.isNotBlank()) {
                    applyDirectTargetUpdateLocked(tr.stateKey, tr.packageName, tr.actionKey, 0.9, 0.18 * approvalScale, nowMs)
                    dirtyKeys.add(tr.stateKey to tr.actionKey)
                }
            }

            // 2) B6: Proportional prioritized WHOLE-EPISODE replay with random mix, IS weights & tdError refresh
            if (!config.batterySaveMode && !config.thermalHot && replayByEpisode.isNotEmpty() && replayBatchSize > 0) {
                val sampled = samplePrioritizedEpisodesLocked(max(1, replayBatchSize / 4))
                for ((epSteps, isWeight) in sampled) {
                    val ordered = epSteps.sortedBy { it.stepIndex }.asReversed()
                    for (tr in ordered) {
                        val (_, newTd) = applyDoubleQUpdateLocked(
                            stateKey = tr.stateKey,
                            packageName = tr.packageName,
                            actionKey = tr.actionKey,
                            reward = tr.reward,
                            nextStateKey = tr.nextStateKey,
                            terminal = tr.terminal,
                            countAsVisit = false,
                            succeeded = false,
                            alphaMultiplier = (0.28 * isWeight * approvalScale).coerceIn(0.05, 0.35),
                            nowMs = nowMs
                        )
                        updateReplayTdErrorLocked(tr.episodeId, tr.stepIndex, abs(newTd))
                        dirtyKeys.add(tr.stateKey to tr.actionKey)
                    }
                }
            }

            // 3) Routine saving ONLY on verified success (A2, B2); increment failCount on failure
            if (effectiveSucceeded && steps.size in 1..12) {
                val template = steps.first().goalTemplate.ifBlank { "$intent+app" }
                val rKey = "$safePkg||$template"
                val prev = learnedRoutines[rKey]
                val stepsJson = JSONArray().apply {
                    steps.forEach { s ->
                        put(
                            JSONObject()
                                .put("actionKey", s.actionKey)
                                .put("actionName", s.actionKey.substringBefore("|"))
                                .put("targetLabel", s.actionKey.split("|").getOrNull(2).orEmpty())
                                .put("expectedNextScreenType", s.nextStateKey.split("|").getOrNull(1).orEmpty())
                        )
                    }
                }.toString()
                val routine = RlRoutineEntity(
                    packageName = safePkg,
                    goalTemplate = template,
                    stepsJson = stepsJson,
                    successCount = (prev?.successCount ?: 0) + 1,
                    failCount = prev?.failCount ?: 0,
                    updatedAtMs = nowMs
                )
                learnedRoutines[rKey] = routine
                routineToPersist = routine
                debugLog("RL_ROUTINE_SAVE $rKey ok=${routine.successCount} fail=${routine.failCount}")
            } else if (!isUnknownOutcome && !succeeded && usedRoutine != null) {
                val rKey = "${usedRoutine.first}||${usedRoutine.second}"
                learnedRoutines[rKey]?.let { prev ->
                    val next = prev.copy(failCount = prev.failCount + 1, updatedAtMs = nowMs)
                    learnedRoutines[rKey] = next
                    routineToPersist = next
                    routineFailToPersist = usedRoutine
                }
            }

            // 4) Track habit & time-of-day pattern (suggestion-only)
            if (!isUnknownOutcome) {
                habitLearner.recordAppHabit(intent, safePkg)
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                habitLearner.recordTimeOfDayIntent(hour, intent, safePkg)
            }

            // 5) Episode summary, persisted counters (E3.12), & regression guards (E3.11)
            val ep = RlEpisodeEntity(
                packageName = safePkg,
                goalIntent = intent,
                steps = steps.size,
                totalReward = totalReward,
                discountedReturn = discounted,
                avgStepReward = avgStepReward,
                succeeded = effectiveSucceeded,
                durationMs = (nowMs - startMs).coerceAtLeast(1L),
                createdAtMs = nowMs
            )
            episodeEntity = ep

            if (!isUnknownOutcome) {
                totalEpisodesCount += 1
                appCompletedEpisodes[safePkg] = (appCompletedEpisodes[safePkg] ?: 0) + 1
                if (effectiveSucceeded) {
                    successfulEpisodesCount += 1
                    appVerifiedSuccesses[safePkg] = (appVerifiedSuccesses[safePkg] ?: 0) + 1
                    cumulativeStepsToSuccess += steps.size
                    if (hadRlChange) rlChangeHelpedCount++
                    appConsecutiveRlFailures[safePkg] = 0
                } else if (hadRlChange) {
                    val streak = (appConsecutiveRlFailures[safePkg] ?: 0) + 1
                    appConsecutiveRlFailures[safePkg] = streak
                    // E3.11: fast regression guard (6 consecutive failed episodes after RL changed Gemini)
                    if (streak >= 6 && appRegressionGuarded.add(safePkg)) {
                        val msg = "RL paused active advice for $safePkg immediately after $streak consecutive failures following RL changes."
                        pendingRegressionNotifications.addLast(msg)
                        debugLog("RL_GUARD_FAST $msg")
                    }
                }
                val today = todayKey()
                if (today != episodesDayKey) {
                    episodesDayKey = today
                    episodesTodayCount = 1
                } else {
                    episodesTodayCount++
                }
                cumulativeEpisodeReturn += discounted
                recentEpisodes.addLast(ep)
                while (recentEpisodes.size > 250) recentEpisodes.removeFirst()

                val hist = appEpisodeHistory.getOrPut(safePkg) { ArrayDeque() }
                hist.addLast(effectiveSucceeded)
                while (hist.size > 40) hist.removeFirst()
                recomputeRegressionGuardsLocked(safePkg)

                val aggKey = "$safePkg||$today"
                val prevAgg = dailyAggregates[aggKey]
                val newAgg = RlAggregateEntity(
                    packageName = safePkg,
                    dayKey = today,
                    episodes = (prevAgg?.episodes ?: 0) + 1,
                    successes = (prevAgg?.successes ?: 0) + if (effectiveSucceeded) 1 else 0,
                    totalSteps = (prevAgg?.totalSteps ?: 0) + steps.size,
                    totalReturn = (prevAgg?.totalReturn ?: 0.0) + discounted,
                    updatedAtMs = nowMs
                )
                dailyAggregates[aggKey] = newAgg
                aggregateToPersist = newAgg

                if (effectiveSucceeded) {
                    pendingActiveFeedbackGoal = steps.first().goalTemplate.ifBlank { "$intent+app" }
                }
            }

            dirtyQEntities = dirtyKeys.mapNotNull { (sk, ak) -> qByState[sk]?.get(ak)?.toEntity() }
            // Mark final step terminal when episode is truly finished (E2.4)
            replayEntities = steps.mapIndexed { idx, s ->
                RlReplayEntity(
                    episodeId = epId,
                    stepIndex = s.stepIndex,
                    stateKey = s.stateKey,
                    packageName = s.packageName,
                    screenType = s.screenType,
                    actionKey = s.actionKey,
                    reward = s.reward,
                    nextStateKey = s.nextStateKey,
                    terminal = s.terminal || (!isUnknownOutcome && idx == steps.lastIndex),
                    tdError = s.tdError,
                    appVersion = s.appVersion,
                    goalTemplate = s.goalTemplate,
                    subGoal = s.subGoal,
                    timestampMs = s.timestampMs
                )
            }
            if (nowMs - lastKvPersistAtMs > 15_000L || totalEpisodesCount % 5 == 0) {
                lastKvPersistAtMs = nowMs
                kvToPersist = snapshotKvEntitiesLocked(nowMs)
            }
            if (!isUnknownOutcome && totalEpisodesCount > 0 && totalEpisodesCount % 25 == 0) {
                createSnapshotNow = true
            }
            debugLog("RL_EPISODE $safePkg intent=$intent steps=${steps.size} ok=$effectiveSucceeded verified=$verified unknown=$isUnknownOutcome r=${"%.2f".format(discounted)}")
            publishStatsLocked()
        }

        // Non-blocking DB writes OUTSIDE the mutex
        rlDao?.let { dao ->
            runCatching {
                if (dirtyQEntities.isNotEmpty()) dao.upsertQEntries(dirtyQEntities)
                if (replayEntities.isNotEmpty()) dao.insertReplayBatch(replayEntities)
                routineToPersist?.let { dao.upsertRoutine(it) }
                if (!isUnknownOutcome) {
                    aggregateToPersist?.let { dao.upsertAggregate(it) }
                    episodeEntity?.let { dao.insertEpisode(it) }
                }
                if (kvToPersist.isNotEmpty()) kvToPersist.forEach { dao.upsertKvState(it) }
            }
        }
        routineFailToPersist?.let { debugLog("RL_ROUTINE_FAIL_PERSIST ${it.first}||${it.second}") }
        if (createSnapshotNow) {
            savePolicySnapshot("auto_ep_$totalEpisodesCount")
        }
        return if (isUnknownOutcome) null else episodeEntity
    }

    /**
     * Explicit user feedback ("galat"/"wrong"/"sahi"/"good"/thumbs):
     * spreads decaying credit across the last 3 steps (1.0, 0.55, 0.25) AND updates reward weights!
     */
    suspend fun recordUserFeedback(positive: Boolean): Boolean {
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        val dirtyEntities = mutableListOf<RlQEntryEntity>()
        var weightsKv: RlKvStateEntity? = null

        val ok = mutex.withLock {
            val recent = if (currentEpisodeTransitions.isNotEmpty()) {
                currentEpisodeTransitions.takeLast(3)
            } else {
                replayBuffer.takeLast(3)
            }
            if (recent.isEmpty()) return@withLock false
            val baseNudge = if (positive) 2.5 else -3.5
            val decays = listOf(1.0, 0.55, 0.25)
            recent.asReversed().forEachIndexed { idx, tr ->
                val scaled = baseNudge * decays.getOrElse(idx) { 0.25 }
                // E3.8: keep terminal=false unless the episode is actually finished!
                val isEpEnded = currentEpisodeTransitions.isEmpty()
                applyDoubleQUpdateLocked(
                    stateKey = tr.stateKey,
                    packageName = tr.packageName,
                    actionKey = tr.actionKey,
                    reward = scaled,
                    nextStateKey = tr.nextStateKey,
                    terminal = idx == 0 && isEpEnded,
                    countAsVisit = true,
                    succeeded = positive,
                    nowMs = nowMs
                )
                qByState[tr.stateKey]?.get(tr.actionKey)?.let { dirtyEntities.add(it.toEntity()) }
            }
            // E3.10: Online safe-bounded reward weight calibration with daily total delta cap (<=0.25/day)
            val today = todayKey()
            if (today != rewardWeightDayKey) {
                rewardWeightDayKey = today
                rewardWeightDeltaToday = 0.0
            }
            lastStepRewardBreakdown?.componentMap?.let { comps ->
                if (rewardWeightDeltaToday < 0.25) {
                    val prev = rewardWeights
                    val next = RlRewardModel.updateWeightsFromFeedback(prev, comps, positive)
                    val delta = abs(next.screenChanged - prev.screenChanged) +
                        abs(next.stateVerified - prev.stateVerified) +
                        abs(next.milestoneVerified - prev.milestoneVerified) +
                        abs(next.goalCompleted - prev.goalCompleted) +
                        abs(next.noChangePenalty - prev.noChangePenalty) +
                        abs(next.failPenalty - prev.failPenalty) +
                        abs(next.undoPenalty - prev.undoPenalty) +
                        abs(next.loopPenalty - prev.loopPenalty)
                    rewardWeights = next
                    rewardWeightDeltaToday += delta
                    weightsKv = buildRewardWeightsKv(nowMs)
                }
            }
            debugLog("RL_FEEDBACK positive=$positive steps=${recent.size}")
            publishStatsLocked()
            true
        }

        if (ok) {
            rlDao?.let { dao ->
                runCatching {
                    if (dirtyEntities.isNotEmpty()) dao.upsertQEntries(dirtyEntities)
                    weightsKv?.let { dao.upsertKvState(it) }
                }
            }
        }
        return ok
    }

    /**
     * Implicit feedback: user continuing smoothly with next task = small positive; undo/back right after = negative.
     */
    suspend fun recordImplicitFeedback(undidLastAction: Boolean) {
        if (!config.enabled || config.pauseLearningUseOnly) return
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        var dirty: RlQEntryEntity? = null
        mutex.withLock {
            val last = currentEpisodeTransitions.lastOrNull() ?: replayBuffer.lastOrNull() ?: return@withLock
            val delta = if (undidLastAction) -0.8 else 0.35
            val existing = qByState[last.stateKey]?.get(last.actionKey)
            if (existing != null) {
                val step = max(0.05, config.learningRate / sqrt(1.0 + existing.visitCount.toDouble())) * 0.4
                val nudge = delta * step
                val updated = existing.copy(
                    qValue = (existing.qValue + nudge).coerceIn(-15.0, 15.0),
                    qValueB = (existing.qValueB + nudge).coerceIn(-15.0, 15.0),
                    lastReward = delta,
                    updatedAtMs = nowMs
                )
                putQEntryLocked(updated)
            } else {
                applyDoubleQUpdateLocked(
                    stateKey = last.stateKey,
                    packageName = last.packageName,
                    actionKey = last.actionKey,
                    reward = delta,
                    nextStateKey = last.nextStateKey,
                    terminal = false,
                    countAsVisit = false,
                    succeeded = !undidLastAction,
                    alphaMultiplier = 0.4,
                    nowMs = nowMs
                )
            }
            dirty = qByState[last.stateKey]?.get(last.actionKey)?.toEntity()
            featureUsage.markUsed("implicit_feedback")
            debugLog("RL_IMPLICIT undid=$undidLastAction act=${last.actionKey} delta=$delta")
        }
        dirty?.let { d -> runCatching { rlDao?.upsertQEntry(d) } }
    }

    /**
     * Active feedback prompt: asks at most ONCE per task template so Vayu never nags.
     */
    suspend fun shouldAskActiveFeedback(goalTemplate: String, succeeded: Boolean): Boolean = mutex.withLock {
        if (!succeeded || goalTemplate.isBlank()) return@withLock false
        if (goalTemplate in activeFeedbackAskedTemplates) return@withLock false
        activeFeedbackAskedTemplates.add(goalTemplate)
        true
    }

    /**
     * Ranked recommendations with cold-start fallback hierarchy:
     *   EXACT -> APP_SCREEN_TYPE -> SCREEN_TYPE_PRIOR -> LINEAR_MODEL
     */
    suspend fun getRecommendations(state: RlState, topK: Int = 5): List<RlRecommendation> {
        ensureLoaded()
        return mutex.withLock { getRecommendationsLocked(state, topK) }
    }

    private fun getRecommendationsLocked(state: RlState, topK: Int): List<RlRecommendation> {
        val exactMap = qByState[state.key]
        if (!exactMap.isNullOrEmpty()) {
            val totalVisits = exactMap.values.sumOf { it.visitCount }.coerceAtLeast(1)
            return exactMap.values.map { e ->
                val blendedQ = linearModel.blend(e.meanQ, e.effectiveVisits, state, e.actionKey)
                val ucb = ucbExplorationC * sqrt(ln(totalVisits + 1.0) / (e.visitCount + 1.0))
                // B7: tiny tie-breaker (<=0.04) when coarse layout hash matches, never fragmenting Q-table keys
                val layoutBonus = if (state.coarseLayoutHash.isNotBlank() &&
                    lastLayoutHashByAction["${state.key}|${e.actionKey}"] == state.coarseLayoutHash
                ) 0.04 else 0.0
                RlRecommendation(
                    actionKey = e.actionKey,
                    qValue = blendedQ,
                    ucbScore = blendedQ + ucb + layoutBonus,
                    visits = e.effectiveVisits,
                    successes = e.successCount,
                    lastReward = e.lastReward,
                    lookupLevel = RlLookupLevel.EXACT
                )
            }.sortedByDescending { it.ucbScore }.take(topK.coerceAtLeast(1))
        }

        // Level 2 (E3.13): indexed app + screenType lookup (O(matching keys), zero full-table scan!)
        val idxKeys = stateKeysByAppAndScreen["${state.packageName}|${state.screenType}"]
        val appScreenEntries = idxKeys?.flatMap { sk -> qByState[sk]?.values.orEmpty() }.orEmpty()
        if (appScreenEntries.isNotEmpty()) {
            return appScreenEntries.groupBy { it.actionKey }.map { (act, list) ->
                val avgQ = list.map { it.meanQ }.average() * RlLookupLevel.APP_SCREEN_TYPE.confidenceWeight
                val v = list.sumOf { it.effectiveVisits }
                val s = list.sumOf { it.successCount }
                RlRecommendation(act, avgQ, avgQ, v, s, list.last().lastReward, RlLookupLevel.APP_SCREEN_TYPE)
            }.sortedByDescending { it.qValue }.take(topK.coerceAtLeast(1))
        }

        // Level 3: cross-app screenType prior
        val priorMap = qByState[state.screenTypeOnlyKey]
        if (!priorMap.isNullOrEmpty()) {
            return priorMap.values.map { e ->
                val wq = e.meanQ * RlLookupLevel.SCREEN_TYPE_PRIOR.confidenceWeight
                RlRecommendation(e.actionKey, wq, wq, e.visitCount, e.successCount, e.lastReward, RlLookupLevel.SCREEN_TYPE_PRIOR)
            }.sortedByDescending { it.qValue }.take(topK.coerceAtLeast(1))
        }

        // Level 4: feature linear model over safe actions
        val candidates = listOf("scroll_down", "scroll_up", "back", "tap|btn|search|top", "tap|input|search|top")
        return candidates.map { act ->
            val q = linearModel.predict(state, act)
            RlRecommendation(act, q, q, 0, 0, 0.0, RlLookupLevel.LINEAR_MODEL)
        }.filter { abs(it.qValue) > 0.05 }.sortedByDescending { it.qValue }.take(topK.coerceAtLeast(1))
    }

    /**
     * Checks whether RL is allowed to actively influence this app (respects Shadow Mode & Regression Guard).
     */
    suspend fun isInfluenceActiveForApp(packageName: String): Boolean {
        ensureLoaded()
        return mutex.withLock { isInfluenceActiveLocked(packageName) }
    }

    suspend fun getAppRlStatus(packageName: String): RlAppStatus {
        ensureLoaded()
        return mutex.withLock {
            when {
                !config.enabled -> RlAppStatus.DISABLED
                packageName in appRegressionGuarded -> RlAppStatus.REGRESSION_GUARDED
                isInfluenceActiveLocked(packageName) -> RlAppStatus.ACTIVE
                else -> RlAppStatus.SHADOW
            }
        }
    }

    /**
     * R4: user-friendly status sentence for the foreground app in RL Policy tab.
     */
    suspend fun getAppStatusLine(packageName: String): String {
        ensureLoaded()
        return mutex.withLock {
            when {
                !config.enabled -> "RL is disabled"
                packageName in appRegressionGuarded -> "RL is paused by the regression guard"
                isInfluenceActiveLocked(packageName) -> "RL is advising"
                else -> {
                    val eps = max(appCompletedEpisodes[packageName] ?: 0, appEpisodeHistory[packageName]?.size ?: 0)
                    "RL is in shadow mode ($eps of ${config.shadowEpisodesPerApp} episodes)"
                }
            }
        }
    }

    private fun isInfluenceActiveLocked(packageName: String): Boolean {
        if (!config.enabled) return false
        if (packageName in appRegressionGuarded) return false
        if (config.shadowModeEnabled) {
            // B4 + E3.12: persisted episode count + early activation from proven routines or teaching seeds
            val eps = max(appCompletedEpisodes[packageName] ?: 0, appEpisodeHistory[packageName]?.size ?: 0)
            val hasProvenRoutine = learnedRoutines.values.any {
                it.packageName == packageName && it.successCount >= 2 && it.successCount > it.failCount
            }
            val hasTeachingSeed = packageName in appSeededPackages
            if (eps < config.shadowEpisodesPerApp && !hasProvenRoutine && !hasTeachingSeed) return false
        }
        return true
    }

    /**
     * Evaluates Gemini's proposed action. If RL strongly knows this action fails here (Q < -0.7, effectiveVisits >= 3),
     * returns `shouldReconsider = true` with better alternatives.
     * In shadow mode or regression guard, logs decision without blocking.
     */
    suspend fun evaluateProposedAction(state: RlState, proposedActionKey: String): RlActionReview {
        ensureLoaded()
        return mutex.withLock {
            val active = isInfluenceActiveLocked(state.packageName)
            val entry = qByState[state.key]?.get(proposedActionKey)
            val recs = getRecommendationsLocked(state, 5)
            val better = recs.filter { it.actionKey != proposedActionKey && it.qValue > 0.25 }.map { it.actionKey }.take(2)
            // E3.3: count backpropVisits / 2 so backprop-only entries aren't ignored forever
            val effVisits = entry?.effectiveVisits ?: 0
            val isBad = entry != null && effVisits >= 3 && entry.meanQ < -0.7
            if (isBad && active) {
                rlInfluenceCount++
                rlChangedGeminiCount++
                lastProposedActionChanged = true
                debugLog("RL_REVIEW reconsider ${state.packageName}: $proposedActionKey Q=${"%.2f".format(entry!!.meanQ)} (n=$effVisits) -> $better")
                publishStatsLocked()
                RlActionReview(
                    shouldReconsider = true,
                    reason = "Past data shows '$proposedActionKey' failed often (Q=${"%.2f".format(entry.meanQ)}, n=$effVisits)",
                    qValue = entry.meanQ,
                    visits = effVisits,
                    suggestedAlternatives = better,
                    lookupLevel = RlLookupLevel.EXACT
                )
            } else {
                RlActionReview(
                    shouldReconsider = false,
                    reason = if (!active && isBad) "shadow_or_regression_guard" else "ok",
                    qValue = entry?.meanQ ?: linearModel.predict(state, proposedActionKey),
                    visits = effVisits,
                    suggestedAlternatives = better,
                    lookupLevel = if (entry != null) RlLookupLevel.EXACT else RlLookupLevel.LINEAR_MODEL
                )
            }
        }
    }

    /**
     * Safe epsilon-greedy exploration: returns a low-risk action ONLY (scroll/back/wait),
     * never touching pay/confirm/delete/passwords/permissions.
     */
    suspend fun maybeExploreSafeAction(state: RlState, candidateSafeActions: List<String>): String? {
        ensureLoaded()
        return mutex.withLock {
            if (!isInfluenceActiveLocked(state.packageName)) return@withLock null
            val eps = currentEpsilonLocked()
            if (eps <= 0.0 || random.nextDouble() >= eps) return@withLock null
            val safe = candidateSafeActions.filter { RlStateEncoder.isSafeExplorationAction(it, state.screenType) }
            if (safe.isEmpty()) return@withLock null
            explorationStepsCount++
            rlInfluenceCount++
            val chosen = safe.minByOrNull { qByState[state.key]?.get(it)?.visitCount ?: 0 } ?: safe.random(random)
            featureUsage.markUsed("safe_exploration")
            debugLog("Safe explore ${state.packageName}: chose $chosen (eps=${"%.2f".format(eps)})")
            chosen
        }
    }

    /**
     * Ranks visible UI elements via LinUCB before sending to Gemini prompt.
     */
    fun rankElementsForPrompt(elements: List<UiElement>, goalIntent: String, limit: Int = 6): List<RlElementRank> =
        elementBandit.rankTop(elements, goalIntent, limit)

    /**
     * Returns saved routine shortcut if well-proven for this (package, goalTemplate).
     */
    suspend fun getProvenRoutine(packageName: String, goalTemplate: String): List<RlRoutineStep> {
        ensureLoaded()
        return mutex.withLock {
            val r = learnedRoutines["$packageName||$goalTemplate"] ?: return@withLock emptyList()
            if (r.successCount < 2 || r.successCount <= r.failCount) return@withLock emptyList()
            featureUsage.markUsed("routine_hint")
            runCatching {
                val arr = JSONArray(r.stepsJson)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    RlRoutineStep(
                        actionKey = o.optString("actionKey"),
                        actionName = o.optString("actionName"),
                        targetLabel = o.optString("targetLabel"),
                        expectedNextScreenType = o.optString("expectedNextScreenType")
                    )
                }
            }.getOrDefault(emptyList())
        }
    }

    /**
     * Formats concise RL policy hint for Gemini prompt (includes PREFER, AVOID, Top Elements, and World-Model plan hint).
     */
    suspend fun formatPolicyHintForPrompt(
        state: RlState,
        elements: List<UiElement> = emptyList(),
        targetScreenType: String? = null
    ): String {
        ensureLoaded()
        val (recs, active, pathHint, rankedEls) = mutex.withLock {
            val r = getRecommendationsLocked(state, 6)
            val act = isInfluenceActiveLocked(state.packageName)
            val path = if (!targetScreenType.isNullOrBlank()) {
                worldModel.planPath(state.packageName, state.screenType, targetScreenType)
            } else emptyList()
            val els = if (elements.isNotEmpty()) elementBandit.rankTop(elements, state.goalIntent, 4) else emptyList()
            Quad(r, act, path, els)
        }
        if (recs.isEmpty() && pathHint.isEmpty() && rankedEls.isEmpty()) return ""
        val prefer = recs.filter { it.qValue > 0.15 }.take(3)
        val avoid = recs.filter { it.qValue < -0.5 && it.visits >= 2 }.sortedBy { it.qValue }.take(3)
        if (prefer.isEmpty() && avoid.isEmpty() && pathHint.isEmpty() && rankedEls.isEmpty()) return ""

        val status = if (active) "active" else "shadow-only (advisory)"
        return buildString {
            appendLine("Learned RL Policy (${state.packageName}, ${state.screenType}, $status):")
            if (prefer.isNotEmpty()) {
                appendLine("- PREFER: " + prefer.joinToString(", ") {
                    "${it.actionKey}(Q=${"%.2f".format(it.qValue)}, ${(it.winRate * 100).toInt()}% ok, n=${it.visits}, src=${it.lookupLevel.label})"
                })
            }
            if (avoid.isNotEmpty()) {
                appendLine("- AVOID: " + avoid.joinToString(", ") {
                    "${it.actionKey}(Q=${"%.2f".format(it.qValue)}, ${(it.winRate * 100).toInt()}% ok, n=${it.visits})"
                })
            }
            if (rankedEls.isNotEmpty()) {
                featureUsage.markUsed("element_ranking")
                appendLine("- LIKELY ELEMENTS: " + rankedEls.joinToString(", ") { "${it.elementKey}('${it.label}')" })
            }
            if (pathHint.isNotEmpty()) {
                featureUsage.markUsed("world_model_path_hint")
                appendLine("- LEARNED PATH: " + pathHint.joinToString(" -> ") { it.actionKey })
            }
        }.trim()
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    /**
     * Predicts task success probability & adaptive step limit for this app/goal.
     */
    suspend fun predictTaskSuccess(
        packageName: String,
        configuredMaxSteps: Int,
        isMultiAppOrComplex: Boolean
    ): RlSuccessPrediction {
        ensureLoaded()
        return mutex.withLock {
            val eps = recentEpisodes.filter { it.packageName == packageName }
            val winRate = if (eps.isEmpty()) 0.7 else eps.count { it.succeeded }.toDouble() / eps.size
            val succSteps = eps.filter { it.succeeded }.map { it.steps }
            val avgSteps = if (succSteps.isEmpty()) 0.0 else succSteps.average()
            SuccessAndStepPredictor.predict(packageName, winRate, eps.size, avgSteps, configuredMaxSteps, isMultiAppOrComplex)
        }
    }

    /**
     * Contextual UCB1 + Sliding Window Bandit choosing FAST vs STRONG model tier.
     * Supports `forced` flag so quota/safety-forced calls do NOT pollute exploration stats.
     */
    suspend fun recommendModelTier(
        state: RlState,
        forceStrong: Boolean = false
    ): BanditDecision {
        ensureLoaded()
        return mutex.withLock {
            if (forceStrong) {
                return@withLock BanditDecision(ModelTier.STRONG, state.banditContextKey, explored = false, forced = true, score = 0.0, reason = "forced_strong")
            }
            val ctx = state.banditContextKey
            val fastArm = banditArms[armPairKey(ctx, ModelTier.FAST.name)]
            val strongArm = banditArms[armPairKey(ctx, ModelTier.STRONG.name)]
            val fastPulls = fastArm?.pullCount ?: 0
            val strongPulls = strongArm?.pullCount ?: 0

            if (fastPulls < 2) {
                return@withLock BanditDecision(ModelTier.FAST, ctx, explored = true, forced = false, score = 0.0, reason = "warmup_fast")
            }
            if (strongPulls < 2) {
                return@withLock BanditDecision(ModelTier.STRONG, ctx, explored = true, forced = false, score = 0.0, reason = "warmup_strong")
            }
            val slidingChoice = modelSlidingBandit.selectArm(ctx, listOf(ModelTier.FAST.name, ModelTier.STRONG.name)).first
            val fastScore = modelSlidingBandit.getArmMean(ctx, ModelTier.FAST.name)
            val strongScore = modelSlidingBandit.getArmMean(ctx, ModelTier.STRONG.name)
            if (slidingChoice == ModelTier.STRONG.name) {
                BanditDecision(ModelTier.STRONG, ctx, explored = false, forced = false, score = strongScore, reason = "sliding_ucb_strong")
            } else {
                BanditDecision(ModelTier.FAST, ctx, explored = false, forced = false, score = fastScore, reason = "sliding_ucb_fast")
            }
        }
    }

    /**
     * Records a bandit pull. Credits the `answeredTier` actually used.
     * E4.5: forced pulls are recorded under a separate `"forced|$contextKey"` context so hard-screen
     * statistics are kept without polluting normal exploration statistics!
     */
    suspend fun recordBanditPull(
        contextKey: String,
        tier: ModelTier,
        reward: Double,
        forced: Boolean = false
    ) {
        ensureLoaded()
        val effectiveContext = if (forced) "forced|$contextKey" else contextKey
        val nowMs = System.currentTimeMillis()
        val next = mutex.withLock {
            val armKey = tier.name
            val pk = armPairKey(effectiveContext, armKey)
            val prev = banditArms[pk]
            val updated = RlBanditArm(
                contextKey = effectiveContext,
                armKey = armKey,
                pullCount = (prev?.pullCount ?: 0) + 1,
                totalReward = (prev?.totalReward ?: 0.0) + reward,
                updatedAtMs = nowMs
            )
            banditArms[pk] = updated
            if (!forced) {
                modelSlidingBandit.update(contextKey, armKey, reward, nowMs)
            }
            updated.toEntity()
        }
        runCatching { rlDao?.upsertBanditArm(next) }
    }

    /**
     * Seeds initial weak priors from recorded Teaching skills (marks package as seeded for B4).
     */
    suspend fun seedFromTeaching(packageName: String, screenType: String, actionKeys: List<String>, ownPackageName: String = "") {
        if (isRlBlockedPackage(packageName, ownPackageName) || actionKeys.isEmpty()) return
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        val stateKey = "$packageName|$screenType|kb0"
        val entities = mutex.withLock {
            appSeededPackages.add(packageName)
            actionKeys.mapNotNull { ak ->
                val safe = PiiSanitizer.sanitize(ak)
                val existing = qByState[stateKey]?.get(safe)
                if (existing != null && existing.visitCount >= 3) return@mapNotNull null
                val entry = RlQEntry(
                    stateKey = stateKey,
                    actionKey = safe,
                    packageName = packageName,
                    qValue = max(existing?.qValue ?: 0.0, 0.9),
                    qValueB = max(existing?.qValueB ?: 0.0, 0.9),
                    visitCount = (existing?.visitCount ?: 0) + 1,
                    successCount = (existing?.successCount ?: 0) + 1,
                    lastReward = 0.9,
                    updatedAtMs = nowMs,
                    isWeakPrior = true
                )
                putQEntryLocked(entry)
                entry.toEntity()
            }.also {
                if (it.isNotEmpty()) {
                    featureUsage.markUsed("teaching_seed")
                    debugLog("RL_SEED_TEACH $packageName ($screenType) +${it.size} priors")
                }
            }
        }
        if (entities.isNotEmpty()) runCatching { rlDao?.upsertQEntries(entities) }
    }

    /**
     * Seeds weak world-model graph edges from Explorer app maps and persists them.
     */
    suspend fun seedFromAppMap(packageName: String, fromScreen: String, actionKey: String, toScreen: String, ownPackageName: String = "") {
        if (isRlBlockedPackage(packageName, ownPackageName)) return
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        val safeAct = PiiSanitizer.sanitize(actionKey).ifBlank { return }
        val edgeToSave = mutex.withLock {
            worldModel.recordTransition(packageName, fromScreen, safeAct, toScreen, 0.3, nowMs)
            featureUsage.markUsed("explorer_seed")
            debugLog("RL_SEED_MAP $packageName: $fromScreen --($safeAct)--> $toScreen")
            worldModel.getAllEdges().lastOrNull {
                it.packageName == packageName && it.fromScreenType == fromScreen &&
                    it.actionKey == safeAct && it.toScreenType == toScreen
            }?.let { e ->
                RlWorldEdgeEntity(e.packageName, e.fromScreenType, e.actionKey, e.toScreenType, e.count, e.totalReward, e.updatedAtMs)
            }
        }
        edgeToSave?.let { runCatching { rlDao?.upsertWorldEdges(listOf(it)) } }
    }

    /**
     * Suggests permanent AppLesson entries for strongly positive/negative learned behaviors.
     */
    suspend fun suggestLessonsFromPolicy(): List<RlLessonSuggestion> {
        ensureLoaded()
        return mutex.withLock {
            qByState.values.flatMap { it.values }
                .filter { it.packageName != "*" && it.visitCount >= 6 }
                .mapNotNull { e ->
                    val wr = e.successCount.toDouble() / e.visitCount
                    when {
                        e.meanQ <= -0.9 && wr <= 0.25 -> RlLessonSuggestion(
                            packageName = e.packageName,
                            actionKey = e.actionKey,
                            lessonText = "Avoid '${e.actionKey}' (${(wr * 100).toInt()}% success in ${e.visitCount} tries)",
                            isAvoid = true,
                            visits = e.visitCount,
                            winRate = wr
                        )
                        e.meanQ >= 1.2 && wr >= 0.80 -> RlLessonSuggestion(
                            packageName = e.packageName,
                            actionKey = e.actionKey,
                            lessonText = "Prefer '${e.actionKey}' (${(wr * 100).toInt()}% success in ${e.visitCount} tries)",
                            isAvoid = false,
                            visits = e.visitCount,
                            winRate = wr
                        )
                        else -> null
                    }
                }
                .sortedByDescending { it.visits }
                .take(15)
        }
    }

    /**
     * Explains Vayu's last action decision in plain language (for "kyun kiya" command).
     */
    fun explainLastActionHindi(): String {
        val e = lastExplanation ?: return "Abhi koi recent RL decision recorded nahi hai."
        val wr = (e.winRate * 100).toInt()
        val reasonText = e.reasons.take(3).joinToString(", ")
        return "Maine '${e.actionKey}' ${e.packageName} mein chuna (${e.lookupLevel.label}, Q=${"%.2f".format(e.qValue)}, $wr% safal, n=${e.visits}). Wajah: $reasonText."
    }

    /**
     * Nightly consolidation while idle & charging: gentle time decay (never deletes!) + replay + snapshot.
     */
    suspend fun runNightlyConsolidation(isChargingAndIdle: Boolean): Int {
        if (!isChargingAndIdle || !config.enabled || config.pauseLearningUseOnly) return 0
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        val dirtyEntities = mutableListOf<RlQEntryEntity>()
        var count = 0
        mutex.withLock {
            // E3.14: decay old (>30d) entries at most once per 7 days using lastDecayedAtMs (NEVER deletes!)
            val thirtyDaysMs = 30L * 24L * 3600L * 1000L
            val sevenDaysMs = 7L * 24L * 3600L * 1000L
            for (map in qByState.values) {
                for ((_, e) in map.entries.toList()) {
                    if (nowMs - e.updatedAtMs > thirtyDaysMs &&
                        nowMs - e.lastDecayedAtMs >= sevenDaysMs &&
                        abs(e.meanQ) > 0.05
                    ) {
                        val decayed = e.copy(
                            qValue = e.qValue * 0.99,
                            qValueB = e.qValueB * 0.99,
                            updatedAtMs = e.updatedAtMs,
                            lastDecayedAtMs = nowMs
                        )
                        putQEntryLocked(decayed)
                        dirtyEntities.add(decayed.toEntity())
                        count++
                    }
                }
            }
            // Extra prioritized replay sweep with proportional sampling & tdError refresh (B6)
            val sampled = samplePrioritizedEpisodesLocked(12)
            for ((epSteps, isWeight) in sampled) {
                for (tr in epSteps.sortedBy { it.stepIndex }.asReversed()) {
                    val (_, newTd) = applyDoubleQUpdateLocked(
                        stateKey = tr.stateKey,
                        packageName = tr.packageName,
                        actionKey = tr.actionKey,
                        reward = tr.reward,
                        nextStateKey = tr.nextStateKey,
                        terminal = tr.terminal,
                        countAsVisit = false,
                        succeeded = false,
                        alphaMultiplier = (0.2 * isWeight).coerceIn(0.05, 0.25),
                        nowMs = nowMs
                    )
                    updateReplayTdErrorLocked(tr.episodeId, tr.stepIndex, abs(newTd))
                    qByState[tr.stateKey]?.get(tr.actionKey)?.let { dirtyEntities.add(it.toEntity()) }
                }
            }
            featureUsage.markUsed("nightly_replay")
            debugLog("RL_NIGHTLY decayed=$count replayEpisodes=${sampled.size}")
            count += sampled.size
        }
        if (dirtyEntities.isNotEmpty()) {
            runCatching { rlDao?.upsertQEntries(dirtyEntities.distinctBy { it.stateKey to it.actionKey }) }
        }
        savePolicySnapshot("nightly_consolidation")
        return count
    }

    private fun isRlBlockedPackage(packageName: String?, ownPackageName: String = ""): Boolean =
        SafetyPolicy.isPackageBlocked(packageName, ownPackageName) || SafetyPolicy.isPaymentApp(packageName)

    /**
     * Builds per-app offline evaluation report including win-rate trends, best/worst actions, and time saved.
     */
    suspend fun buildOfflineEvalReport(): RlOfflineEvalReport {
        ensureLoaded()
        return mutex.withLock {
            val allQ = qByState.values.flatMap { it.values }.filter { it.packageName != "*" }
            val pkgs = (allQ.map { it.packageName } + recentEpisodes.map { it.packageName }).distinct().sorted()
            val perApp = pkgs.map { pkg ->
                val eps = recentEpisodes.filter { it.packageName == pkg }
                val wr = if (eps.isEmpty()) 0.0 else eps.count { it.succeeded }.toDouble() / eps.size
                val recent20 = eps.takeLast(20)
                val earlier = if (eps.size > 20) eps.dropLast(20).takeLast(20) else emptyList()
                val recentWr = if (recent20.isEmpty()) wr else recent20.count { it.succeeded }.toDouble() / recent20.size
                val earlierWr = if (earlier.isEmpty()) wr else earlier.count { it.succeeded }.toDouble() / earlier.size
                val succSteps = eps.filter { it.succeeded }.map { it.steps }
                val avgSteps = if (succSteps.isEmpty()) 0.0 else succSteps.average()
                val pkgQ = allQ.filter { it.packageName == pkg }
                val best = pkgQ.sortedByDescending { it.meanQ }.take(3).map {
                    RlRecommendation(it.actionKey, it.meanQ, it.meanQ, it.visitCount, it.successCount, it.lastReward)
                }
                val worst = pkgQ.filter { it.meanQ < 0.0 }.sortedBy { it.meanQ }.take(3).map {
                    RlRecommendation(it.actionKey, it.meanQ, it.meanQ, it.visitCount, it.successCount, it.lastReward)
                }
                val totalAppEps = max(appCompletedEpisodes[pkg] ?: 0, eps.size)
                RlAppSummary(
                    packageName = pkg,
                    totalEpisodes = totalAppEps,
                    winRate = wr,
                    recentWinRate = recentWr,
                    earlierWinRate = earlierWr,
                    avgStepsToSuccess = avgSteps,
                    inShadowMode = !isInfluenceActiveLocked(pkg) && pkg !in appRegressionGuarded && config.enabled,
                    regressionGuarded = pkg in appRegressionGuarded,
                    bestActions = best,
                    worstActions = worst,
                    timeSavedSec = SuccessAndStepPredictor.estimateTimeSavedSec(eps.count { it.succeeded }, avgSteps)
                )
            }
            val globalWr = if (totalEpisodesCount <= 0) 0.0 else successfulEpisodesCount.toDouble() / totalEpisodesCount
            val helpedRate = if (rlChangedGeminiCount <= 0) 0.0 else rlChangeHelpedCount.toDouble() / rlChangedGeminiCount
            RlOfflineEvalReport(perApp, globalWr, rlChangedGeminiCount, helpedRate)
        }
    }

    /**
     * R8: Saves a GZIP-compressed policy snapshot (skipping Q entries with <2 visits & no weak prior).
     * Room keeps the last 5 snapshots; stores compressed byte size for UI display.
     */
    suspend fun savePolicySnapshot(label: String): Long? {
        val dao = rlDao ?: return null
        val json = exportRlJson(minVisitsForSnapshot = 2)
        val (compressedPayload, byteSize) = compressGzipBase64(json)
        val id = runCatching {
            val inserted = dao.insertSnapshot(
                RlSnapshotEntity(
                    label = label.take(40),
                    payloadJson = compressedPayload,
                    createdAtMs = System.currentTimeMillis(),
                    payloadSizeBytes = byteSize,
                    isCompressed = true
                )
            )
            dao.pruneSnapshotsKeepLast(5)
            inserted
        }.getOrNull()
        mutex.withLock {
            snapshotCountCached = runCatching { dao.getAllSnapshots().size }.getOrDefault(snapshotCountCached)
            publishStatsLocked()
        }
        return id
    }

    /**
     * R7 & R8: Rolls back policy to a saved snapshot (handles both GZIP & legacy uncompressed JSON).
     * Atomically replaces Q-table, bandit arms, routines, and world edges in ONE DB transaction.
     */
    suspend fun restoreSnapshot(snapshot: RlSnapshotEntity): Boolean {
        val rawJson = decompressSnapshotPayload(snapshot.payloadJson, snapshot.isCompressed)
        val ok = importRlJsonMerge(rawJson, preferSnapshotValues = true)
        if (ok) debugLog("Restored RL snapshot '${snapshot.label}' (${snapshot.payloadSizeBytes.takeIf { it > 0 } ?: rawJson.length}B)")
        return ok
    }

    /**
     * Exports full RL policy (Q-table, bandits, routines, world edges, learners, weights, feature usage) as JSON.
     * When [minVisitsForSnapshot] > 0, skips noisy single-visit Q entries that aren't weak priors.
     */
    suspend fun exportRlJson(minVisitsForSnapshot: Int = 0): String {
        ensureLoaded()
        return mutex.withLock {
            val root = JSONObject()
            root.put("version", 5)
            root.put("exportedAtMs", System.currentTimeMillis())
            val qArr = JSONArray()
            qByState.values.flatMap { it.values }.forEach { e ->
                if (minVisitsForSnapshot > 0 && e.visitCount < minVisitsForSnapshot && !e.isWeakPrior) return@forEach
                qArr.put(
                    JSONObject()
                        .put("s", e.stateKey).put("a", e.actionKey).put("p", e.packageName)
                        .put("qa", e.qValue).put("qb", e.qValueB)
                        .put("v", e.visitCount).put("ok", e.successCount)
                        .put("r", e.lastReward).put("t", e.updatedAtMs)
                        .put("ver", e.appVersion).put("wp", e.isWeakPrior)
                )
            }
            root.put("q", qArr)
            val bArr = JSONArray()
            banditArms.values.forEach { a ->
                bArr.put(
                    JSONObject().put("c", a.contextKey).put("a", a.armKey)
                        .put("n", a.pullCount).put("r", a.totalReward).put("t", a.updatedAtMs)
                )
            }
            root.put("bandits", bArr)
            val rArr = JSONArray()
            learnedRoutines.values.forEach { rt ->
                rArr.put(
                    JSONObject().put("p", rt.packageName).put("g", rt.goalTemplate)
                        .put("steps", rt.stepsJson).put("ok", rt.successCount)
                        .put("fail", rt.failCount).put("t", rt.updatedAtMs)
                )
            }
            root.put("routines", rArr)
            val wArr = JSONArray()
            worldModel.getAllEdges().forEach { ed ->
                wArr.put(
                    JSONObject().put("p", ed.packageName).put("from", ed.fromScreenType)
                        .put("a", ed.actionKey).put("to", ed.toScreenType)
                        .put("c", ed.count).put("r", ed.totalReward).put("t", ed.updatedAtMs)
                )
            }
            root.put("worldEdges", wArr)
            root.put("linear", linearModel.toJson())
            root.put("elements", elementBandit.toJson())
            root.put("gestures", gestureBandits.toJson())
            root.put("voice", voiceBandits.toJson())
            root.put("sliding", modelSlidingBandit.toJson())
            root.put("habits", habitLearner.toJson())
            root.put("features", featureUsage.toJson())
            root.put("weights", buildRewardWeightsJson())
            root.toString()
        }
    }

    /**
     * R6 & R7: Merges RL JSON backup safely (all 6 learners merged; double-import of same payload is idempotent!).
     * When [preferSnapshotValues] is true (restoreSnapshot), atomically replaces DB policy tables.
     */
    suspend fun importRlJsonMerge(jsonString: String, preferSnapshotValues: Boolean = false): Boolean {
        if (jsonString.isBlank()) return false
        val root = runCatching { JSONObject(jsonString) }.getOrNull() ?: return false
        val nowMs = System.currentTimeMillis()
        val batchHash = jsonString.hashCode().toString()
        val qToSave = mutableListOf<RlQEntryEntity>()
        val bToSave = mutableListOf<RlBanditArmEntity>()
        val rToSave = mutableListOf<RlRoutineEntity>()
        val eToSave = mutableListOf<RlWorldEdgeEntity>()
        val kvToSave: List<RlKvStateEntity>

        mutex.withLock {
            if (!preferSnapshotValues && batchHash in importedBatchHashes) {
                return@importRlJsonMerge true
            }
            if (preferSnapshotValues) {
                qByState.clear()
                maxQByStateA.clear()
                maxQByStateB.clear()
                bestActionByStateA.clear()
                bestActionByStateB.clear()
                stateKeysByAppAndScreen.clear()
                banditArms.clear()
                learnedRoutines.clear()
                worldModel.clear()
                importedBatchHashes.clear()
            }
            root.optJSONArray("q")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val sk = o.optString("s")
                    val ak = o.optString("a")
                    if (sk.isBlank() || ak.isBlank()) continue
                    val incoming = RlQEntry(
                        stateKey = sk,
                        actionKey = ak,
                        packageName = o.optString("p", "unknown"),
                        qValue = o.optDouble("qa", 0.0),
                        qValueB = o.optDouble("qb", o.optDouble("qa", 0.0)),
                        visitCount = o.optInt("v", 0),
                        successCount = o.optInt("ok", 0),
                        lastReward = o.optDouble("r", 0.0),
                        updatedAtMs = o.optLong("t", nowMs),
                        appVersion = o.optString("ver", ""),
                        isWeakPrior = o.optBoolean("wp", false)
                    )
                    val cur = qByState[sk]?.get(ak)
                    if (preferSnapshotValues || cur == null || incoming.visitCount >= cur.visitCount) {
                        putQEntryLocked(incoming)
                        qToSave.add(incoming.toEntity())
                    }
                }
            }
            root.optJSONArray("bandits")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val ctx = o.optString("c")
                    val arm = o.optString("a")
                    if (ctx.isBlank() || arm.isBlank()) continue
                    val incoming = RlBanditArm(ctx, arm, o.optInt("n", 0), o.optDouble("r", 0.0), o.optLong("t", nowMs))
                    val pk = armPairKey(ctx, arm)
                    val cur = banditArms[pk]
                    if (preferSnapshotValues || cur == null || incoming.pullCount >= cur.pullCount) {
                        banditArms[pk] = incoming
                        bToSave.add(incoming.toEntity())
                    }
                }
            }
            root.optJSONArray("routines")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pkg = o.optString("p")
                    val tpl = o.optString("g")
                    if (pkg.isBlank() || tpl.isBlank()) continue
                    val rt = RlRoutineEntity(
                        packageName = pkg,
                        goalTemplate = tpl,
                        stepsJson = o.optString("steps", "[]"),
                        successCount = o.optInt("ok", 0),
                        failCount = o.optInt("fail", 0),
                        updatedAtMs = o.optLong("t", nowMs)
                    )
                    val key = "$pkg||$tpl"
                    val cur = learnedRoutines[key]
                    if (preferSnapshotValues || cur == null || rt.successCount >= cur.successCount) {
                        learnedRoutines[key] = rt
                        rToSave.add(rt)
                    }
                }
            }
            root.optJSONArray("worldEdges")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pkg = o.optString("p")
                    val from = o.optString("from")
                    val act = o.optString("a")
                    val to = o.optString("to")
                    if (pkg.isBlank() || from.isBlank() || act.isBlank() || to.isBlank()) continue
                    val ed = RlWorldEdgeEntity(pkg, from, act, to, o.optInt("c", 1), o.optDouble("r", 0.0), o.optLong("t", nowMs))
                    worldModel.recordTransition(pkg, from, act, to, ed.totalReward, ed.updatedAtMs)
                    eToSave.add(ed)
                }
            }
            if (preferSnapshotValues || !loadedFromDb) {
                linearModel.fromJson(root.optJSONObject("linear"))
                elementBandit.fromJson(root.optJSONObject("elements"))
                gestureBandits.fromJson(root.optJSONObject("gestures"))
                voiceBandits.fromJson(root.optJSONObject("voice"))
                modelSlidingBandit.fromJson(root.optJSONObject("sliding"))
                habitLearner.fromJson(root.optJSONObject("habits"))
                featureUsage.fromJson(root.optJSONObject("features"))
            } else {
                // R6: normal merge blends ALL learners instead of dropping them!
                linearModel.mergeFromJson(root.optJSONObject("linear"))
                elementBandit.mergeFromJson(root.optJSONObject("elements"))
                gestureBandits.mergeFromJson(root.optJSONObject("gestures"))
                voiceBandits.mergeFromJson(root.optJSONObject("voice"))
                modelSlidingBandit.mergeFromJson(root.optJSONObject("sliding"))
                habitLearner.mergeFromJson(root.optJSONObject("habits"))
                featureUsage.mergeFromJson(root.optJSONObject("features"))
            }
            if (!preferSnapshotValues) importedBatchHashes.add(batchHash)
            kvToSave = snapshotKvEntitiesLocked(nowMs)
            publishStatsLocked()
        }

        rlDao?.let { dao ->
            runCatching {
                if (preferSnapshotValues) {
                    dao.replacePolicyTables(qToSave, bToSave, rToSave, eToSave)
                } else {
                    if (qToSave.isNotEmpty()) dao.upsertQEntries(qToSave)
                    if (bToSave.isNotEmpty()) dao.upsertBanditArms(bToSave)
                    if (rToSave.isNotEmpty()) dao.upsertRoutines(rToSave)
                    if (eToSave.isNotEmpty()) dao.upsertWorldEdges(eToSave)
                }
                kvToSave.forEach { dao.upsertKvState(it) }
            }
        }
        return true
    }

    private fun compressGzipBase64(plainText: String): Pair<String, Int> {
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(baos).use { it.write(plainText.toByteArray(Charsets.UTF_8)) }
        val bytes = baos.toByteArray()
        val b64 = java.util.Base64.getEncoder().encodeToString(bytes)
        return "GZIP:$b64" to bytes.size
    }

    private fun decompressSnapshotPayload(payload: String, isCompressed: Boolean): String {
        if (!isCompressed && !payload.startsWith("GZIP:")) return payload
        return runCatching {
            val b64 = payload.removePrefix("GZIP:")
            val bytes = java.util.Base64.getDecoder().decode(b64)
            java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault(payload)
    }

    /** Manual delete of a single Q-entry. */
    suspend fun deleteQEntryManually(stateKey: String, actionKey: String) {
        mutex.withLock {
            qByState[stateKey]?.remove(actionKey)
            recomputeMaxQLocked(stateKey)
            publishStatsLocked()
        }
        runCatching { rlDao?.deleteQEntry(stateKey, actionKey) }
    }

    /** Manual reset of ONE app's learned RL data. */
    suspend fun resetPackageManually(packageName: String) {
        mutex.withLock {
            val keysToUpdate = qByState.entries.filter { (_, m) -> m.values.any { it.packageName == packageName } }.map { it.key }
            keysToUpdate.forEach { sk ->
                qByState[sk]?.entries?.removeAll { it.value.packageName == packageName }
                if (qByState[sk].isNullOrEmpty()) qByState.remove(sk)
                recomputeMaxQLocked(sk)
            }
            recoveryQ.keys.removeAll { it.startsWith("$packageName|") }
            banditArms.keys.removeAll { it.startsWith("$packageName|") }
            modelSlidingBandit.removePackage(packageName)
            gestureBandits.removePackage(packageName)
            worldModel.removePackage(packageName)
            learnedRoutines.keys.removeAll { it.startsWith("$packageName||") }
            appEpisodeHistory.remove(packageName)
            appRegressionGuarded.remove(packageName)
            dailyAggregates.keys.removeAll { it.startsWith("$packageName||") }
            replayBuffer.removeAll { it.packageName == packageName }
            recentEpisodes.removeAll { it.packageName == packageName }
            publishStatsLocked()
        }
        runCatching { rlDao?.clearPackageRlData(packageName) }
    }

    /** Explicit global manual reset ONLY. Never called automatically. */
    suspend fun resetAllManually() {
        mutex.withLock {
            qByState.clear()
            maxQByStateA.clear()
            maxQByStateB.clear()
            bestActionByStateA.clear()
            bestActionByStateB.clear()
            stateKeysByAppAndScreen.clear()
            lastLayoutHashByAction.clear()
            priorVisitsByApp.clear()
            recoveryQ.clear()
            banditArms.clear()
            modelSlidingBandit.reset()
            linearModel.reset()
            elementBandit.reset()
            gestureBandits.reset()
            voiceBandits.reset()
            worldModel.clear()
            habitLearner.reset()
            learnedRoutines.clear()
            dailyAggregates.clear()
            replayBuffer.clear()
            replayByEpisode.clear()
            currentEpisodeTransitions.clear()
            currentEpisodeRewardsBreakdown.clear()
            recentEpisodes.clear()
            appEpisodeHistory.clear()
            appCompletedEpisodes.clear()
            appVerifiedSuccesses.clear()
            appConsecutiveRlFailures.clear()
            appSeededPackages.clear()
            appRegressionGuarded.clear()
            pendingRegressionNotifications.clear()
            activeFeedbackAskedTemplates.clear()
            activeRoutineUsed = null
            episodeStartedAtMs = 0L
            activeEpisodeId = ""
            totalEpisodesCount = 0
            successfulEpisodesCount = 0
            cumulativeEpisodeReturn = 0.0
            cumulativeStepsToSuccess = 0.0
            episodesTodayCount = 0
            totalStepsRecorded = 0
            explorationStepsCount = 0
            rlInfluenceCount = 0
            rlChangedGeminiCount = 0
            rlChangeHelpedCount = 0
            snapshotCountCached = 0
            rewardWeights = RlRewardWeights()
            rewardWeightDeltaToday = 0.0
            lastExplanation = null
            lastStepRewardBreakdown = null
            publishStatsLocked()
        }
        runCatching { rlDao?.clearAllRlData() }
    }

    fun getQValueSnapshot(stateKey: String, actionKey: String): Double? =
        qByState[stateKey]?.get(actionKey)?.meanQ

    fun currentEpsilon(): Double = currentEpsilonLocked()

    private fun currentEpsilonLocked(): Double {
        if (!config.enabled) return 0.0
        val modeScale = config.explorationMode.epsilonScale
        if (modeScale <= 0.0) return 0.0
        val decayed = max(0.03, baseEpsilon / sqrt(1.0 + totalEpisodesCount.toDouble() / 10.0))
        return decayed * modeScale
    }

    private fun putQEntryLocked(entry: RlQEntry) {
        val map = qByState.getOrPut(entry.stateKey) { LinkedHashMap() }
        map[entry.actionKey] = entry
        // E3.13: maintain index from "package|screenType" -> stateKeys
        if (entry.packageName != "*") {
            val parts = entry.stateKey.split("|")
            if (parts.size >= 2) {
                stateKeysByAppAndScreen.getOrPut("${entry.packageName}|${parts[1]}") { HashSet() }.add(entry.stateKey)
            }
        }
        val curA = maxQByStateA[entry.stateKey]
        if (curA == null || entry.qValue >= curA) {
            maxQByStateA[entry.stateKey] = entry.qValue
            bestActionByStateA[entry.stateKey] = entry.actionKey
        } else if (bestActionByStateA[entry.stateKey] == entry.actionKey) {
            recomputeMaxQLocked(entry.stateKey)
        }
        val curB = maxQByStateB[entry.stateKey]
        if (curB == null || entry.qValueB >= curB) {
            maxQByStateB[entry.stateKey] = entry.qValueB
            bestActionByStateB[entry.stateKey] = entry.actionKey
        } else if (bestActionByStateB[entry.stateKey] == entry.actionKey) {
            recomputeMaxQLocked(entry.stateKey)
        }
    }

    private fun recomputeMaxQLocked(stateKey: String) {
        val map = qByState[stateKey]
        if (map.isNullOrEmpty()) {
            maxQByStateA.remove(stateKey)
            maxQByStateB.remove(stateKey)
            bestActionByStateA.remove(stateKey)
            bestActionByStateB.remove(stateKey)
            return
        }
        val bestA = map.values.maxByOrNull { it.qValue }
        val bestB = map.values.maxByOrNull { it.qValueB }
        if (bestA != null) {
            maxQByStateA[stateKey] = bestA.qValue
            bestActionByStateA[stateKey] = bestA.actionKey
        }
        if (bestB != null) {
            maxQByStateB[stateKey] = bestB.qValueB
            bestActionByStateB[stateKey] = bestB.actionKey
        }
    }

    private fun getMaxMeanQLocked(stateKey: String): Double {
        val a = maxQByStateA[stateKey] ?: 0.0
        val b = maxQByStateB[stateKey] ?: 0.0
        if (a == 0.0 && b == 0.0 && qByState[stateKey].isNullOrEmpty()) return 0.0
        return 0.5 * (a + b)
    }

    /**
     * Double Q-learning update (O(1) bootstrap via cached argmax — E3.5, random coin flip — E3.7).
     */
    private fun applyDoubleQUpdateLocked(
        stateKey: String,
        packageName: String,
        actionKey: String,
        reward: Double,
        nextStateKey: String,
        terminal: Boolean,
        countAsVisit: Boolean,
        succeeded: Boolean,
        alphaMultiplier: Double = 1.0,
        appVersion: String = "",
        isWeakPrior: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Double, Double> {
        val existing = qByState[stateKey]?.get(actionKey)
        var oldQA = existing?.qValue ?: 0.0
        var oldQB = existing?.qValueB ?: oldQA
        val oldVisits = existing?.visitCount ?: 0
        val oldSuccesses = existing?.successCount ?: 0

        val versionChanged = appVersion.isNotBlank() &&
            !existing?.appVersion.isNullOrBlank() &&
            existing?.appVersion != appVersion
        if (versionChanged) {
            oldQA *= 0.65
            oldQB *= 0.65
        }

        val adaptiveAlpha = max(0.08, config.learningRate / sqrt(1.0 + oldVisits.toDouble())) * alphaMultiplier
        // E3.7: random coin flip prevents Q_A/Q_B update count drift across replay & feedback
        val updateA = random.nextBoolean()

        // E3.5: O(1) Double-Q bootstrap using cached argmax action keys!
        val bootstrap = if (terminal || nextStateKey.isBlank()) {
            0.0
        } else {
            val nextMap = qByState[nextStateKey]
            if (nextMap.isNullOrEmpty()) 0.0
            else if (updateA) {
                val actA = bestActionByStateA[nextStateKey]
                (actA?.let { nextMap[it]?.qValueB }) ?: 0.0
            } else {
                val actB = bestActionByStateB[nextStateKey]
                (actB?.let { nextMap[it]?.qValue }) ?: 0.0
            }
        }

        val target = reward + config.gamma * bootstrap
        val tdError: Double
        val newQA: Double
        val newQB: Double
        if (updateA) {
            tdError = target - oldQA
            newQA = (oldQA + adaptiveAlpha * tdError).coerceIn(-15.0, 15.0)
            newQB = oldQB
        } else {
            tdError = target - oldQB
            newQB = (oldQB + adaptiveAlpha * tdError).coerceIn(-15.0, 15.0)
            newQA = oldQA
        }

        val updated = RlQEntry(
            stateKey = stateKey,
            actionKey = actionKey,
            packageName = packageName,
            qValue = newQA,
            qValueB = newQB,
            visitCount = if (countAsVisit) oldVisits + 1 else oldVisits,
            successCount = if (countAsVisit && succeeded) oldSuccesses + 1 else oldSuccesses,
            lastReward = reward,
            updatedAtMs = nowMs,
            appVersion = appVersion.ifBlank { existing?.appVersion.orEmpty() },
            isWeakPrior = isWeakPrior && (existing?.isWeakPrior ?: true),
            lastDecayedAtMs = existing?.lastDecayedAtMs ?: 0L,
            backpropVisits = existing?.backpropVisits ?: 0
        )
        putQEntryLocked(updated)
        return updated.meanQ to tdError
    }

    private fun applyDirectTargetUpdateLocked(
        stateKey: String,
        packageName: String,
        actionKey: String,
        target: Double,
        alpha: Double,
        nowMs: Long
    ) {
        val existing = qByState[stateKey]?.get(actionKey)
        val qa = ((existing?.qValue ?: 0.0) + alpha * (target - (existing?.qValue ?: 0.0))).coerceIn(-15.0, 15.0)
        val qb = ((existing?.qValueB ?: 0.0) + alpha * (target - (existing?.qValueB ?: 0.0))).coerceIn(-15.0, 15.0)
        putQEntryLocked(
            RlQEntry(
                stateKey = stateKey,
                actionKey = actionKey,
                packageName = packageName,
                qValue = qa,
                qValueB = qb,
                visitCount = existing?.visitCount ?: 0,
                successCount = existing?.successCount ?: 0,
                lastReward = existing?.lastReward ?: target,
                updatedAtMs = nowMs,
                appVersion = existing?.appVersion.orEmpty(),
                isWeakPrior = existing?.isWeakPrior ?: false,
                lastDecayedAtMs = existing?.lastDecayedAtMs ?: 0L,
                // E3.3: track backprop visits separately so entries aren't stuck at 0 effective visits
                backpropVisits = (existing?.backpropVisits ?: 0) + 1
            )
        )
    }

    private fun recomputeRegressionGuardsLocked(onlyPackage: String? = null) {
        val targets = if (onlyPackage != null) listOf(onlyPackage) else appEpisodeHistory.keys.toList()
        for (pkg in targets) {
            val hist = appEpisodeHistory[pkg]?.toList() ?: continue
            if (hist.size < 30) continue
            val recent20 = hist.takeLast(20)
            val earlier = hist.dropLast(20).takeLast(20)
            if (earlier.size < 10) continue
            val recentWr = recent20.count { it }.toDouble() / recent20.size
            val earlierWr = earlier.count { it }.toDouble() / earlier.size
            if (earlierWr - recentWr >= 0.25) {
                if (appRegressionGuarded.add(pkg)) {
                    pendingRegressionNotifications.addLast(
                        "RL paused active advice for $pkg after win rate dropped (${(earlierWr * 100).toInt()}% -> ${(recentWr * 100).toInt()}%). Learning silently."
                    )
                }
            } else if (recentWr >= earlierWr - 0.05 && (appConsecutiveRlFailures[pkg] ?: 0) < 6) {
                appRegressionGuarded.remove(pkg)
            }
        }
    }

    // E3.15: incremental replay-by-episode grouping
    private fun pushReplayLocked(transition: RlTransition) {
        if (replayBuffer.size >= replayCapacity) {
            val evicted = replayBuffer.removeFirst()
            val evEp = evicted.episodeId.ifBlank { "legacy" }
            replayByEpisode[evEp]?.let { list ->
                list.removeFirstOrNull()
                if (list.isEmpty()) replayByEpisode.remove(evEp)
            }
        }
        replayBuffer.addLast(transition)
        val epKey = transition.episodeId.ifBlank { "legacy" }
        replayByEpisode.getOrPut(epKey) { mutableListOf() }.add(transition)
    }

    // B6: proportional prioritized sampling with random mix & importance-sampling weights
    private fun samplePrioritizedEpisodesLocked(k: Int): List<Pair<List<RlTransition>, Double>> {
        if (replayByEpisode.isEmpty() || k <= 0) return emptyList()
        val entries = replayByEpisode.entries.toList()
        val n = entries.size
        val alpha = 0.6
        val beta = 0.4
        val eps = 0.05
        val rawPriorities = DoubleArray(n) { i ->
            val maxTd = entries[i].value.maxOfOrNull { abs(it.tdError) } ?: 0.0
            Math.pow(maxTd + eps, alpha)
        }
        val sumP = rawPriorities.sum().coerceAtLeast(1e-6)
        val picks = mutableListOf<Pair<List<RlTransition>, Double>>()
        val chosenIdx = HashSet<Int>()
        val targetCount = minOf(k, n)
        repeat(targetCount) {
            val idx = if (random.nextDouble() < 0.2) {
                random.nextInt(n) // small uniform random exploration component
            } else {
                var r = random.nextDouble() * sumP
                var picked = n - 1
                for (i in 0 until n) {
                    r -= rawPriorities[i]
                    if (r <= 0.0) { picked = i; break }
                }
                picked
            }
            if (chosenIdx.add(idx)) {
                val prob = (rawPriorities[idx] / sumP).coerceAtLeast(1e-4)
                val isWeight = Math.pow(n * prob, -beta).coerceIn(0.2, 1.0)
                picks.add(entries[idx].value.toList() to isWeight)
            }
        }
        return picks
    }

    private fun updateReplayTdErrorLocked(episodeId: String, stepIndex: Int, newTdError: Double) {
        val list = replayByEpisode[episodeId.ifBlank { "legacy" }] ?: return
        val i = list.indexOfFirst { it.stepIndex == stepIndex }
        if (i >= 0) {
            list[i] = list[i].copy(tdError = newTdError.coerceAtLeast(0.01))
        }
    }

    private fun buildRewardWeightsJson() = JSONObject()
        .put("sc", rewardWeights.screenChanged)
        .put("sv", rewardWeights.stateVerified)
        .put("mv", rewardWeights.milestoneVerified)
        .put("gc", rewardWeights.goalCompleted)
        .put("nc", rewardWeights.noChangePenalty)
        .put("fp", rewardWeights.failPenalty)
        .put("up", rewardWeights.undoPenalty)
        .put("lp", rewardWeights.loopPenalty)
        .put("st", rewardWeights.stepCost)
        .put("sf", rewardWeights.safetyViolation)

    private fun buildRewardWeightsKv(nowMs: Long) =
        RlKvStateEntity("reward_weights", buildRewardWeightsJson().toString(), nowMs)

    private fun snapshotKvEntitiesLocked(nowMs: Long): List<RlKvStateEntity> = listOf(
        RlKvStateEntity("linear_model", linearModel.toJson().toString(), nowMs),
        RlKvStateEntity("element_bandit", elementBandit.toJson().toString(), nowMs),
        RlKvStateEntity("gesture_bandits", gestureBandits.toJson().toString(), nowMs),
        RlKvStateEntity("voice_bandits", voiceBandits.toJson().toString(), nowMs),
        RlKvStateEntity("model_sliding", modelSlidingBandit.toJson().toString(), nowMs),
        RlKvStateEntity("habit_learner", habitLearner.toJson().toString(), nowMs),
        buildRewardWeightsKv(nowMs),
        RlKvStateEntity(
            "counters",
            JSONObject()
                .put("inf", rlInfluenceCount)
                .put("chg", rlChangedGeminiCount)
                .put("hlp", rlChangeHelpedCount)
                .put("steps", totalStepsRecorded)
                .put("exp", explorationStepsCount)
                .toString(),
            nowMs
        ),
        RlKvStateEntity(
            "app_meta",
            JSONObject()
                .put("eps", JSONObject().also { o -> appCompletedEpisodes.forEach { (k, v) -> o.put(k, v) } })
                .put("vok", JSONObject().also { o -> appVerifiedSuccesses.forEach { (k, v) -> o.put(k, v) } })
                .put("cfail", JSONObject().also { o -> appConsecutiveRlFailures.forEach { (k, v) -> o.put(k, v) } })
                .put("seeded", JSONArray().also { a -> appSeededPackages.forEach { a.put(it) } })
                .put("guarded", JSONArray().also { a -> appRegressionGuarded.forEach { a.put(it) } })
                .toString(),
            nowMs
        ),
        RlKvStateEntity(
            "prior_apps",
            JSONObject().also { root ->
                priorVisitsByApp.forEach { (scr, map) ->
                    root.put(scr, JSONObject().also { o -> map.forEach { (p, c) -> o.put(p, c) } })
                }
            }.toString(),
            nowMs
        ),
        RlKvStateEntity(FeatureUsageRegistry.KV_KEY, featureUsage.toJson().toString(), nowMs),
        RlKvStateEntity(
            "recent_decisions_v1",
            JSONObject().put(
                "logs",
                JSONArray().also { arr ->
                    synchronized(debugLogRing) { debugLogRing.forEach { arr.put(it) } }
                }
            ).toString(),
            nowMs
        ),
        RlKvStateEntity(
            "imported_hashes",
            JSONObject().put("h", JSONArray().also { arr -> importedBatchHashes.forEach { arr.put(it) } }).toString(),
            nowMs
        )
    )

    private fun publishStatsLocked() {
        val allEntries = qByState.values.flatMap { it.values }.filter { it.packageName != "*" }
        val totalVisits = allEntries.sumOf { it.visitCount }
        val avgReturn = if (totalEpisodesCount <= 0) 0.0 else cumulativeEpisodeReturn / totalEpisodesCount
        val avgSteps = if (successfulEpisodesCount <= 0) 0.0 else cumulativeStepsToSuccess / successfulEpisodesCount
        val actualExplore = if (totalStepsRecorded <= 0) 0.0 else explorationStepsCount.toDouble() / totalStepsRecorded
        _statsFlow.value = RlStatsSnapshot(
            totalEpisodes = totalEpisodesCount,
            successfulEpisodes = successfulEpisodesCount,
            averageReturn = avgReturn,
            averageStepsToSuccess = avgSteps,
            episodesToday = episodesTodayCount,
            totalStateActions = allEntries.size,
            totalVisits = totalVisits,
            currentEpsilon = currentEpsilonLocked(),
            actualExplorationRate = actualExplore,
            rlInfluenceCount = rlInfluenceCount,
            rlChangedGeminiCount = rlChangedGeminiCount,
            rlChangeHelpedCount = rlChangeHelpedCount,
            replayBufferSize = replayBuffer.size,
            estimatedTimeSavedSec = SuccessAndStepPredictor.estimateTimeSavedSec(successfulEpisodesCount, avgSteps),
            snapshotCount = snapshotCountCached
        )
    }

    private fun debugLog(msg: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val entry = "$ts | $msg"
        synchronized(debugLogRing) {
            if (debugLogRing.size >= 200) debugLogRing.removeFirst()
            debugLogRing.addLast(entry)
        }
        if (config.debugLogging) runCatching { Log.d(tag, entry) }
    }

    private fun RlQEntry.toEntity() = RlQEntryEntity(
        stateKey = stateKey,
        actionKey = actionKey,
        packageName = packageName,
        qValue = qValue,
        visitCount = visitCount,
        successCount = successCount,
        lastReward = lastReward,
        updatedAtMs = updatedAtMs,
        qValueB = qValueB,
        appVersion = appVersion,
        lastDecayedAtMs = lastDecayedAtMs,
        isWeakPrior = isWeakPrior
    )

    private fun RlBanditArm.toEntity() = RlBanditArmEntity(
        contextKey = contextKey,
        armKey = armKey,
        pullCount = pullCount,
        totalReward = totalReward,
        updatedAtMs = updatedAtMs
    )
}
