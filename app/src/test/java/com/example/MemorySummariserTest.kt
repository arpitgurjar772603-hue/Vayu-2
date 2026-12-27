package com.example

import com.example.data.MemoryContextSnapshot
import com.example.data.MemorySummariser
import com.example.data.MemoryTurn
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySummariserTest {

    @Test
    fun detectsWhenRollingSummaryRefreshIsNeeded() {
        assertFalse(MemorySummariser.needsSummaryRefresh(totalTurns = 5, turnsCovered = 0))
        assertTrue(MemorySummariser.needsSummaryRefresh(totalTurns = 11, turnsCovered = 0))
        assertFalse(MemorySummariser.needsSummaryRefresh(totalTurns = 11, turnsCovered = 8))
    }

    @Test
    fun buildsCompactRollingSummaryRespectingMaxLength() {
        val turns = (1..20).map { i ->
            MemoryTurn(
                command = "Open app $i and send message to Rahul about meeting $i",
                actionTaken = "tap",
                result = "Completed action step number $i successfully",
                succeeded = i % 3 != 0,
                timestampMs = i * 1000L
            )
        }
        val summary = MemorySummariser.buildDeterministicSummary("", turns)
        assertTrue(summary.length <= MemorySummariser.MAX_SUMMARY_CHARS)
        assertTrue(summary.contains("Open app 20"))
    }

    @Test
    fun formatsContextSnapshotForModelSwitching() {
        val snap = MemoryContextSnapshot(
            rollingSummary = "Checked WhatsApp and Gmail",
            facts = listOf("Boss" to "Anil"),
            recentTurns = listOf(MemoryTurn("open calendar", "open_app", "Opened Calendar", true, 1L))
        )
        val prompt = snap.formatForPrompt()
        assertTrue(prompt.contains("Boss: Anil"))
        assertTrue(prompt.contains("Checked WhatsApp and Gmail"))
        assertTrue(prompt.contains("open calendar"))
    }

    @Test
    fun filtersRolling24HourWindowAndSanitizesPrompt() {
        val now = 2_000_000_000L
        val oldTurn = MemoryTurn("old cmd", "tap", "done", true, now - MemorySummariser.DAY_WINDOW_MS - 10_000L)
        val freshTurn = MemoryTurn("email me@test.com", "type", "sent", true, now - 60_000L)
        val kept = MemorySummariser.filterRollingWindow(listOf(oldTurn, freshTurn), nowMs = now)
        assertTrue(kept.size == 1)

        val prompt = MemoryContextSnapshot("", emptyList(), kept).formatForPrompt()
        assertFalse(prompt.contains("me@test.com"))
        assertTrue(prompt.contains("[REDACTED_EMAIL]"))
    }
}
