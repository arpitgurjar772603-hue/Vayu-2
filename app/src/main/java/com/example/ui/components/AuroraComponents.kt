package com.example.ui.components

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.core.AgentStatus
import com.example.core.PlanStepStatus
import com.example.core.PlanStepUi
import com.example.ui.theme.NeonViolet
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private data class Particle(
    val x: Float,
    val y: Float,
    val speed: Float,
    val radius: Float,
    val phase: Float
)

@Composable
fun AuroraBackground(
    accent: Color,
    reduceMotion: Boolean,
    animationSpeed: Float = 1f,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember { mutableStateOf(true) }
    var tiltX by remember { mutableFloatStateOf(0f) }
    var tiltY by remember { mutableFloatStateOf(0f) }
    var touchOffset by remember { mutableStateOf(Offset.Zero) }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            isResumed = event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_START
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(reduceMotion, isResumed) {
        if (reduceMotion || !isResumed) return@DisposableEffect onDispose {}
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                tiltX = (event.values[0] * 0.08f).coerceIn(-1f, 1f)
                tiltY = (event.values[1] * 0.08f).coerceIn(-1f, 1f)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (accel != null) {
            sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { sm.unregisterListener(listener) }
    }

    val particles = remember {
        val rng = Random(42)
        List(28) {
            Particle(
                x = rng.nextFloat(),
                y = rng.nextFloat(),
                speed = 0.004f + rng.nextFloat() * 0.01f,
                radius = 1.6f + rng.nextFloat() * 2.8f,
                phase = rng.nextFloat() * 6.28f
            )
        }
    }

    val infinite = rememberInfiniteTransition(label = "aurora")
    val drift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = (14000f / animationSpeed.coerceIn(0.4f, 2f)).toInt(),
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "drift"
    )

    val activeDrift = if (reduceMotion || !isResumed) 0f else drift

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pos = event.changes.firstOrNull()?.position
                        if (pos != null && size.width > 0 && size.height > 0) {
                            touchOffset = Offset(
                                (pos.x / size.width - 0.5f) * 0.06f,
                                (pos.y / size.height - 0.5f) * 0.06f
                            )
                        }
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val angle = activeDrift * 2f * PI.toFloat()
            val blobAlpha = if (isDark) 0.22f else 0.14f
            val c1 = Offset(
                size.width * (0.28f + 0.14f * sin(angle) + tiltX * 0.04f + touchOffset.x),
                size.height * (0.22f + 0.08f * cos(angle) + tiltY * 0.03f + touchOffset.y)
            )
            val c2 = Offset(
                size.width * (0.76f + 0.12f * cos(angle * 0.9f) - tiltX * 0.03f),
                size.height * (0.64f + 0.10f * sin(angle * 0.9f) - tiltY * 0.03f)
            )
            val c3 = Offset(
                size.width * (0.48f + 0.18f * sin(angle * 0.7f + 1.4f) + tiltX * 0.02f),
                size.height * (0.86f + 0.07f * cos(angle * 1.1f) - tiltY * 0.02f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = blobAlpha), Color.Transparent),
                    center = c1,
                    radius = size.maxDimension * 0.48f
                ),
                center = c1,
                radius = size.maxDimension * 0.48f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(NeonViolet.copy(alpha = blobAlpha * 0.9f), Color.Transparent),
                    center = c2,
                    radius = size.maxDimension * 0.52f
                ),
                center = c2,
                radius = size.maxDimension * 0.52f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0EA5E9).copy(alpha = blobAlpha * 0.65f), Color.Transparent),
                    center = c3,
                    radius = size.maxDimension * 0.44f
                ),
                center = c3,
                radius = size.maxDimension * 0.44f
            )

            if (!reduceMotion && isResumed) {
                particles.forEach { p ->
                    val px = ((p.x + activeDrift * p.speed * 18f + tiltX * 0.05f + touchOffset.x) % 1f + 1f) % 1f
                    val py = ((p.y + activeDrift * p.speed * 12f + tiltY * 0.04f + touchOffset.y) % 1f + 1f) % 1f
                    val alpha = (0.14f + 0.12f * sin(angle * 2f + p.phase)).coerceIn(0.05f, 0.35f)
                    drawCircle(
                        color = accent.copy(alpha = alpha),
                        radius = p.radius,
                        center = Offset(px * size.width, py * size.height)
                    )
                }
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground
        ) {
            content()
        }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    accentBorder: Color? = null,
    content: @Composable () -> Unit
) {
    LiquidGlassCard(
        modifier = modifier,
        accentBorder = accentBorder,
        content = content
    )
}

