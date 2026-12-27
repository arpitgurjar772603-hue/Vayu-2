package com.example.tools

import com.example.data.AppMapEntity
import org.json.JSONArray
import org.json.JSONObject

enum class PlanStepStatus {
    PENDING,
    RUNNING,
    VERIFIED,
    FAILED,
    SKIPPED
}

data class PlanStepRecord(
    val index: Int,
    val title: String,
    val toolHint: String = "",
    val verifyCondition: String = "",
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val retries: Int = 0
)

data class TaskCheckpoint(
    val taskId: String,
    val goal: String,
    val currentStepIndex: Int,
    val steps: List<PlanStepRecord>,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): String = JSONObject().apply {
        put("taskId", taskId)
        put("goal", goal)
        put("currentStepIndex", currentStepIndex)
        put("updatedAtMs", updatedAtMs)
        put("steps", JSONArray().also { arr ->
            steps.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("i", s.index)
                        .put("t", s.title)
                        .put("h", s.toolHint)
                        .put("v", s.verifyCondition)
                        .put("st", s.status.name)
                        .put("r", s.retries)
                )
            }
        })
    }.toString()

    companion object {
        fun fromJson(raw: String): TaskCheckpoint? = runCatching {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("steps") ?: JSONArray()
            val steps = (0 until arr.length()).map { idx ->
                val item = arr.getJSONObject(idx)
                PlanStepRecord(
                    index = item.optInt("i", idx),
                    title = item.optString("t"),
                    toolHint = item.optString("h"),
                    verifyCondition = item.optString("v"),
                    status = runCatching { PlanStepStatus.valueOf(item.optString("st")) }
                        .getOrDefault(PlanStepStatus.PENDING),
                    retries = item.optInt("r", 0)
                )
            }
            TaskCheckpoint(
                taskId = o.optString("taskId"),
                goal = o.optString("goal"),
                currentStepIndex = o.optInt("currentStepIndex", 0),
                steps = steps,
                updatedAtMs = o.optLong("updatedAtMs", 0L)
            )
        }.getOrNull()
    }
}

/**
 * Detects duplicate consecutive tool calls and A-B-A-B stuck loops so the agent switches strategy
 * instead of burning steps repeating the same action.
 */
class LoopAndDuplicateDetector(private val maxHistory: Int = 12) {
    private val history = ArrayDeque<String>()

    data class Detection(
        val isDuplicate: Boolean,
        val isOscillating: Boolean,
        val escalationHint: String = ""
    ) {
        val shouldIntervene: Boolean get() = isDuplicate || isOscillating
    }

    fun recordAndCheck(actionSignature: String): Detection {
        val sig = actionSignature.trim().lowercase()
        if (sig.isBlank()) return Detection(false, false)
        val prev = history.lastOrNull()
        val isDup = prev != null && prev == sig
        val isOsc = if (history.size >= 3) {
            val list = history.toList()
            val n = list.size
            // Pattern: A, B, A -> current is B
            list[n - 1] != sig && list[n - 2] == sig && list[n - 3] == list[n - 1]
        } else false

        history.addLast(sig)
        while (history.size > maxHistory) history.removeFirst()

        val hint = when {
            isOsc -> "LOOP DETECTED (alternating between two actions). Try scrolling, pressing back, using a deep link, or asking the user."
            isDup -> "DUPLICATE ACTION BLOCKED: '$sig' just ran. Inspect the screen diff and choose a different method."
            else -> ""
        }
        return Detection(isDuplicate = isDup, isOscillating = isOsc, escalationHint = hint)
    }

    fun clear() {
        history.clear()
    }
}

/**
 * Compact screen-control playbook injected into every session (sky-agent-android inspired).
 */
object ScreenControlPlaybook {
    const val TEXT: String = """
SCREEN CONTROL PLAYBOOK:
1. Prefer direct deep links, app shortcuts, or media/notification actions over menu tapping.
2. Read the filtered UI tree + phone state first; call get_full_tree only when an element is missing.
3. Never repeat an identical action after no screen change; switch method (scroll, back, Vayu IME, or coordinates).
4. For typing, prefer Vayu Keyboard (base64/key events) when active; clear fields before replacing text.
5. For drawing, specify semantic shape parameters (shape, center, size) — do not guess raw stroke points.
6. After every code/file edit, run Termux shell or GitHub build loop and verify exit code 0.
7. Always ask the user before destructive shell commands, uninstalls, SMS sends, deletes, or final pay/confirm taps.
"""
}

/**
 * Ensures saved ExplorerEngine app maps are injected into the Gemini prompt when opening an app.
 */
object AppMapPromptFormatter {
    fun formatForPackage(maps: List<AppMapEntity>, packageName: String, maxScreens: Int = 5): String {
        val matching = maps.filter { it.packageName == packageName }
            .sortedByDescending { it.updatedAtMs }
            .take(maxScreens)
        if (matching.isEmpty()) return ""
        return buildString {
            appendLine("APP MAP ($packageName):")
            matching.forEach { m ->
                appendLine("- Screen '${m.screenName}' (back=${m.backMethod}): ${m.elementsJson.take(180)}")
            }
        }.trim()
    }
}
