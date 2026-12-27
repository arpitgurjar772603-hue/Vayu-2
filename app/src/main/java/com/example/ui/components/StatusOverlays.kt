package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.AgentStatus
import com.example.core.AnnouncementEntry
import com.example.core.ThinkingStepState
import com.example.core.ThinkingStepUi
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared rounded bubble style (soft drop shadow + 1px outline) for captions,
 * announcements, thinking steps, and end-of-session pill.
 */
@Composable
fun StatusBubbleSurface(
    accent: Color,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(18.dp),
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier.shadow(elevation = 6.dp, shape = shape, clip = false),
        shape = shape,
        color = Color(0xE80F172A),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        content()
    }
}

/**
 * Transient announcement banner below status bar with fade in/out and looping dots while connecting.
 */
@Composable
fun AnnouncementBanner(
    entry: AnnouncementEntry?,
    accent: Color,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    onDismiss: (Long) -> Unit = {}
) {
    var visible by remember(entry?.id) { mutableStateOf(entry != null) }
    LaunchedEffect(entry?.id) {
        if (entry == null) {
            visible = false
            return@LaunchedEffect
        }
        visible = true
        val waitMs = if (entry.isConnecting) 20_000L else entry.durationMs.coerceIn(1000L, 12_000L)
        delay(waitMs)
        visible = false
        onDismiss(entry.id)
    }

    val dotPhase = if (entry?.isConnecting == true && !reduceMotion) {
        val inf = rememberInfiniteTransition(label = "ann_dots")
        val p by inf.animateFloat(
            initialValue = 0f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "dot_p"
        )
        p.toInt()
    } else 0

    AnimatedVisibility(
        visible = visible && entry != null,
        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.94f),
        exit = fadeOut(tween(220)) + scaleOut(targetScale = 0.95f),
        modifier = modifier
    ) {
        if (entry != null) {
            val suffix = if (entry.isConnecting) ".".repeat((dotPhase % 3) + 1) else ""
            StatusBubbleSurface(
                accent = accent,
                shape = RoundedCornerShape(99.dp)
            ) {
                Text(
                    text = "${entry.text}$suffix",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }
        }
    }
}

/**
 * Auto-fading caption/action text strip:
 * - Replaces old text immediately when a new caption arrives.
 * - Fades out automatically after [durationMs].
 * - Supports safe dismissal via [onDismiss] when tapped/swiped on interactive surfaces.
 */
