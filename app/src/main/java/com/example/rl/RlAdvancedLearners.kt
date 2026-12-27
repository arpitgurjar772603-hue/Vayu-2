package com.example.rl

import com.example.accessibility.UiElement
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Hashed linear Q-value approximator (256 buckets, L2-regularized SGD) blended with tabular Q.
 * Solves cold-start generalization across unseen states and apps without storing raw PII.
 */
class FeatureLinearQModel(private val bucketCount: Int = 256) {
    private val weights = DoubleArray(bucketCount)
    private val visitCountByBucket = IntArray(bucketCount)

    fun predict(state: RlState, actionKey: String): Double {
        val indices = RlStateEncoder.extractFeatureIndices(state, actionKey, bucketCount)
        if (indices.isEmpty()) return 0.0
        var sum = 0.0
        for (idx in indices) sum += weights[idx]
        return (sum / indices.size).coerceIn(-8.0, 8.0)
    }

    fun update(state: RlState, actionKey: String, target: Double, lr: Double = 0.08, l2: Double = 0.002) {
        val indices = RlStateEncoder.extractFeatureIndices(state, actionKey, bucketCount)
        if (indices.isEmpty()) return
        val pred = predict(state, actionKey)
        val err = (target - pred).coerceIn(-6.0, 6.0)
        // predict() already averages across indices, so apply lr directly to each active bucket.
        val step = lr.coerceIn(0.01, 0.25)
        for (idx in indices) {
            weights[idx] = (weights[idx] * (1.0 - l2) + step * err).coerceIn(-8.0, 8.0)
            visitCountByBucket[idx]++
        }
    }

    /**
     * Smoothly blends tabular Q with linear generalization based on exact visit count.
     * Prioritizes exact observations strongly so unrelated bad actions cannot drown out a proven action.
     */
    fun blend(tabularQ: Double, exactVisits: Int, state: RlState, actionKey: String): Double {
        if (exactVisits >= 3) return tabularQ
        val alpha = when {
            exactVisits <= 0 -> 0.0
            exactVisits == 1 -> 0.72
            else -> 0.85
        }
        val linearQ = predict(state, actionKey)
        return alpha * tabularQ + (1.0 - alpha) * linearQ
    }

    fun reset() {
        weights.fill(0.0)
        visitCountByBucket.fill(0)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        val wArr = JSONArray()
        for (w in weights) wArr.put(w)
        put("w", wArr)
        put("v", visitCountByBucket.sum())
    }

    fun fromJson(json: JSONObject?) {
        if (json == null) return
        val arr = json.optJSONArray("w") ?: return
        val n = minOf(arr.length(), weights.size)
        for (i in 0 until n) weights[i] = arr.optDouble(i, 0.0).coerceIn(-8.0, 8.0)
        val totalV = json.optInt("v", 0)
        if (totalV > 0) visitCountByBucket[0] = totalV
    }

    fun mergeFromJson(json: JSONObject?) {
        if (json == null) return
        val arr = json.optJSONArray("w") ?: return
        val curVisits = visitCountByBucket.sum().coerceAtLeast(0).toDouble()
        val incVisits = json.optInt("v", 1).coerceAtLeast(1).toDouble()
        val denom = (curVisits + incVisits).coerceAtLeast(1.0)
        val n = minOf(arr.length(), weights.size)
        for (i in 0 until n) {
            val incW = arr.optDouble(i, 0.0).coerceIn(-8.0, 8.0)
            weights[i] = if (curVisits <= 0.0) incW else ((weights[i] * curVisits + incW * incVisits) / denom).coerceIn(-8.0, 8.0)
        }
        visitCountByBucket[0] = (visitCountByBucket[0] + json.optInt("v", 1)).coerceAtLeast(1)
    }
}

/**
 * Lightweight contextual LinUCB-style diagonal ridge bandit for ranking on-screen UiElements
 * BEFORE sending them to the LLM planner.
 */
class ElementLinUcbBandit(private val dim: Int = 12) {
    private val aDiag = DoubleArray(dim) { 1.0 }
    private val bVec = DoubleArray(dim) { 0.0 }
    private val alpha = 0.65

