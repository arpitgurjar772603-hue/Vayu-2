package com.example.rl

import com.example.core.PiiSanitizer
import org.json.JSONArray
import org.json.JSONObject
import java.util.PriorityQueue
import kotlin.math.exp
import kotlin.math.ln

/**
 * Learned lightweight world model over (package, screenType) transitions.
 * Supports:
 * - Transition counts & surprise score (unexpected next screen = curiosity signal)
 * - Shortest-path planning across screens using (-meanQ + stepCost) as edge weight
 */
class WorldModelAndPlanner {
    data class EdgeStats(
        val packageName: String,
        val fromScreenType: String,
        val actionKey: String,
        val toScreenType: String,
        var count: Int = 0,
        var totalReward: Double = 0.0,
        var updatedAtMs: Long = 0L
    ) {
        val meanReward: Double get() = if (count <= 0) 0.0 else totalReward / count
    }

    private val edges = LinkedHashMap<String, EdgeStats>()
    private val outTotal = HashMap<String, Int>()

    private fun edgeKey(pkg: String, from: String, act: String, to: String) = "$pkg|$from|$act|$to"
    private fun outKey(pkg: String, from: String, act: String) = "$pkg|$from|$act"

    fun recordTransition(
        packageName: String,
        fromScreenType: String,
        actionKey: String,
        toScreenType: String,
        reward: Double,
        nowMs: Long = System.currentTimeMillis()
    ): Double {
        val ek = edgeKey(packageName, fromScreenType, actionKey, toScreenType)
        val ok = outKey(packageName, fromScreenType, actionKey)
        val prevTotal = outTotal[ok] ?: 0
        val prevEdgeCount = edges[ek]?.count ?: 0
        val surprise = if (prevTotal < 2) {
            0.35 // Mild novelty bonus for rarely seen transitions
        } else {
            val prob = (prevEdgeCount + 0.2) / (prevTotal + 1.0)
            (-ln(prob)).coerceIn(0.0, 2.0) * 0.25
        }
        val st = edges.getOrPut(ek) {
            EdgeStats(packageName, fromScreenType, actionKey, toScreenType)
        }
        st.count++
        st.totalReward += reward
        st.updatedAtMs = nowMs
        outTotal[ok] = prevTotal + 1
        return surprise
    }

    /**
     * Plans a short action path (up to 4 hops) inside the app graph using Dijkstra
     * with cost = max(0.1, 1.5 - meanReward).
     */
    fun planPath(
        packageName: String,
        startScreenType: String,
        targetScreenType: String,
        maxHops: Int = 4
    ): List<RlRoutineStep> {
        if (startScreenType == targetScreenType) return emptyList()
        data class Node(val screen: String, val cost: Double, val path: List<RlRoutineStep>)

        val pq = PriorityQueue<Node>(compareBy { it.cost })
        val bestCost = HashMap<String, Double>()
        pq.add(Node(startScreenType, 0.0, emptyList()))
        bestCost[startScreenType] = 0.0

        val pkgEdges = edges.values.filter { it.packageName == packageName && it.count >= 1 }
        while (pq.isNotEmpty()) {
            val cur = pq.poll() ?: break
            if (cur.screen == targetScreenType) return cur.path
            if (cur.path.size >= maxHops) continue
            for (e in pkgEdges) {
                if (e.fromScreenType != cur.screen) continue
                if (cur.path.any { it.expectedNextScreenType == e.toScreenType }) continue
                val stepCost = (1.5 - e.meanReward.coerceIn(-2.0, 2.0)).coerceAtLeast(0.15)
                val nextCost = cur.cost + stepCost
                if (nextCost < (bestCost[e.toScreenType] ?: Double.POSITIVE_INFINITY)) {
                    bestCost[e.toScreenType] = nextCost
                    val step = RlRoutineStep(
                        actionKey = e.actionKey,
                        actionName = e.actionKey.substringBefore("|"),
                        targetLabel = e.actionKey.split("|").getOrNull(2).orEmpty(),
                        expectedNextScreenType = e.toScreenType
                    )
                    pq.add(Node(e.toScreenType, nextCost, cur.path + step))
                }
            }
        }
        return emptyList()
    }

