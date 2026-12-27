package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.AgentStatus
import com.example.core.OrbStyle
import com.example.core.OrbTheme
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Glowing layered 3D-looking Vayu Orb reacting smoothly to agent state and audio energy.
 * Styles: Glass, Plasma, Particles.
 */
@Composable
fun VayuOrb(
    status: AgentStatus,
    liveSpeaking: Boolean,
    audioLevel: Float,
    muted: Boolean,
    style: OrbStyle,
    theme: OrbTheme,
    sizeDp: Dp = 132.dp,
    muteFadeMs: Int = 380,
    reduceMotion: Boolean = false,
    pauseReason: com.example.core.MicPauseReason = com.example.core.MicPauseReason.NONE,
    orbTouchEnabled: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isListening = status == AgentStatus.LISTENING && pauseReason == com.example.core.MicPauseReason.NONE
    val isThinking = status == AgentStatus.THINKING || status == AgentStatus.PLANNING || status == AgentStatus.ACTING
    val isError = status == AgentStatus.ERROR

    // Brief red flash when entering ERROR, then calm back down
    var errorFlash by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isError) {
        if (isError) {
            errorFlash = 1f
            delay(520L)
            errorFlash = 0f
        } else {
            errorFlash = 0f
        }
    }

    val flashAlpha by animateFloatAsState(
        targetValue = errorFlash,
        animationSpec = tween(durationMillis = 360),
        label = "orb_err"
    )
    val muteMix by animateFloatAsState(
        targetValue = if (muted) 1f else 0f,
        animationSpec = tween(durationMillis = if (reduceMotion) 80 else muteFadeMs.coerceIn(100, 1000)),
        label = "orb_mute"
    )
    val scaleTarget = when {
        muted -> 0.90f
        liveSpeaking -> (1.03f + audioLevel.coerceIn(0f, 1f) * 0.10f)
        isListening -> (1.02f + audioLevel.coerceIn(0f, 1f) * 0.08f)
        isThinking -> 0.98f
        else -> 0.95f
    }
    val smoothScale by animateFloatAsState(
        targetValue = scaleTarget,
        animationSpec = tween(durationMillis = 220),
        label = "orb_scale"
    )

    val phase = if (reduceMotion) {
        0f
    } else {
        val inf = rememberInfiniteTransition(label = "orb_inf")
        val p by inf.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (isThinking) 2200 else 4400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "orb_phase"
        )
        p
    }

    val basePrimary = lerp(Color(theme.primaryHex), Color(0xFF94A3B8), muteMix)
    val baseSecondary = lerp(Color(theme.secondaryHex), Color(0xFF475569), muteMix)
    val primary = lerp(basePrimary, Color(0xFFEF4444), flashAlpha * 0.85f)
    val secondary = lerp(baseSecondary, Color(0xFFB91C1C), flashAlpha * 0.75f)

    Canvas(modifier = modifier.size(sizeDp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val idleBreath = if (reduceMotion) 1f else (1f + 0.03f * sin(phase))
        val r = (size.minDimension * 0.37f) * smoothScale * idleBreath
        val amp = audioLevel.coerceIn(0f, 1f)

        // Outer ambient aura
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primary.copy(alpha = 0.42f * (1f - muteMix * 0.6f)), Color.Transparent),
                center = Offset(cx, cy),
                radius = r * 1.55f
            ),
            radius = r * 1.55f,
            center = Offset(cx, cy)
        )

        when (style) {
            OrbStyle.GLASS -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.55f),
                            primary.copy(alpha = 0.72f),
                            secondary.copy(alpha = 0.85f)
                        ),
                        center = Offset(cx - r * 0.28f, cy - r * 0.3f),
                        radius = r * 1.35f
                    ),
                    radius = r,
                    center = Offset(cx, cy)
                )
                // Gloss rim highlight
                drawCircle(
                    color = Color.White.copy(alpha = 0.34f),
                    radius = r * 0.96f,
                    center = Offset(cx, cy),
                    style = Stroke(width = (r * 0.06f).coerceAtLeast(1.5f))
                )
                // Inner floating crescent specular
                drawCircle(
                    color = Color.White.copy(alpha = 0.36f),
                    radius = r * 0.28f,
                    center = Offset(cx - r * 0.30f, cy - r * 0.32f)
                )
            }

            OrbStyle.PLASMA -> {
                val lobeOffset = r * 0.22f
                val p1 = Offset(cx + cos(phase) * lobeOffset, cy + sin(phase * 1.3f) * lobeOffset)
                val p2 = Offset(cx + cos(phase + 2.1f) * lobeOffset, cy + sin(phase * 0.9f + 1.8f) * lobeOffset)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primary.copy(alpha = 0.95f), secondary.copy(alpha = 0.55f), Color.Transparent),
                        center = p1,
                        radius = r * 1.15f
                    ),
                    radius = r * 1.05f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.65f), secondary.copy(alpha = 0.75f), Color.Transparent),
                        center = p2,
                        radius = r * 0.95f
                    ),
                    radius = r * 0.95f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.PARTICLES -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primary.copy(alpha = 0.65f), secondary.copy(alpha = 0.25f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.05f
                    ),
                    radius = r * 0.92f,
                    center = Offset(cx, cy)
                )
                val count = 18
                for (i in 0 until count) {
                    val angle = phase * (if (i % 2 == 0) 1f else -0.8f) + (i * (2f * PI / count).toFloat())
                    val orbit = r * (0.48f + 0.44f * ((i % 3) / 2f) + amp * 0.14f)
                    val px = cx + cos(angle) * orbit
                    val py = cy + sin(angle) * orbit * (if (isThinking) 0.72f else 0.95f)
                    val dotR = (r * (0.055f + 0.03f * (i % 2))).coerceAtLeast(2f)
                    drawCircle(
                        color = if (i % 2 == 0) primary else Color.White.copy(alpha = 0.85f),
                        radius = dotR,
                        center = Offset(px, py)
                    )
                }
            }

            OrbStyle.SATURN, OrbStyle.DYSON_SPHERE -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.45f), primary.copy(alpha = 0.82f), secondary.copy(alpha = 0.92f)),
                        center = Offset(cx - r * 0.22f, cy - r * 0.25f),
                        radius = r * 1.1f
                    ),
                    radius = r * 0.76f,
                    center = Offset(cx, cy)
                )
                drawOval(
                    color = primary.copy(alpha = 0.75f),
                    topLeft = Offset(cx - r * 1.32f, cy - r * 0.34f),
                    size = androidx.compose.ui.geometry.Size(r * 2.64f, r * 0.68f),
                    style = Stroke(width = (r * 0.12f).coerceAtLeast(2f))
                )
                drawOval(
                    color = Color.White.copy(alpha = 0.4f),
                    topLeft = Offset(cx - r * 1.16f, cy - r * 0.26f),
                    size = androidx.compose.ui.geometry.Size(r * 2.32f, r * 0.52f),
                    style = Stroke(width = (r * 0.04f).coerceAtLeast(1.2f))
                )
            }

            OrbStyle.BLACK_HOLE -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFD580), primary.copy(alpha = 0.8f), secondary.copy(alpha = 0.25f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.35f
                    ),
                    radius = r * 1.3f,
                    center = Offset(cx, cy)
                )
                drawOval(
                    color = Color(0xFFFFE5B4).copy(alpha = 0.9f),
                    topLeft = Offset(cx - r * 1.38f, cy - r * 0.22f),
                    size = androidx.compose.ui.geometry.Size(r * 2.76f, r * 0.44f),
                    style = Stroke(width = (r * 0.11f).coerceAtLeast(2f))
                )
                drawCircle(
                    color = Color(0xFF030509),
                    radius = r * 0.62f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = Color(0xFFFFE29A).copy(alpha = 0.85f),
                    radius = r * 0.65f,
                    center = Offset(cx, cy),
                    style = Stroke(width = (r * 0.045f).coerceAtLeast(1.5f))
                )
            }

            OrbStyle.EXOPLANET, OrbStyle.STAR_PULSAR, OrbStyle.GALAXY, OrbStyle.NEBULA -> {
                val lobeOffset = r * 0.18f
                val p1 = Offset(cx + cos(phase) * lobeOffset, cy + sin(phase) * lobeOffset)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.72f), primary.copy(alpha = 0.9f), secondary.copy(alpha = 0.75f), Color.Transparent),
                        center = p1,
                        radius = r * 1.2f
                    ),
                    radius = r,
                    center = Offset(cx, cy)
                )
                drawOval(
                    color = primary.copy(alpha = 0.6f),
                    topLeft = Offset(cx - r * 1.28f, cy - r * 0.40f),
                    size = androidx.compose.ui.geometry.Size(r * 2.56f, r * 0.80f),
                    style = Stroke(width = (r * 0.06f).coerceAtLeast(1.5f))
                )
            }

            OrbStyle.MILKY_WAY -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFF3D1).copy(alpha = 0.95f), Color(0xFF60A5FA).copy(alpha = 0.55f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.25f
                    ),
                    radius = r * 1.25f,
                    center = Offset(cx, cy)
                )
                for (arm in 0..3) {
                    val path = Path()
                    val baseAngle = phase * 0.8f + arm * (PI.toFloat() / 2f)
                    for (s in 0..18) {
                        val t = s / 18f
                        val ang = baseAngle + t * 2.6f
                        val rr = r * (0.12f + t * 0.98f)
                        val px = cx + cos(ang) * rr
                        val py = cy + sin(ang) * rr * 0.58f
                        if (s == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    drawPath(
                        path = path,
                        color = if (arm % 2 == 0) Color(0xFF93C5FD).copy(alpha = 0.8f) else Color(0xFFF472B6).copy(alpha = 0.5f),
                        style = Stroke(width = (r * 0.07f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
                    )
                }
            }

            OrbStyle.ANDROMEDA -> {
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFEAB5).copy(alpha = 0.95f), Color(0xFF38BDF8).copy(alpha = 0.65f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.28f
                    ),
                    topLeft = Offset(cx - r * 1.28f, cy - r * 0.52f),
                    size = androidx.compose.ui.geometry.Size(r * 2.56f, r * 1.04f)
                )
                drawOval(
                    color = Color(0xFF7DD3FC).copy(alpha = 0.62f),
                    topLeft = Offset(cx - r * 1.12f, cy - r * 0.42f),
                    size = androidx.compose.ui.geometry.Size(r * 2.24f, r * 0.84f),
                    style = Stroke(width = (r * 0.05f).coerceAtLeast(1.4f))
                )
                // Companion dwarf galaxies M32 & M110
                drawCircle(Color(0xFFFFF3CC).copy(alpha = 0.85f), r * 0.08f, Offset(cx + r * 0.72f * cos(phase * 0.4f), cy - r * 0.48f))
                drawCircle(Color(0xFFFFE6B3).copy(alpha = 0.72f), r * 0.11f, Offset(cx - r * 0.78f * cos(phase * 0.3f), cy + r * 0.52f))
            }

            OrbStyle.QUASAR -> {
                // Twin relativistic jets
                drawLine(
                    brush = Brush.verticalGradient(listOf(Color.Transparent, Color.White, primary, Color.Transparent)),
                    start = Offset(cx, cy - r * 1.38f),
                    end = Offset(cx, cy + r * 1.38f),
                    strokeWidth = (r * 0.11f).coerceAtLeast(2.5f),
                    cap = StrokeCap.Round
                )
                drawOval(
                    color = primary.copy(alpha = 0.75f),
                    topLeft = Offset(cx - r * 1.2f, cy - r * 0.30f),
                    size = androidx.compose.ui.geometry.Size(r * 2.4f, r * 0.60f),
                    style = Stroke(width = (r * 0.08f).coerceAtLeast(2f))
                )
                drawCircle(
                    brush = Brush.radialGradient(listOf(Color.White, primary, Color.Transparent), Offset(cx, cy), r * 0.78f),
                    radius = r * 0.78f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.GLASS_BALL -> {
                // Optical glass ball: magnified center sheen, chromatic rim, top specular, bottom caustic
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.16f),
                            primary.copy(alpha = 0.18f),
                            secondary.copy(alpha = 0.34f),
                            Color.White.copy(alpha = 0.58f)
                        ),
                        center = Offset(cx, cy),
                        radius = r
                    ),
                    radius = r,
                    center = Offset(cx, cy)
                )
                // Chromatic aberration edge rings (R / G / B split)
                drawCircle(Color(0x66FF4D6D), r * 0.99f, Offset(cx - r * 0.015f, cy), style = Stroke((r * 0.045f).coerceAtLeast(1.2f)))
                drawCircle(Color(0x6600F5D4), r * 0.97f, Offset(cx + r * 0.015f, cy), style = Stroke((r * 0.045f).coerceAtLeast(1.2f)))
                // Fresnel rim
                drawCircle(Color.White.copy(alpha = 0.72f), r * 0.96f, Offset(cx, cy), style = Stroke((r * 0.04f).coerceAtLeast(1.3f)))
                // Top-left crisp studio specular
                drawOval(
                    color = Color.White.copy(alpha = 0.78f),
                    topLeft = Offset(cx - r * 0.52f, cy - r * 0.64f),
                    size = androidx.compose.ui.geometry.Size(r * 0.52f, r * 0.28f)
                )
                // Bottom caustic focus
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.65f + amp * 0.25f), primary.copy(alpha = 0.25f), Color.Transparent),
                        center = Offset(cx, cy + r * 0.66f),
                        radius = r * 0.36f
                    ),
                    topLeft = Offset(cx - r * 0.34f, cy + r * 0.52f),
                    size = androidx.compose.ui.geometry.Size(r * 0.68f, r * 0.26f)
                )
            }

            OrbStyle.SATURN_POLAR -> {
                // Top-down polar Saturn with concentric gold/blue rings & straight planet shadow
                val ringWidths = listOf(1.42f to 0.08f, 1.24f to 0.14f, 1.06f to 0.10f)
                ringWidths.forEachIndexed { idx, (mult, thick) ->
                    drawCircle(
                        color = (if (idx == 1) Color(0xFFE7CFA0) else Color(0xFF9FB8D8)).copy(alpha = 0.75f - idx * 0.1f),
                        radius = r * mult,
                        center = Offset(cx, cy),
                        style = Stroke(width = (r * thick).coerceAtLeast(2f))
                    )
                }
                // Straight planet shadow across bottom rings
                drawRect(
                    brush = Brush.verticalGradient(listOf(Color(0xE6000000), Color(0x88000000), Color.Transparent)),
                    topLeft = Offset(cx - r * 0.64f, cy),
                    size = androidx.compose.ui.geometry.Size(r * 1.28f, r * 1.5f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF7B9AB8), Color(0xFFD9B783), Color(0xFF423121), Color(0xFF0A0A0D)),
                        center = Offset(cx, cy - r * 0.22f),
                        radius = r * 0.92f
                    ),
                    radius = r * 0.66f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.JUPITER -> {
                // Classic terracotta/cream/slate Jupiter with Great Red Spot
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF7F7A70), Color(0xFFD8CCB8), Color(0xFFAD6D43),
                            Color(0xFF99ABB5), Color(0xFFE6DAC4), Color(0xFFB56E42),
                            Color(0xFFD4C6AE), Color(0xFF6B6A68)
                        ),
                        startY = cy - r,
                        endY = cy + r
                    ),
                    radius = r * 0.96f,
                    center = Offset(cx, cy)
                )
                // Great Red Spot
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFD95B2B), Color(0xFF9D3D1C)),
                        center = Offset(cx + r * 0.28f, cy + r * 0.28f),
                        radius = r * 0.26f
                    ),
                    topLeft = Offset(cx + r * 0.08f, cy + r * 0.16f),
                    size = androidx.compose.ui.geometry.Size(r * 0.44f, r * 0.24f)
                )
                // Night terminator shadow
                drawCircle(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color.Transparent, Color(0xCC000000)),
                        startX = cx - r,
                        endX = cx + r
                    ),
                    radius = r * 0.96f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.JUPITER_JUNO -> {
                // Juno electric cyan/teal polar swirls + fiery amber equatorial jet streams
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF0E7490), Color(0xFF22D3EE), Color(0xFFF5F3EB), Color(0xFFEA580C), Color(0xFF0891B2)),
                        start = Offset(cx - r, cy - r),
                        end = Offset(cx + r, cy + r)
                    ),
                    radius = r * 0.96f,
                    center = Offset(cx, cy)
                )
                drawOval(
                    color = Color(0xFFEA580C),
                    topLeft = Offset(cx + r * 0.06f, cy + r * 0.14f),
                    size = androidx.compose.ui.geometry.Size(r * 0.42f, r * 0.24f)
                )
                drawCircle(
                    brush = Brush.radialGradient(listOf(Color.Transparent, Color(0xAA02101A)), Offset(cx - r * 0.2f, cy - r * 0.2f), r * 1.15f),
                    radius = r * 0.96f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.SUN -> {
                // Granulated boiling solar photosphere + amber corona flares
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFFBE6), Color(0xFFFFC14D), Color(0xFFD95B00), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.48f
                    ),
                    radius = r * 1.45f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFFFFF), Color(0xFFFFE28A), Color(0xFFE67E00), Color(0xFF8C2F00)),
                        center = Offset(cx, cy),
                        radius = r * 0.94f
                    ),
                    radius = r * 0.90f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.BLACK_HOLE_BLUE -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFE0F7FF), Color(0xFF38BDF8), Color(0xFF1D4ED8).copy(alpha = 0.3f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.38f
                    ),
                    radius = r * 1.32f,
                    center = Offset(cx, cy)
                )
                drawOval(
                    color = Color(0xFFBAE6FD).copy(alpha = 0.95f),
                    topLeft = Offset(cx - r * 1.42f, cy - r * 0.22f),
                    size = androidx.compose.ui.geometry.Size(r * 2.84f, r * 0.44f),
                    style = Stroke(width = (r * 0.11f).coerceAtLeast(2f))
                )
                drawCircle(Color(0xFF010409), r * 0.62f, Offset(cx, cy))
                drawCircle(Color(0xFF7DD3FC).copy(alpha = 0.92f), r * 0.65f, Offset(cx, cy), style = Stroke((r * 0.045f).coerceAtLeast(1.5f)))
            }

            OrbStyle.WORMHOLE -> {
                val pAlt = Color(secondary.blue, primary.red, maxOf(primary.green, 0.65f))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFD080).copy(alpha = 0.9f), pAlt.copy(alpha = 0.72f), Color(0xFF0A0F1F)),
                        center = Offset(cx + cos(phase) * r * 0.12f, cy + sin(phase) * r * 0.12f),
                        radius = r * 0.92f
                    ),
                    radius = r * 0.88f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = primary.copy(alpha = 0.9f),
                    radius = r * 0.94f,
                    center = Offset(cx, cy),
                    style = Stroke(width = (r * 0.075f).coerceAtLeast(2f))
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.75f),
                    radius = r * 0.88f,
                    center = Offset(cx, cy),
                    style = Stroke(width = (r * 0.025f).coerceAtLeast(1f))
                )
            }

            OrbStyle.SATURN_POLAR_GOLD -> {
                listOf(1.42f to 0.08f, 1.24f to 0.14f, 1.06f to 0.10f).forEachIndexed { idx, (mult, thick) ->
                    drawCircle(
                        color = Color(0xFFEAD4A3).copy(alpha = 0.85f - idx * 0.12f),
                        radius = r * mult,
                        center = Offset(cx, cy),
                        style = Stroke(width = (r * thick).coerceAtLeast(2f))
                    )
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFFF3DFB0), Color(0xFFC59B5E), Color(0xFF4A341C)),
                        Offset(cx + r * 0.15f, cy),
                        r * 0.88f
                    ),
                    radius = r * 0.66f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.SUN_FLARE -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFFFFF5CC), Color(0xFFFFA726), Color(0xFFE65100), Color.Transparent),
                        Offset(cx, cy),
                        r * 1.5f
                    ),
                    radius = r * 1.48f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFFFFFFFF), Color(0xFFFFCC33), Color(0xFFBF360C)),
                        Offset(cx, cy),
                        r * 0.92f
                    ),
                    radius = r * 0.90f,
                    center = Offset(cx, cy)
                )
            }

            OrbStyle.BLACK_HOLE_BLUE_TILT -> {
                drawOval(
                    color = Color(0xFF7DD3FC).copy(alpha = 0.9f),
                    topLeft = Offset(cx - r * 1.45f, cy - r * 0.25f),
                    size = androidx.compose.ui.geometry.Size(r * 2.9f, r * 0.5f),
                    style = Stroke(width = (r * 0.12f).coerceAtLeast(2f))
                )
                drawCircle(Color(0xFF010409), r * 0.60f, Offset(cx, cy))
                drawCircle(Color(0xFF38BDF8), r * 0.64f, Offset(cx, cy), style = Stroke((r * 0.05f).coerceAtLeast(1.5f)))
            }

            OrbStyle.BLACK_HOLE_GIF -> {
                drawOval(
                    color = Color(0xFFFF6D00).copy(alpha = 0.92f),
                    topLeft = Offset(cx - r * 1.42f, cy - r * 0.24f),
                    size = androidx.compose.ui.geometry.Size(r * 2.84f, r * 0.48f),
                    style = Stroke(width = (r * 0.14f).coerceAtLeast(2f))
                )
                drawCircle(Color(0xFF030305), r * 0.60f, Offset(cx, cy))
                drawCircle(Color(0xFFFFAB40), r * 0.64f, Offset(cx, cy), style = Stroke((r * 0.05f).coerceAtLeast(1.5f)))
            }

            OrbStyle.ANDROMEDA_DEEP, OrbStyle.ANDROMEDA_PINK -> {
                val outer = if (style == OrbStyle.ANDROMEDA_PINK) Color(0xFFF472B6) else Color(0xFF60A5FA)
                drawOval(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFFFFF3CC), outer.copy(alpha = 0.72f), Color.Transparent),
                        Offset(cx, cy),
                        r * 1.32f
                    ),
                    topLeft = Offset(cx - r * 1.32f, cy - r * 0.52f),
                    size = androidx.compose.ui.geometry.Size(r * 2.64f, r * 1.04f)
                )
            }

            OrbStyle.QUASAR_RED -> {
                drawLine(
                    brush = Brush.verticalGradient(listOf(Color.Transparent, Color(0xFF93C5FD), Color.White, Color.Transparent)),
                    start = Offset(cx, cy - r * 1.42f),
                    end = Offset(cx, cy + r * 0.25f),
                    strokeWidth = (r * 0.11f).coerceAtLeast(2.2f),
                    cap = StrokeCap.Round
                )
                drawOval(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFFFFF0C2), Color(0xFFFF5722), Color(0xFF7F1D1D).copy(alpha = 0.3f), Color.Transparent),
                        Offset(cx, cy + r * 0.15f),
                        r * 1.28f
                    ),
                    topLeft = Offset(cx - r * 1.28f, cy - r * 0.22f),
                    size = androidx.compose.ui.geometry.Size(r * 2.56f, r * 0.74f)
                )
            }

            OrbStyle.PULSAR_GIF -> {
                drawLine(
                    brush = Brush.verticalGradient(listOf(Color.Transparent, Color(0xFF7DD3FC), Color.White, Color(0xFF7DD3FC), Color.Transparent)),
                    start = Offset(cx - r * 0.18f, cy - r * 1.38f),
                    end = Offset(cx + r * 0.18f, cy + r * 1.38f),
                    strokeWidth = (r * 0.08f).coerceAtLeast(2f),
                    cap = StrokeCap.Round
                )
                drawCircle(
                    brush = Brush.radialGradient(listOf(Color.White, Color(0xFF38BDF8), Color.Transparent), Offset(cx, cy), r * 0.9f),
                    radius = r * 0.78f,
                    center = Offset(cx, cy)
                )
            }
        }

        // Speaking surface ripple ring driven from audio level
        if ((liveSpeaking || isListening) && !muted && amp > 0.04f) {
            val ripplePath = Path()
            val segments = 48
            val waveBase = r * (1.06f + amp * 0.08f)
            for (i in 0..segments) {
                val theta = (i.toFloat() / segments) * (2f * PI).toFloat()
                val wobble = sin(theta * 5f + phase * 2f) * r * 0.08f * amp
                val rad = waveBase + wobble
                val px = cx + cos(theta) * rad
                val py = cy + sin(theta) * rad
                if (i == 0) ripplePath.moveTo(px, py) else ripplePath.lineTo(px, py)
            }
            ripplePath.close()
            drawPath(
                path = ripplePath,
                color = primary.copy(alpha = 0.55f),
                style = Stroke(width = (r * 0.045f).coerceAtLeast(1.8f))
            )
        }

        // Subtle thinking swirl arc
        if (isThinking && !muted) {
            val deg = (phase * 180f / PI.toFloat()) % 360f
            drawArc(
                color = Color.White.copy(alpha = 0.65f),
                startAngle = deg,
                sweepAngle = 78f,
                useCenter = false,
                topLeft = Offset(cx - r * 1.12f, cy - r * 1.12f),
                size = androidx.compose.ui.geometry.Size(r * 2.24f, r * 2.24f),
                style = Stroke(width = (r * 0.055f).coerceAtLeast(2f), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            )
        }
    }
}