    private fun extractElementFeatures(el: UiElement, goalIntent: String): DoubleArray {
        val f = DoubleArray(dim)
        val cls = el.className.lowercase()
        val label = el.label.lowercase()
        f[0] = 1.0 // bias
        f[1] = if (el.clickable) 1.0 else 0.0
        f[2] = if (el.editable) 1.0 else 0.0
        f[3] = if (el.checkable) 1.0 else 0.0
        f[4] = if (el.enabled) 1.0 else -0.5
        f[5] = if (cls.contains("button") || cls.contains("imagebutton")) 1.0 else 0.0
        f[6] = if (el.viewId.isNotBlank()) 0.8 else 0.0
        f[7] = if (goalIntent == "search" && (label.contains("search") || el.editable)) 1.0 else 0.0
        f[8] = if (goalIntent == "toggle" && el.checkable) 1.0 else 0.0
        f[9] = if (goalIntent == "message" && (label.contains("send") || label.contains("message") || el.editable)) 1.0 else 0.0
        f[10] = if (el.label.isNotBlank()) 0.6 else 0.0
        f[11] = if (el.bounds.centerY() < 0.85f) 0.5 else 0.2
        return f
    }

    fun score(el: UiElement, goalIntent: String): Double {
        val x = extractElementFeatures(el, goalIntent)
        var mean = 0.0
        var bonus = 0.0
        for (i in 0 until dim) {
            val invA = 1.0 / aDiag[i].coerceAtLeast(1e-4)
            val theta = bVec[i] * invA
            mean += theta * x[i]
            bonus += invA * x[i] * x[i]
        }
        return mean + alpha * sqrt(bonus.coerceAtLeast(0.0))
    }

    fun update(el: UiElement, goalIntent: String, reward: Double) {
        val x = extractElementFeatures(el, goalIntent)
        val r = reward.coerceIn(-4.0, 4.0)
        for (i in 0 until dim) {
            aDiag[i] = (aDiag[i] + x[i] * x[i]).coerceAtMost(5000.0)
            bVec[i] = (bVec[i] + r * x[i]).coerceIn(-5000.0, 5000.0)
        }
    }

    fun rankTop(elements: List<UiElement>, goalIntent: String, limit: Int = 6): List<RlElementRank> {
        if (elements.isEmpty()) return emptyList()
        return elements
            .filter { it.enabled && (it.clickable || it.editable || it.checkable) && it.label.isNotBlank() }
            .map { el ->
                val tok = RlStateEncoder.safeLabelToken(el.label, el.viewId).ifBlank { el.index.toString() }
                RlElementRank(
                    elementKey = "#${el.index}:$tok",
                    label = el.label.take(40),
                    score = score(el, goalIntent)
                )
            }
            .sortedByDescending { it.score }
            .take(limit)
    }

    fun reset() {
        aDiag.fill(1.0)
        bVec.fill(0.0)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("a", JSONArray().also { arr -> aDiag.forEach { arr.put(it) } })
        put("b", JSONArray().also { arr -> bVec.forEach { arr.put(it) } })
    }

    fun fromJson(json: JSONObject?) {
        if (json == null) return
        val aArr = json.optJSONArray("a")
        val bArr = json.optJSONArray("b")
        if (aArr != null && bArr != null) {
            val n = minOf(dim, aArr.length(), bArr.length())
            for (i in 0 until n) {
                aDiag[i] = aArr.optDouble(i, 1.0).coerceAtLeast(1.0)
                bVec[i] = bArr.optDouble(i, 0.0)
            }
        }
    }

    fun mergeFromJson(json: JSONObject?) {
        if (json == null) return
        val aArr = json.optJSONArray("a") ?: return
        val bArr = json.optJSONArray("b") ?: return
        val n = minOf(dim, aArr.length(), bArr.length())
        for (i in 0 until n) {
            val curInfo = (aDiag[i] - 1.0).coerceAtLeast(0.0)
            val incA = aArr.optDouble(i, 1.0).coerceAtLeast(1.0)
            val incInfo = (incA - 1.0).coerceAtLeast(0.0)
            val incB = bArr.optDouble(i, 0.0)
            if (curInfo + incInfo > 0.0) {
                val totalA = (1.0 + curInfo + incInfo).coerceAtMost(5000.0)
                val blendedB = ((bVec[i] + incB) * (if (curInfo > 0.0 && incInfo > 0.0) 0.5 else 1.0)).coerceIn(-5000.0, 5000.0)
                aDiag[i] = totalA
                bVec[i] = blendedB
            }
        }
    }
}

