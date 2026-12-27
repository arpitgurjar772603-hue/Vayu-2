package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.ui.components.VayuLogoAnimated
import com.example.ui.theme.NeonViolet
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.ui.threed.FoilPouchCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun SplashScreen(
    accent: Color,
    onFinished: () -> Unit
) {
    LaunchedEffect(Unit) {
        delay(1450L)
        onFinished()
    }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            VayuLogoAnimated(accent = accent, size = 148.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                "Vayu",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "Voice + Screen Control",
                style = MaterialTheme.typography.bodyMedium,
                color = accent
            )
        }
    }
}

private data class OnboardingPageData(
    val title: String,
    val subtitle: String,
    val ctaLabel: String
)

private val onboardingPages = listOf(
    OnboardingPageData(
        "Welcome to Vayu",
        "Talk to your phone. It does the rest.",
        "Get Started"
    ),
    OnboardingPageData(
        "See and act",
        "Vayu reads your screen, finds the right button, and taps or scrolls directly for you.",
        "Next"
    ),
    OnboardingPageData(
        "Speak naturally",
        "English, Hindi, or Hinglish. Multi-part commands automatically become a clear step-by-step plan.",
        "Next"
    ),
    OnboardingPageData(
        "Many keys, no limits",
        "Paste multiple keys across Gemini, OpenRouter, or Ollama. Automatic failover keeps you running.",
        "Next"
    ),
    OnboardingPageData(
        "You stay in control",
        "Confirm risky actions, block sensitive apps, and stop everything instantly with one big Stop button.",
        "Set Up Permissions"
    )
)

