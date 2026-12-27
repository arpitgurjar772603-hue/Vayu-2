package com.example.ui.threed

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private fun triggerPouchHaptic(context: Context) {
    runCatching {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vib.vibrate(VibrationEffect.createOneShot(18L, 120))
        }
    }
}

/**
 * Pure Jetpack Compose 3D Foil Pouch Card (zero GLSurfaceView — never shows a black square).
 * Interactive drag across the glowing seam peels open the top lip with 3D perspective lift.
 */
@Composable
fun FoilPouchCard(
    accent: Color,
    hapticsEnabled: Boolean,
    reduceMotion: Boolean,
    onRevealed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var tearProgress by remember { mutableFloatStateOf(0f) }
    var lastHapticBucket by remember { mutableIntStateOf(-1) }
    var revealed by remember { mutableStateOf(false) }

    if (revealed) {
        Surface(
            modifier = modifier.fillMaxWidth().height(176.dp),
            shape = RoundedCornerShape(22.dp),
            color = accent.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = accent, modifier = Modifier.size(34.dp))
                Text(
                    "Vayu 3D Unlocked",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    "Swipe, speak, and control your phone smoothly",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f)
                )
            }
        }
        return
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(210.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val delta = dragAmount.x / (size.width * 0.65f).coerceAtLeast(1f)
                    tearProgress = (tearProgress + delta).coerceIn(0f, 1f)
                    val bucket = (tearProgress / Vayu3dTokens.POUCH_HAPTIC_STEP).toInt()
                    if (hapticsEnabled && bucket > lastHapticBucket) {
                        lastHapticBucket = bucket
                        triggerPouchHaptic(context)
                    }
                    if (tearProgress >= Vayu3dTokens.POUCH_TEAR_FINISH_THRESHOLD && !revealed) {
                        revealed = true
                        onRevealed()
                    }
                }
            },
        shape = RoundedCornerShape(22.dp),
        color = Color(0xCC0B1220),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f))
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val pouchW = w * 0.56f
                val pouchH = h * 0.74f
                val left = (w - pouchW) / 2f
                val top = (h - pouchH) / 2f - 6.dp.toPx()
                val seamY = top + pouchH * 0.28f

                // Outer glow
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(accent.copy(alpha = 0.26f), Color.Transparent),
                        center = Offset(w / 2f, h / 2f),
                        radius = pouchH * 0.9f
                    ),
                    radius = pouchH * 0.9f,
                    center = Offset(w / 2f, h / 2f)
                )

                // Pouch body (metallic foil sheen)
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF152238), Color(0xFF284266), accent.copy(alpha = 0.38f), Color(0xFF0F172A)),
                        start = Offset(left, top),
                        end = Offset(left + pouchW, top + pouchH)
                    ),
                    topLeft = Offset(left, seamY),
                    size = Size(pouchW, top + pouchH - seamY),
                    cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx())
                )

                // Top peeling flap lifting up dynamically with tearProgress
                val lift = tearProgress * 28.dp.toPx()
                val flapPath = Path().apply {
                    moveTo(left, seamY)
                    lineTo(left, top - lift * 0.5f)
                    lineTo(left + pouchW, top - lift)
                    lineTo(left + pouchW, seamY - lift * 0.35f)
                    close()
                }
                drawPath(
                    path = flapPath,
                    brush = Brush.linearGradient(
                        colors = listOf(accent.copy(alpha = 0.55f), Color(0xFF334E73), Color(0xFF142136)),
                        start = Offset(left, top),
                        end = Offset(left + pouchW, seamY)
                    )
                )

                // Glowing tear seam line
                drawLine(
                    color = accent.copy(alpha = 0.9f),
                    start = Offset(left - 4.dp.toPx(), seamY),
                    end = Offset(left + pouchW + 4.dp.toPx(), seamY - lift * 0.35f),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Subtle emblem ring
                drawCircle(
                    color = Color.White.copy(alpha = 0.25f),
                    radius = 22.dp.toPx(),
                    center = Offset(w / 2f, seamY + (top + pouchH - seamY) * 0.48f),
                    style = Stroke(width = 2.dp.toPx())
                )
            }
            Text(
                text = "Swipe across the seam to open (${(tearProgress * 100).toInt()}%)",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
            )
        }
    }
}

private data class OrbitTile(val label: String, val icon: ImageVector, val tintHex: Long)