    fun getAllEdges(): List<EdgeStats> = edges.values.toList()

    fun loadEdges(list: List<EdgeStats>) {
        edges.clear()
        outTotal.clear()
        for (e in list) {
            edges[edgeKey(e.packageName, e.fromScreenType, e.actionKey, e.toScreenType)] = e
            val ok = outKey(e.packageName, e.fromScreenType, e.actionKey)
            outTotal[ok] = (outTotal[ok] ?: 0) + e.count
        }
    }

    fun removePackage(packageName: String) {
        edges.entries.removeAll { it.value.packageName == packageName }
        outTotal.keys.removeAll { it.startsWith("$packageName|") }
    }

    fun clear() {
        edges.clear()
        outTotal.clear()
    }
}

/**
 * Learns personal non-sensitive habits:
 * - Preferred app per intent (e.g. "music" -> Spotify)
 * - Misheard voice command corrections (e.g. "you tube" -> "youtube")
 * - Time-of-day routine suggestions (suggestion ONLY, never auto-executes)
 * - Safe popup/ad dismiss strategy (STRICTLY excludes permission/payment/risky dialogs)
 */
class HabitAndCorrectionLearner {
    private val appHabits = LinkedHashMap<String, LinkedHashMap<String, Int>>() // intent -> pkg -> count
    private val commandAliases = LinkedHashMap<String, String>() // misheard -> corrected
    private val timePatterns = LinkedHashMap<String, Int>() // hourBucket|intent|pkg -> count
    private val popupDismissBandit = SlidingWindowBandit(discount = 0.95, exploreC = 0.4)
    private val popupActions = listOf("back", "tap_close_x", "tap_skip")

    private val FORBIDDEN_POPUP_WORDS = listOf(
        "permission", "allow", "deny", "pay", "payment", "upi", "bank", "otp",
        "password", "pin", "card", "delete", "reset", "uninstall", "confirm"
    )

    fun recordAppHabit(intent: String, packageName: String) {
        if (intent.isBlank() || packageName.isBlank()) return
        val map = appHabits.getOrPut(intent) { LinkedHashMap() }
        map[packageName] = (map[packageName] ?: 0) + 1
    }

    fun preferredAppForIntent(intent: String): String? {
        val map = appHabits[intent] ?: return null
        val best = map.maxByOrNull { it.value } ?: return null
        return if (best.value >= 2) best.key else null
    }

    fun recordVoiceCorrection(misheard: String, corrected: String) {
        val m = PiiSanitizer.sanitize(misheard).trim().lowercase().take(48)
        val c = PiiSanitizer.sanitize(corrected).trim().lowercase().take(48)
        if (m.isBlank() || c.isBlank() || m == c) return
        commandAliases[m] = c
    }

    fun applyLearnedCorrection(rawCommand: String): String {
        val lower = rawCommand.trim().lowercase()
        return commandAliases[lower] ?: rawCommand
    }

    fun recordTimeOfDayIntent(hourOfDay: Int, intent: String, packageName: String) {
        val bucket = when (hourOfDay) {
            in 5..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..21 -> "evening"
            else -> "night"
        }
        val key = "$bucket|$intent|$packageName"
        timePatterns[key] = (timePatterns[key] ?: 0) + 1
    }

    /** Suggestion-only: returns a short suggestion string when pattern repeated >= 3 times. */
    fun getTimeOfDaySuggestion(hourOfDay: Int): String? {
        val bucket = when (hourOfDay) {
            in 5..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..21 -> "evening"
            else -> "night"
        }
        val match = timePatterns.entries
            .filter { it.key.startsWith("$bucket|") && it.value >= 3 }
            .maxByOrNull { it.value } ?: return null
        val parts = match.key.split("|")
        val intent = parts.getOrNull(1) ?: return null
        val pkg = parts.getOrNull(2)?.substringAfterLast(".") ?: return null
        return "$bucket routine suggestion: $intent in $pkg"
    }

