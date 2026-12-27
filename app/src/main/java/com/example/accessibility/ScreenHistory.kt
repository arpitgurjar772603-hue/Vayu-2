package com.example.accessibility

import com.example.core.PiiSanitizer
import com.example.core.SafetyPolicy
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max

data class ElementBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class IndexedElement(
    val index: Int,
    val label: String,
    val text: String,
    val contentDesc: String,
    val viewId: String,
    val bounds: ElementBounds,
    val clickable: Boolean,
    val editable: Boolean,
    val packageName: String,
    val checked: Boolean = false,
    val checkable: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val stableKey: String = "",
    val windowTitle: String = ""
)

data class CompactScreenEntry(
    val packageName: String,
    val labels: List<String>,
    val bounds: List<ElementBounds>,
    val timestampMs: Long
) {
    fun toCompactSummary(maxLabels: Int = 20): String {
        val sample = labels.filter { it.isNotBlank() }.distinct().take(maxLabels).joinToString(", ")
        return "app=$packageName items=[$sample]"
    }
}

data class ScreenComparisonResult(
    val changed: Boolean,
    val summary: String,
    val addedLabels: List<String> = emptyList(),
    val removedLabels: List<String> = emptyList()
)

sealed class ElementMatchResult {
    data class Exact(val element: IndexedElement) : ElementMatchResult()
    data class Single(val element: IndexedElement, val matchKind: String) : ElementMatchResult()
    data class Multiple(val candidates: List<IndexedElement>) : ElementMatchResult()
    data object NotFound : ElementMatchResult()
}

/**
 * In-memory ring buffer storing the last 10 compact screen readings.
 * Never written to disk and never logged. Automatically skips blocked apps
 * and sanitizes labels with [PiiSanitizer].
 */
class ScreenHistory(private val maxEntries: Int = 10) {

    private val lock = Any()
    private val buffer = ArrayDeque<CompactScreenEntry>(maxEntries)

