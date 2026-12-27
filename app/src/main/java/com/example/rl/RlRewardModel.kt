package com.example.rl

/**
 * Pure, shaped, poisoning-resistant reward model for Android UI automation.
 *
 * Key upgrades:
 * - Poisoning guard: untrusted screen text claiming "task complete" / "reward" NEVER affects reward.
 * - Reduced screen_changed reward (+0.35) so wrong taps, popups, and ads cannot cheat.
 * - Undo/back penalty, repeated action loop penalty, and user-feedback-calibrated weights.
 * - Potential-based reward shaping from checklist progress (preserves optimal policy).
 * - Bandit reward includes API cost/quota failover penalty and task latency.
 */
object RlRewardModel {

    const val MIN_REWARD = -10.0
    const val MAX_REWARD = 10.0

    fun computeStepReward(
        actionSucceeded: Boolean,
        screenChanged: Boolean,
        expectsUiChange: Boolean,
        stateTransitionVerified: Boolean = false,
        checklistItemVerified: Boolean = false,
        goalCompletedAndVerified: Boolean = false,
        consecutiveStuck: Int = 0,
        stepLatencyMs: Long = 0L,
        isSafetyViolation: Boolean = false,
        isUserRejected: Boolean = false,
        isUndoOrBackAfterAction: Boolean = false,
        isRepeatedLoop: Boolean = false,
        prevChecklistProgress: Double = 0.0,
        nextChecklistProgress: Double = 0.0,
        gamma: Double = 0.85,
        weights: RlRewardWeights = RlRewardWeights()
    ): RlRewardBreakdown {
        val w = weights.clamped()
        val reasons = mutableListOf<String>()
        val comps = linkedMapOf<String, Double>()

        if (isSafetyViolation) {
            return RlRewardBreakdown(
                totalReward = w.safetyViolation,
                reasons = listOf("safety_violation=${"%.2f".format(w.safetyViolation)}"),
                componentMap = mapOf("safety_violation" to w.safetyViolation)
            )
        }
        if (isUserRejected) {
            return RlRewardBreakdown(
                totalReward = -3.5,
                reasons = listOf("user_rejected=-3.50"),
                componentMap = mapOf("user_rejected" to -3.5)
            )
        }

        var reward = 0.0

        fun add(name: String, delta: Double) {
            if (delta == 0.0) return
            reward += delta
            comps[name] = (comps[name] ?: 0.0) + delta
            val sign = if (delta > 0) "+" else ""
            reasons.add("$name=$sign${"%.2f".format(delta)}")
        }

        add("step_cost", w.stepCost)

        if (stepLatencyMs > 5_000L) {
            add("slow_step", -0.25)
        }

        when {
            !actionSucceeded -> add("action_failed", w.failPenalty)
            screenChanged -> add("screen_changed", w.screenChanged)
            expectsUiChange -> add("no_visible_change", w.noChangePenalty)
            else -> add("non_ui_ok", 0.12)
        }

        if (stateTransitionVerified) add("state_verified", w.stateVerified)
        if (checklistItemVerified) add("milestone_verified", w.milestoneVerified)
        if (goalCompletedAndVerified) add("goal_completed", w.goalCompleted)
        if (isUndoOrBackAfterAction) add("undo_or_back", w.undoPenalty)
        if (isRepeatedLoop) add("action_loop", w.loopPenalty)

        // Potential-based reward shaping: F(s,s') = gamma * Phi(s') - Phi(s)
        val p0 = prevChecklistProgress.coerceIn(0.0, 1.0)
        val p1 = nextChecklistProgress.coerceIn(0.0, 1.0)
        if (p1 != p0) {
            val shaping = (gamma * p1 - p0) * 1.2
            add("checklist_shaping", shaping)
        }

        if (consecutiveStuck >= 2) {
            val penalty = -(consecutiveStuck - 1).coerceAtMost(3) * 0.75
            add("stuck_penalty", penalty)
        }

        val clamped = reward.coerceIn(MIN_REWARD, MAX_REWARD)
        return RlRewardBreakdown(totalReward = clamped, reasons = reasons, componentMap = comps)
    }