/**
 * Animated Vayu geometric wave logo that draws its stroke, fills with color,
 * and sweeps a soft specular highlight across it.
 */
@Composable
fun VayuLogoAnimated(
    accent: Color,
    modifier: Modifier = Modifier,
    size: Dp = 110.dp,
    progressOverride: Float? = null
) {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (progressOverride == null) {
            anim.animateTo(1f, tween(1350))
        }
    }
    val p = progressOverride ?: anim.value

    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val emblemPath = Path().apply {
            moveTo(w * 0.22f, h * 0.22f)
            lineTo(w * 0.72f, h * 0.44f)
            lineTo(w * 0.50f, h * 0.53f)
            lineTo(w * 0.40f, h * 0.78f)
            close()
        }

        // Glow aura
        drawCircle(
            brush = Brush.radialGradient(
                listOf(accent.copy(alpha = 0.28f * p), NeonViolet.copy(alpha = 0.16f * p), Color.Transparent),
                radius = w * 0.58f
            ),
            radius = w * 0.58f
        )

        // Stroke draw phase (0..0.55)
        val strokeProg = (p / 0.55f).coerceIn(0f, 1f)
        val pm = PathMeasure()
        pm.setPath(emblemPath, true)
        val partial = Path()
        pm.getSegment(0f, pm.length * strokeProg, partial, true)
        drawPath(
            path = partial,
            brush = Brush.linearGradient(listOf(accent, NeonViolet)),
            style = Stroke(width = w * 0.045f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Fill phase (0.4..0.8)
        val fillAlpha = ((p - 0.35f) / 0.45f).coerceIn(0f, 1f)
        if (fillAlpha > 0f) {
            drawPath(
                path = emblemPath,
                brush = Brush.linearGradient(listOf(accent.copy(alpha = fillAlpha), NeonViolet.copy(alpha = fillAlpha)))
            )
        }

        // Soundwave arcs
        val waveAlpha = ((p - 0.5f) / 0.45f).coerceIn(0f, 1f)
        if (waveAlpha > 0f) {
            for (i in 1..2) {
                val r = w * (0.28f + i * 0.11f)
                drawArc(
                    color = accent.copy(alpha = waveAlpha * (0.9f - i * 0.22f)),
                    startAngle = -55f,
                    sweepAngle = 80f,
                    useCenter = false,
                    topLeft = Offset(w * 0.56f - r * 0.5f, h * 0.42f - r * 0.5f),
                    size = androidx.compose.ui.geometry.Size(r, r),
                    style = Stroke(width = w * 0.036f, cap = StrokeCap.Round)
                )
            }
        }
    }
}

