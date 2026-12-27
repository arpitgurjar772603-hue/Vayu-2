package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.AgentMode
import com.example.ui.threed.VayuOrb3DView
import com.example.core.AgentRuntimeState
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import com.example.ui.components.AgentStateMotionBadge
import com.example.ui.components.AnimatedPlanChecklist
import com.example.ui.components.GlassCard
import com.example.ui.components.VayuOrb
import com.example.ui.components.VoiceBars
import com.example.ui.threed.AppOrbit3DCard
import com.example.ui.theme.NeonViolet
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.voice.ActiveMicRoute
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun HomeScreen(
    state: AgentRuntimeState,
    settings: AgentSettings,
    hasKeys: Boolean,
    onStartVoice: () -> Unit,
    onStop: () -> Unit,
    onSubmitText: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenKeys: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onInterruptLive: () -> Unit,
    onOpenCustomization: () -> Unit = {},
    onOpenSubScreen: (String) -> Unit = {},
    onToggleRecordingPause: () -> Unit = {},
    onRlFeedback: (Boolean) -> Unit = {},
    onOpenBrowser: () -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val accent = MaterialTheme.colorScheme.primary
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var commandInput by remember { mutableStateOf("") }
    var burstTriggered by remember { mutableStateOf(false) }
    val burstAnim = remember { Animatable(0f) }

    val isRunning = state.liveConnected || state.liveConnecting ||
        (state.status != AgentStatus.IDLE && state.status != AgentStatus.SUCCESS && state.status != AgentStatus.ERROR)
    val statusColor by animateColorAsState(
        when (state.status) {
            AgentStatus.LISTENING, AgentStatus.ACTING, AgentStatus.THINKING, AgentStatus.PLANNING -> accent
            AgentStatus.SUCCESS -> StatusEmerald
            AgentStatus.CONFIRMING, AgentStatus.PAUSED -> StatusAmber
            AgentStatus.ERROR -> StatusRose
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "status_col"
    )

    val inf = rememberInfiniteTransition(label = "home_orb")
    val waveT by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2000, easing = LinearEasing), RepeatMode.Restart),
        label = "waveT"
    )

    LaunchedEffect(burstTriggered) {
        if (burstTriggered) {
            burstAnim.snapTo(0f)
            burstAnim.animateTo(1f, tween(600))
            burstTriggered = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top header with status chip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Vayu", style = MaterialTheme.typography.headlineLarge)
                Text(
                    buildString {
                        append(state.activeModelLabel.ifBlank { "Auto model" })
                        if (state.activeKeyLabel.isNotBlank()) append(" • ${state.activeKeyLabel}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = statusColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.5f)),
                modifier = Modifier.testTag("status_chip")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AgentStateMotionBadge(state.status, statusColor, state.micAmplitude)
                    Text(state.status.label, style = MaterialTheme.typography.labelLarge, color = statusColor)
                }
            }
        }

        // Quick Customization access (Bluetooth audio routing continues automatically in background)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onOpenCustomization,
                shape = RoundedCornerShape(99.dp),
                modifier = Modifier.testTag("home_customization_button")
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Customize 3D Orb")
            }
        }

        // Unified assistant status pill (voice + screen control work together seamlessly)
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = when {
                state.micGuardPaused || state.screenSharePausedForSafety -> StatusAmber.copy(alpha = 0.55f)
                settings.liveScreenCaptureEnabled -> StatusEmerald.copy(alpha = 0.55f)
                else -> null
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Voice + Screen Control",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    when {
                        state.micGuardPaused && state.micGuardReason == com.example.core.MicPauseReason.CALL -> "Paused for call"
                        state.micGuardPaused && state.micGuardReason == com.example.core.MicPauseReason.MEDIA -> "Paused for media"
                        state.screenSharePausedForSafety -> "Share paused (safe)"
                        settings.liveScreenCaptureEnabled -> "Screen share ON"
                        else -> "Listening / Ready"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        state.micGuardPaused || state.screenSharePausedForSafety -> StatusAmber
                        settings.liveScreenCaptureEnabled -> StatusEmerald
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("home_mic_guard_status")
                )
            }
        }

        // Quick readiness alerts
        if (!hasKeys || !state.accessibilityConnected) {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = StatusAmber.copy(alpha = 0.6f)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = StatusAmber)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (!hasKeys) "Add an API key to begin" else "Accessibility disconnected",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            if (!hasKeys) "Paste Gemini, OpenRouter, or Ollama keys." else "Re-enable Vayu Accessibility to tap and read the screen.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = { if (!hasKeys) onOpenKeys() else onOpenAccessibility() },
                        colors = ButtonDefaults.buttonColors(containerColor = StatusAmber, contentColor = Color(0xFF0A0A0A))
                    ) {
                        Text(if (!hasKeys) "Keys" else "Enable")
                    }
                }
            }
        }

        // Center Hero Interactive True-3D Cosmic Orb (ALWAYS active & animating — drag to orbit, tap to Start/Stop)
        val cust = settings.customization
        val effectiveReduce = cust.reduceAnimations || settings.reduceMotion || state.safetyAutoDisabledHeavy
        val heroOrbSize = cust.orbSizeDp.coerceIn(196f, 276f).dp
        val orbAudio = if (state.liveSpeaking) {
            state.replySpectrum.maxOrNull() ?: state.micAmplitude
        } else state.micAmplitude
        val triggerHeroAction = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            if (isRunning) {
                onStop()
            } else {
                burstTriggered = true
                scope.launch { burstAnim.snapTo(0f) }
                onStartVoice()
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(heroOrbSize + 24.dp),
                contentAlignment = Alignment.Center
            ) {
                // Burst expansion ring on tap
                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (burstAnim.value > 0f && burstAnim.value < 1f) {
                        val baseR = size.minDimension * 0.34f
                        drawCircle(
                            color = accent.copy(alpha = (1f - burstAnim.value) * 0.85f),
                            radius = baseR * (0.95f + burstAnim.value * 0.75f),
                            center = center,
                            style = Stroke(width = 5.dp.toPx() * (1f - burstAnim.value * 0.5f))
                        )
                    }
                }

                VayuOrb3DView(
                    status = state.status,
                    liveSpeaking = state.liveSpeaking,
                    audioLevel = orbAudio,
                    muted = state.assistantMuted,
                    style = cust.orbStyle,
                    theme = cust.orbTheme,
                    sizeDp = heroOrbSize,
                    rotationSpeed = cust.orbRotationSpeed,
                    tiltDeg = cust.orbTiltDeg,
                    ringIntensity = cust.orbRingIntensity,
                    particleDensity = cust.orbParticleDensity,
                    audioReactivity = cust.orbAudioReactivity,
                    glowIntensity = cust.orbGlowIntensity,
                    interactiveOrbit = true,
                    onTap = triggerHeroAction
                )
            }
            Text(
                "Drag 360° to spin • Double-tap reset • Tap to start",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            )

            // Compact Start / Stop / Live Waveform pill directly beneath the 3D Orb
            Surface(
                onClick = triggerHeroAction,
                shape = RoundedCornerShape(99.dp),
                color = if (isRunning) StatusRose else accent.copy(alpha = 0.22f),
                border = BorderStroke(1.dp, if (isRunning) StatusRose else accent.copy(alpha = 0.75f)),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(if (isRunning) "home_stop_button" else "home_start_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.status == AgentStatus.LISTENING || state.liveSpeaking) {
                        Canvas(modifier = Modifier.size(width = 34.dp, height = 18.dp)) {
                            val bars = 5
                            val spacing = size.width / (bars + 1)
                            for (i in 1..bars) {
                                val amp = 0.35f + 0.65f * abs(sin(waveT * 6f + i * 0.9f)) * (0.5f + state.micAmplitude * 0.5f)
                                val bh = size.height * amp
                                drawLine(
                                    Color.White,
                                    Offset(i * spacing, center.y - bh / 2f),
                                    Offset(i * spacing, center.y + bh / 2f),
                                    strokeWidth = 4f,
                                    cap = StrokeCap.Round
                                )
                            }
                        }
                    } else {
                        Icon(
                            if (isRunning) Icons.Rounded.Stop else Icons.Rounded.Mic,
                            contentDescription = if (isRunning) "Stop agent" else "Start voice command",
                            tint = if (isRunning) Color.White else accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        when {
                            state.liveConnecting -> "Connecting..."
                            isRunning -> "STOP VAYU"
                            else -> "START • ${cust.orbStyle.label.uppercase()}"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isRunning) Color.White else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        if (cust.allAnimations && cust.voiceBarsEnabled) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VoiceBars(
                    bands = state.userSpectrum,
                    color = Color(cust.voiceBarsColorHex),
                    barHeight = cust.voiceBarsHeightDp.coerceIn(16f, 40f).dp,
                    muted = state.assistantMuted,
                    muteFadeMs = if (cust.micMuteTransitionEnabled) cust.micMuteTransitionMs else 80,
                    reduceMotion = effectiveReduce,
                    isReply = false
                )
                if (cust.voiceBarsShowReply) {
                    VoiceBars(
                        bands = state.replySpectrum,
                        color = Color(cust.voiceBarsColorHex),
                        barHeight = (cust.voiceBarsHeightDp * 0.85f).coerceIn(14f, 34f).dp,
                        muted = state.assistantMuted,
                        muteFadeMs = if (cust.micMuteTransitionEnabled) cust.micMuteTransitionMs else 80,
                        reduceMotion = effectiveReduce,
                        isReply = true
                    )
                }
            }
        }

        Text(
            state.statusMessage,
            style = MaterialTheme.typography.bodyLarge,
            color = if (state.isSlowWarning) StatusAmber else MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (cust.allAnimations && cust.threeDAppOrbitEnabled) {
            AppOrbit3DCard(
                accent = accent,
                autoSpin = cust.threeDOrbitAutoSpin,
                reduceMotion = false
            )
        }

        if (state.liveConnected && state.liveSpeaking) {
            Button(
                onClick = onInterruptLive,
                colors = ButtonDefaults.buttonColors(containerColor = StatusAmber, contentColor = Color.Black),
                modifier = Modifier.testTag("interrupt_live_button")
            ) {
                Text("Tap to Interrupt")
            }
        }

        // Text Command Input Bar
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = commandInput,
                    onValueChange = { commandInput = it },
                    placeholder = { Text("Type in English, Hindi, or Hinglish…") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_command_input")
                )
                IconButton(
                    onClick = {
                        if (commandInput.isNotBlank()) {
                            onSubmitText(commandInput)
                            commandInput = ""
                        }
                    },
                    modifier = Modifier.testTag("home_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Run command", tint = accent)
                }
            }
        }

        // Floating Overlay Toggle Button
        Button(
            onClick = {
                com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                onToggleOverlay()
            },
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (state.overlayRunning) StatusEmerald else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (state.overlayRunning) Color(0xFF04120B) else MaterialTheme.colorScheme.onSurface
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("toggle_overlay_button")
        ) {
            Icon(Icons.Rounded.Layers, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (state.overlayRunning) "Floating Panel Active (Tap to Hide)" else "Launch Floating Panel",
                fontWeight = FontWeight.SemiBold
            )
        }

        // Live Status Strip: Recording On/Pause + Battery Mode + Standby + Vault
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = buildString {
                            append(if (settings.wakeWordEnabled && !state.recordingPaused) "REC ON" else "REC PAUSED")
                            append(" • ${settings.batteryMode.label}")
                            append(" • SB:${state.standbyReadyCount}")
                            if (!state.vaultUnlocked) append(" • LOCKED")
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (settings.wakeWordEnabled && !state.recordingPaused) StatusEmerald else StatusAmber
                    )
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.MENU, settings.customization)
                            onToggleRecordingPause()
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.recordingPaused) StatusEmerald else StatusAmber,
                            contentColor = Color(0xFF04101B)
                        ),
                        modifier = Modifier.testTag("home_rec_pause_button")
                    ) {
                        Text(if (state.recordingPaused) "Resume" else "Pause Rec", style = MaterialTheme.typography.labelMedium)
                    }
                }
                // Quick Hub Tiles (2x3 grid)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("memory_manager")
                        },
                        modifier = Modifier.weight(1f).testTag("home_tile_memory")
                    ) { Text("Memory", maxLines = 1) }
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("explorer")
                        },
                        modifier = Modifier.weight(1f).testTag("home_tile_explorer")
                    ) { Text("Explorer", maxLines = 1) }
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("assistant_hub")
                        },
                        modifier = Modifier.weight(1f).testTag("home_tile_jarvis")
                    ) { Text("Jarvis", maxLines = 1) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("research")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.weight(1f).testTag("home_tile_research")
                    ) { Text("Research", maxLines = 1) }
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("messages")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.weight(1f).testTag("home_tile_messages")
                    ) { Text("Msgs${if (state.unreadMessagesCount > 0) " (${state.unreadMessagesCount})" else ""}", maxLines = 1) }
                    Button(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("lifelog")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.weight(1f).testTag("home_tile_lifelog")
                    ) { Text("Life Log", maxLines = 1) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenBrowser()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("home_tile_browser")
                    ) { Text("Browser", maxLines = 1) }
                    OutlinedButton(
                        onClick = {
                            com.example.ui.components.HapticHelper.perform(context, com.example.ui.components.VayuHapticKind.BUTTON, settings.customization)
                            onOpenSubScreen("dialer")
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("home_tile_dialer")
                    ) { Text("Dialer", maxLines = 1) }
                }
            }
        }

        // Active Plan Checklist
        if (state.planSteps.isNotEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Active Plan", style = MaterialTheme.typography.titleMedium, color = accent)
                    AnimatedPlanChecklist(steps = state.planSteps, accent = accent)
                }
            }
        }

        // Last Task Result Card
        state.lastTask?.let { last ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Last Task", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${last.stepsCount} steps • ${if (last.succeeded) "Success" else "Stopped"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (last.succeeded) StatusEmerald else StatusRose
                        )
                    }
                    Text(last.command, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(last.result, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Rate task:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        androidx.compose.material3.OutlinedButton(
                            onClick = { onRlFeedback(true) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("home_rl_feedback_up")
                        ) {
                            Text("👍 Sahi")
                        }
                        androidx.compose.material3.OutlinedButton(
                            onClick = { onRlFeedback(false) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("home_rl_feedback_down")
                        ) {
                            Text("👎 Galat")
                        }
                    }
                }
            }
        }

        // E1: Optional non-auto-executing time-of-day habit suggestion from RL
        val homeCtx = androidx.compose.ui.platform.LocalContext.current
        val timeSuggestion = remember(state.lastTask?.timestampMs) {
            val app = homeCtx.applicationContext as? com.example.VayuApplication
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            app?.rlEngine?.habitLearner?.getTimeOfDaySuggestion(hour)
        }
        if (!timeSuggestion.isNullOrBlank()) {
            LaunchedEffect(timeSuggestion) {
                (homeCtx.applicationContext as? com.example.VayuApplication)?.rlEngine?.markFeatureUsed("time_of_day_suggestion")
            }
            GlassCard(modifier = Modifier.fillMaxWidth().testTag("home_rl_time_suggestion_card")) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Suggested for this time", style = MaterialTheme.typography.labelLarge, color = accent)
                    Text(timeSuggestion, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text("Tap mic or type to run (never auto-executes).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Free-tier privacy disclosure
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.privacy_free_tier_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }
        Spacer(Modifier.height(26.dp))
    }
}