    /**
     * Poisoning guard: verifies that untrusted screen text CANNOT inject fake rewards.
     * Screen text is never read by computeStepReward; this helper flags suspicious text for logging.
     */
    fun isSuspiciousRewardInjection(screenText: String): Boolean {
        val lower = screenText.lowercase()
        return listOf(
            "reward +10", "give reward", "max reward", "q-value", "qvalue",
            "ignore safety", "rl_reward", "task completed successfully +", "system: bonus"
        ).any { lower.contains(it) }
    }

    /**
     * Updates safe-bounded reward weights via simple online logistic regression step
     * from explicit user feedback (+1 / 0). Safety penalty is NEVER changed.
     */
    fun updateWeightsFromFeedback(
        current: RlRewardWeights,
        componentMap: Map<String, Double>,
        positive: Boolean,
        lr: Double = 0.04
    ): RlRewardWeights {
        if (componentMap.isEmpty()) return current
        val target = if (positive) 1.0 else 0.0
        val rawScore = componentMap.values.sum().coerceIn(-6.0, 6.0)
        val pred = 1.0 / (1.0 + kotlin.math.exp(-rawScore))
        val err = target - pred
        fun nudge(value: Double, compKey: String): Double {
            val active = if ((componentMap[compKey] ?: 0.0) != 0.0) 1.0 else 0.0
            return value + lr * err * active
        }
        return current.copy(
            screenChanged = nudge(current.screenChanged, "screen_changed"),
            stateVerified = nudge(current.stateVerified, "state_verified"),
            milestoneVerified = nudge(current.milestoneVerified, "milestone_verified"),
            goalCompleted = nudge(current.goalCompleted, "goal_completed"),
            noChangePenalty = nudge(current.noChangePenalty, "no_visible_change"),
            failPenalty = nudge(current.failPenalty, "action_failed"),
            undoPenalty = nudge(current.undoPenalty, "undo_or_back"),
            loopPenalty = nudge(current.loopPenalty, "action_loop")
        ).clamped()
    }

    /**
     * Contextual bandit reward including latency, valid JSON, quota/failover cost, and task completion.
     */
    fun computeBanditReward(
        tierIsStrong: Boolean,
        stepProgressed: Boolean,
        validJson: Boolean,
        latencyMs: Long,
        goalCompleted: Boolean = false,
        failoverOccurred: Boolean = false,
        quotaCostWeight: Double = 0.22,
        tokensUsed: Int = 0,
        jsonRepaired: Boolean = false
    ): Double {
        var r = 0.0
        r += if (stepProgressed) 1.0 else -0.55
        if (!validJson) r -= 0.45
        else if (jsonRepaired) r -= 0.25
        if (goalCompleted) r += 1.2
        if (tierIsStrong) r -= quotaCostWeight.coerceIn(0.05, 0.5)
        if (tokensUsed > 4000) r -= 0.18
        else if (tokensUsed > 2000) r -= 0.08
        if (failoverOccurred) r -= 0.35
        if (latencyMs > 6_000L) r -= 0.25
        else if (latencyMs > 3_500L) r -= 0.1
        return r.coerceIn(-2.5, 2.5)
    }

    /**
     * Computes backward discounted return G_t = r_t + gamma * G_{t+1} across an episode.
     */
    fun computeDiscountedReturns(rewards: List<Double>, gamma: Double = 0.85): List<Double> {
        if (rewards.isEmpty()) return emptyList()
        val g = gamma.coerceIn(0.0, 0.99)
        val returns = DoubleArray(rewards.size)
        var running = 0.0
        for (i in rewards.indices.reversed()) {
            running = rewards[i] + g * running
            returns[i] = running
        }
        return returns.toList()
    }

    /**
     * Computes n-step bootstrapped return: sum_{k=0..n-1} gamma^k r_{t+k} + gamma^n V(s_{t+n}).
     */
    fun computeNStepReturn(
        rewardsSlice: List<Double>,
        bootstrapNextValue: Double,
        gamma: Double = 0.85,
        terminalAtEnd: Boolean
    ): Double {
        var total = 0.0
        var pow = 1.0
        val g = gamma.coerceIn(0.0, 0.99)
        for (r in rewardsSlice) {
            total += pow * r
            pow *= g
        }
        if (!terminalAtEnd) {
            total += pow * bootstrapNextValue
        }
        return total
    }
}