private val orbitTiles = listOf(
    OrbitTile("Voice", Icons.Rounded.Mic, 0xFF00E5FF),
    OrbitTile("Web", Icons.Rounded.Language, 0xFF38BDF8),
    OrbitTile("Shell", Icons.Rounded.Terminal, 0xFF10B981),
    OrbitTile("Search", Icons.Rounded.Search, 0xFF8B5CF6),
    OrbitTile("Memory", Icons.Rounded.Memory, 0xFFF59E0B),
    OrbitTile("Explore", Icons.Rounded.Explore, 0xFFEC4899),
    OrbitTile("Alerts", Icons.Rounded.Notifications, 0xFF60A5FA),
    OrbitTile("Calls", Icons.Rounded.Phone, 0xFF34D399)
)

/**
 * Pure Jetpack Compose 3D Orbiting App Ring (zero GLSurfaceView — NEVER shows a black box!).
 * 8 glowing translucent glass tiles orbit in true 3D perspective with drag-to-spin inertia.
 */
@Composable
fun AppOrbit3DCard(
    accent: Color,
    autoSpin: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density
    var angleRad by remember { mutableFloatStateOf(0f) }
    var angularVel by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(autoSpin) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                if (lastNs != 0L) {
                    val dt = ((ns - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    if (autoSpin && abs(angularVel) < 0.15f) {
                        angleRad += dt * Vayu3dTokens.ORBIT_AUTO_SPIN_RAD_PER_SEC
                    }
                    if (abs(angularVel) > 0.01f) {
                        angleRad += angularVel * dt
                        angularVel *= 0.94f
                    } else {
                        angularVel = 0f
                    }
                }
                lastNs = ns
            }
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(148.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val delta = dragAmount.x * Vayu3dTokens.ORBIT_DRAG_SENSITIVITY
                    angleRad += delta
                    angularVel = (delta * 38f).coerceIn(-8f, 8f)
                }
            },
        shape = RoundedCornerShape(22.dp),
        color = Color(0x990A1324),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.34f))
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // Subtle elliptical orbit path ring in the background
            Canvas(modifier = Modifier.fillMaxSize()) {
                val rx = size.width * 0.40f
                val ry = size.height * 0.18f
                drawOval(
                    color = accent.copy(alpha = 0.18f),
                    topLeft = Offset(center.x - rx, center.y - ry - 4.dp.toPx()),
                    size = Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }

            // Depth-sorted 8 glowing 3D orbiting app tiles
            val radiusX = 128.dp
            val radiusY = 22.dp
            val tileOrder = remember(angleRad) {
                orbitTiles.indices.sortedBy { i ->
                    val theta = angleRad + i * (2.0 * PI / orbitTiles.size).toFloat()
                    cos(theta)
                }
            }

            tileOrder.forEach { i ->
                val tile = orbitTiles[i]
                val theta = angleRad + i * (2.0 * PI / orbitTiles.size).toFloat()
                val depth = cos(theta) // -1 back .. +1 front
                val side = sin(theta)  // -1 left .. +1 right
                val depth01 = (depth + 1f) * 0.5f
                val scale = 0.58f + depth01 * 0.46f
                val alpha = 0.34f + depth01 * 0.66f
                val txPx = side * radiusX.value * density
                val tyPx = depth * radiusY.value * density - 6f * density
                val tileAccent = Color(tile.tintHex)

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF0F1D33).copy(alpha = 0.90f),
                    border = BorderStroke(
                        width = if (depth > 0.5f) 1.4.dp else 0.9.dp,
                        color = tileAccent.copy(alpha = 0.35f + depth01 * 0.55f)
                    ),
                    modifier = Modifier
                        .zIndex(depth01)
                        .graphicsLayer {
                            cameraDistance = 12f * density
                            translationX = txPx
                            translationY = tyPx
                            scaleX = scale
                            scaleY = scale
                            rotationY = -side * 34f
                            this.alpha = alpha
                        }
                ) {
                    Column(
                        modifier = Modifier
                            .size(width = 62.dp, height = 68.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(tileAccent.copy(alpha = 0.22f), Color.Transparent)
                                )
                            )
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = tile.icon,
                            contentDescription = tile.label,
                            tint = tileAccent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = tile.label,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }

            Text(
                text = "Swipe to spin 3D app orbit",
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
            )
        }
    }
}
