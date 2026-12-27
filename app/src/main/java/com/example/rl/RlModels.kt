package com.example.rl

import androidx.compose.runtime.Immutable
import com.example.keys.ModelTier

/**
 * Exploration safety level configurable from Settings / RL control panel.
 * Exploration is ALWAYS restricted to low-risk actions (scroll/back/wait).
 */
enum class RlExplorationMode(val label: String, val epsilonScale: Double) {
    OFF("Off", 0.0),
    CAREFUL("Careful", 0.5),
    NORMAL("Normal", 1.0)
}

/**
 * Fallback lookup level used when scoring an action on a state.
 */
enum class RlLookupLevel(val label: String, val confidenceWeight: Double) {
    EXACT("exact", 1.0),
    APP_SCREEN_TYPE("app+screen", 0.55),
    SCREEN_TYPE_PRIOR("cross_app_prior", 0.25),
    LINEAR_MODEL("feature_model", 0.35),
    NONE("none", 0.0)
}

/**
 * Discrete, privacy-safe MDP state representing a screen situation.
 * NOTE: `stuckBucket` and `goalIntent` are kept as separate context signals rather than
 * fragmenting the primary Q-table key, so learning transfers across similar screens.
 */
@Immutable
data class RlState(
    val packageName: String,
    val goalIntent: String,
    val screenType: String,
    val keyboardOpen: Boolean,
    val stuckBucket: String,
    val elementCountBucket: String,
    val screenFingerprint: String,
    val appVersion: String = "",
    val goalTemplate: String = "",
    val lastFailed: Boolean = false,
    val coarseLayoutHash: String = ""
) {
    /** Primary Q-table key — avoids splitting by stuckBucket or volatile goal text. */
    val key: String
        get() = "$packageName|$screenType|kb${if (keyboardOpen) 1 else 0}"

    /** Secondary fallback key (app + screenType). */
    val appScreenTypeKey: String
        get() = "$packageName|$screenType"

    /** Tertiary cross-app transfer prior key (screenType only). */
    val screenTypeOnlyKey: String
        get() = "*|$screenType"

    /** Contextual bandit key including `lastFailed` so STRONG tier is not unfairly penalized. */
    val banditContextKey: String
        get() = "$packageName|$elementCountBucket|$stuckBucket|f${if (lastFailed) 1 else 0}"

    /** Separate recovery Q key used strictly when stuck. */
    val recoveryKey: String
        get() = "$packageName|recovery|$screenType|$stuckBucket"
}

/**
 * Richer sanitized action descriptor avoiding volatile personal text.
 */
@Immutable
data class RlActionDescriptor(
    val actionName: String,
    val role: String = "any",
    val token: String = "",
    val region: String = "mid"
) {
    val key: String
        get() = buildString {
            append(actionName)
            if (role.isNotBlank() && role != "any") append("|$role")
            if (token.isNotBlank()) append("|$token")
            if (region.isNotBlank()) append("|$region")
        }
}

/**
 * Single (s, a, r, s', done) transition stored in the persistent prioritized replay buffer.
 */