    fun record(
        packageName: String,
        elements: List<IndexedElement>,
        ownPackageName: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (packageName.isBlank()) return false
        if (SafetyPolicy.isPackageBlocked(packageName, ownPackageName)) return false

        val cleanLabels = mutableListOf<String>()
        val cleanBounds = mutableListOf<ElementBounds>()
        for (el in elements) {
            val raw = el.label.trim()
            if (raw.isEmpty()) continue
            val sanitized = PiiSanitizer.sanitize(raw).take(64)
            cleanLabels.add(sanitized)
            cleanBounds.add(el.bounds)
        }
        val entry = CompactScreenEntry(
            packageName = packageName,
            labels = cleanLabels,
            bounds = cleanBounds,
            timestampMs = timestampMs
        )
        synchronized(lock) {
            // Avoid duplicating identical consecutive snapshots
            val prev = buffer.peekLast()
            if (prev != null && prev.packageName == entry.packageName && prev.labels == entry.labels) {
                return false
            }
            if (buffer.size >= maxEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
        return true
    }

    fun latest(): CompactScreenEntry? = synchronized(lock) { buffer.peekLast() }

    /**
     * stepsBack = 0 returns the most recent screen, 1 returns the previous screen, etc.
     */
    fun readHistory(stepsBack: Int): CompactScreenEntry? = synchronized(lock) {
        if (buffer.isEmpty()) return null
        val list = buffer.toList()
        val idx = (list.size - 1) - stepsBack.coerceAtLeast(0)
        return list.getOrNull(idx)
    }

    fun size(): Int = synchronized(lock) { buffer.size }

    fun snapshotList(): List<CompactScreenEntry> = synchronized(lock) { buffer.toList() }

    fun clear() = synchronized(lock) {
        buffer.clear()
    }
}

/**
 * Compares before/after screen readings to confirm whether an action produced
 * a visible UI change.
 */
object ScreenComparator {
    fun compare(
        beforePackage: String,
        beforeLabels: List<String>,
        afterPackage: String,
        afterLabels: List<String>
    ): ScreenComparisonResult {
        if (beforePackage.isNotBlank() && afterPackage.isNotBlank() && beforePackage != afterPackage) {
            val preview = afterLabels.filter { it.isNotBlank() }.distinct().take(6).joinToString(", ")
            val detail = if (preview.isNotBlank()) " ($preview)" else ""
            return ScreenComparisonResult(
                changed = true,
                summary = "changed: switched from $beforePackage to $afterPackage$detail"
            )
        }

        val beforeSet = beforeLabels.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val afterSet = afterLabels.map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        val added = (afterSet - beforeSet).take(6)
        val removed = (beforeSet - afterSet).take(6)
        val labelCountChanged = abs(beforeLabels.size - afterLabels.size) >= 2

        if (added.isEmpty() && removed.isEmpty() && !labelCountChanged) {
            return ScreenComparisonResult(
                changed = false,
                summary = "no visible change"
            )
        }

        val parts = mutableListOf<String>()
        if (added.isNotEmpty()) parts.add("appeared: ${added.joinToString(", ")}")
        if (removed.isNotEmpty()) parts.add("gone: ${removed.joinToString(", ")}")
        if (parts.isEmpty() && labelCountChanged) {
            parts.add("element count ${beforeLabels.size} -> ${afterLabels.size}")
        }
        return ScreenComparisonResult(
            changed = true,
            summary = "changed: ${parts.joinToString("; ")}",
            addedLabels = added,
            removedLabels = removed
        )
    }

    /**
     * State-aware comparison that detects package changes, label changes, AND
     * state transitions on matching elements (checked, selected, enabled, focused).
     */
    fun compareStates(
        beforePackage: String,
        beforeElements: List<IndexedElement>,
        afterPackage: String,
        afterElements: List<IndexedElement>
    ): ScreenComparisonResult {
        val labelResult = compare(
            beforePackage = beforePackage,
            beforeLabels = beforeElements.map { it.label },
            afterPackage = afterPackage,
            afterLabels = afterElements.map { it.label }
        )
        if (beforePackage.isNotBlank() && afterPackage.isNotBlank() && beforePackage != afterPackage) {
            return labelResult
        }

        val stateChanges = mutableListOf<String>()
        val beforeByKey = linkedMapOf<String, IndexedElement>()
        for (el in beforeElements) {
            val k = stateMatchKey(el)
            if (k.isNotEmpty() && !beforeByKey.containsKey(k)) beforeByKey[k] = el
        }
        val seenKeys = mutableSetOf<String>()
        for (after in afterElements) {
            val k = stateMatchKey(after)
            if (k.isEmpty() || !seenKeys.add(k)) continue
            val before = beforeByKey[k] ?: continue
            val name = after.label.ifBlank { before.label }.take(32)
            if (before.checked != after.checked) {
                stateChanges.add("'$name' ${if (after.checked) "turned on" else "turned off"}")
            }
            if (before.selected != after.selected) {
                stateChanges.add("'$name' ${if (after.selected) "selected" else "unselected"}")
            }
            if (before.enabled != after.enabled) {
                stateChanges.add("'$name' ${if (after.enabled) "enabled" else "disabled"}")
            }
            if (before.focused != after.focused && after.focused) {
                stateChanges.add("'$name' focused")
            }
        }

        if (stateChanges.isEmpty()) return labelResult

        val stateDesc = stateChanges.take(6).joinToString(", ")
        return if (labelResult.changed) {
            labelResult.copy(summary = "${labelResult.summary}; state: $stateDesc")
        } else {
            ScreenComparisonResult(
                changed = true,
                summary = "state changed: $stateDesc"
            )
        }
    }

    private fun stateMatchKey(el: IndexedElement): String {
        if (el.stableKey.isNotBlank()) return el.stableKey
        val labelNorm = el.label.trim().lowercase()
        val id = el.viewId.substringAfterLast('/').trim().lowercase()
        return if (id.isNotEmpty() || labelNorm.isNotEmpty()) "$id|$labelNorm" else ""
    }
}

/**
 * Exact -> contains -> fuzzy matcher for accessibility element labels
 * supporting English, Hindi, and Hinglish synonyms. Returns candidates
 * instead of guessing when multiple distinct elements match equally well.
 */
object ElementMatcher {

    private val synonyms: List<Set<String>> = listOf(
        setOf("search", "khoj", "khojo", "dhoondho", "find"),
        setOf("send", "bhej", "bhejo", "submit"),
        setOf("back", "peeche", "piche", "wapas"),
        setOf("home", "ghar"),
        setOf("call", "phone", "dial", "milao"),
        setOf("message", "msg", "sandesh", "chat"),
        setOf("settings", "setting", "seting"),
        setOf("close", "band", "cancel", "radd"),
        setOf("ok", "okay", "theek", "thik", "haan", "yes", "allow", "agree"),
        setOf("no", "nahi", "deny", "decline"),
        setOf("delete", "remove", "hatao", "mita", "mitao"),
        setOf("save", "rakho", "mehfooz"),
        setOf("next", "aage", "agla"),
        setOf("play", "chalao", "start", "shuru"),
        setOf("pause", "roko", "ruko"),
        setOf("share", "banto"),
        setOf("open", "kholo", "khol"),
        setOf("camera", "cam", "photo", "tasveer"),
        setOf("notifications", "notification", "soochana")
    )

    private fun normalize(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun expandQueryTerms(queryNorm: String): Set<String> {
        val terms = mutableSetOf(queryNorm)
        for (group in synonyms) {
            if (group.any { it == queryNorm || queryNorm.contains(it) }) {
                terms.addAll(group)
            }
        }
        return terms
    }

    fun findMatch(query: String, elements: List<IndexedElement>): ElementMatchResult {
        val qNorm = normalize(query)
        if (qNorm.isBlank() || elements.isEmpty()) return ElementMatchResult.NotFound

        // 1. Exact match on text, contentDesc, or label
        val exact = elements.filter { el ->
            normalize(el.text) == qNorm ||
                normalize(el.contentDesc) == qNorm ||
                normalize(el.label) == qNorm
        }.distinctBy { "${it.label}|${it.bounds.centerX}|${it.bounds.centerY}" }

        if (exact.size == 1) return ElementMatchResult.Exact(exact.first())
        if (exact.size > 1) {
            val clickableExact = exact.filter { it.clickable }
            return if (clickableExact.size == 1) {
                ElementMatchResult.Exact(clickableExact.first())
            } else {
                ElementMatchResult.Multiple(exact.take(6))
            }
        }

        // 2. Contains match (direct + synonym terms)
        val expanded = expandQueryTerms(qNorm)
        val contains = elements.filter { el ->
            val t = normalize(el.text)
            val d = normalize(el.contentDesc)
            val l = normalize(el.label)
            val v = normalize(el.viewId.substringAfterLast('/'))
            expanded.any { term ->
                term.length >= 2 && (t.contains(term) || d.contains(term) || l.contains(term) || v == term)
            }
        }.distinctBy { "${it.label}|${it.bounds.centerX}|${it.bounds.centerY}" }

        if (contains.size == 1) return ElementMatchResult.Single(contains.first(), "contains")
        if (contains.size > 1) {
            // Prefer exact direct-query contains over synonym-only matches
            val directOnly = contains.filter { el ->
                normalize(el.text).contains(qNorm) ||
                    normalize(el.contentDesc).contains(qNorm) ||
                    normalize(el.label).contains(qNorm)
            }
            val pool = if (directOnly.isNotEmpty()) directOnly else contains
            if (pool.size == 1) return ElementMatchResult.Single(pool.first(), "contains")
            val clickableOnly = pool.filter { it.clickable }
            if (clickableOnly.size == 1) return ElementMatchResult.Single(clickableOnly.first(), "contains")
            // Check if one is clearly shorter/tighter than all others
            val sortedByLen = pool.sortedBy { normalize(it.label).length }
            val shortest = sortedByLen.first()
            if (normalize(shortest.label).length <= qNorm.length + 2 &&
                normalize(sortedByLen[1].label).length >= normalize(shortest.label).length + 6
            ) {
                return ElementMatchResult.Single(shortest, "contains")
            }
            return ElementMatchResult.Multiple(pool.take(6))
        }

        // 3. Fuzzy match (Levenshtein similarity >= 0.65)
        val scored = elements.mapNotNull { el ->
            val labelNorm = normalize(el.label)
            if (labelNorm.isBlank()) return@mapNotNull null
            val sim = max(
                similarity(qNorm, labelNorm),
                labelNorm.split(" ").maxOfOrNull { word -> similarity(qNorm, word) } ?: 0.0
            )
            if (sim >= 0.65) el to sim else null
        }.sortedByDescending { it.second }
            .distinctBy { "${it.first.label}|${it.first.bounds.centerX}|${it.first.bounds.centerY}" }

        if (scored.isEmpty()) return ElementMatchResult.NotFound
        val topScore = scored.first().second
        val close = scored.filter { topScore - it.second <= 0.08 }.map { it.first }
        return if (close.size == 1) {
            ElementMatchResult.Single(close.first(), "fuzzy")
        } else {
            ElementMatchResult.Multiple(close.take(6))
        }
    }

    internal fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        val dist = levenshtein(a, b)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            System.arraycopy(curr, 0, prev, 0, n + 1)
        }
        return prev[n]
    }
}
