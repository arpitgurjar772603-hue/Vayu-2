package com.example.ai

import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

data class RegisteredToolStats(
    val name: String,
    val purpose: String,
    val runs: Int = 0,
    val successes: Int = 0,
    val failures: Int = 0,
    val lastOutcome: String = ""
)

/**
 * Live self-awareness registry populated directly from real Gemini Live function declarations.
 * Tracks actual runtime success/failure counts so the assistant honestly knows which tools exist
 * and how reliably they work in the current session.
 */
object SelfAwarenessToolRegistry {
    private val tools = ConcurrentHashMap<String, RegisteredToolStats>()

    fun syncFromDeclarations(decls: JSONArray) {
        val seen = HashSet<String>()
        for (i in 0 until decls.length()) {
            val obj = decls.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            if (name.isBlank()) continue
            seen.add(name)
            val desc = obj.optString("description", "").trim().take(120)
            tools.compute(name) { _, existing ->
                if (existing == null) RegisteredToolStats(name = name, purpose = desc)
                else existing.copy(purpose = desc.ifBlank { existing.purpose })
            }
        }
        // Keep registry faithful to the real live declaration set
        tools.keys.filter { it !in seen }.forEach { tools.remove(it) }
    }

    fun recordOutcome(name: String, success: Boolean, note: String = "") {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        tools.compute(cleanName) { _, existing ->
            val base = existing ?: RegisteredToolStats(name = cleanName, purpose = "live tool")
            base.copy(
                runs = base.runs + 1,
                successes = base.successes + if (success) 1 else 0,
                failures = base.failures + if (success) 0 else 1,
                lastOutcome = note.trim().take(80)
            )
        }
    }

    fun listAll(): List<RegisteredToolStats> =
        tools.values.sortedBy { it.name }

    fun count(): Int = tools.size

    fun resetForTest() {
        tools.clear()
    }

    /**
     * Generates a compact summary block for injection into the Live system prompt at session start.
     */
    fun buildPromptSummary(maxChars: Int = 900): String {
        val items = listAll()
        if (items.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("Live Tool Registry (${items.size} active tools):\n")
        for (t in items) {
            val stat = if (t.runs > 0) " [ok=${t.successes}/${t.runs}]" else ""
            val line = "- ${t.name}$stat: ${t.purpose.take(64)}\n"
            if (sb.length + line.length > maxChars) {
                sb.append("... (+${items.size} total)")
                break
            }
            sb.append(line)
        }
        return sb.toString().trim()
    }
}