/**
 * Exponentially discounted sliding-window UCB bandit for non-stationary environments
 * (e.g. model quality shifts, API latency spikes, quota exhaustion, app updates).
 */
class SlidingWindowBandit(private val discount: Double = 0.96, private val exploreC: Double = 0.7) {
    data class ArmStats(var pulls: Double = 0.0, var rewardSum: Double = 0.0, var lastUpdateMs: Long = 0L) {
        val mean: Double get() = if (pulls <= 1e-6) 0.0 else rewardSum / pulls
    }

    private val contexts = LinkedHashMap<String, LinkedHashMap<String, ArmStats>>()

    fun selectArm(contextKey: String, arms: List<String>, forcedArm: String? = null): Pair<String, Boolean> {
        if (arms.isEmpty()) return "" to false
        if (forcedArm != null && forcedArm in arms) return forcedArm to false
        val map = contexts.getOrPut(contextKey) { LinkedHashMap() }
        val unpulled = arms.firstOrNull { (map[it]?.pulls ?: 0.0) < 1.0 }
        if (unpulled != null) return unpulled to true

        val totalPulls = arms.sumOf { map[it]?.pulls ?: 0.0 }.coerceAtLeast(1.0)
        var bestArm = arms.first()
        var bestScore = Double.NEGATIVE_INFINITY
        for (arm in arms) {
            val st = map[arm] ?: ArmStats()
            val ucb = st.mean + exploreC * sqrt(ln(totalPulls + 1.0) / st.pulls.coerceAtLeast(0.5))
            if (ucb > bestScore) {
                bestScore = ucb
                bestArm = arm
            }
        }
        return bestArm to false
    }

    fun update(contextKey: String, arm: String, reward: Double, nowMs: Long = System.currentTimeMillis()) {
        val map = contexts.getOrPut(contextKey) { LinkedHashMap() }
        // Apply gentle discount to all arms in this context so recent performance dominates.
        val d = discount.coerceIn(0.8, 0.999)
        for (st in map.values) {
            st.pulls *= d
            st.rewardSum *= d
        }
        val target = map.getOrPut(arm) { ArmStats() }
        target.pulls += 1.0
        target.rewardSum += reward.coerceIn(-4.0, 4.0)
        target.lastUpdateMs = nowMs
    }

    fun getBestArm(contextKey: String, arms: List<String>): String? {
        val map = contexts[contextKey] ?: return null
        return arms.filter { (map[it]?.pulls ?: 0.0) >= 0.8 }
            .maxByOrNull { map[it]?.mean ?: Double.NEGATIVE_INFINITY }
    }

    fun getArmMean(contextKey: String, arm: String): Double = contexts[contextKey]?.get(arm)?.mean ?: 0.0

    fun removePackage(packageName: String) {
        val prefix = "$packageName|"
        contexts.keys.removeAll { it.startsWith(prefix) || it.contains("|$packageName") }
    }

    fun reset() = contexts.clear()

    fun toJson(): JSONObject = JSONObject().apply {
        for ((ctx, arms) in contexts) {
            val obj = JSONObject()
            for ((arm, st) in arms) {
                obj.put(arm, JSONObject().put("p", st.pulls).put("r", st.rewardSum).put("t", st.lastUpdateMs))
            }
            put(ctx, obj)
        }
    }

    fun fromJson(json: JSONObject?) {
        if (json == null) return
        contexts.clear()
        val ctxKeys = json.keys()
        while (ctxKeys.hasNext()) {
            val ctx = ctxKeys.next()
            val obj = json.optJSONObject(ctx) ?: continue
            val map = LinkedHashMap<String, ArmStats>()
            val armKeys = obj.keys()
            while (armKeys.hasNext()) {
                val arm = armKeys.next()
                val aObj = obj.optJSONObject(arm) ?: continue
                map[arm] = ArmStats(
                    pulls = aObj.optDouble("p", 0.0).coerceAtLeast(0.0),
                    rewardSum = aObj.optDouble("r", 0.0),
                    lastUpdateMs = aObj.optLong("t", 0L)
                )
            }
            contexts[ctx] = map
        }
    }

