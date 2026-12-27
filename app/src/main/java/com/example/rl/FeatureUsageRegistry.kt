package com.example.rl

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class FeatureUsageEntry(
    val feature: String,
    val label: String,
    val lastUsedMs: Long,
    val useCount: Int
)

/**
 * R1: Tracks when each RL feature was actually invoked at runtime and how many times.
 * Persisted inside rl_kv_state ("feature_usage_v1") and NEVER auto-cleared.
 */
class FeatureUsageRegistry {
    private val entries = ConcurrentHashMap<String, Pair<Long, Int>>() // feature -> (lastUsedMs, count)

    fun markUsed(feature: String, nowMs: Long = System.currentTimeMillis()) {
        if (feature.isBlank()) return
        entries.compute(feature) { _, prev ->
            val nextCount = (prev?.second ?: 0) + 1
            nowMs to nextCount
        }
    }

    fun getSnapshot(): List<FeatureUsageEntry> {
        return ALL_FEATURES.map { (id, label) ->
            val st = entries[id]
            FeatureUsageEntry(
                feature = id,
                label = label,
                lastUsedMs = st?.first ?: 0L,
                useCount = st?.second ?: 0
            )
        }
    }

    fun getCount(feature: String): Int = entries[feature]?.second ?: 0

    fun toJson(): JSONObject = JSONObject().apply {
        entries.forEach { (k, v) ->
            put(k, JSONObject().put("t", v.first).put("c", v.second))
        }
    }

    fun fromJson(json: JSONObject?) {
        if (json == null) return
        val keys = json.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val o = json.optJSONObject(k) ?: continue
            val t = o.optLong("t", 0L)
            val c = o.optInt("c", 0).coerceAtLeast(0)
            if (c > 0) entries[k] = t to c
        }
    }

    fun mergeFromJson(json: JSONObject?) {
        if (json == null) return
        val keys = json.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val o = json.optJSONObject(k) ?: continue
            val t = o.optLong("t", 0L)
            val c = o.optInt("c", 0).coerceAtLeast(0)
            if (c <= 0) continue
            entries.compute(k) { _, prev ->
                if (prev == null) t to c
                else maxOf(prev.first, t) to maxOf(prev.second, c)
            }
        }
    }

    fun clearManually() {
        entries.clear()
    }

    companion object {
        const val KV_KEY = "feature_usage_v1"

        val ALL_FEATURES: List<Pair<String, String>> = listOf(
            "safe_exploration" to "Safe exploration",
            "routine_hint" to "Routine hint",
            "teaching_seed" to "Teaching seed",
            "explorer_seed" to "Explorer seed",
            "nightly_replay" to "Nightly replay",
            "implicit_feedback" to "Implicit feedback",
            "active_feedback" to "Active feedback",
            "wake_bandit" to "Wake bandit",
            "silence_bandit" to "Silence bandit",
            "talkback_bandit" to "Talk-back bandit",
            "habit_correction" to "Habit correction",
            "preferred_app" to "Preferred app",
            "popup_dismiss" to "Popup dismiss",
            "time_of_day_suggestion" to "Time-of-day suggestion",
            "world_model_path_hint" to "World-model path hint",
            "element_ranking" to "Element ranking",
            "tap_tuning" to "Tap tuning",
            "scroll_tuning" to "Scroll tuning",
            "swipe_tuning" to "Swipe tuning",
            "long_press_tuning" to "Long-press tuning",
            "settle_wait_tuning" to "Settle wait tuning",
            "screenshot_spec" to "Screenshot spec",
            "vision_choice" to "Vision choice",
            "ask_or_act_choice" to "Ask-or-act choice"
        )
    }
}
