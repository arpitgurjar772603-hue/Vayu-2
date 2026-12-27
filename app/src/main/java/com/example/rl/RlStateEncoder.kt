package com.example.rl

import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.UiElement
import com.example.core.PiiSanitizer
import kotlin.math.abs

/**
 * Encodes Android screens, goals, and actions into compact, PII-safe, generalizable
 * RL state/action keys with whole-token intent classification and goal templates.
 */
object RlStateEncoder {

    private val WORD_REGEX = Regex("[a-z0-9\\u0900-\\u097F]+")
    private val STOP_WORDS = setOf(
        "the", "a", "an", "to", "in", "on", "of", "for", "and", "or", "kar", "karo", "do", "de",
        "please", "plz", "me", "my", "mera", "meri", "ye", "wo", "is", "se", "ko", "par", "hai"
    )

    private val SAFE_EXPLORATION_ACTIONS = setOf(
        "scroll_down", "scroll_up", "scroll_left", "scroll_right",
        "back", "wait"
    )

    private val UNSAFE_EXPLORATION_KEYWORDS = listOf(
        "pay", "buy", "checkout", "confirm", "order", "delete", "remove", "uninstall",
        "reset", "factory", "send", "transfer", "upi", "otp", "pin", "password", "card", "cvv",
        "call", "block", "report", "format", "wipe", "allow", "permission"
    )

    fun encodeState(
        snapshot: ScreenSnapshot,
        goal: String,
        keyboardOpen: Boolean,
        consecutiveStuck: Int,
        appVersion: String = "",
        geminiIntentHint: String? = null,
        lastFailed: Boolean = false
    ): RlState {
        val pkg = PiiSanitizer.sanitize(snapshot.packageName.trim().lowercase()).ifBlank { "unknown" }.take(64)
        val intent = classifyGoalIntent(goal, geminiIntentHint)
        val screenType = classifyScreenType(snapshot)
        val stuckBucket = when {
            consecutiveStuck <= 0 -> "s0"
            consecutiveStuck == 1 -> "s1"
            consecutiveStuck == 2 -> "s2"
            else -> "s3+"
        }
        val sizeBucket = elementCountBucket(snapshot.elements.size)
        val fp = abs(snapshot.treeSignature).toString(16).take(8)
        return RlState(
            packageName = pkg,
            goalIntent = intent,
            screenType = screenType,
            keyboardOpen = keyboardOpen,
            stuckBucket = stuckBucket,
            elementCountBucket = sizeBucket,
            screenFingerprint = fp,
            appVersion = PiiSanitizer.sanitize(appVersion).take(24),
            goalTemplate = classifyGoalTemplate(goal, intent, pkg),
            lastFailed = lastFailed,
            coarseLayoutHash = computeCoarseLayoutHash(snapshot)
        )
    }

    fun encodeLiveState(
        packageName: String,
        elementCount: Int,
        editableCount: Int,
        checkableCount: Int,
        keyboardOpen: Boolean,
        treeSignature: Int,
        goalHint: String = "live_control",
        appVersion: String = "",
        lastFailed: Boolean = false
    ): RlState {
        val pkg = PiiSanitizer.sanitize(packageName.trim().lowercase()).ifBlank { "unknown" }.take(64)
        val screenType = when {
            elementCount == 0 -> "empty"
            editableCount > 0 && keyboardOpen -> "typing_form"
            editableCount > 0 -> "form"
            checkableCount >= 2 -> "settings_toggles"
            elementCount >= 35 -> "dense_list"
            else -> "general_ui"
        }
        val intent = classifyGoalIntent(goalHint)
        return RlState(
            packageName = pkg,
            goalIntent = intent,
            screenType = screenType,
            keyboardOpen = keyboardOpen,
            stuckBucket = "s0",
            elementCountBucket = elementCountBucket(elementCount),
            screenFingerprint = abs(treeSignature).toString(16).take(8),
            appVersion = PiiSanitizer.sanitize(appVersion).take(24),
            goalTemplate = classifyGoalTemplate(goalHint, intent, pkg),
            lastFailed = lastFailed
        )
    }