    /**
     * R6: merges bandit arms by adding pulls/rewards with this bandit's discount factor applied.
     */
    fun mergeFromJson(json: JSONObject?) {
        if (json == null) return
        val d = discount.coerceIn(0.8, 0.999)
        val ctxKeys = json.keys()
        while (ctxKeys.hasNext()) {
            val ctx = ctxKeys.next()
            val obj = json.optJSONObject(ctx) ?: continue
            val map = contexts.getOrPut(ctx) { LinkedHashMap() }
            val armKeys = obj.keys()
            while (armKeys.hasNext()) {
                val arm = armKeys.next()
                val aObj = obj.optJSONObject(arm) ?: continue
                val incP = aObj.optDouble("p", 0.0).coerceAtLeast(0.0)
                val incR = aObj.optDouble("r", 0.0)
                val incT = aObj.optLong("t", 0L)
                val cur = map[arm]
                if (cur == null) {
                    map[arm] = ArmStats(incP, incR, incT)
                } else {
                    cur.pulls = (cur.pulls * d + incP * d).coerceAtLeast(0.0)
                    cur.rewardSum = cur.rewardSum * d + incR * d
                    cur.lastUpdateMs = maxOf(cur.lastUpdateMs, incT)
                }
            }
        }
    }
}

/**
 * Per-app tuning bandits for taps, gestures, settle wait, screenshot compression, vision vs tree-only,
 * and ask-or-act thresholds.
 */
class GestureAndTapTuningBandits {
    private val bandit = SlidingWindowBandit(discount = 0.95, exploreC = 0.45)

    // Discrete safe arms
    private val tapOffsetArms = listOf("0,0", "0,-0.012", "0,0.012", "-0.012,0", "0.012,0")
    private val scrollDistArms = listOf("0.42", "0.58", "0.72")
    private val swipeSpeedArms = listOf("260", "380", "520")
    private val longPressArms = listOf("500", "680", "900")
    private val settleWaitArms = listOf("320", "520", "800")
    private val screenshotQualityArms = listOf("720,65", "960,72", "1080,80")
    private val inputModeArms = listOf("tree_only", "vision_plus_tree")
    private val askOrActArms = listOf("act_fast", "ask_when_uncertain")

    // Running per-app tap coordinate error offset EMA (small clamped adjustment <= 0.025)
    private val tapOffsetX = HashMap<String, Double>()
    private val tapOffsetY = HashMap<String, Double>()

    fun chooseTapOffset(packageName: String): Pair<Float, Float> {
        val dx = (tapOffsetX[packageName] ?: 0.0).coerceIn(-0.025, 0.025)
        val dy = (tapOffsetY[packageName] ?: 0.0).coerceIn(-0.025, 0.025)
        if (abs(dx) > 0.002 || abs(dy) > 0.002) return dx.toFloat() to dy.toFloat()
        val chosen = bandit.getBestArm("tap_off|$packageName", tapOffsetArms) ?: "0,0"
        val parts = chosen.split(",")
        return (parts.getOrNull(0)?.toFloatOrNull() ?: 0f) to (parts.getOrNull(1)?.toFloatOrNull() ?: 0f)
    }

    fun recordTapOutcome(packageName: String, offsetX: Float, offsetY: Float, succeeded: Boolean, screenChanged: Boolean) {
        val r = when {
            succeeded && screenChanged -> 1.0
            succeeded -> 0.25
            else -> -0.9
        }
        val arm = "${offsetX.coerceIn(-0.012f, 0.012f)},${offsetY.coerceIn(-0.012f, 0.012f)}"
        val mapped = tapOffsetArms.minByOrNull { a ->
            val p = a.split(",")
            abs((p[0].toFloat() - offsetX)) + abs((p[1].toFloat() - offsetY))
        } ?: "0,0"
        bandit.update("tap_off|$packageName", mapped, r)
        if (succeeded && screenChanged && (offsetX != 0f || offsetY != 0f)) {
            tapOffsetX[packageName] = ((tapOffsetX[packageName] ?: 0.0) * 0.8 + offsetX * 0.2).coerceIn(-0.025, 0.025)
            tapOffsetY[packageName] = ((tapOffsetY[packageName] ?: 0.0) * 0.8 + offsetY * 0.2).coerceIn(-0.025, 0.025)
        }
        // Suppress unused warning while keeping signature expressive.
        arm.length
    }