@Composable
fun OnboardingScreen(
    accent: Color,
    reduceMotion: Boolean,
    showThreeDPouch: Boolean = false,
    onComplete: () -> Unit
) {
    val pagerState = rememberPagerState(pageCount = { onboardingPages.size })
    val scope = rememberCoroutineScope()
    val inf = rememberInfiniteTransition(label = "onb_art")
    val t by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2800, easing = LinearEasing), RepeatMode.Restart),
        label = "t"
    )
    val animT = if (reduceMotion) 0.4f else t
    val breath = if (reduceMotion) 1f else 1f + 0.03f * sin(animT * 2f * PI.toFloat())

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = onComplete,
                modifier = Modifier.testTag("onboarding_skip_button")
            ) {
                Text("Skip", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { page ->
            val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
            val data = onboardingPages[page]
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(250.dp)
                        .graphicsLayer {
                            translationX = pageOffset * 48f
                            alpha = 1f - (kotlin.math.abs(pageOffset) * 0.45f).coerceIn(0f, 0.7f)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    when (page) {
                        0 -> if (showThreeDPouch) {
                            FoilPouchCard(
                                accent = accent,
                                hapticsEnabled = !reduceMotion,
                                reduceMotion = reduceMotion,
                                onRevealed = {},
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            VayuLogoAnimated(accent = accent, size = 180.dp, progressOverride = 1f)
                        }
                        1 -> SeeAndActArt(accent = accent, t = animT)
                        2 -> SpeakToPlanArt(accent = accent, t = animT)
                        3 -> MultiKeysArt(accent = accent, t = animT)
                        else -> SafetyShieldArt(accent = accent, t = animT)
                    }
                }
                Spacer(Modifier.height(28.dp))
                Text(
                    data.title,
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    data.subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Animated page dots
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 20.dp)
        ) {
            repeat(onboardingPages.size) { index ->
                val selected = pagerState.currentPage == index
                val width by animateDpAsState(if (selected) 28.dp else 8.dp, label = "dot_w")
                val color by animateColorAsState(
                    if (selected) accent else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                    label = "dot_c"
                )
                Box(
                    modifier = Modifier
                        .height(8.dp)
                        .width(width)
                        .clip(CircleShape)
                        .background(color)
                )
            }
        }

        Button(
            onClick = {
                if (pagerState.currentPage < onboardingPages.lastIndex) {
                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                } else {
                    onComplete()
                }
            },
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = accent),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .scale(if (pagerState.currentPage == 0) breath else 1f)
                .testTag("onboarding_next_button")
        ) {
            Text(
                onboardingPages[pagerState.currentPage].ctaLabel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SeeAndActArt(accent: Color, t: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val phoneW = w * 0.56f
        val phoneH = h * 0.84f
        val left = (w - phoneW) / 2f
        val top = (h - phoneH) / 2f
        drawRoundRect(
            color = accent.copy(alpha = 0.14f),
            topLeft = Offset(left, top),
            size = Size(phoneW, phoneH),
            cornerRadius = CornerRadius(32f, 32f)
        )
        drawRoundRect(
            color = accent.copy(alpha = 0.7f),
            topLeft = Offset(left, top),
            size = Size(phoneW, phoneH),
            cornerRadius = CornerRadius(32f, 32f),
            style = Stroke(width = 4f)
        )
        val btnCenter = Offset(left + phoneW * 0.5f, top + phoneH * 0.58f)
        drawRoundRect(
            color = NeonViolet.copy(alpha = 0.4f),
            topLeft = Offset(btnCenter.x - phoneW * 0.3f, btnCenter.y - 24f),
            size = Size(phoneW * 0.6f, 48f),
            cornerRadius = CornerRadius(14f, 14f)
        )
        val glide = (t / 0.55f).coerceIn(0f, 1f)
        val cur = Offset(
            left + phoneW * (0.18f + 0.32f * glide),
            top + phoneH * (0.24f + 0.34f * glide)
        )
        if (t > 0.55f) {
            val rp = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f)
            drawCircle(
                accent.copy(alpha = (1f - rp) * 0.85f),
                radius = 16f + rp * 64f,
                center = btnCenter,
                style = Stroke(width = 4f)
            )
        }
        drawCircle(accent, radius = 14f, center = cur)
        drawCircle(Color.White, radius = 6f, center = cur)
    }
}

@Composable
private fun SpeakToPlanArt(accent: Color, t: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        // Soundwave bars on top
        val bars = 11
        val startX = w * 0.16f
        val gap = (w * 0.68f) / (bars - 1)
        for (i in 0 until bars) {
            val amp = 16f + 42f * kotlin.math.abs(sin(t * 2f * PI.toFloat() * 1.5f + i * 0.7f))
            val x = startX + i * gap
            drawLine(
                brush = Brush.verticalGradient(listOf(accent, NeonViolet)),
                start = Offset(x, h * 0.28f - amp / 2f),
                end = Offset(x, h * 0.28f + amp / 2f),
                strokeWidth = 9f,
                cap = StrokeCap.Round
            )
        }
        // Plan checklist rows below
        for (i in 0..2) {
            val y = h * (0.52f + i * 0.14f)
            val active = ((t * 3f).toInt() % 3) == i
            val done = i < ((t * 3f).toInt() % 3)
            drawRoundRect(
                color = if (active) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.08f),
                topLeft = Offset(w * 0.14f, y - 16f),
                size = Size(w * 0.72f, 34f),
                cornerRadius = CornerRadius(12f, 12f)
            )
            drawCircle(
                color = if (done) StatusEmerald else if (active) accent else Color.White.copy(alpha = 0.3f),
                radius = 9f,
                center = Offset(w * 0.22f, y + 1f)
            )
            drawLine(
                color = Color.White.copy(alpha = 0.72f),
                start = Offset(w * 0.30f, y + 1f),
                end = Offset(w * (0.76f - i * 0.08f), y + 1f),
                strokeWidth = 6f,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun MultiKeysArt(accent: Color, t: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val count = 4
        val activeIdx = (t * count).toInt() % count
        val cardW = w * 0.17f
        val gap = w * 0.05f
        val totalW = count * cardW + (count - 1) * gap
        val startX = (w - totalW) / 2f
        for (i in 0 until count) {
            val x = startX + i * (cardW + gap)
            val isLit = i == activeIdx
            val yOff = if (isLit) -14f else 0f
            drawRoundRect(
                color = if (isLit) accent.copy(alpha = 0.38f) else Color.White.copy(alpha = 0.09f),
                topLeft = Offset(x, h * 0.34f + yOff),
                size = Size(cardW, h * 0.32f),
                cornerRadius = CornerRadius(16f, 16f)
            )
            drawRoundRect(
                color = if (isLit) accent else Color.White.copy(alpha = 0.22f),
                topLeft = Offset(x, h * 0.34f + yOff),
                size = Size(cardW, h * 0.32f),
                cornerRadius = CornerRadius(16f, 16f),
                style = Stroke(width = if (isLit) 4f else 2f)
            )
            drawCircle(
                color = if (isLit) accent else StatusEmerald.copy(alpha = 0.65f),
                radius = 12f,
                center = Offset(x + cardW / 2f, h * 0.46f + yOff)
            )
            drawLine(
                color = if (isLit) Color.White else Color.White.copy(alpha = 0.4f),
                start = Offset(x + cardW / 2f, h * 0.50f + yOff),
                end = Offset(x + cardW / 2f, h * 0.60f + yOff),
                strokeWidth = 5f,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun SafetyShieldArt(accent: Color, t: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val pulse = 1f + 0.07f * sin(t * 2f * PI.toFloat())
        val cx = w / 2f
        val cy = h / 2f
        drawCircle(StatusRose.copy(alpha = 0.16f), radius = w * 0.34f * pulse, center = Offset(cx, cy))
        val shield = Path().apply {
            moveTo(cx, cy - h * 0.28f)
            lineTo(cx + w * 0.22f, cy - h * 0.18f)
            lineTo(cx + w * 0.18f, cy + h * 0.08f)
            quadraticTo(cx, cy + h * 0.28f, cx, cy + h * 0.28f)
            quadraticTo(cx, cy + h * 0.28f, cx - w * 0.18f, cy + h * 0.08f)
            lineTo(cx - w * 0.22f, cy - h * 0.18f)
            close()
        }
        drawPath(shield, Brush.verticalGradient(listOf(accent.copy(alpha = 0.32f), NeonViolet.copy(alpha = 0.28f))))
        drawPath(shield, accent, style = Stroke(width = 5f, join = StrokeJoin.Round))
        drawCircle(StatusRose, radius = 34f, center = Offset(cx, cy - 4f))
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(cx - 12f, cy - 16f),
            size = Size(24f, 24f),
            cornerRadius = CornerRadius(6f, 6f)
        )
    }
}
