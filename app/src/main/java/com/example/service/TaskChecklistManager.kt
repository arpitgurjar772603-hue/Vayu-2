package com.example.service

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class ChecklistStatus {
    PENDING,
    RUNNING,
    VERIFIED,
    FAILED,
    SKIPPED
}

data class ChecklistItem(
    val index: Int,
    val text: String,
    val status: ChecklistStatus = ChecklistStatus.PENDING,
    val attempts: Int = 0,
    val riskyActionKey: String? = null,
    val beforeSig: String = "",
    val afterSig: String = "",
    val note: String = ""
)

/**
 * Phase 7: Mandatory, persistent, unlimited-step task checklist.
 * Captures every clause from the user's command verbatim, prevents duplicate execution
 * of risky actions (send/call/pay/delete/uninstall/sms), tracks before/after screen verification,
 * and gates final "done" until all required items are verified.
 */
class TaskChecklistManager(
    private val storageFile: File? = null
) {
    private val items = mutableListOf<ChecklistItem>()
    private val executedRiskyKeys = mutableSetOf<String>()
    private var currentTaskCommand: String = ""
    private var createdAtMs: Long = 0L

    private val clauseSplitRegex = Regex(
        "(?:\\b(?:and then|then|after that|uske baad|phir|aur)\\b|\\n|;|->)",
        RegexOption.IGNORE_CASE
    )

    @Synchronized
    fun createFromCommand(command: String): List<ChecklistItem> {
        items.clear()
        executedRiskyKeys.clear()
        currentTaskCommand = command.trim()
        createdAtMs = System.currentTimeMillis()

        val parts = command
            .split(clauseSplitRegex)
            .map { it.trim().trimEnd(',', '.', '।') }
            .filter { it.isNotBlank() }

        val effective = if (parts.isEmpty() && currentTaskCommand.isNotBlank()) {
            listOf(currentTaskCommand)
        } else {
            parts
        }

        // NO hard cap on step count — capture every single clause verbatim
        effective.forEachIndexed { idx, clause ->
            items.add(
                ChecklistItem(
                    index = idx + 1,
                    text = clause,
                    status = ChecklistStatus.PENDING
                )
            )
        }
        persistLocked()
        return items.toList()
    }

    @Synchronized
    fun mergePlanGoals(goals: List<String>) {
        if (goals.isEmpty()) return
        // Keep verbatim command clauses when already richer; only populate if single item or empty
        if (items.size <= 1 && goals.size >= 2) {
            items.clear()
            goals.forEachIndexed { idx, goal ->
                items.add(
                    ChecklistItem(
                        index = idx + 1,
                        text = goal.trim(),
                        status = ChecklistStatus.PENDING
                    )
                )
            }
            persistLocked()
        }
    }

    @Synchronized
    fun currentItems(): List<ChecklistItem> = items.toList()

    @Synchronized
    fun activeItem(): ChecklistItem? =
        items.firstOrNull { it.status == ChecklistStatus.RUNNING }
            ?: items.firstOrNull { it.status == ChecklistStatus.PENDING }

    @Synchronized
    fun beginItem(index: Int, beforeSig: String) {
        val pos = items.indexOfFirst { it.index == index }
        if (pos < 0) return
        val cur = items[pos]
        items[pos] = cur.copy(
            status = ChecklistStatus.RUNNING,
            attempts = cur.attempts + 1,
            beforeSig = beforeSig
        )
        persistLocked()
    }

    @Synchronized
    fun markStatus(
        index: Int,
        status: ChecklistStatus,
        afterSig: String = "",
        note: String = "",
        riskyActionKey: String? = null
    ) {
        val pos = items.indexOfFirst { it.index == index }
        if (pos < 0) return
        val cur = items[pos]
        if (!riskyActionKey.isNullOrBlank() && status == ChecklistStatus.VERIFIED) {
            executedRiskyKeys.add(riskyActionKey)
        }
        items[pos] = cur.copy(
            status = status,
            afterSig = afterSig.ifBlank { cur.afterSig },
            note = note.ifBlank { cur.note },
            riskyActionKey = riskyActionKey ?: cur.riskyActionKey
        )
        persistLocked()
    }

    /**
     * Prevents a risky action (SMS send, phone call, delete, uninstall, etc.)
     * from ever firing twice during a task or retry loop.
     */
    @Synchronized
    fun canExecuteRiskyAction(actionKey: String): Boolean {
        val key = actionKey.trim().lowercase()
        if (key.isBlank()) return true
        return key !in executedRiskyKeys
    }

    @Synchronized
    fun recordRiskyActionExecuted(actionKey: String) {
        val key = actionKey.trim().lowercase()
        if (key.isNotBlank()) {
            executedRiskyKeys.add(key)
            persistLocked()
        }
    }

    @Synchronized
    fun markNextPendingVerified(afterSig: String, note: String = "") {
        val next = activeItem() ?: return
        markStatus(next.index, ChecklistStatus.VERIFIED, afterSig = afterSig, note = note)
    }

    @Synchronized
    fun unverifiedItems(): List<ChecklistItem> =
        items.filter { it.status != ChecklistStatus.VERIFIED && it.status != ChecklistStatus.SKIPPED }

    @Synchronized
    fun allVerified(): Boolean =
        items.isNotEmpty() && unverifiedItems().isEmpty()

    @Synchronized
    fun summaryLine(): String {
        if (items.isEmpty()) return ""
        val done = items.count { it.status == ChecklistStatus.VERIFIED }
        val active = activeItem()
        return if (active != null) {
            "Checklist $done/${items.size} • Next #${active.index}: ${active.text.take(40)}"
        } else {
            "Checklist $done/${items.size} ✓"
        }
    }

    @Synchronized
    fun formatForPrompt(): String {
        if (items.isEmpty()) return ""
        return buildString {
            appendLine("MANDATORY CHECKLIST (do not skip any item; verify before finishing):")
            items.forEach { item ->
                val mark = when (item.status) {
                    ChecklistStatus.VERIFIED -> "[x]"
                    ChecklistStatus.RUNNING -> "[~]"
                    ChecklistStatus.FAILED -> "[!]"
                    ChecklistStatus.SKIPPED -> "[-]"
                    ChecklistStatus.PENDING -> "[ ]"
                }
                val extra = buildString {
                    if (item.attempts > 0) append(" (try ${item.attempts})")
                    if (item.note.isNotBlank()) append(" — ${item.note.take(80)}")
                }
                appendLine("$mark ${item.index}. ${item.text}$extra")
            }
            if (executedRiskyKeys.isNotEmpty()) {
                appendLine("Already-executed risky actions (DO NOT repeat): ${executedRiskyKeys.joinToString(", ")}")
            }
        }.trim()
    }

    @Synchronized
    fun clear() {
        items.clear()
        executedRiskyKeys.clear()
        currentTaskCommand = ""
        createdAtMs = 0L
        runCatching { storageFile?.delete() }
    }

    @Synchronized
    fun load(): Boolean {
        val file = storageFile ?: return false
        if (!file.exists()) return false
        return runCatching {
            val obj = JSONObject(file.readText())
            currentTaskCommand = obj.optString("command", "")
            createdAtMs = obj.optLong("createdAtMs", 0L)
            items.clear()
            val arr = obj.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                items.add(
                    ChecklistItem(
                        index = it.optInt("index", i + 1),
                        text = it.optString("text", ""),
                        status = runCatching {
                            ChecklistStatus.valueOf(it.optString("status", "PENDING"))
                        }.getOrDefault(ChecklistStatus.PENDING),
                        attempts = it.optInt("attempts", 0),
                        riskyActionKey = it.optString("riskyActionKey", "").ifBlank { null },
                        beforeSig = it.optString("beforeSig", ""),
                        afterSig = it.optString("afterSig", ""),
                        note = it.optString("note", "")
                    )
                )
            }
            executedRiskyKeys.clear()
            val riskyArr = obj.optJSONArray("executedRiskyKeys") ?: JSONArray()
            for (i in 0 until riskyArr.length()) {
                val key = riskyArr.optString(i, "")
                if (key.isNotBlank()) executedRiskyKeys.add(key)
            }
            true
        }.getOrDefault(false)
    }

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            val obj = JSONObject().apply {
                put("command", currentTaskCommand)
                put("createdAtMs", createdAtMs)
                put("items", JSONArray().apply {
                    items.forEach { item ->
                        put(JSONObject().apply {
                            put("index", item.index)
                            put("text", item.text)
                            put("status", item.status.name)
                            put("attempts", item.attempts)
                            put("riskyActionKey", item.riskyActionKey ?: "")
                            put("beforeSig", item.beforeSig)
                            put("afterSig", item.afterSig)
                            put("note", item.note)
                        })
                    }
                })
                put("executedRiskyKeys", JSONArray().apply {
                    executedRiskyKeys.forEach { put(it) }
                })
            }
            file.parentFile?.mkdirs()
            file.writeText(obj.toString())
        }
    }
}