@Composable
fun AutoFadingCaptionStrip(
    captionId: Long,
    captions: List<String>,
    durationMs: Int,
    accent: Color,
    reduceMotion: Boolean,
    onExpired: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var visible by remember(captionId) { mutableStateOf(captionId > 0L && captions.isNotEmpty()) }
    LaunchedEffect(captionId, captions.size, durationMs) {
        if (captionId <= 0L || captions.isEmpty()) {
            visible = false
            return@LaunchedEffect
        }
        visible = true
        delay(durationMs.toLong().coerceIn(1200L, 12_000L))
        visible = false
        delay(if (reduceMotion) 80L else 260L)
        onExpired(captionId)
    }

    AnimatedVisibility(
        visible = visible && captions.isNotEmpty(),
        enter = fadeIn(tween(if (reduceMotion) 80 else 180)) + scaleIn(initialScale = 0.95f),
        exit = fadeOut(tween(if (reduceMotion) 80 else 280)) + scaleOut(targetScale = 0.96f),
        modifier = modifier
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            captions.forEachIndexed { idx, line ->
                val isOld = captions.size > 1 && idx == 0
                StatusBubbleSurface(
                    accent = accent,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                ) {
                    Text(
                        text = line,
                        color = Color.White.copy(alpha = if (isOld) 0.72f else 1f),
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

/**
 * Corner stack of up to 3 agent thinking steps.
 */
@Composable
fun AgentThinkingStepsStack(
    steps: List<ThinkingStepUi>,
    accent: Color,
    scale: Float = 1f,
    reduceMotion: Boolean = false,
    modifier: Modifier = Modifier
) {
    val shown = steps.takeLast(3)
    if (shown.isEmpty()) return

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        shown.forEach { step ->
            var shakeX by remember(step.id, step.state) { mutableFloatStateOf(0f) }
            LaunchedEffect(step.state) {
                if (step.state == ThinkingStepState.FAILED && !reduceMotion) {
                    val offsets = listOf(-8f, 8f, -5f, 5f, 0f)
                    for (o in offsets) {
                        shakeX = o
                        delay(38L)
                    }
                }
            }
            val borderColor = when (step.state) {
                ThinkingStepState.ACTIVE -> accent
                ThinkingStepState.DONE -> Color(0xFF10B981)
                ThinkingStepState.FAILED -> Color(0xFFEF4444)
            }
            val alpha = when (step.state) {
                ThinkingStepState.ACTIVE -> 1f
                ThinkingStepState.DONE -> 0.72f
                ThinkingStepState.FAILED -> 0.95f
            }
            StatusBubbleSurface(
                accent = borderColor,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.offset { IntOffset(shakeX.roundToInt(), 0) }
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = (10f * scale).dp,
                        vertical = (5f * scale).dp
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when (step.state) {
                        ThinkingStepState.ACTIVE -> {
                            Box(
                                modifier = Modifier
                                    .size((7f * scale).dp)
                                    .background(accent, CircleShape)
                            )
                        }
                        ThinkingStepState.DONE -> {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = "Done",
                                tint = Color(0xFF10B981),
                                modifier = Modifier.size((13f * scale).dp)
                            )
                        }
                        ThinkingStepState.FAILED -> {
                            Icon(
                                Icons.Rounded.ErrorOutline,
                                contentDescription = "Failed",
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size((13f * scale).dp)
                            )
                        }
                    }
                    Text(
                        text = step.label,
                        color = Color.White.copy(alpha = alpha),
                        fontSize = (11f * scale).sp,
                        fontWeight = if (step.state == ThinkingStepState.ACTIVE) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Brief pill shown when a task or Live session ends (only when device is unlocked).
 */
@Composable
fun SessionEndPill(
    eventId: Long,
    text: String,
    durationMs: Int,
    accent: Color,
    modifier: Modifier = Modifier
) {
    var visible by remember(eventId) { mutableStateOf(eventId > 0L && text.isNotBlank()) }
    LaunchedEffect(eventId) {
        if (eventId > 0L && text.isNotBlank()) {
            visible = true
            delay(durationMs.toLong().coerceIn(1000L, 6000L))
            visible = false
        }
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.9f),
        exit = fadeOut(tween(260)) + scaleOut(targetScale = 0.92f),
        modifier = modifier
    ) {
        StatusBubbleSurface(accent = accent, shape = RoundedCornerShape(99.dp)) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(15.dp)
                )
                Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Pop-in Bluetooth / phone mic badge triggered on headset connect/disconnect.
 */
@Composable
fun BluetoothRouteBadge(
    eventId: Long,
    connected: Boolean,
    showIcon: Boolean,
    accent: Color,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    if (!showIcon) return
    var visible by remember(eventId) { mutableStateOf(eventId > 0L) }
    LaunchedEffect(eventId) {
        if (eventId > 0L) {
            visible = true
            delay(2600L)
            visible = false
        }
    }
    val enterAnim = if (reduceMotion) fadeIn(tween(120)) else {
        fadeIn(tween(160)) + scaleIn(
            initialScale = 0.55f,
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)
        )
    }
    AnimatedVisibility(
        visible = visible,
        enter = enterAnim,
        exit = fadeOut(tween(220)),
        modifier = modifier
    ) {
        val badgeColor = if (connected) accent else Color(0xFFF59E0B)
        StatusBubbleSurface(accent = badgeColor, shape = RoundedCornerShape(99.dp)) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    if (connected) Icons.Rounded.BluetoothAudio else Icons.Rounded.PhoneAndroid,
                    contentDescription = if (connected) "Bluetooth mic connected" else "Using phone mic",
                    tint = badgeColor,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    if (connected) "Bluetooth mic" else "Phone mic",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/**
 * Soft 4-edge touch-transparent screen glow indicating listening / speaking / thinking state.
 */
@Composable
fun ScreenEdgeGlow(
    status: AgentStatus,
    liveConnected: Boolean,
    liveSpeaking: Boolean,
    muted: Boolean,
    listeningColor: Color,
    speakingColor: Color,
    thinkingColor: Color,
    thicknessDp: Dp,
    brightness: Float,
    muteFadeMs: Int,
    reduceMotion: Boolean,
    autoDim: Boolean,
    modifier: Modifier = Modifier
) {
    val active = liveConnected ||
        status == AgentStatus.LISTENING ||
        status == AgentStatus.THINKING ||
        status == AgentStatus.PLANNING ||
        status == AgentStatus.ACTING
    if (!active) return

    val muteMix by animateFloatAsState(
        targetValue = if (muted) 1f else 0f,
        animationSpec = tween(if (reduceMotion) 80 else muteFadeMs.coerceIn(100, 1000)),
        label = "eg_mute"
    )
    val baseColor = when {
        liveSpeaking -> speakingColor
        status == AgentStatus.THINKING || status == AgentStatus.PLANNING || status == AgentStatus.ACTING -> thinkingColor
        else -> listeningColor
    }
    val glowColor = lerp(baseColor, Color(0xFF64748B), muteMix)
    val effectiveAlpha = (brightness.coerceIn(0.1f, 1f) * (if (autoDim) 0.55f else 1f) * (1f - muteMix * 0.65f))

    val angle = if (reduceMotion) 0f else {
        val inf = rememberInfiniteTransition(label = "eg_inf")
        val a by inf.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(3400, easing = LinearEasing), RepeatMode.Restart),
            label = "eg_angle"
        )
        a
    }
    val pulse = if (reduceMotion) 1f else (0.84f + 0.16f * sin(angle))
    val c = glowColor.copy(alpha = (effectiveAlpha * pulse).coerceIn(0f, 0.9f))
    val cAlt = glowColor.copy(alpha = (effectiveAlpha * 0.55f * (0.84f + 0.16f * cos(angle))).coerceIn(0f, 0.9f))

    Canvas(modifier = modifier.fillMaxSize()) {
        val t = thicknessDp.toPx().coerceAtLeast(4f)
        // Top
        drawRect(
            brush = Brush.verticalGradient(listOf(c, Color.Transparent), startY = 0f, endY = t * 2.2f),
            topLeft = Offset.Zero,
            size = Size(size.width, t * 2.2f)
        )
        // Bottom
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Transparent, cAlt), startY = size.height - t * 2.2f, endY = size.height),
            topLeft = Offset(0f, size.height - t * 2.2f),
            size = Size(size.width, t * 2.2f)
        )
        // Left
        drawRect(
            brush = Brush.horizontalGradient(listOf(cAlt, Color.Transparent), startX = 0f, endX = t * 2f),
            topLeft = Offset.Zero,
            size = Size(t * 2f, size.height)
        )
        // Right
        drawRect(
            brush = Brush.horizontalGradient(listOf(Color.Transparent, c), startX = size.width - t * 2f, endX = size.width),
            topLeft = Offset(size.width - t * 2f, 0f),
            size = Size(t * 2f, size.height)
        )
    }
}
