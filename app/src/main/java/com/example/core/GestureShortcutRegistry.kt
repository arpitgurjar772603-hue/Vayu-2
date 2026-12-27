package com.example.core

/**
 * Problem 15 + 22 + 24: Instant EN/HI/Hinglish gesture & voice shortcuts.
 * Kept in a dedicated registry so InstantCommandRegistry preserves its exact 148-command invariant.
 */
sealed class GestureShortcutMatch {
    data class Scroll(val direction: String, val distance: String = "medium") : GestureShortcutMatch()
    data class ScrollToTop(val unused: Boolean = true) : GestureShortcutMatch()
    data class ScrollToBottom(val unused: Boolean = true) : GestureShortcutMatch()
    data class Zoom(val zoomIn: Boolean, val scale: Float = 1.0f) : GestureShortcutMatch()
    data class DoubleTapCenter(val unused: Boolean = true) : GestureShortcutMatch()
    data class LongPressCenter(val unused: Boolean = true) : GestureShortcutMatch()
    data class Swipe(val direction: String, val distance: String = "medium") : GestureShortcutMatch()
    data class Fling(val direction: String) : GestureShortcutMatch()
    data class EdgeSwipe(val edge: String) : GestureShortcutMatch()
    data class ScaleLast(val factor: Float) : GestureShortcutMatch()
    data class UndoLast(val unused: Boolean = true) : GestureShortcutMatch()
    data class ChangeVoice(val query: String) : GestureShortcutMatch()
    data class RepeatLast(val unused: Boolean = true) : GestureShortcutMatch()
    data class WhatDidISay(val unused: Boolean = true) : GestureShortcutMatch()
}

object GestureShortcutRegistry {

    fun match(rawCommand: String): GestureShortcutMatch? {
        val c = rawCommand.trim().lowercase().replace(Regex("\\s+"), " ")
        if (c.isBlank()) return null

        // Voice history & repeat (Problem 22)
        if (c in setOf("repeat last", "phir se karo", "wahi dobara", "dobara karo", "phir se", "repeat")) {
            return GestureShortcutMatch.RepeatLast()
        }
        if (c.contains("what did i say") || c.contains("pichli baar kya bola") || c.contains("last command kya") || c == "pichla command") {
            return GestureShortcutMatch.WhatDidISay()
        }

        // Change voice (Problem 24)
        val changeVoiceMatch = Regex("^(?:change voice(?: to)?|switch voice(?: to)?|awaaz badlo(?: to)?|voice badlo(?: to)?)\\s+(.+)$").find(c)
        if (changeVoiceMatch != null) {
            return GestureShortcutMatch.ChangeVoice(changeVoiceMatch.groupValues[1].trim())
        }
        if (c.contains("ladki ki awaaz") || c.contains("female voice") || c.contains("mahila awaaz")) {
            return GestureShortcutMatch.ChangeVoice("female")
        }
        if (c.contains("ladke ki awaaz") || c.contains("male voice") || c.contains("purush awaaz")) {
            return GestureShortcutMatch.ChangeVoice("male")
        }

        // Scale last & undo last (Problem 4)
        if (c in setOf("aur bada", "make it bigger", "double karo", "do guna", "thoda aur", "bigger", "more")) {
            return GestureShortcutMatch.ScaleLast(1.6f)
        }
        if (c in setOf("aur chhota", "make it smaller", "aadha karo", "half", "smaller", "less")) {
            return GestureShortcutMatch.ScaleLast(0.55f)
        }
        if (c in setOf("undo last", "undo gesture", "wapas karo", "piche karo")) {
            return GestureShortcutMatch.UndoLast()
        }

        // Top / bottom
        if (c in setOf("scroll to top", "top pe jao", "sabse upar", "upar jao top", "go to top")) {
            return GestureShortcutMatch.ScrollToTop()
        }
        if (c in setOf("scroll to bottom", "bottom pe jao", "sabse neeche", "sabse niche", "go to bottom")) {
            return GestureShortcutMatch.ScrollToBottom()
        }

        // Zoom
        if (c in setOf("zoom in", "bada karo", "pass lao", "enlarge")) {
            return GestureShortcutMatch.Zoom(zoomIn = true)
        }
        if (c in setOf("zoom out", "chhota karo", "door karo", "shrink")) {
            return GestureShortcutMatch.Zoom(zoomIn = false)
        }

        // Double tap & long press center
        if (c in setOf("double tap", "double tap center", "do baar tap", "beech mein double tap")) {
            return GestureShortcutMatch.DoubleTapCenter()
        }
        if (c in setOf("long press", "long press center", "daba ke rakho", "beech mein daba ke rakho")) {
            return GestureShortcutMatch.LongPressCenter()
        }

        // Edge swipe
        if (c in setOf("edge swipe back", "edge se back", "left edge swipe", "kinare se back")) {
            return GestureShortcutMatch.EdgeSwipe("left")
        }
        if (c in setOf("right edge swipe", "dayein kinare se swipe")) {
            return GestureShortcutMatch.EdgeSwipe("right")
        }

        // Fling
        if (c in setOf("fling down", "tez neeche", "fast scroll down", "jhatke se neeche")) {
            return GestureShortcutMatch.Fling("down")
        }
        if (c in setOf("fling up", "tez upar", "fast scroll up", "jhatke se upar")) {
            return GestureShortcutMatch.Fling("up")
        }

        // Swipe shortcuts
        if (c in setOf("swipe left", "bayan swipe", "baayein swipe", "left swipe")) {
            return GestureShortcutMatch.Swipe("left")
        }
        if (c in setOf("swipe right", "dayan swipe", "daayein swipe", "right swipe")) {
            return GestureShortcutMatch.Swipe("right")
        }
        if (c in setOf("swipe up", "upar swipe", "up swipe")) {
            return GestureShortcutMatch.Swipe("up")
        }
        if (c in setOf("swipe down", "neeche swipe", "niche swipe", "down swipe")) {
            return GestureShortcutMatch.Swipe("down")
        }

        // Scroll shortcuts (supports tiny/small/full Hinglish)
        if (c in setOf("scroll down", "neeche scroll", "niche scroll", "thoda neeche", "thoda niche", "neeche jao", "niche jao")) {
            val dist = if (c.contains("thoda")) "small" else "medium"
            return GestureShortcutMatch.Scroll("down", dist)
        }
        if (c in setOf("scroll up", "upar scroll", "thoda upar", "upar jao")) {
            val dist = if (c.contains("thoda")) "small" else "medium"
            return GestureShortcutMatch.Scroll("up", dist)
        }
        if (c in setOf("poora neeche", "full scroll down", "poora niche")) {
            return GestureShortcutMatch.Scroll("down", "full")
        }
        if (c in setOf("poora upar", "full scroll up")) {
            return GestureShortcutMatch.Scroll("up", "full")
        }

        return null
    }
}