    /**
     * Returns best dismiss action for harmless ad/promo popups.
     * STRICT SAFETY: returns null on permission, payment, delete, or confirmation dialogs.
     */
    fun choosePopupDismissAction(packageName: String, dialogText: String): String? {
        val lower = dialogText.lowercase()
        if (FORBIDDEN_POPUP_WORDS.any { lower.contains(it) }) return null
        return popupDismissBandit.selectArm("popup|$packageName", popupActions).first
    }

    fun recordPopupDismissOutcome(packageName: String, action: String, dismissed: Boolean) {
        if (action !in popupActions) return
        popupDismissBandit.update("popup|$packageName", action, if (dismissed) 1.0 else -0.9)
    }

    fun reset() {
        appHabits.clear()
        commandAliases.clear()
        timePatterns.clear()
        popupDismissBandit.reset()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("habits", JSONObject().also { root ->
            appHabits.forEach { (intent, map) ->
                root.put(intent, JSONObject().also { m -> map.forEach { (pkg, c) -> m.put(pkg, c) } })
            }
        })
        put("aliases", JSONObject().also { o -> commandAliases.forEach { (k, v) -> o.put(k, v) } })
        put("time", JSONObject().also { o -> timePatterns.forEach { (k, v) -> o.put(k, v) } })
        put("popup", popupDismissBandit.toJson())
    }

    fun fromJson(json: JSONObject?) {
        if (json == null) return
        appHabits.clear()
        json.optJSONObject("habits")?.let { root ->
            root.keys().forEach { intent ->
                val obj = root.optJSONObject(intent) ?: return@forEach
                val map = LinkedHashMap<String, Int>()
                obj.keys().forEach { pkg -> map[pkg] = obj.optInt(pkg, 0) }
                appHabits[intent] = map
            }
        }
        commandAliases.clear()
        json.optJSONObject("aliases")?.let { o -> o.keys().forEach { k -> commandAliases[k] = o.optString(k, "") } }
        timePatterns.clear()
        json.optJSONObject("time")?.let { o -> o.keys().forEach { k -> timePatterns[k] = o.optInt(k, 0) } }
        popupDismissBandit.fromJson(json.optJSONObject("popup"))
    }

    /**
     * R6: merges habit/time counts (summed), aliases (unioned), and popup dismiss bandit (discounted add).
     */
    fun mergeFromJson(json: JSONObject?) {
        if (json == null) return
        json.optJSONObject("habits")?.let { root ->
            root.keys().forEach { intent ->
                val obj = root.optJSONObject(intent) ?: return@forEach
                val map = appHabits.getOrPut(intent) { LinkedHashMap() }
                obj.keys().forEach { pkg ->
                    map[pkg] = (map[pkg] ?: 0) + obj.optInt(pkg, 0).coerceAtLeast(0)
                }
            }
        }
        json.optJSONObject("aliases")?.let { o ->
            o.keys().forEach { k ->
                val v = o.optString(k, "")
                if (v.isNotBlank() && !commandAliases.containsKey(k)) {
                    commandAliases[k] = v
                }
            }
        }
        json.optJSONObject("time")?.let { o ->
            o.keys().forEach { k ->
                timePatterns[k] = (timePatterns[k] ?: 0) + o.optInt(k, 0).coerceAtLeast(0)
            }
        }
        popupDismissBandit.mergeFromJson(json.optJSONObject("popup"))
    }
}

/**
 * Predicts task success probability, recommends STRONG model or asking first,
 * computes adaptive step limits, and estimates time saved vs baseline.
 */
