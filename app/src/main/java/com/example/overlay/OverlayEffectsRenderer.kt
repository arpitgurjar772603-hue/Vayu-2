package com.example.overlay

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.example.core.AnnotationShape
import com.example.core.FingerTrackVisual
import com.example.core.GestureAnimation
import com.example.core.LongPressRippleStyle
import com.example.core.ScreenAnnotation
import com.example.core.SwipeStreakStyle
import com.example.core.TapAnimation
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Overlay visual effects renderer (tap ripples, swipe streaks, multi-finger tracks,
 * ink annotations, numbered grid overlay, and debug tap marker).
 */
object OverlayEffectsRenderer {

    fun DrawScope.drawTapEffect(
        pos: Offset,
        progress: Float, // 0f..1f
        accent: Color = Color(0xFF00E5FF),
        tapAnimation: TapAnimation = TapAnimation.RIPPLE,
        opacity: Float = 0.92f,
        isLongPress: Boolean = false,
        isDoubleTap: Boolean = false,
        customSizeDp: Float = 56f,
        longPressStyle: LongPressRippleStyle = LongPressRippleStyle.CONCENTRIC
    ) {
        if (progress <= 0f || progress >= 1f || tapAnimation == TapAnimation.NONE) return
        val alpha = (1f - progress) * opacity
        val baseR = customSizeDp.dp.toPx()

        if (isDoubleTap && !isLongPress) {
            val p1 = (progress * 1.15f).coerceIn(0f, 1f)
            val p2 = ((progress - 0.18f) * 1.22f).coerceIn(0f, 1f)
            drawCircle(accent.copy(alpha = (1f - p1) * 0.9f * opacity), baseR * (0.24f + p1 * 1.25f), pos, style = Stroke(width = 4.5f))
            if (p2 > 0f) {
                drawCircle(Color.White.copy(alpha = (1f - p2) * 0.85f * opacity), baseR * (0.20f + p2 * 1.55f), pos, style = Stroke(width = 3.5f))
                drawCircle(accent.copy(alpha = (1f - p2) * 0.35f * opacity), baseR * (0.18f + p2 * 0.9f), pos)
            }
            return
        }

        if (isLongPress) {
            when (longPressStyle) {
                LongPressRippleStyle.CONCENTRIC -> {
                    drawCircle(accent.copy(alpha = alpha * 0.9f), baseR * (0.28f + progress * 1.45f), pos, style = Stroke(5f))
                    drawCircle(Color.White.copy(alpha = alpha * 0.75f), baseR * (0.18f + progress * 0.95f), pos, style = Stroke(3f))
                }
                LongPressRippleStyle.HALO_HOLD -> {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(accent.copy(alpha = alpha * 0.45f), Color.Transparent),
                            center = pos,
                            radius = baseR * (0.7f + progress * 1.1f)
                        ),
                        radius = baseR * (0.7f + progress * 1.1f),
                        center = pos
                    )
                }
                LongPressRippleStyle.PULSE_RING -> {
                    drawArc(
                        color = accent.copy(alpha = alpha),
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(pos.x - baseR * 0.75f, pos.y - baseR * 0.75f),
                        size = Size(baseR * 1.5f, baseR * 1.5f),
                        style = Stroke(width = 6f, cap = StrokeCap.Round)
                    )
                }
            }
            return
        }

        when (tapAnimation) {
            TapAnimation.RIPPLE -> {
                drawCircle(
                    color = accent.copy(alpha = alpha * 0.32f),
                    radius = baseR * (0.3f + progress * 1.25f),
                    center = pos
                )
                drawCircle(
                    color = accent.copy(alpha = alpha * 0.9f),
                    radius = baseR * (0.25f + progress * 1.1f),
                    center = pos,
                    style = Stroke(width = 4f * (1f - progress * 0.5f))
                )
            }

            TapAnimation.EXPANDING_RING -> {
                drawCircle(
                    color = accent.copy(alpha = alpha),
                    radius = baseR * (0.35f + progress * 1.55f),
                    center = pos,
                    style = Stroke(width = 5f * (1f - progress))
                )
                drawCircle(
                    color = Color.White.copy(alpha = alpha * 0.8f),
                    radius = baseR * (0.15f + progress * 0.95f),
                    center = pos,
                    style = Stroke(width = 2.5f)
                )
            }

            TapAnimation.PULSE_BURST -> {
                val rays = 8
                val inner = baseR * (0.25f + progress * 0.7f)
                val outer = baseR * (0.55f + progress * 1.15f)
                for (i in 0 until rays) {
                    val angle = (i * (360f / rays)) * PI.toFloat() / 180f
                    drawLine(
                        color = accent.copy(alpha = alpha),
                        start = Offset(pos.x + cos(angle) * inner, pos.y + sin(angle) * inner),
                        end = Offset(pos.x + cos(angle) * outer, pos.y + sin(angle) * outer),
                        strokeWidth = 4.5f * (1f - progress * 0.4f),
                        cap = StrokeCap.Round
                    )
                }
            }

            TapAnimation.SPARKLE -> {
                val count = 10
                for (i in 0 until count) {
                    val angle = (i * 36f + progress * 40f) * PI.toFloat() / 180f
                    val dist = baseR * (0.25f + progress * (0.9f + (i % 3) * 0.25f))
                    val p = Offset(pos.x + cos(angle) * dist, pos.y + sin(angle) * dist)
                    val dotR = (5f - i % 2 * 1.5f) * (1f - progress * 0.6f)
                    drawCircle(
                        color = if (i % 2 == 0) accent.copy(alpha = alpha) else Color.White.copy(alpha = alpha),
                        radius = dotR.coerceAtLeast(1f),
                        center = p
                    )
                }
            }

            TapAnimation.NONE -> Unit
        }
    }

    fun DrawScope.drawGestureTrail(
        start: Offset,
        end: Offset,
        progress: Float,
        accent: Color = Color(0xFF00E5FF),
        gestureAnimation: GestureAnimation = GestureAnimation.FADING_TRAIL,
        opacity: Float = 0.92f,
        swipeStreakStyle: SwipeStreakStyle? = null
    ) {
        if (progress <= 0f || progress >= 1f || gestureAnimation == GestureAnimation.NONE) return
        val alpha = (1f - progress * 0.85f) * opacity
        val head = Offset(
            start.x + (end.x - start.x) * progress.coerceIn(0f, 1f),
            start.y + (end.y - start.y) * progress.coerceIn(0f, 1f)
        )

        if (swipeStreakStyle == SwipeStreakStyle.WATER_WAKE) {
            drawLine(
                brush = Brush.linearGradient(listOf(Color.Transparent, accent.copy(alpha = alpha * 0.5f)), start, head),
                start = start,
                end = head,
                strokeWidth = 20f * (1f - progress * 0.45f),
                cap = StrokeCap.Round
            )
            drawCircle(
                color = Color.White.copy(alpha = alpha * 0.6f),
                radius = 16f + progress * 14f,
                center = head,
                style = Stroke(width = 2.5f)
            )
            return
        } else if (swipeStreakStyle == SwipeStreakStyle.DASHED) {
            drawLine(
                color = accent.copy(alpha = alpha),
                start = start,
                end = head,
                strokeWidth = 7f,
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 14f), phase = progress * 48f)
            )
            return
        }

        when (gestureAnimation) {
            GestureAnimation.FADING_TRAIL -> {
                drawLine(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.Transparent, accent.copy(alpha = alpha)),
                        start = start,
                        end = head
                    ),
                    start = start,
                    end = head,
                    strokeWidth = 10f * (1f - progress * 0.35f),
                    cap = StrokeCap.Round
                )
            }

            GestureAnimation.FOLLOW_ARROW -> {
                drawLine(
                    color = accent.copy(alpha = alpha * 0.8f),
                    start = start,
                    end = head,
                    strokeWidth = 6f,
                    cap = StrokeCap.Round
                )
                val angle = atan2(end.y - start.y, end.x - start.x)
                val len = 24f
                val left = Offset(
                    head.x - len * cos(angle - 0.55f),
                    head.y - len * sin(angle - 0.55f)
                )
                val right = Offset(
                    head.x - len * cos(angle + 0.55f),
                    head.y - len * sin(angle + 0.55f)
                )
                drawLine(accent.copy(alpha = alpha), left, head, 6f, StrokeCap.Round)
                drawLine(accent.copy(alpha = alpha), right, head, 6f, StrokeCap.Round)
            }

            GestureAnimation.DOTTED_PATH -> {
                drawLine(
                    color = accent.copy(alpha = alpha),
                    start = start,
                    end = head,
                    strokeWidth = 7f,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 16f), phase = progress * 40f)
                )
            }

            GestureAnimation.NONE -> Unit
        }
    }

    fun DrawScope.drawPathGestureTrail(
        points: List<Offset>,
        progress: Float,
        accent: Color = Color(0xFF00E5FF),
        opacity: Float = 0.92f
    ) {
        if (points.size < 2 || progress <= 0f || progress >= 1f) return
        val alpha = (1f - progress * 0.72f) * opacity
        val headIdx = (progress * (points.size - 1)).toInt().coerceIn(1, points.size - 1)
        val partial = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1..headIdx) {
                lineTo(points[i].x, points[i].y)
            }
        }
        drawPath(
            path = partial,
            color = Color(0xFF020617).copy(alpha = 0.45f * alpha),
            style = Stroke(width = 14f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawPath(
            path = partial,
            color = accent.copy(alpha = 0.92f * alpha),
            style = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        val head = points[headIdx]
        drawCircle(accent.copy(alpha = 0.35f * alpha), radius = 22f, center = head)
        drawCircle(Color.White.copy(alpha = alpha), radius = 8f, center = head)
    }

    fun DrawScope.drawMultiFingerGesture(
        tracks: List<FingerTrackVisual>,
        progress: Float,
        accent: Color = Color(0xFF00E5FF),
        opacity: Float = 0.92f
    ) {
        if (tracks.isEmpty() || progress <= 0f || progress >= 1f) return
        val alpha = (1f - progress * 0.72f) * opacity
        val palette = listOf(
            accent,
            Color(0xFFA78BFA),
            Color(0xFF34D399),
            Color(0xFFFBBF24),
            Color(0xFFFB7185)
        )
        val heads = mutableListOf<Offset>()
        tracks.forEachIndexed { idx, track ->
            val pts = track.points.map { (nx, ny) -> Offset(nx * size.width, ny * size.height) }
            if (pts.isEmpty()) return@forEachIndexed
            val color = if (track.colorHex != 0xFF00E5FF) Color(track.colorHex) else palette[idx % palette.size]
            if (pts.size >= 2) {
                val headIdx = (progress * (pts.size - 1)).toInt().coerceIn(0, pts.size - 1)
                val p = Path().apply {
                    moveTo(pts.first().x, pts.first().y)
                    for (i in 1..headIdx) lineTo(pts[i].x, pts[i].y)
                }
                drawPath(p, color = color.copy(alpha = 0.85f * alpha), style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                val head = pts[headIdx]
                heads.add(head)
                drawCircle(color.copy(alpha = 0.3f * alpha), radius = 22f, center = head)
                drawCircle(color.copy(alpha = alpha), radius = 12f, center = head, style = Stroke(width = 3f))
                drawCircle(Color.White.copy(alpha = alpha), radius = 5f, center = head)
            } else {
                val head = pts.first()
                heads.add(head)
                drawCircle(color.copy(alpha = 0.35f * alpha), radius = 22f + progress * 14f, center = head)
                drawCircle(color.copy(alpha = alpha), radius = 14f + progress * 10f, center = head, style = Stroke(width = 3f))
            }
        }
        if (heads.size == 2) {
            val mid = Offset((heads[0].x + heads[1].x) / 2f, (heads[0].y + heads[1].y) / 2f)
            val dist = kotlin.math.hypot(heads[1].x - heads[0].x, heads[1].y - heads[0].y) / 2f
            drawCircle(
                color = Color.White.copy(alpha = 0.35f * alpha),
                radius = dist.coerceAtLeast(16f),
                center = mid,
                style = Stroke(width = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
            )
        }
    }

    fun DrawScope.drawAnnotations(
        annotations: List<ScreenAnnotation>,
        nowMs: Long,
        accent: Color,
        strokeWidthDp: Float = 3.5f
    ) {
        val coreStroke = strokeWidthDp.dp.toPx().coerceIn(2f, 14f)
        val rimStroke = coreStroke + 3.dp.toPx()
        val rimColor = Color(0xFF020617)

        annotations.forEach { ann ->
            val age = (nowMs - ann.createdAtMs).coerceAtLeast(0L)
            if (age >= ann.ttlMs) return@forEach
            val lifeFrac = age.toFloat() / ann.ttlMs.toFloat()
            val alpha = if (lifeFrac > 0.7f) (1f - lifeFrac) / 0.3f else 1f
            val annColor = if (ann.colorHex != 0L) Color(ann.colorHex) else accent
            val p1 = Offset(ann.x1 * size.width, ann.y1 * size.height)
            val p2 = Offset(ann.x2 * size.width, ann.y2 * size.height)

            when (ann.shape) {
                AnnotationShape.BOX -> {
                    val left = minOf(p1.x, p2.x)
                    val top = minOf(p1.y, p2.y)
                    val w = kotlin.math.abs(p2.x - p1.x).coerceAtLeast(60f)
                    val h = kotlin.math.abs(p2.y - p1.y).coerceAtLeast(60f)
                    drawRoundRect(
                        color = rimColor.copy(alpha = 0.65f * alpha),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        cornerRadius = CornerRadius(18f, 18f),
                        style = Stroke(width = rimStroke, join = StrokeJoin.Round)
                    )
                    drawRoundRect(
                        color = annColor.copy(alpha = 0.92f * alpha),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        cornerRadius = CornerRadius(18f, 18f),
                        style = Stroke(width = coreStroke, join = StrokeJoin.Round)
                    )
                }
                AnnotationShape.CIRCLE -> {
                    val r = kotlin.math.hypot(p2.x - p1.x, p2.y - p1.y).coerceAtLeast(42f)
                    drawCircle(rimColor.copy(alpha = 0.65f * alpha), r, p1, style = Stroke(width = rimStroke))
                    drawCircle(annColor.copy(alpha = 0.94f * alpha), r, p1, style = Stroke(width = coreStroke))
                }
                AnnotationShape.LINE -> {
                    drawLine(rimColor.copy(alpha = 0.65f * alpha), p1, p2, rimStroke, StrokeCap.Round)
                    drawLine(annColor.copy(alpha = 0.94f * alpha), p1, p2, coreStroke, StrokeCap.Round)
                }
                AnnotationShape.ARROW -> {
                    val angle = atan2(p2.y - p1.y, p2.x - p1.x)
                    val left = Offset(p2.x - 24f * cos(angle - 0.5f), p2.y - 24f * sin(angle - 0.5f))
                    val right = Offset(p2.x - 24f * cos(angle + 0.5f), p2.y - 24f * sin(angle + 0.5f))
                    drawLine(rimColor.copy(alpha = 0.65f * alpha), p1, p2, rimStroke, StrokeCap.Round)
                    drawLine(rimColor.copy(alpha = 0.65f * alpha), left, p2, rimStroke, StrokeCap.Round)
                    drawLine(rimColor.copy(alpha = 0.65f * alpha), right, p2, rimStroke, StrokeCap.Round)
                    drawLine(annColor.copy(alpha = alpha), p1, p2, coreStroke, StrokeCap.Round)
                    drawLine(annColor.copy(alpha = alpha), left, p2, coreStroke, StrokeCap.Round)
                    drawLine(annColor.copy(alpha = alpha), right, p2, coreStroke, StrokeCap.Round)
                }
                AnnotationShape.LABEL -> {
                    drawCircle(rimColor.copy(alpha = 0.7f * alpha), radius = 12f, center = p1)
                    drawCircle(annColor.copy(alpha = alpha), radius = 9f, center = p1)
                }
            }
        }
    }

    fun DrawScope.drawNumberedGrid(
        cols: Int,
        rows: Int,
        accent: Color = Color(0xFF22D3EE)
    ) {
        val (c, r) = com.example.accessibility.GridMath.normalizeGridDimensions(cols, rows)
        val cellW = size.width / c
        val cellH = size.height / r

        val lineColor = accent.copy(alpha = 0.42f)
        val borderColor = Color(0xFF020617).copy(alpha = 0.35f)
        val strokeW = 1.5.dp.toPx()

        for (i in 1 until c) {
            val x = i * cellW
            drawLine(borderColor, Offset(x, 0f), Offset(x, size.height), strokeW + 1.5f)
            drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), strokeW)
        }
        for (j in 1 until r) {
            val y = j * cellH
            drawLine(borderColor, Offset(0f, y), Offset(size.width, y), strokeW + 1.5f)
            drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeW)
        }

        val badgeR = minOf(cellW, cellH) * 0.14f
        val effectiveR = badgeR.coerceIn(13.dp.toPx(), 22.dp.toPx())
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            textSize = (effectiveR * 0.92f).coerceIn(11.dp.toPx(), 16.dp.toPx())
        }
        val textOffsetY = (textPaint.descent() + textPaint.ascent()) / 2f

        var num = 1
        for (row in 0 until r) {
            for (col in 0 until c) {
                val cx = (col + 0.5f) * cellW
                val cy = (row + 0.5f) * cellH
                drawCircle(
                    color = Color(0xFF020617).copy(alpha = 0.72f),
                    radius = effectiveR,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = accent.copy(alpha = 0.78f),
                    radius = effectiveR,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.4.dp.toPx())
                )
                val label = num.toString()
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawText(label, cx, cy - textOffsetY, textPaint)
                }
                num++
            }
        }
    }

    fun DrawScope.drawDebugTapMarker(
        pxX: Float,
        pxY: Float,
        normX: Float,
        normY: Float,
        label: String,
        ageMs: Long
    ) {
        if (ageMs !in 0L..2000L) return
        val fadeAlpha = if (ageMs > 1400L) ((2000L - ageMs).toFloat() / 600f).coerceIn(0f, 1f) else 1f
        val markerColor = Color(0xFFFF1744).copy(alpha = fadeAlpha)
        val haloColor = Color(0xFF020617).copy(alpha = 0.85f * fadeAlpha)
        val r = 18.dp.toPx()
        val arm = 26.dp.toPx()

        drawCircle(haloColor, radius = r + 2.dp.toPx(), center = Offset(pxX, pxY), style = Stroke(width = 5.dp.toPx()))
        drawCircle(markerColor, radius = r, center = Offset(pxX, pxY), style = Stroke(width = 2.5.dp.toPx()))
        drawLine(haloColor, Offset(pxX - arm, pxY), Offset(pxX + arm, pxY), 4.dp.toPx(), StrokeCap.Round)
        drawLine(haloColor, Offset(pxX, pxY - arm), Offset(pxX, pxY + arm), 4.dp.toPx(), StrokeCap.Round)
        drawLine(markerColor, Offset(pxX - arm, pxY), Offset(pxX + arm, pxY), 2.dp.toPx(), StrokeCap.Round)
        drawLine(markerColor, Offset(pxX, pxY - arm), Offset(pxX, pxY + arm), 2.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White.copy(alpha = fadeAlpha), radius = 3.5.dp.toPx(), center = Offset(pxX, pxY))

        val coordText = String.format("%.3f,%.3f (%d,%d)", normX, normY, pxX.toInt(), pxY.toInt())
        val line2 = label.take(20)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            alpha = (fadeAlpha * 255).toInt().coerceIn(0, 255)
            textSize = 11.dp.toPx()
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val pad = 6.dp.toPx()
        val textW = maxOf(paint.measureText(coordText), if (line2.isNotBlank()) paint.measureText(line2) else 0f)
        val boxW = textW + pad * 2
        val lineH = 14.dp.toPx()
        val boxH = if (line2.isNotBlank()) lineH * 2 + pad * 1.5f else lineH + pad * 1.5f
        val boxX = (pxX + 16.dp.toPx()).let { if (it + boxW > size.width - 8f) pxX - boxW - 16.dp.toPx() else it }
            .coerceIn(8f, (size.width - boxW - 8f).coerceAtLeast(8f))
        val boxY = (pxY - boxH - 12.dp.toPx()).let { if (it < 8f) pxY + 18.dp.toPx() else it }
            .coerceIn(8f, (size.height - boxH - 8f).coerceAtLeast(8f))

        drawRoundRect(
            color = haloColor,
            topLeft = Offset(boxX, boxY),
            size = Size(boxW, boxH),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        )
        drawRoundRect(
            color = markerColor.copy(alpha = 0.85f * fadeAlpha),
            topLeft = Offset(boxX, boxY),
            size = Size(boxW, boxH),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
            style = Stroke(width = 1.dp.toPx())
        )
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawText(coordText, boxX + pad, boxY + pad + lineH * 0.72f, paint)
            if (line2.isNotBlank()) {
                canvas.nativeCanvas.drawText(line2, boxX + pad, boxY + pad + lineH * 1.72f, paint)
            }
        }
    }
}