data class RlTransition(
    val episodeId: String = "",
    val stepIndex: Int = 0,
    val stateKey: String,
    val packageName: String,
    val screenType: String = "general_ui",
    val actionKey: String,
    val reward: Double,
    val nextStateKey: String,
    val terminal: Boolean,
    val tdError: Double = 0.0,
    val appVersion: String = "",
    val goalTemplate: String = "",
    val subGoal: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Breakdown of every reward component so RL decisions stay transparent and inspectable.
 */
@Immutable
data class RlRewardBreakdown(
    val totalReward: Double,
    val reasons: List<String>,
    val componentMap: Map<String, Double> = emptyMap()
)

/**
 * Safe-bounded reward weights adjusted online via simple logistic regression from user feedback.
 * Safety violation penalty is hard-floored at <= -10.0 and can NEVER be weakened.
 */
data class RlRewardWeights(
    val screenChanged: Double = 0.35,
    val stateVerified: Double = 0.65,
    val milestoneVerified: Double = 1.6,
    val goalCompleted: Double = 4.0,
    val noChangePenalty: Double = -0.9,
    val failPenalty: Double = -1.5,
    val undoPenalty: Double = -0.65,
    val loopPenalty: Double = -0.75,
    val stepCost: Double = -0.12,
    val safetyViolation: Double = -10.0
) {
    fun clamped(): RlRewardWeights = copy(
        screenChanged = screenChanged.coerceIn(0.05, 0.7),
        stateVerified = stateVerified.coerceIn(0.25, 1.5),
        milestoneVerified = milestoneVerified.coerceIn(0.8, 3.0),
        goalCompleted = goalCompleted.coerceIn(2.0, 6.0),
        noChangePenalty = noChangePenalty.coerceIn(-2.0, -0.3),
        failPenalty = failPenalty.coerceIn(-3.0, -0.6),
        undoPenalty = undoPenalty.coerceIn(-1.5, -0.2),
        loopPenalty = loopPenalty.coerceIn(-1.8, -0.25),
        stepCost = stepCost.coerceIn(-0.35, -0.04),
        safetyViolation = minOf(-10.0, safetyViolation) // NEVER weakened!
    )
}

/**
 * Runtime RL control panel settings passed into ReinforcementLearningEngine.
 */
@Immutable
data class RlConfig(
    val enabled: Boolean = true,
    val explorationMode: RlExplorationMode = RlExplorationMode.CAREFUL,
    val shadowModeEnabled: Boolean = true,
    val shadowEpisodesPerApp: Int = 5,
    val gamma: Double = 0.85,
    val learningRate: Double = 0.35,
    val learnOnlyApprovedResults: Boolean = false,
    val pauseLearningUseOnly: Boolean = false,
    val nStep: Int = 3,
    val batterySaveMode: Boolean = false,
    val thermalHot: Boolean = false,
    val debugLogging: Boolean = true
)

/**
 * Policy recommendation surfaced to the LLM planner/controller and RL inspector UI.
 */
@Immutable
data class RlRecommendation(
    val actionKey: String,
    val qValue: Double,
    val ucbScore: Double,
    val visits: Int,
    val successes: Int,
    val lastReward: Double,
    val lookupLevel: RlLookupLevel = RlLookupLevel.EXACT
) {
    val winRate: Double
        get() = if (visits <= 0) 0.0 else successes.toDouble() / visits.toDouble()
}

/**
 * Outcome of RL evaluating Gemini's proposed action.
 */
@Immutable
data class RlActionReview(
    val shouldReconsider: Boolean,
    val reason: String,
    val qValue: Double,
    val visits: Int,
    val suggestedAlternatives: List<String> = emptyList(),
    val lookupLevel: RlLookupLevel = RlLookupLevel.NONE
)

/**
 * Result of a contextual bandit query selecting FAST vs STRONG model tier.
 */
@Immutable
data class BanditDecision(
    val tier: ModelTier,
    val contextKey: String,
    val explored: Boolean,
    val forced: Boolean = false,
    val score: Double,
    val reason: String
)

/**
 * Aggregate snapshot rendered in the Memory & Vault -> RL Policy screen.
 */
@Immutable
data class RlStatsSnapshot(
    val totalEpisodes: Int = 0,
    val successfulEpisodes: Int = 0,
    val averageReturn: Double = 0.0,
    val averageStepsToSuccess: Double = 0.0,
    val episodesToday: Int = 0,
    val totalStateActions: Int = 0,
    val totalVisits: Int = 0,
    val currentEpsilon: Double = 0.15,
    val actualExplorationRate: Double = 0.0,
    val rlInfluenceCount: Int = 0,
    val rlChangedGeminiCount: Int = 0,
    val rlChangeHelpedCount: Int = 0,
    val replayBufferSize: Int = 0,
    val estimatedTimeSavedSec: Long = 0L,
    val snapshotCount: Int = 0
) {
    val successRate: Double
        get() = if (totalEpisodes <= 0) 0.0 else successfulEpisodes.toDouble() / totalEpisodes.toDouble()
}

@Immutable
data class RlAppSummary(
    val packageName: String,
    val totalEpisodes: Int,
    val winRate: Double,
    val recentWinRate: Double,
    val earlierWinRate: Double,
    val avgStepsToSuccess: Double,
    val inShadowMode: Boolean,
    val regressionGuarded: Boolean,
    val bestActions: List<RlRecommendation>,
    val worstActions: List<RlRecommendation>,
    val timeSavedSec: Long
)

@Immutable
data class RlOfflineEvalReport(
    val perApp: List<RlAppSummary>,
    val globalWinRate: Double,
    val totalChangedChoices: Int,
    val changeHelpedRate: Double
)

@Immutable
data class RlLastExplanation(
    val packageName: String,
    val actionKey: String,
    val qValue: Double,
    val winRate: Double,
    val visits: Int,
    val lastReward: Double,
    val reasons: List<String>,
    val lookupLevel: RlLookupLevel
)

/**
 * Internal mutable Q-entry mirroring `rl_q_table` in Room (Double Q-learning supported).
 */
data class RlQEntry(
    val stateKey: String,
    val actionKey: String,
    val packageName: String,
    val qValue: Double,
    val qValueB: Double = qValue,
    val visitCount: Int,
    val successCount: Int,
    val lastReward: Double,
    val updatedAtMs: Long,
    val appVersion: String = "",
    val isWeakPrior: Boolean = false,
    val lastDecayedAtMs: Long = 0L,
    val backpropVisits: Int = 0
) {
    val meanQ: Double get() = 0.5 * (qValue + qValueB)
    val effectiveVisits: Int get() = visitCount + (backpropVisits / 2)
}

enum class RlAppStatus(val label: String) {
    ACTIVE("Active"),
    SHADOW("Shadow Mode"),
    REGRESSION_GUARDED("Regression Guarded"),
    DISABLED("Disabled")
}

/**
 * Internal mutable bandit arm entry mirroring `rl_bandit_arms` in Room.
 */
data class RlBanditArm(
    val contextKey: String,
    val armKey: String,
    val pullCount: Int,
    val totalReward: Double,
    val updatedAtMs: Long
) {
    val meanReward: Double
        get() = if (pullCount <= 0) 0.0 else totalReward / pullCount.toDouble()
}

@Immutable
data class RlElementRank(
    val elementKey: String,
    val label: String,
    val score: Double
)

@Immutable
data class RlRoutineStep(
    val actionKey: String,
    val actionName: String,
    val targetLabel: String,
    val expectedNextScreenType: String
)

@Immutable
data class RlSuccessPrediction(
    val probability: Double,
    val recommendStrong: Boolean,
    val askFirst: Boolean,
    val adaptiveMaxSteps: Int,
    val reason: String
)

@Immutable
data class RlLessonSuggestion(
    val packageName: String,
    val actionKey: String,
    val lessonText: String,
    val isAvoid: Boolean,
    val visits: Int,
    val winRate: Double
)