    fun chooseScrollDistance(packageName: String): Float =
        (bandit.selectArm("scroll|$packageName", scrollDistArms).first.toFloatOrNull() ?: 0.58f).coerceIn(0.35f, 0.8f)

    fun recordScrollOutcome(packageName: String, distance: Float, newItemsFound: Boolean) {
        val arm = scrollDistArms.minByOrNull { abs(it.toFloat() - distance) } ?: "0.58"
        bandit.update("scroll|$packageName", arm, if (newItemsFound) 1.0 else -0.6)
    }

    fun chooseSwipeDurationMs(packageName: String): Long =
        bandit.selectArm("swipe_ms|$packageName", swipeSpeedArms).first.toLongOrNull() ?: 380L

    fun recordSwipeOutcome(packageName: String, durationMs: Long, succeeded: Boolean) {
        val arm = swipeSpeedArms.minByOrNull { abs(it.toLong() - durationMs) } ?: "380"
        bandit.update("swipe_ms|$packageName", arm, if (succeeded) 0.9 else -0.7)
    }

    fun chooseLongPressMs(packageName: String): Long =
        bandit.selectArm("lp_ms|$packageName", longPressArms).first.toLongOrNull() ?: 680L

    fun recordLongPressOutcome(packageName: String, durationMs: Long, succeeded: Boolean) {
        val arm = longPressArms.minByOrNull { abs(it.toLong() - durationMs) } ?: "680"
        bandit.update("lp_ms|$packageName", arm, if (succeeded) 0.9 else -0.7)
    }

    fun chooseSettleWaitMs(packageName: String, screenType: String): Long =
        bandit.selectArm("wait|$packageName|$screenType", settleWaitArms).first.toLongOrNull() ?: 520L

    fun recordSettleWaitOutcome(packageName: String, screenType: String, waitMs: Long, settledCleanly: Boolean) {
        val arm = settleWaitArms.minByOrNull { abs(it.toLong() - waitMs) } ?: "520"
        val speedBonus = if (waitMs <= 350L) 0.15 else if (waitMs >= 750L) -0.15 else 0.0
        bandit.update("wait|$packageName|$screenType", arm, (if (settledCleanly) 0.9 else -0.9) + speedBonus)
    }

    fun chooseScreenshotSpec(packageName: String): Pair<Int, Int> {
        val arm = bandit.selectArm("img|$packageName", screenshotQualityArms).first
        val parts = arm.split(",")
        val maxPx = parts.getOrNull(0)?.toIntOrNull() ?: 960
        val q = parts.getOrNull(1)?.toIntOrNull() ?: 72
        return maxPx to q
    }

    fun recordScreenshotOutcome(packageName: String, maxPx: Int, succeeded: Boolean, latencyMs: Long) {
        val arm = screenshotQualityArms.minByOrNull { abs(it.substringBefore(",").toInt() - maxPx) } ?: "960,72"
        val latPenalty = if (latencyMs > 4_000L) -0.25 else 0.0
        bandit.update("img|$packageName", arm, (if (succeeded) 0.85 else -0.8) + latPenalty)
    }

    fun shouldUseVision(packageName: String, screenType: String, hasRichTree: Boolean): Boolean {
        if (!hasRichTree) return true
        val chosen = bandit.selectArm("mode|$packageName|$screenType", inputModeArms).first
        return chosen != "tree_only"
    }

    fun recordInputModeOutcome(packageName: String, screenType: String, usedVision: Boolean, succeeded: Boolean) {
        val arm = if (usedVision) "vision_plus_tree" else "tree_only"
        val costAdj = if (!usedVision) 0.12 else -0.05
        bandit.update("mode|$packageName|$screenType", arm, (if (succeeded) 0.9 else -0.9) + costAdj)
    }

    fun shouldAskBeforeActing(packageName: String, isRiskyAction: Boolean): Boolean {
        if (isRiskyAction) return true // Safety always wins!
        val chosen = bandit.getBestArm("ask|$packageName", askOrActArms) ?: return false
        return chosen == "ask_when_uncertain"
    }

