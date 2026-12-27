package com.example.drawing

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class NormPoint(val x: Float, val y: Float)

/**
 * Parametric shape generator: the model specifies semantic shape + center + size + rotation,
 * and Kotlin computes exact normalized [0..1] stroke waypoints so coordinates never drift.
 */
object ShapeGeometry {

    fun generateShapePoints(
        shape: String,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        size: Float = 0.2f,
        rotationDeg: Float = 0f,
        sides: Int = 6,
        endX: Float? = null,
        endY: Float? = null
    ): List<List<NormPoint>> {
        val cx = centerX.coerceIn(0.05f, 0.95f)
        val cy = centerY.coerceIn(0.05f, 0.95f)
        val r = size.coerceIn(0.02f, 0.45f)
        val rot = Math.toRadians(rotationDeg.toDouble())

        fun rotPt(dx: Double, dy: Double): NormPoint {
            val rx = dx * cos(rot) - dy * sin(rot)
            val ry = dx * sin(rot) + dy * cos(rot)
            return NormPoint((cx + rx.toFloat()).coerceIn(0.01f, 0.99f), (cy + ry.toFloat()).coerceIn(0.01f, 0.99f))
        }

        return when (shape.trim().lowercase()) {
            "circle" -> listOf((0..36).map { i ->
                val a = (2.0 * PI * i) / 36.0
                rotPt(r * cos(a), r * sin(a))
            })
            "ellipse", "oval" -> listOf((0..36).map { i ->
                val a = (2.0 * PI * i) / 36.0
                rotPt(r * 1.3 * cos(a), r * 0.7 * sin(a))
            })
            "rectangle", "rect", "square" -> {
                val hw = if (shape.equals("square", true)) r.toDouble() else r * 1.25
                val hh = if (shape.equals("square", true)) r.toDouble() else r * 0.85
                listOf(listOf(rotPt(-hw, -hh), rotPt(hw, -hh), rotPt(hw, hh), rotPt(-hw, hh), rotPt(-hw, -hh)))
            }
            "triangle" -> listOf((0..3).map { i ->
                val a = -PI / 2.0 + (2.0 * PI * (i % 3)) / 3.0
                rotPt(r * cos(a), r * sin(a))
            })
            "polygon" -> {
                val n = sides.coerceIn(3, 12)
                listOf((0..n).map { i ->
                    val a = -PI / 2.0 + (2.0 * PI * (i % n)) / n
                    rotPt(r * cos(a), r * sin(a))
                })
            }
            "star" -> {
                val points = sides.coerceIn(4, 10)
                val inner = r * 0.45
                listOf((0..(points * 2)).map { i ->
                    val rad = if (i % 2 == 0) r.toDouble() else inner
                    val a = -PI / 2.0 + (PI * i) / points
                    rotPt(rad * cos(a), rad * sin(a))
                })
            }
            "heart" -> listOf((0..40).map { i ->
                val t = (2.0 * PI * i) / 40.0
                val x = 16.0 * Math.pow(sin(t), 3.0) / 16.0 * r
                val y = -(13.0 * cos(t) - 5.0 * cos(2 * t) - 2.0 * cos(3 * t) - cos(4 * t)) / 16.0 * r
                rotPt(x, y)
            })
            "arc" -> listOf((0..18).map { i ->
                val a = PI + (PI * i) / 18.0
                rotPt(r * cos(a), r * sin(a))
            })
            "line" -> {
                val ex = (endX ?: (cx + r)).coerceIn(0.01f, 0.99f)
                val ey = (endY ?: cy).coerceIn(0.01f, 0.99f)
                listOf(listOf(NormPoint(cx, cy), NormPoint(ex, ey)))
            }
            "arrow" -> {
                val ex = (endX ?: (cx + r)).coerceIn(0.01f, 0.99f)
                val ey = (endY ?: cy).coerceIn(0.01f, 0.99f)
                val angle = kotlin.math.atan2((ey - cy).toDouble(), (ex - cx).toDouble())
                val head = 0.045
                val left = NormPoint(
                    (ex - head * cos(angle - 0.5)).toFloat().coerceIn(0.01f, 0.99f),
                    (ey - head * sin(angle - 0.5)).toFloat().coerceIn(0.01f, 0.99f)
                )
                val right = NormPoint(
                    (ex - head * cos(angle + 0.5)).toFloat().coerceIn(0.01f, 0.99f),
                    (ey - head * sin(angle + 0.5)).toFloat().coerceIn(0.01f, 0.99f)
                )
                listOf(
                    listOf(NormPoint(cx, cy), NormPoint(ex, ey)),
                    listOf(left, NormPoint(ex, ey), right)
                )
            }
            else -> listOf(listOf(rotPt(-r.toDouble(), 0.0), rotPt(r.toDouble(), 0.0)))
        }
    }
}

/**
 * Policy deciding whether a drawn stroke changed the canvas enough or should be auto-undone.
 */
object StrokeVerifyPolicy {
    fun shouldUndoStroke(changed: Boolean, changePercent: Float, minChangePercent: Float = 0.05f): Boolean {
        if (!changed) return true
        return changePercent in 0f..minChangePercent
    }
}