@Composable
fun AgentStateMotionBadge(
    status: AgentStatus,
    accent: Color,
    amplitude: Float = 0f,
    modifier: Modifier = Modifier
) {
    val inf = rememberInfiniteTransition(label = "state_motion")
    val t by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "t"
    )
    val shakeX = if (status == AgentStatus.ERROR) sin(t * 16f) * 3f else 0f

    Canvas(
        modifier = modifier
            .size(22.dp)
            .offset { IntOffset(shakeX.roundToInt(), 0) }
    ) {
        val c = Offset(size.width / 2f, size.height / 2f)
        when (status) {
            AgentStatus.IDLE -> {
                val pulse = 0.5f + 0.5f * sin(t * 2f * PI.toFloat())
                drawCircle(accent.copy(alpha = 0.25f + pulse * 0.25f), size.minDimension * (0.34f + pulse * 0.14f), c)
                drawCircle(accent, size.minDimension * 0.2f, c)
            }
            AgentStatus.LISTENING -> {
                val bars = 4
                val bw = size.width / 7f
                for (i in 0 until bars) {
                    val wave = 0.35f + 0.65f * kotlin.math.abs(sin(t * 6f + i * 1.1f))
                    val bh = size.height * (0.28f + wave * (0.45f + amplitude * 0.25f))
                    val x = (i + 1) * (size.width / 5f)
                    drawLine(accent, Offset(x, c.y - bh / 2f), Offset(x, c.y + bh / 2f), bw, StrokeCap.Round)
                }
            }
            AgentStatus.THINKING, AgentStatus.PLANNING -> {
                for (i in 0 until 3) {
                    val ang = t * 2f * PI.toFloat() + i * 2.094f
                    val p = Offset(c.x + cos(ang) * size.minDimension * 0.33f, c.y + sin(ang) * size.minDimension * 0.33f)
                    drawCircle(accent, size.minDimension * 0.12f, p)
                }
            }
            AgentStatus.ACTING -> {
                val x = size.width * (0.2f + t * 0.6f)
                drawLine(accent.copy(alpha = 0.45f), Offset(size.width * 0.15f, c.y), Offset(x, c.y), 4f, StrokeCap.Round)
                drawCircle(accent, size.minDimension * 0.2f, Offset(x, c.y))
            }
            AgentStatus.SUCCESS -> {
                val tick = Path().apply {
                    moveTo(size.width * 0.2f, size.height * 0.54f)
                    lineTo(size.width * 0.42f, size.height * 0.76f)
                    lineTo(size.width * 0.82f, size.height * 0.28f)
                }
                drawPath(tick, StatusEmerald, style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            AgentStatus.ERROR -> {
                drawCircle(StatusRose.copy(alpha = 0.28f), size.minDimension * 0.46f, c)
                drawCircle(StatusRose, size.minDimension * 0.24f, c)
            }
            else -> {
                drawCircle(accent, size.minDimension * 0.24f, c)
            }
        }
    }
}

@Composable
fun AnimatedPlanChecklist(
    steps: List<PlanStepUi>,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        steps.forEachIndexed { idx, step ->
            var visible by remember(step.number, step.goal) { mutableStateOf(false) }
            LaunchedEffect(step.number, step.goal) {
                delay(idx * 65L)
                visible = true
            }
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 3 }
            ) {
                val border = when (step.status) {
                    PlanStepStatus.RUNNING -> accent
                    PlanStepStatus.DONE -> StatusEmerald.copy(alpha = 0.7f)
                    PlanStepStatus.FAILED -> StatusRose
                    else -> MaterialTheme.colorScheme.outline
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val badgeColor = when (step.status) {
                            PlanStepStatus.DONE -> StatusEmerald
                            PlanStepStatus.RUNNING -> accent
                            PlanStepStatus.FAILED -> StatusRose
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        if (step.status == PlanStepStatus.FAILED) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Retry", tint = StatusRose, modifier = Modifier.size(18.dp))
                        } else {
                            AgentStateMotionBadge(
                                status = when (step.status) {
                                    PlanStepStatus.DONE -> AgentStatus.SUCCESS
                                    PlanStepStatus.RUNNING -> AgentStatus.THINKING
                                    else -> AgentStatus.IDLE
                                },
                                accent = badgeColor
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${step.number}. ${step.goal}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (step.app.isNotBlank()) {
                                Text(step.app, style = MaterialTheme.typography.labelSmall, color = badgeColor)
                            }
                        }
                    }
                }
            }
        }
    }
}
