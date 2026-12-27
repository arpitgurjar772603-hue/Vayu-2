package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 5-band rounded voice spectrum equalizer driven by VoiceSpectrum FFT bands.
 * Uses critically damped springs (~52ms feel) and smoothly flattens to zero when muted.
 */
@Composable
fun VoiceBars(
    bands: List<Float>,
    color: Color,
    modifier: Modifier = Modifier,
    barHeight: Dp = 26.dp,
    barWidth: Dp = 4.dp,
    spacing: Dp = 3.5.dp,
    muted: Boolean = false,
    muteFadeMs: Int = 380,
    reduceMotion: Boolean = false,
    isReply: Boolean = false
) {
    val safeBands = List(5) { idx ->
        if (muted) 0f else bands.getOrElse(idx) { 0f }.coerceIn(0f, 1f)
    }

    val muteFactor by animateFloatAsState(
        targetValue = if (muted) 1f else 0f,
        animationSpec = tween(durationMillis = if (reduceMotion) 80 else muteFadeMs.coerceIn(100, 1000)),
        label = "vb_mute"
    )

    val springSpec = if (reduceMotion) {
        tween<Float>(durationMillis = 80)
    } else {
        // Critically damped (~52ms perceived response)
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 980f)
    }

    val animated = List(5) { idx ->
        val target = if (muted) 0.04f else safeBands[idx].coerceAtLeast(0.08f)
        val v by animateFloatAsState(targetValue = target, animationSpec = springSpec, label = "vb_$idx")
        v
    }

    val barColor = lerp(
        if (isReply) color.copy(alpha = 0.62f) else color,
        Color(0xFF94A3B8).copy(alpha = if (isReply) 0.35f else 0.55f),
        muteFactor
    )

    val totalWidth = (barWidth * 5) + (spacing * 4)

    Canvas(
        modifier = modifier
            .width(totalWidth)
            .height(barHeight)
    ) {
        val w = barWidth.toPx()
        val gap = spacing.toPx()
        val maxH = size.height
        val minH = (w * 0.85f).coerceAtMost(maxH * 0.25f)
        val radius = CornerRadius(w / 2f, w / 2f)

        for (i in 0 until 5) {
            val h = (minH + (maxH - minH) * animated[i]).coerceIn(minH, maxH)
            val x = i * (w + gap)
            val y = (maxH - h) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, y),
                size = Size(w, h),
                cornerRadius = radius
            )
        }
    }
}
