package com.example

import com.example.accessibility.GridMath
import com.example.accessibility.RollingStepHistory
import com.example.accessibility.SnapCandidate
import com.example.accessibility.SpokenMessageDebouncer
import com.example.accessibility.StepHistoryEntry
import com.example.ai.ActionParseResult
import com.example.ai.ActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VayuTouchVerifyLoopTest {

    @Test
    fun convertNormalized_tallScreenWithCutout_0_05_1() {
        val dispW = 1080
        val dispH = 2400
        val cutoutTop = 100
        val cutoutBottom = 48

        val topEdge = GridMath.convertNormalizedToDisplayPx(
            normX = 0.0f, normY = 0.0f,
            captureWidth = dispW, captureHeight = dispH,
            displayWidth = dispW, displayHeight = dispH,
            cutoutTop = cutoutTop, cutoutBottom = cutoutBottom
        )
        assertEquals(1f, topEdge.pixelX, 0.5f)
        assertEquals(100f, topEdge.pixelY, 0.5f)
        assertTrue(topEdge.clampedEdge)

        val center = GridMath.convertNormalizedToDisplayPx(
            normX = 0.5f, normY = 0.5f,
            captureWidth = dispW, captureHeight = dispH,
            displayWidth = dispW, displayHeight = dispH,
            cutoutTop = cutoutTop, cutoutBottom = cutoutBottom
        )
        assertEquals(540f, center.pixelX, 0.5f)
        assertEquals(1200f, center.pixelY, 0.5f)
        assertFalse(center.clampedEdge)
        assertEquals(0f, center.aspectRatioDiff, 0.0001f)

        val bottomEdge = GridMath.convertNormalizedToDisplayPx(
            normX = 1.0f, normY = 1.0f,
            captureWidth = dispW, captureHeight = dispH,
            displayWidth = dispW, displayHeight = dispH,
            cutoutTop = cutoutTop, cutoutBottom = cutoutBottom
        )
        assertEquals(1078f, bottomEdge.pixelX, 0.5f)
        assertEquals((2400 - 1 - 48).toFloat(), bottomEdge.pixelY, 0.5f)
        assertTrue(bottomEdge.clampedEdge)
    }

    @Test
    fun convertNormalized_mismatchedAspectRatio_usesExplicitScale() {
        val res = GridMath.convertNormalizedToDisplayPx(
            normX = 0.5f, normY = 0.75f,
            captureWidth = 1080, captureHeight = 2160,
            displayWidth = 1080, displayHeight = 2400
        )
        assertTrue(res.aspectRatioDiff > 0.04f)
        assertEquals(1.0f, res.scaleX, 0.001f)
        assertEquals(2400f / 2160f, res.scaleY, 0.001f)
        assertEquals(540f, res.pixelX, 0.5f)
        assertEquals(1800f, res.pixelY, 0.5f)
    }

    @Test
    fun convertNormalized_clampsToInteriorPixels() {
        val low = GridMath.convertNormalizedToDisplayPx(-0.5f, -0.2f, 1080, 2400, 1080, 2400)
        assertEquals(1f, low.pixelX, 0.01f)
        assertEquals(1f, low.pixelY, 0.01f)

        val high = GridMath.convertNormalizedToDisplayPx(1.5f, 1.3f, 1080, 2400, 1080, 2400)
        assertEquals(1078f, high.pixelX, 0.01f)
        assertEquals(2398f, high.pixelY, 0.01f)
    }

    @Test
    fun resolveSwipePixels_edgeToEdgeVsSafeMargin() {
        val safe = GridMath.resolveSwipePixels(
            startNormX = 0f, startNormY = 0f,
            endNormX = 1f, endNormY = 1f,
            displayWidth = 1080, displayHeight = 2400,
            edgeToEdge = false, safeMarginPx = 66f
        )
        assertEquals(66f, safe.startX, 0.5f)
        assertEquals(66f, safe.startY, 0.5f)
        assertEquals(1080f - 1f - 66f, safe.endX, 0.5f)
        assertEquals(2400f - 1f - 66f, safe.endY, 0.5f)

        val edge = GridMath.resolveSwipePixels(
            startNormX = 0f, startNormY = 0f,
            endNormX = 1f, endNormY = 1f,
            displayWidth = 1080, displayHeight = 2400,
            edgeToEdge = true, safeMarginPx = 66f
        )
        assertEquals(1f, edge.startX, 0.5f)
        assertEquals(1f, edge.startY, 0.5f)
        assertEquals(1078f, edge.endX, 0.5f)
        assertEquals(2398f, edge.endY, 0.5f)
    }

    @Test
    fun selectSnapTarget_respectsInsideNestedAndSingle8dpRule() {
        val outer = SnapCandidate(0, "Container", 100, 100, 500, 500, clickable = true, editable = false)
        val inner = SnapCandidate(1, "Send", 200, 200, 300, 300, clickable = true, editable = false)
        val far = SnapCandidate(2, "Other", 800, 800, 950, 950, clickable = true, editable = false)

        // Inside nested bounds: keep exact point, pick smallest containing candidate
        val inside = GridMath.selectSnapTarget(230f, 240f, listOf(outer, inner, far), singleRadiusPx = 24f)
        assertTrue(inside.insideBounds)
        assertFalse(inside.snappedToCenter)
        assertEquals("Send", inside.candidate?.label)
        assertEquals(230f, inside.finalX, 0.01f)
        assertEquals(240f, inside.finalY, 0.01f)

        // Outside all bounds, exactly 1 within 8dp (24px): snap to center
        val singleNear = GridMath.selectSnapTarget(190f, 250f, listOf(inner, far), singleRadiusPx = 24f)
        assertFalse(singleNear.insideBounds)
        assertTrue(singleNear.snappedToCenter)
        assertEquals(250f, singleNear.finalX, 0.01f)
        assertEquals(250f, singleNear.finalY, 0.01f)

        // Outside all bounds, 2 elements within 8dp: DO NOT snap
        val neighbor = SnapCandidate(3, "Cancel", 140, 200, 180, 300, clickable = true, editable = false)
        val ambiguous = GridMath.selectSnapTarget(190f, 250f, listOf(inner, neighbor), singleRadiusPx = 24f)
        assertFalse(ambiguous.snappedToCenter)
        assertNull(ambiguous.candidate)
        assertEquals(190f, ambiguous.finalX, 0.01f)

        // Outside all bounds beyond 8dp: keep exact point
        val tooFar = GridMath.selectSnapTarget(150f, 250f, listOf(inner), singleRadiusPx = 24f)
        assertFalse(tooFar.snappedToCenter)
        assertEquals(150f, tooFar.finalX, 0.01f)
    }

    @Test
    fun actionParser_enforcesOneActionPerTurn() {
        val rawArray = """[{"action":"tap","args":{"x":0.4,"y":0.6}},{"action":"type","args":{"text":"hello"}}]"""
        val resArray = ActionParser.parse(rawArray)
        assertTrue(resArray is ActionParseResult.Valid)
        val a1 = (resArray as ActionParseResult.Valid).action
        assertEquals("tap", a1.action)
        assertEquals(1, a1.droppedExtraActionsCount)

        val rawWrapped = """{"actions":[{"action":"scroll","args":{"direction":"down"}},{"action":"tap_text","args":{"text":"OK"}},{"action":"done"}]}"""
        val resWrapped = ActionParser.parse(rawWrapped)
        assertTrue(resWrapped is ActionParseResult.Valid)
        val a2 = (resWrapped as ActionParseResult.Valid).action
        assertEquals("scroll", a2.action)
        assertEquals(2, a2.droppedExtraActionsCount)
    }

    @Test
    fun actionParser_parsesVerifyMetadata() {
        val raw = """{"action":"tap","args":{"x":0.5,"y":0.5},"reason":"open chat","observed_change":"list visible","expected_match":true,"plan_item_done":true}"""
        val res = ActionParser.parse(raw) as ActionParseResult.Valid
        assertEquals("list visible", res.action.observedChange)
        assertEquals(true, res.action.expectedMatch)
        assertTrue(res.action.planItemDone)
        assertEquals(0, res.action.droppedExtraActionsCount)
    }

    @Test
    fun rollingStepHistory_capsAt5AndCountsSamePointUnchanged() {
        val hist = RollingStepHistory(maxEntries = 5)
        for (i in 1..6) {
            hist.record(StepHistoryEntry(i, "tap", "(0.50,0.50)", "Btn$i", gestureSucceeded = true, screenChanged = i == 6, changeSummary = "s$i"))
        }
        assertEquals(5, hist.snapshot().size)
        assertEquals(2, hist.snapshot().first().stepNumber)
        assertEquals(4, hist.samePointUnchangedCount("tap", 0.51f, 0.49f))
        assertTrue(hist.formatForPrompt().contains("Previous steps"))
    }

    @Test
    fun spokenMessageDebouncer_blocksDuplicates() {
        val deb = SpokenMessageDebouncer()
        assertTrue(deb.shouldSpeak("Grid dikhaoon?"))
        assertFalse(deb.shouldSpeak("  grid   dikhaoon? "))
        assertTrue(deb.shouldSpeak("Done!"))
        deb.reset()
        assertTrue(deb.shouldSpeak("Grid dikhaoon?"))
    }

    @Test
    fun gridVoiceTrigger_tolerantHindiHinglishEnglish() {
        assertEquals(true, GridMath.matchesGridVoiceTrigger("please grid dikhao screen pe"))
        assertEquals(true, GridMath.matchesGridVoiceTrigger("ग्रिड खोलो"))
        assertEquals(true, GridMath.matchesGridVoiceTrigger("show grid now"))
        assertEquals(false, GridMath.matchesGridVoiceTrigger("grid hatao bhai"))
        assertEquals(false, GridMath.matchesGridVoiceTrigger("ग्रिड बंद कर दो"))
        assertEquals(false, GridMath.matchesGridVoiceTrigger("hide grid"))
        assertNull(GridMath.matchesGridVoiceTrigger("open youtube"))
    }

    @Test
    fun computeBoundsIoU_exactPartialDisjoint() {
        assertEquals(1f, GridMath.computeBoundsIoU(0, 0, 100, 100, 0, 0, 100, 100), 0.001f)
        assertEquals(0f, GridMath.computeBoundsIoU(0, 0, 100, 100, 200, 200, 300, 300), 0.001f)
        val partial = GridMath.computeBoundsIoU(0, 0, 100, 100, 25, 0, 125, 100)
        assertEquals(7500f / 12500f, partial, 0.001f)
        assertTrue(partial >= 0.5f)
        assertNotNull(GridMath.computeGridCellCenter(1, 4, 6))
    }
}