    /**
     * Whole-token intent classifier with clear priority order (fixes substring bugs:
     * "open settings" -> settings, "feedback" != back, "restart" != start, Hindi "band" disambiguated).
     */
    fun classifyGoalIntent(rawGoal: String, geminiFallback: String? = null): String {
        val clean = PiiSanitizer.sanitize(rawGoal).lowercase()
        val tokens = WORD_REGEX.findAll(clean).map { it.value }.toSet()

        fun hasAny(vararg words: String): Boolean = words.any { it in tokens }
        fun hasPhrase(vararg phrases: String): Boolean = phrases.any { p ->
            val pTokens = p.split(" ")
            if (pTokens.size == 1) pTokens[0] in tokens
            else clean.contains(Regex("\\b${Regex.escape(p)}\\b"))
        }

        // Priority 1: Explicit settings / toggles (so "open settings" -> settings, not open_app; "wifi band" -> toggle, not navigate)
        if (hasAny("wifi", "bluetooth", "hotspot", "airplane", "flashlight", "torch", "dnd", "toggle", "enable", "disable") ||
            hasPhrase("turn on", "turn off", "on kar", "off kar", "chalu kar") ||
            (hasAny("band") && hasAny("wifi", "bluetooth", "hotspot", "torch", "flashlight", "light", "data", "net", "alarm", "music", "song"))
        ) return "toggle"

        if (hasAny("settings", "setting", "volume", "brightness", "slider", "alarm", "timer", "notification", "display")) {
            return "settings"
        }

        // Priority 2: Search
        if (hasAny("search", "find", "khoj", "khojo", "dhoondh", "dhoondo", "lookup")) return "search"

        // Priority 3: Messaging
        if (hasAny("message", "msg", "send", "reply", "chat", "whatsapp", "sms", "bhej", "bhejo")) return "message"

        // Priority 4: Call
        if (hasAny("call", "dial", "milao")) return "call"

        // Priority 5: Media
        if (hasAny("play", "pause", "music", "song", "video", "youtube", "chalao", "roko", "gaana")) return "media"

        // Priority 6: Share / clipboard
        if (hasAny("share", "copy", "paste", "clipboard")) return "share"

        // Priority 7: Scroll
        if (hasAny("scroll", "swipe", "fling", "neeche", "upar")) return "scroll"

        // Priority 8: Navigation / close ("band" without toggle noun -> close)
        if (hasAny("back", "home", "close", "wapas", "exit") || hasPhrase("band kar", "band karo")) return "navigate"

        // Priority 9: Open app (only when not already matched by settings/search/etc.)
        if (hasAny("open", "launch", "start", "kholo", "khol")) return "open_app"

        val fallback = geminiFallback?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_]+"), "_").orEmpty()
        if (fallback.isNotBlank() && fallback.length <= 24) return fallback
        return "general"
    }

    /**
     * Groups goals into reusable templates for cross-task transfer (e.g. `message+app`, `toggle+setting`).
     */
    fun classifyGoalTemplate(rawGoal: String, intent: String, packageName: String): String {
        val pkgFamily = when {
            packageName.contains("whatsapp") || packageName.contains("telegram") || packageName.contains("messaging") || packageName.contains("sms") -> "chat_app"
            packageName.contains("settings") -> "settings_app"
            packageName.contains("youtube") || packageName.contains("spotify") || packageName.contains("music") -> "media_app"
            packageName.contains("chrome") || packageName.contains("browser") -> "browser_app"
            packageName.contains("maps") -> "maps_app"
            else -> "app"
        }
        return "$intent+$pkgFamily"
    }

    fun classifyScreenType(snapshot: ScreenSnapshot): String {
        val count = snapshot.elements.size
        if (count == 0) return "empty"
        val editables = snapshot.elements.count { it.editable }
        val checkables = snapshot.elements.count { it.checkable }
        val dialogs = snapshot.elements.count { it.windowLabel.isNotBlank() }
        val labelTokens = snapshot.elements
            .flatMap { WORD_REGEX.findAll(it.label.lowercase()).map { m -> m.value } }
            .toSet()
        return when {
            "allow" in labelTokens && ("deny" in labelTokens || "dont" in labelTokens) -> "permission_prompt"
            dialogs > 0 && count <= 25 -> "dialog"
            editables > 0 && snapshot.elements.any { it.focused && it.editable } -> "typing_form"
            editables > 0 -> "form"
            checkables >= 2 -> "settings_toggles"
            count >= 40 -> "dense_list"
            count <= 10 -> "sparse_ui"
            else -> "general_ui"
        }
    }

    fun elementCountBucket(count: Int): String = when {
        count <= 15 -> "small"
        count <= 60 -> "medium"
        count <= 200 -> "large"
        else -> "huge"
    }

    /**
     * Coarse screen region (`top`, `mid`, `bottom`, `left`, `right`).
     */
    fun regionBucket(xNorm: Float?, yNorm: Float?): String {
        if (xNorm == null && yNorm == null) return "mid"
        val y = yNorm ?: 0.5f
        val x = xNorm ?: 0.5f
        val v = when {
            y < 0.25f -> "top"
            y > 0.78f -> "bot"
            else -> "mid"
        }
        val h = when {
            x < 0.30f -> "L"
            x > 0.70f -> "R"
            else -> ""
        }
        return "$v$h"
    }

    fun inferElementRole(el: UiElement?): String {
        if (el == null) return "any"
        val cls = el.className.lowercase()
        return when {
            el.editable || cls.contains("edittext") -> "input"
            el.checkable || cls.contains("switch") || cls.contains("checkbox") -> "toggle"
            cls.contains("button") || cls.contains("imagebutton") -> "btn"
            cls.contains("imageview") -> "img"
            cls.contains("seekbar") || cls.contains("slider") -> "slider"
            cls.contains("recyclerview") || cls.contains("listview") || cls.contains("scrollview") -> "list"
            el.clickable -> "click"
            else -> "text"
        }
    }

    /**
     * Extracts a single safe, normalized UI token (e.g. `search`, `save`, `next`, `send`)
     * while rejecting emails, phone numbers, digits-only strings, and personal text.
     */
    fun safeLabelToken(rawLabel: String?, viewId: String? = null): String {
        val candidate = viewId?.substringAfterLast("/")?.takeIf { it.isNotBlank() }
            ?: rawLabel.orEmpty()
        val sanitized = PiiSanitizer.sanitize(candidate).lowercase()
        if (sanitized.contains("[redacted") || sanitized.contains("@")) return ""
        val firstToken = WORD_REGEX.findAll(sanitized)
            .map { it.value }
            .firstOrNull { tok ->
                tok.length in 2..14 &&
                    tok !in STOP_WORDS &&
                    !tok.all { it.isDigit() }
            }
            .orEmpty()
        return firstToken
    }

    /**
     * Normalizes an action into a richer, sanitized descriptor key:
     * e.g. `tap|btn|search|top`, `scroll_down`, `toggle|toggle|wifi|mid`.
     */
    fun normalizeActionKey(
        actionName: String,
        direction: String? = null,
        element: UiElement? = null,
        targetLabel: String? = null,
        xNorm: Float? = null,
        yNorm: Float? = null
    ): String {
        val a = actionName.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_")
        val d = direction?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_]+"), "_").orEmpty()
        return when (a) {
            "scroll", "swipe", "fling", "two_finger_scroll", "three_finger_swipe" ->
                if (d.isNotBlank()) "${a}_$d" else a
            "tap", "tap_text", "double_tap", "long_press" -> {
                val role = inferElementRole(element)
                val tok = safeLabelToken(targetLabel ?: element?.label, element?.viewId)
                val reg = regionBucket(xNorm, yNorm)
                if (element == null && tok.isBlank() && xNorm == null && yNorm == null) {
                    a
                } else {
                    RlActionDescriptor(a, role, tok, reg).key
                }
            }
            else -> a.ifBlank { "unknown" }
        }
    }

    /**
     * Strict safety gate for epsilon-greedy exploration: ONLY low-risk actions allowed.
     */
    fun isSafeExplorationAction(actionKey: String, screenType: String = ""): Boolean {
        if (screenType in setOf("permission_prompt", "payment", "login", "captcha")) return false
        val base = actionKey.substringBefore("|").lowercase()
        if (base !in SAFE_EXPLORATION_ACTIONS) return false
        if (UNSAFE_EXPLORATION_KEYWORDS.any { actionKey.lowercase().contains(it) }) return false
        return true
    }

    /**
     * Deterministic safe feature hashing into [0, bucketCount) for linear Q approximation.
     */
    fun extractFeatureIndices(state: RlState, actionKey: String, bucketCount: Int = 256): IntArray {
        val tokens = mutableListOf(
            "pkg:${state.packageName}",
            "scr:${state.screenType}",
            "kb:${if (state.keyboardOpen) 1 else 0}",
            "stk:${state.stuckBucket}",
            "tpl:${state.goalTemplate}",
            "act:${actionKey.substringBefore('|')}",
            "pair:${state.screenType}|${actionKey.substringBefore('|')}",
            "p_act:${state.packageName}|${actionKey.substringBefore('|')}"
        )
        val parts = actionKey.split("|")
        if (parts.size >= 2) tokens.add("role:${parts[1]}")
        if (parts.size >= 3 && parts[2].isNotBlank()) tokens.add("tok:${parts[2]}")
        if (parts.size >= 4) tokens.add("reg:${parts[3]}")
        return tokens.map { t -> (t.hashCode() and 0x7FFFFFFF) % bucketCount }.distinct().toIntArray()
    }

    /**
     * Coarse layout hash (top/mid/bot element counts & control roles) used ONLY as a tie-breaker
     * inside getRecommendationsLocked — NEVER added to RlState.key so the Q-table does not fragment.
     */
    fun computeCoarseLayoutHash(snapshot: ScreenSnapshot): String {
        val els = snapshot.elements
        if (els.isEmpty()) return "e0"
        val maxY = els.maxOfOrNull { it.bounds.bottom }?.coerceAtLeast(1) ?: 1000
        var top = 0; var mid = 0; var bot = 0
        for (el in els) {
            val ny = el.bounds.centerY().toFloat() / maxY.toFloat()
            when {
                ny < 0.25f -> top++
                ny > 0.78f -> bot++
                else -> mid++
            }
        }
        val edit = els.count { it.editable }.coerceAtMost(3)
        val chk = els.count { it.checkable }.coerceAtMost(3)
        return "t${top / 3}m${mid / 5}b${bot / 3}e${edit}c$chk"
    }

    /**
     * Guesses a likely target screenType from goal intent so WorldModelAndPlanner.planPath
     * can surface a LEARNED PATH hint in prompts.
     */
    fun inferTargetScreenType(goalIntent: String): String? = when (goalIntent.trim().lowercase()) {
        "search", "message" -> "typing_form"
        "settings", "toggle" -> "settings_toggles"
        "media", "scroll" -> "dense_list"
        "call" -> "form"
        else -> null
    }
}