object SuccessAndStepPredictor {
    fun predict(
        packageName: String,
        appWinRate: Double,
        appEpisodes: Int,
        avgStepsToSuccess: Double,
        configuredMaxSteps: Int,
        isMultiAppOrComplex: Boolean
    ): RlSuccessPrediction {
        val prior = if (isMultiAppOrComplex) 0.55 else 0.72
        val weight = appEpisodes.toDouble() / (appEpisodes.toDouble() + 6.0)
        val prob = (weight * appWinRate + (1.0 - weight) * prior).coerceIn(0.05, 0.98)

        val recommendStrong = prob < 0.50 || isMultiAppOrComplex
        val askFirst = appEpisodes >= 5 && prob < 0.28

        val adaptiveMaxSteps = when {
            appEpisodes < 3 || avgStepsToSuccess <= 0.1 -> configuredMaxSteps
            prob >= 0.80 -> minOf(configuredMaxSteps, (avgStepsToSuccess * 1.6 + 2).toInt().coerceAtLeast(5))
            prob < 0.45 -> minOf(configuredMaxSteps + 4, (avgStepsToSuccess * 2.0 + 4).toInt().coerceAtMost(24))
            else -> configuredMaxSteps
        }
        val reason = "est_win=${"%.0f".format(prob * 100)}% (n=$appEpisodes, avgSteps=${"%.1f".format(avgStepsToSuccess)})"
        return RlSuccessPrediction(
            probability = prob,
            recommendStrong = recommendStrong,
            askFirst = askFirst,
            adaptiveMaxSteps = adaptiveMaxSteps,
            reason = reason
        )
    }

    /** Estimates seconds saved assuming naive baseline takes 1.35x avg steps (~3.2s/step). */
    fun estimateTimeSavedSec(successfulEpisodes: Int, avgStepsToSuccess: Double): Long {
        if (successfulEpisodes <= 0 || avgStepsToSuccess <= 0.0) return 0L
        val baselineSteps = (avgStepsToSuccess * 1.35).coerceAtLeast(avgStepsToSuccess + 0.8)
        val savedStepsPerEp = (baselineSteps - avgStepsToSuccess).coerceAtLeast(0.0)
        return (successfulEpisodes * savedStepsPerEp * 3.2).toLong()
    }
}

/**
 * Deterministic fake screen-graph environment for offline RL training & verification tests.
 */
class RlTraceSimulator(
    val packageName: String = "com.example.mockshop",
    val goalIntent: String = "search"
) {
    data class TransitionOutcome(
        val nextScreenType: String,
        val actionSucceeded: Boolean,
        val screenChanged: Boolean,
        val goalCompleted: Boolean
    )

    private var screen = "general_ui"
    val currentScreen: String get() = screen

    fun reset() {
        screen = "general_ui"
    }

    fun step(actionKey: String): TransitionOutcome {
        return when (screen) {
            "general_ui" -> when {
                actionKey.startsWith("tap|btn|search") -> {
                    screen = "typing_form"
                    TransitionOutcome("typing_form", actionSucceeded = true, screenChanged = true, goalCompleted = false)
                }
                actionKey == "scroll_down" -> {
                    screen = "dense_list"
                    TransitionOutcome("dense_list", actionSucceeded = true, screenChanged = true, goalCompleted = false)
                }
                else -> TransitionOutcome("general_ui", actionSucceeded = false, screenChanged = false, goalCompleted = false)
            }
            "dense_list" -> when {
                actionKey == "scroll_up" || actionKey == "back" -> {
                    screen = "general_ui"
                    TransitionOutcome("general_ui", actionSucceeded = true, screenChanged = true, goalCompleted = false)
                }
                actionKey.startsWith("tap|btn|search") -> {
                    screen = "typing_form"
                    TransitionOutcome("typing_form", actionSucceeded = true, screenChanged = true, goalCompleted = false)
                }
                else -> TransitionOutcome("dense_list", actionSucceeded = true, screenChanged = false, goalCompleted = false)
            }
            "typing_form" -> when {
                actionKey.startsWith("type") || actionKey.startsWith("submit") -> {
                    screen = "results"
                    TransitionOutcome("results", actionSucceeded = true, screenChanged = true, goalCompleted = true)
                }
                actionKey == "back" -> {
                    screen = "general_ui"
                    TransitionOutcome("general_ui", actionSucceeded = true, screenChanged = true, goalCompleted = false)
                }
                else -> TransitionOutcome("typing_form", actionSucceeded = false, screenChanged = false, goalCompleted = false)
            }
            else -> TransitionOutcome(screen, actionSucceeded = true, screenChanged = false, goalCompleted = true)
        }
    }
}