    fun recordAskOrActOutcome(packageName: String, didAsk: Boolean, userApproved: Boolean) {
        val arm = if (didAsk) "ask_when_uncertain" else "act_fast"
        bandit.update("ask|$packageName", arm, if (userApproved) 0.9 else -1.1)
    }

    fun removePackage(packageName: String) {
        bandit.removePackage(packageName)
        tapOffsetX.remove(packageName)
        tapOffsetY.remove(packageName)
    }

    fun reset() {
        bandit.reset()
        tapOffsetX.clear()
        tapOffsetY.clear()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("bandit", bandit.toJson())
        put("tx", JSONObject().also { o -> tapOffsetX.forEach { (k, v) -> o.put(k, v) } })
        put("ty", JSONObject().also { o -> tapOffsetY.forEach { (k, v) -> o.put(k, v) } })
    }

    fun fromJson(json: JSONObject?) {
        if (json == null) return
        bandit.fromJson(json.optJSONObject("bandit"))
        json.optJSONObject("tx")?.let { o -> o.keys().forEach { k -> tapOffsetX[k] = o.optDouble(k, 0.0) } }
        json.optJSONObject("ty")?.let { o -> o.keys().forEach { k -> tapOffsetY[k] = o.optDouble(k, 0.0) } }
    }

    fun mergeFromJson(json: JSONObject?) {
        if (json == null) return
        bandit.mergeFromJson(json.optJSONObject("bandit"))
        json.optJSONObject("tx")?.let { o ->
            o.keys().forEach { k ->
                val cur = tapOffsetX[k]
                val inc = o.optDouble(k, 0.0)
                tapOffsetX[k] = if (cur == null) inc else (cur + inc) / 2.0
            }
        }
        json.optJSONObject("ty")?.let { o ->
            o.keys().forEach { k ->
                val cur = tapOffsetY[k]
                val inc = o.optDouble(k, 0.0)
                tapOffsetY[k] = if (cur == null) inc else (cur + inc) / 2.0
            }
        }
    }
}

/**
 * Learns voice UX preferences (wake sensitivity, silence timeout, talk-back length).
 * STRICT RULE: NEVER enables microphone automatically — only tunes thresholds when user uses voice.
 */
class VoiceBehaviorBandits {
    private val bandit = SlidingWindowBandit(discount = 0.97, exploreC = 0.4)
    private val wakeArms = listOf("low", "medium", "high")
    private val silenceArms = listOf("900", "1350", "1900")
    private val verbosityArms = listOf("short", "balanced", "detailed")

    fun chooseWakeSensitivity(): String = bandit.getBestArm("voice|wake", wakeArms) ?: "medium"
    fun recordWakeFeedback(sensitivity: String, falseWake: Boolean, missedWake: Boolean) {
        val arm = sensitivity.takeIf { it in wakeArms } ?: "medium"
        val r = when {
            falseWake -> -1.0
            missedWake -> -0.8
            else -> 0.8
        }
        bandit.update("voice|wake", arm, r)
    }

    fun chooseSilenceTimeoutMs(): Long =
        bandit.getBestArm("voice|silence", silenceArms)?.toLongOrNull() ?: 1350L

    fun recordSilenceOutcome(timeoutMs: Long, cutOffEarly: Boolean, waitedTooLong: Boolean) {
        val arm = silenceArms.minByOrNull { abs(it.toLong() - timeoutMs) } ?: "1350"
        val r = if (cutOffEarly || waitedTooLong) -0.9 else 0.85
        bandit.update("voice|silence", arm, r)
    }

    fun chooseTalkBackLength(): String = bandit.getBestArm("voice|len", verbosityArms) ?: "short"
    fun recordTalkBackFeedback(length: String, userInterruptedOrDisliked: Boolean) {
        val arm = length.takeIf { it in verbosityArms } ?: "short"
        bandit.update("voice|len", arm, if (userInterruptedOrDisliked) -0.9 else 0.75)
    }

    fun reset() = bandit.reset()
    fun toJson(): JSONObject = bandit.toJson()
    fun fromJson(json: JSONObject?) = bandit.fromJson(json)
    fun mergeFromJson(json: JSONObject?) = bandit.mergeFromJson(json)
}
