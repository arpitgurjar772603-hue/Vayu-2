package com.example.ui.threed

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.AgentStatus
import com.example.core.OrbStyle
import com.example.core.OrbTheme
import com.example.ui.components.VayuOrb
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Runtime parameters shared across Vayu 3D orb rendering.
 */
data class Orb3DParams(
    val style: OrbStyle = OrbStyle.SATURN,
    val primaryColor: Color = Color(OrbTheme.CYAN.primaryHex),
    val secondaryColor: Color = Color(OrbTheme.CYAN.secondaryHex),
    val audioLevel: Float = 0f,
    val activeEnergy: Float = 0f,
    val isRunning: Boolean = false,
    val isError: Boolean = false,
    val muted: Boolean = false,
    val rotationSpeed: Float = 1.0f,
    val tiltDeg: Float = 18f,
    val ringIntensity: Float = 1.25f,
    val particleDensity: Float = 1.25f,
    val audioReactivity: Float = 1.25f,
    val glowIntensity: Float = 1.25f
)

/**
 * Black-box-free, GPU-accelerated true-3D cosmic Vayu Orb built purely in Jetpack Compose.
 *
 * Uses the user's exact transparent cosmic photos & animated GIF frames (black backgrounds removed)
 * composited directly inside Compose with 3D perspective transforms (cameraDistance, rotationX/Y/Z),
 * full 360-degree drag-to-orbit with inertia, double-tap angle reset, live audio reactivity,
 * ambient glow aura, and orbiting cosmic dust particles.
 *
 * NEVER uses GLSurfaceView so it can never render an opaque black square on any Android GPU/ROM.
 * Always stays active with zero battery/thermal throttling.
 */
