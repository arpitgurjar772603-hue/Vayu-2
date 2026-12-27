package com.example

import com.example.accessibility.GridMath
import com.example.ai.ActionParseResult
import com.example.ai.ActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VayuGestureEngineUpgradeTest {

    @Test
    fun `action parser accepts new gesture actions aliases and clamps ranges`() {
        val circle = ActionParser.parse("""{"action":"draw_circle","args":{"x":0.5,"y":0.5,"radius":0.18,"duration_ms":99999}}""")
        assertTrue(circle is ActionParseResult.Valid)
        val circleAction = (circle as ActionParseResult.Valid).action
        assertEquals("draw_circle", circleAction.action)
        assertTrue((circleAction.durationMs ?: 0L) <= 8000L)

        val pinchAlias = ActionParser.parse("""{"action":"zoom_in","args":{"x":0.5,"y":0.5,"scale":1.4}}""")
        assertTrue(pinchAlias is ActionParseResult.Valid)
        assertEquals("pinch", (pinchAlias as ActionParseResult.Valid).action.action)

        val multi = ActionParser.parse("""{"action":"multi_finger_tap","args":{"fingers":9,"repeat":10}}""")
        assertTrue(multi is ActionParseResult.Valid)
        val multiAction = (multi as ActionParseResult.Valid).action
        assertEquals(5, multiAction.fingers)
        assertEquals(5, multiAction.repeat)

        val numericDist = ActionParser.parse("""{"action":"swipe","args":{"direction":"right","distance":0.12,"distance_dp":60,"easing":"ease_in_out","curve":0.3}}""")
        assertTrue(numericDist is ActionParseResult.Valid)
        val swipeAct = (numericDist as ActionParseResult.Valid).action
        assertEquals(0.12f, swipeAct.distanceNumeric ?: 0f, 0.001f)
        assertEquals(60f, swipeAct.distanceDp ?: 0f, 0.001f)
        assertEquals("ease_in_out", swipeAct.easing)

        val bad = ActionParser.parse("""{"action":"non_existent_magic_gesture"}""")
        assertTrue(bad is ActionParseResult.Invalid)
    }

    @Test
    fun `circle points maintain constant radius and close properly`() {
        val cx = 0.5f
        val cy = 0.5f
        val r = 0.16f
        val pts = GridMath.circlePoints(centerX = cx, centerY = cy, radiusNorm = r, steps = 36, aspectRatioWOverH = 1.0f)
        assertTrue(pts.size >= 36)
        assertEquals(pts.first().first, pts.last().first, 0.0001f)
        assertEquals(pts.first().second, pts.last().second, 0.0001f)
        pts.forEach { (px, py) ->
            val d = hypot(px - cx, py - cy)
            assertEquals(r, d, 0.005f)
        }
    }

    @Test
    fun `all shape generators return valid normalized paths`() {
        val shapes = listOf(
            GridMath.arcPoints(),
            GridMath.zigzagPoints(),
            GridMath.spiralPoints(),
            GridMath.rectanglePoints(),
            GridMath.trianglePoints(),
            GridMath.starPoints(),
            GridMath.heartPoints(),
            GridMath.patternPoints(listOf(1, 2, 5, 9))
        )
        shapes.forEach { pts ->
            assertTrue("Shape must have >= 2 points", pts.size >= 2)
            pts.forEach { (x, y) ->
                assertTrue("x out of bounds: $x", x in 0f..1f)
                assertTrue("y out of bounds: $y", y in 0f..1f)
            }
        }
    }

    @Test
    fun `unit conversions and word distance table resolve cleanly`() {
        assertEquals(540f, GridMath.fractionToPx(0.5f, 1080), 0.1f)
        assertEquals(120f, GridMath.dpToPx(40f, 3f), 0.1f)
        val mmPx = GridMath.mmToPx(10f, 400f)
        assertTrue(mmPx in 150f..165f)
        assertTrue(GridMath.DISTANCE_WORDS.containsKey("nano"))
        assertTrue(GridMath.DISTANCE_WORDS.containsKey("thoda"))
        val resolved = GridMath.resolveDistanceNorm(distanceNumeric = null, distanceWord = "tiny", axisSizePx = 1080)
        assertTrue(resolved in 0.05f..0.15f)
    }

    @Test
    fun `directional swipe preserves length near edge and slows tiny swipe`() {
        val planEdge = GridMath.resolveDirectionalSwipe(
            startNormX = 0.98f,
            startNormY = 0.5f,
            direction = "right",
            distanceFraction = 0.25f,
            displayWidth = 1080,
            displayHeight = 2400
        )
        assertNotNull(planEdge)
        assertTrue(planEdge!!.shiftedForMargin)
        assertTrue(planEdge.actualLengthPx >= planEdge.requestedLengthPx * 0.90f)

        val tiny = GridMath.resolveDirectionalSwipe(
            startNormX = 0.5f,
            startNormY = 0.5f,
            direction = "right",
            distanceFraction = 0.02f,
            displayWidth = 1080,
            displayHeight = 2400
        )
        assertNotNull(tiny)
        assertTrue("Tiny swipe should be >= 300ms, was ${tiny!!.durationMs}", tiny.durationMs >= 300L)

        val full = GridMath.resolveDirectionalSwipe(
            startNormX = null,
            startNormY = null,
            direction = "down",
            distanceFraction = 1.0f,
            displayWidth = 1080,
            displayHeight = 2400
        )
        assertNotNull(full)
        assertTrue(full!!.actualLengthPx > 1500f)
    }

    @Test
    fun `easing curve and curved line produce valid geometry`() {
        listOf("linear", "ease_in", "ease_out", "ease_in_out").forEach { easing ->
            assertEquals(0f, GridMath.applyEasing(0f, easing), 0.001f)
            assertEquals(1f, GridMath.applyEasing(1f, easing), 0.001f)
            val mid = GridMath.applyEasing(0.5f, easing)
            assertTrue(mid in 0f..1f)
        }
        val curved = GridMath.sampleCurvedLine(0.2f, 0.5f, 0.8f, 0.5f, curve = 0.4f, steps = 12, easing = "ease_in_out")
        assertTrue(curved.size >= 12)
        // Midpoint should bend away from y = 0.5
        val midY = curved[curved.size / 2].second
        assertTrue(abs(midY - 0.5f) > 0.02f)
    }

    @Test
    fun `edge swipe pinch rotate and rotation mapping stay inside bounds`() {
        val leftEdge = GridMath.edgeSwipePoints("left", 0.25f)
        assertNotNull(leftEdge)
        assertTrue(leftEdge!!.first.first <= 0.02f)
        val bottomEdge = GridMath.edgeSwipePoints("bottom", 0.3f)
        assertNotNull(bottomEdge)
        assertTrue(bottomEdge!!.first.second >= 0.99f)
        assertNull(GridMath.edgeSwipePoints("middle_nowhere", 0.25f))

        val pinch = GridMath.pinchEndpoints(0.5f, 0.5f, zoomIn = true, angleDegrees = 45f, scale = 1.2f, displayWidth = 1080, displayHeight = 2400)
        assertNotNull(pinch)

        val arcs = GridMath.rotateArcs(540f, 1200f, 90f, true, radiusPx = 180f)
        assertTrue(arcs.first.size >= 2 && arcs.second.size >= 2)

        val r0 = GridMath.rotateNormPoint(0.2f, 0.8f, 0)
        val r90 = GridMath.rotateNormPoint(0.2f, 0.8f, 90)
        val r180 = GridMath.rotateNormPoint(0.2f, 0.8f, 180)
        val r270 = GridMath.rotateNormPoint(0.2f, 0.8f, 270)
        assertEquals(0.2f, r0.first, 0.001f)
        assertEquals(0.8f, r180.first, 0.001f)
        assertTrue(r90.first in 0f..1f && r90.second in 0f..1f)
        assertTrue(r270.first in 0f..1f && r270.second in 0f..1f)

        val mapped = GridMath.mapNormToWindowPx(0.5f, 0.5f, 100, 200, 500, 1000)
        assertEquals(300f, mapped.first, 0.5f)
        assertEquals(600f, mapped.second, 0.5f)

        assertEquals("up", GridMath.oppositeDirection("down"))
        assertTrue(GridMath.scaleLastDistance(0.3f, 1.5f) > 0.3f)
    }
}
