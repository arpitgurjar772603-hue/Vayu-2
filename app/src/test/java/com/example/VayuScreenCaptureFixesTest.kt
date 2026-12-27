package com.example

import android.graphics.Rect
import com.example.accessibility.ElementBounds
import com.example.accessibility.GridMath
import com.example.accessibility.IndexedElement
import com.example.accessibility.ScreenComparator
import com.example.accessibility.ScreenHistory
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.ScreenSnapshotHelpers
import com.example.accessibility.UiElement
import com.example.core.PiiSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VayuScreenCaptureFixesTest {

    @Test
    fun compactPromptIncludesAll300ElementsInReadingOrder() {
        val unsorted = (0 until 300).map { i ->
            val top = if (i == 0) 2100 else (i / 3) * 18
            val left = if (i == 0) 400 else (2 - (i % 3)) * 300
            UiElement(
                index = i,
                text = "Item $i",
                contentDesc = "",
                viewId = "id/item_$i",
                className = "android.widget.TextView",
                bounds = Rect(left, top, left + 200, top + 16),
                clickable = true,
                editable = false,
                password = false,
                focused = false,
                stableKey = "item_${i}_key"
            )
        }
        val sorted = ScreenSnapshotHelpers.sortElementsReadingOrder(unsorted)
        val snap = ScreenSnapshot(
            packageName = "com.example.shop",
            widthPx = 1080,
            heightPx = 2400,
            elements = sorted,
            isBlockedApp = false,
            treeSignature = 42,
            capturedAtMs = 1000L
        )
        val text = snap.toCompactPromptText()
        // All 300 elements must be present — no 65 or 90 cap
        for (i in 0 until 300) {
            assertTrue("Missing Item $i in prompt text", text.contains("Item $i"))
        }
        // Bottom nav element (top = 2100) must appear AFTER top items
        val firstTopIdx = text.indexOf("Item 2")
        val bottomIdx = text.indexOf("Item 0")
        assertTrue("Expected top-to-bottom order with bottom bar last", firstTopIdx in 0 until bottomIdx)
        // Reassigned sequential indices 0..299
        assertEquals(0, sorted.first().index)
        assertEquals(299, sorted.last().index)
    }

    @Test
    fun emptySnapshotShowsScreenshotOnlyNote() {
        val snap = ScreenSnapshot(
            packageName = "com.example.game",
            widthPx = 1080,
            heightPx = 2400,
            elements = emptyList(),
            isBlockedApp = false,
            treeSignature = 1,
            capturedAtMs = 123L
        )
        assertTrue(snap.toCompactPromptText().contains(ScreenSnapshotHelpers.EMPTY_ELEMENTS_NOTE))
    }

    @Test
    fun stableElementKeySurvivesRowsInsertedAbove() {
        val keyBefore = ScreenSnapshotHelpers.computeStableElementKey(
            viewId = "com.example:id/submit_btn",
            className = "android.widget.Button",
            label = "Continue",
            left = 40,
            top = 500
        )
        val keyAfterInsertAbove = ScreenSnapshotHelpers.computeStableElementKey(
            viewId = "com.example:id/submit_btn",
            className = "android.widget.Button",
            label = "Continue",
            left = 40,
            top = 1320
        )
        assertEquals(keyBefore, keyAfterInsertAbove)
    }

    @Test
    fun stateComparatorDetectsCheckedSelectedEnabledFocusedChanges() {
        val base = IndexedElement(
            index = 0,
            label = "Wi-Fi",
            text = "Wi-Fi",
            contentDesc = "",
            viewId = "id/wifi_switch",
            bounds = ElementBounds(100, 200, 300, 280),
            clickable = true,
            editable = false,
            packageName = "com.android.settings",
            checked = false,
            checkable = true,
            selected = false,
            enabled = true,
            focused = false,
            stableKey = "wifi_switch_wi-fi"
        )
        val checkedRes = ScreenComparator.compareStates(
            "com.android.settings", listOf(base),
            "com.android.settings", listOf(base.copy(checked = true))
        )
        assertTrue(checkedRes.changed)
        assertTrue(checkedRes.summary.contains("turned on"))

        val selectedRes = ScreenComparator.compareStates(
            "com.android.settings", listOf(base),
            "com.android.settings", listOf(base.copy(selected = true))
        )
        assertTrue(selectedRes.changed)
        assertTrue(selectedRes.summary.contains("selected"))

        val disabledRes = ScreenComparator.compareStates(
            "com.android.settings", listOf(base),
            "com.android.settings", listOf(base.copy(enabled = false))
        )
        assertTrue(disabledRes.changed)
        assertTrue(disabledRes.summary.contains("disabled"))

        val focusedRes = ScreenComparator.compareStates(
            "com.android.settings", listOf(base),
            "com.android.settings", listOf(base.copy(focused = true))
        )
        assertTrue(focusedRes.changed)
        assertTrue(focusedRes.summary.contains("focused"))
    }

    @Test
    fun toggleNodeClickDoesNotDoubleTapWhenUnchanged() {
        // Checkable element where ACTION_CLICK returned true must NOT trigger second gesture tap
        assertFalse(ScreenSnapshotHelpers.shouldFallbackToGestureTap(nodeClickReturnedTrue = true, isCheckable = true, screenChanged = false))
        assertFalse(ScreenSnapshotHelpers.shouldFallbackToGestureTap(nodeClickReturnedTrue = true, isCheckable = true, screenChanged = true))
        // Non-checkable element where ACTION_CLICK returned true and nothing changed CAN fall back
        assertTrue(ScreenSnapshotHelpers.shouldFallbackToGestureTap(nodeClickReturnedTrue = true, isCheckable = false, screenChanged = false))
        assertFalse(ScreenSnapshotHelpers.shouldFallbackToGestureTap(nodeClickReturnedTrue = true, isCheckable = false, screenChanged = true))
        // Any element where ACTION_CLICK returned false falls back
        assertTrue(ScreenSnapshotHelpers.shouldFallbackToGestureTap(nodeClickReturnedTrue = false, isCheckable = true, screenChanged = false))
    }

    @Test
    fun staleSnapshotIdIsRejectedWhenTreeSignatureChanged() {
        val current = ScreenSnapshot(
            packageName = "com.example.app",
            widthPx = 1080,
            heightPx = 2400,
            elements = emptyList(),
            isBlockedApp = false,
            treeSignature = 99999,
            capturedAtMs = 5000L
        )
        assertTrue(ScreenSnapshotHelpers.isSnapshotFresh("99999_4000", null, current))
        assertFalse(ScreenSnapshotHelpers.isSnapshotFresh("12345_4000", null, current))
        assertTrue(ScreenSnapshotHelpers.isSnapshotFresh(null, 99999, current))
        assertFalse(ScreenSnapshotHelpers.isSnapshotFresh(null, 12345, current))
        assertTrue(ScreenSnapshotHelpers.isSnapshotFresh(null, null, current))
    }

    @Test
    fun piiSanitizerUsesLuhnAndSeparatesLivePromptMode() {
        val validCard = "4111 1111 1111 1111" // passes Luhn
        val orderNumber = "123456789012345" // fails Luhn
        assertTrue(PiiSanitizer.passesLuhn(validCard))
        assertFalse(PiiSanitizer.passesLuhn(orderNumber))

        val input = "Order $orderNumber card $validCard OTP 482910 phone +91 9876543210 email test@example.com key=AIzaSyDummyKeyValue1234567890"
        val strict = PiiSanitizer.sanitize(input)
        assertTrue(strict.contains(orderNumber))
        assertTrue(strict.contains("[REDACTED_CARD]"))
        assertFalse(strict.contains("482910"))
        assertTrue(strict.contains("[REDACTED_PHONE]"))
        assertTrue(strict.contains("[REDACTED_EMAIL]"))
        assertTrue(strict.contains("[REDACTED_KEY]"))

        val live = PiiSanitizer.sanitizeForLivePrompt(input)
        assertTrue(live.contains(orderNumber))
        assertTrue(live.contains("[REDACTED_CARD]"))
        assertFalse(live.contains("482910"))
        assertTrue(live.contains("+91 9876543210"))
        assertTrue(live.contains("test@example.com"))
        assertTrue(live.contains("[REDACTED_KEY]"))
    }

    @Test
    fun gridDimensionsAndWholeWordVoiceTriggersWorkProperly() {
        assertEquals(2 to 12, GridMath.normalizeGridDimensions(1, 99))
        assertEquals(8 to 2, GridMath.normalizeGridDimensions(20, 1))
        assertEquals(4 to 6, GridMath.normalizeGridDimensions(4, 6))

        // Whole-word checks prevent false match of "on" inside "button"
        assertNull(GridMath.matchesGridVoiceTrigger("grid button"))
        assertNull(GridMath.matchesGridVoiceTrigger("grid option"))
        assertEquals(true, GridMath.matchesGridVoiceTrigger("grid on"))
        assertEquals(true, GridMath.matchesGridVoiceTrigger("ग्रिड दिखाओ"))
        assertEquals(false, GridMath.matchesGridVoiceTrigger("grid off"))
        assertEquals(false, GridMath.matchesGridVoiceTrigger("grid band kar do"))
    }

    @Test
    fun screenHistoryStoresMoreThan60Elements() {
        val history = ScreenHistory(maxEntries = 5)
        val elements = (0 until 150).map { i ->
            IndexedElement(
                index = i,
                label = "Row $i",
                text = "Row $i",
                contentDesc = "",
                viewId = "id/row_$i",
                bounds = ElementBounds(0, i * 20, 500, i * 20 + 18),
                clickable = true,
                editable = false,
                packageName = "com.example.list"
            )
        }
        assertTrue(history.record("com.example.list", elements))
        val saved = history.latest()
        assertNotEquals(null, saved)
        assertEquals(150, saved?.labels?.size)
        assertTrue(saved?.labels?.contains("Row 149") == true)
    }
}