@Composable
fun VayuOrb3DView(
    status: AgentStatus,
    liveSpeaking: Boolean,
    audioLevel: Float,
    muted: Boolean,
    style: OrbStyle,
    theme: OrbTheme,
    sizeDp: Dp = 236.dp,
    rotationSpeed: Float = 1.0f,
    tiltDeg: Float = 18f,
    ringIntensity: Float = 1.25f,
    particleDensity: Float = 1.25f,
    audioReactivity: Float = 1.25f,
    glowIntensity: Float = 1.25f,
    interactiveOrbit: Boolean = true,
    onTap: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val spec = remember(style) { OrbAssetCatalog.specFor(style) }

    // Continuous simulation clock + smooth inertia for full 360° movable 3D orbit
    var userYaw by remember { mutableFloatStateOf(0f) }
    var userPitch by remember { mutableFloatStateOf(0f) }
    var velYaw by remember { mutableFloatStateOf(0f) }
    var velPitch by remember { mutableFloatStateOf(0f) }
    var simTime by remember { mutableFloatStateOf(0f) }

    // Load animated GIF frames asynchronously (cached in memory so switching back is instant)
    var gifFrames by remember(spec.gifAssetDir) {
        mutableStateOf(spec.gifAssetDir?.let { OrbAssetCatalog.getCachedGifFrames(it) }.orEmpty())
    }
    var gifFrameIdx by remember(spec.gifAssetDir) { mutableIntStateOf(0) }

    LaunchedEffect(spec.gifAssetDir, spec.gifFrameCount) {
        val dir = spec.gifAssetDir ?: return@LaunchedEffect
        if (gifFrames.isEmpty()) {
            gifFrames = OrbAssetCatalog.loadGifFrames(context, dir, spec.gifFrameCount)
        }
    }

    LaunchedEffect(spec.gifAssetDir, gifFrames.size, rotationSpeed) {
        val frames = gifFrames
        if (spec.gifAssetDir == null || frames.isEmpty()) return@LaunchedEffect
        val speed = rotationSpeed.coerceIn(0.25f, 4.0f)
        val frameMs = (spec.gifFrameDurationMs / speed).toLong().coerceIn(22L, 140L)
        while (true) {
            gifFrameIdx = (gifFrameIdx + 1) % frames.size
            delay(frameMs)
        }
    }

    // Smooth continuous frame clock for silky 60/120fps 3D motion + drag momentum
    LaunchedEffect(rotationSpeed) {
        var lastNs = 0L
        val speed = rotationSpeed.coerceIn(0.15f, 4.0f)
        while (true) {
            withFrameNanos { ns ->
                if (lastNs != 0L) {
                    val dt = ((ns - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    simTime += dt * speed
                    if (abs(velYaw) > 0.02f || abs(velPitch) > 0.02f) {
                        userYaw += velYaw * dt * 60f
                        userPitch = (userPitch + velPitch * dt * 60f).coerceIn(-68f, 68f)
                        val damping = 0.93f
                        velYaw *= damping
                        velPitch *= damping
                    } else {
                        velYaw = 0f
                        velPitch = 0f
                    }
                }
                lastNs = ns
            }
        }
    }

    val isThinking = status == AgentStatus.THINKING || status == AgentStatus.PLANNING || status == AgentStatus.ACTING
    val isListening = status == AgentStatus.LISTENING
    val isError = status == AgentStatus.ERROR

    val amp = if (muted) 0f else (audioLevel.coerceIn(0f, 1f) * audioReactivity.coerceIn(0f, 1.8f)).coerceIn(0f, 1.4f)
    val smoothAmp by animateFloatAsState(amp, tween(90), label = "orb_amp")
    val muteMix by animateFloatAsState(if (muted) 1f else 0f, tween(320), label = "orb_mute")

    val basePrimary = lerp(Color(theme.primaryHex), Color(0xFF94A3B8), muteMix * 0.72f)
    val ambientCol = lerp(Color(spec.ambientColorHex), basePrimary, 0.35f)
    val primary = if (isError) lerp(ambientCol, Color(0xFFEF4444), 0.78f) else ambientCol
    val secondary = lerp(Color(theme.secondaryHex), Color(0xFF334155), muteMix * 0.72f)

    // Smooth 3D gimbal rotation angles
    val bobY = sin(simTime * 1.45f) * 6f
    val breatheScale = 1f + 0.032f * sin(simTime * 1.8f) + smoothAmp * 0.085f
    val autoYaw = if (spec.motionKind == OrbMotionKind.SPIN_FACE_ON) {
        sin(simTime * 0.65f) * 14f
    } else {
        sin(simTime * 0.85f) * 20f
    }
    val autoPitch = if (spec.motionKind == OrbMotionKind.SPIN_FACE_ON) {
        cos(simTime * 0.55f) * 12f
    } else {
        cos(simTime * 0.72f) * 13f
    }
    val autoRoll = when (spec.motionKind) {
        OrbMotionKind.SPIN_FACE_ON -> (simTime * 22f) % 360f
        OrbMotionKind.GIMBAL_FLOAT -> sin(simTime * 0.5f) * 5.5f
    }

    val totalYaw = autoYaw + userYaw
    val totalPitch = (autoPitch + userPitch + tiltDeg * 0.35f).coerceIn(-75f, 75f)
    val totalRoll = autoRoll

    // Precomputed subtle star specks around the cosmic object
    val stars = remember {
        List(28) { i ->
            val a = i * 2.39996f
            val rr = 0.38f + (i % 7) * 0.022f
            Triple(a, rr, 1.4f + (i % 3) * 1.0f)
        }
    }

    val colorFilter = remember(muted, isError) {
        when {
            muted -> ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.28f) })
            else -> null
        }
    }

    val gestureMod = if (interactiveOrbit || onTap != null) {
        Modifier
            .pointerInput(interactiveOrbit) {
                if (interactiveOrbit) {
                    detectDragGestures(
                        onDragEnd = { },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val dyaw = dragAmount.x * 0.42f
                            val dpitch = -dragAmount.y * 0.34f
                            userYaw += dyaw
                            userPitch = (userPitch + dpitch).coerceIn(-68f, 68f)
                            velYaw = dyaw * 0.35f
                            velPitch = dpitch * 0.30f
                        }
                    )
                }
            }
            .pointerInput(interactiveOrbit, onTap) {
                detectTapGestures(
                    onDoubleTap = if (interactiveOrbit) {
                        {
                            userYaw = 0f
                            userPitch = 0f
                            velYaw = 0f
                            velPitch = 0f
                        }
                    } else null,
                    onTap = { onTap?.invoke() }
                )
            }
    } else Modifier

    Box(
        modifier = modifier
            .size(sizeDp)
            .then(gestureMod),
        contentAlignment = Alignment.Center
    ) {
        // Layer 1: Ambient cosmic glow aura + audio pulse ring + orbiting star dust
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val minD = size.minDimension
            val glowScale = glowIntensity.coerceIn(0.2f, 1.8f)

            // Soft radial nebula glow behind the floating transparent object
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primary.copy(alpha = (0.34f + smoothAmp * 0.24f) * glowScale.coerceAtMost(1.3f)),
                        secondary.copy(alpha = 0.14f * glowScale.coerceAtMost(1.2f)),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = minD * (0.50f + smoothAmp * 0.06f)
                ),
                radius = minD * 0.52f,
                center = Offset(cx, cy)
            )

            // Orbiting twinkling cosmic star specks
            val starCount = (particleDensity.coerceIn(0.1f, 1.6f) * 18f).toInt().coerceIn(2, stars.size)
            for (i in 0 until starCount) {
                val (baseAng, distF, dotR) = stars[i]
                val ang = baseAng + simTime * (0.18f + (i % 4) * 0.07f) * (if (i % 2 == 0) 1f else -0.7f)
                val px = cx + cos(ang) * minD * distF
                val py = cy + sin(ang) * minD * distF * 0.90f
                val twinkle = 0.35f + 0.65f * abs(sin(simTime * (1.8f + i * 0.25f)))
                drawCircle(
                    color = (if (i % 3 == 0) Color.White else primary).copy(alpha = twinkle * 0.68f),
                    radius = dotR * (minD / 220f).coerceIn(0.6f, 1.4f),
                    center = Offset(px, py)
                )
            }

            // Audio-reactive ring wave
            if ((liveSpeaking || isListening || smoothAmp > 0.05f) && !muted) {
                val waveAlpha = (0.28f + smoothAmp * 0.48f) * ringIntensity.coerceIn(0.2f, 1.5f).coerceAtMost(1.1f)
                drawCircle(
                    color = primary.copy(alpha = waveAlpha.coerceAtMost(0.85f)),
                    radius = minD * (0.43f + smoothAmp * 0.045f),
                    center = Offset(cx, cy),
                    style = Stroke(width = (2.dp.toPx() * (0.8f + smoothAmp)).coerceAtMost(5.dp.toPx()))
                )
            }

            // Active thinking orbital arc
            if (isThinking && !muted) {
                val deg = (simTime * 110f) % 360f
                drawArc(
                    color = primary.copy(alpha = 0.85f),
                    startAngle = deg,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = Offset(cx - minD * 0.46f, cy - minD * 0.46f),
                    size = androidx.compose.ui.geometry.Size(minD * 0.92f, minD * 0.92f),
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // Layer 2: True-3D perspective transforming exact cosmic asset OR procedural style
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    cameraDistance = 14f * density
                    rotationY = totalYaw
                    rotationX = totalPitch
                    rotationZ = totalRoll
                    translationY = bobY * (sizeDp.value / 236f)
                    val s = breatheScale * spec.scaleMultiplier
                    scaleX = s
                    scaleY = s
                },
            contentAlignment = Alignment.Center
        ) {
            when {
                spec.gifAssetDir != null && gifFrames.isNotEmpty() -> {
                    val frame: ImageBitmap = gifFrames[gifFrameIdx % gifFrames.size]
                    Image(
                        bitmap = frame,
                        contentDescription = style.label,
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        modifier = Modifier.fillMaxSize(0.96f)
                    )
                }

                spec.drawableRes != null -> {
                    Image(
                        painter = painterResource(spec.drawableRes),
                        contentDescription = style.label,
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        modifier = Modifier.fillMaxSize(0.95f)
                    )
                }

                spec.fallbackDrawableRes != null -> {
                    Image(
                        painter = painterResource(spec.fallbackDrawableRes),
                        contentDescription = style.label,
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        modifier = Modifier.fillMaxSize(0.95f)
                    )
                }

                else -> {
                    VayuOrb(
                        status = status,
                        liveSpeaking = liveSpeaking,
                        audioLevel = audioLevel,
                        muted = muted,
                        style = style,
                        theme = theme,
                        sizeDp = sizeDp * 0.94f,
                        reduceMotion = false
                    )
                }
            }
        }
    }
}
