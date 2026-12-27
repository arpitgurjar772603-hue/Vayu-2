package com.example.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.AgentRuntimeState
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import com.example.core.MicPauseReason
import com.example.core.VoiceStage
import com.example.ui.components.VoiceBars
import com.example.ui.theme.InterFamily
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.SpaceGroteskFamily
import kotlin.math.abs

/**
 * Redesigned Floating Lead ("Command Deck") — Aurora Glass 3D (Problem 25B–D):
 * - Collapsed 3D glass pill with tap/double-tap/long-press/drag/edge-hide gestures
 * - Expanded 5-tab deck: Home, Auto, Gestures, Clip, Settings
 * - Header status line (voice name, audio route, stage badge, key status)
 * - Bottom command bar with last-5 command chips, Repeat last, and app-aware suggestions
 * - Confirmation card (always on top) & Error card (Retry + Ask Vayu to fix it)
 * - 3 themes (Dark Glass, AMOLED, Light Glass), bundled fonts, RenderEffect blur (API 31+)
 */
@Composable
fun FloatingLeadDeck(
    state: AgentRuntimeState,
    settings: AgentSettings,
    onPanelExpandedChanged: (Boolean) -> Unit = {},
    onDragBy: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onCommand: (String) -> Unit,
    onCopyCustomText: (String) -> Unit,
    onBubblePrimaryTap: () -> Unit,
    onToggleScreenShare: (Boolean) -> Unit,
    onPauseToggle: () -> Unit,
    onStop: () -> Unit,
    onConfirm: (Boolean) -> Unit,
    onToggleMute: () -> Unit,
    onOpenApp: () -> Unit,
    onCloseOverlay: () -> Unit,
    initiallyExpanded: Boolean = false,
    voiceTelemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.core.VoiceTelemetry>? = null,
    onBeforeExpandChanged: (Boolean) -> Unit = onPanelExpandedChanged,
    onDeckFirstFrameRendered: () -> Unit = {},
    onFeedback: (Boolean) -> Unit = {}
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    var deckMounted by remember { mutableStateOf(initiallyExpanded) }
    var deckAnimating by remember { mutableStateOf(false) }
    val deckProgress = remember { Animatable(if (initiallyExpanded) 1f else 0f) }
    var selectedTab by remember { mutableIntStateOf(0) } // 0=Home, 1=Auto, 2=Gestures, 3=Clip, 4=Settings
    var commandText by remember { mutableStateOf("") }
    var edgeHidden by remember { mutableStateOf(false) }

    // 3D drag tilt & press-in spring state
    var pressed by remember { mutableStateOf(false) }
    var tiltX by remember { mutableFloatStateOf(0f) }
    var tiltY by remember { mutableFloatStateOf(0f) }
    var lastTapMs by remember { mutableLongStateOf(0L) }

    val density = LocalDensity.current
    val tapSlopPx = with(density) { 10.dp.toPx() }
    val palette = remember(settings.floatingTheme) { LeadPalette.forTheme(settings.floatingTheme) }
    val primaryAccent = Color(if (settings.bubbleAccentHex != 0L) settings.bubbleAccentHex else 0xFF00E5FF)

    val isAssistantOn = state.liveConnected || state.liveConnecting ||
        state.status == AgentStatus.LISTENING ||
        state.status == AgentStatus.THINKING ||
        state.status == AgentStatus.PLANNING ||
        state.status == AgentStatus.ACTING ||
        state.status == AgentStatus.WAITING ||
        state.status == AgentStatus.PAUSED

    val needsAttention = state.pendingConfirmation != null || state.lastErrorCard != null || state.status == AgentStatus.ERROR

    val needDeckWindow = expanded || state.pendingConfirmation != null || state.lastErrorCard != null || state.rlActiveFeedbackPrompt != null
    LaunchedEffect(needDeckWindow, settings.reduceMotion) {
        if (expanded) {
            // 1. Single window size/flag update BEFORE animation starts
            onBeforeExpandChanged(true)
            // 2. Mount deck on the next frame so WindowManager finishes layout first
            withFrameNanos { }
            deckMounted = true
            deckAnimating = !settings.reduceMotion
            if (settings.reduceMotion) {
                deckProgress.snapTo(1f)
            } else {
                deckProgress.snapTo(0f)
                withFrameNanos { }
                onDeckFirstFrameRendered()
                deckProgress.animateTo(1f, tween(durationMillis = 170))
            }
            if (settings.reduceMotion) onDeckFirstFrameRendered()
            deckAnimating = false
        } else {
            if (deckMounted) {
                deckAnimating = !settings.reduceMotion
                if (settings.reduceMotion) {
                    deckProgress.snapTo(0f)
                } else {
                    deckProgress.animateTo(0f, tween(durationMillis = 120))
                }
                deckMounted = false
                deckAnimating = false
            }
            onBeforeExpandChanged(needDeckWindow)
        }
    }

    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "pill_press"
    )

    val animTiltX by animateFloatAsState(targetValue = tiltX, animationSpec = spring(), label = "tilt_x")
    val animTiltY by animateFloatAsState(targetValue = tiltY, animationSpec = spring(), label = "tilt_y")

    val statusColor = when {
        state.teachingModeActive -> palette.danger
        state.status == AgentStatus.ERROR || state.voiceStage == VoiceStage.ERROR -> palette.danger
        state.liveSpeaking || state.voiceStage == VoiceStage.SPEAKING -> palette.violet
        state.status == AgentStatus.ACTING || state.status == AgentStatus.THINKING || state.voiceStage == VoiceStage.THINKING -> palette.success
        state.status == AgentStatus.PAUSED -> palette.amber
        state.liveConnected || state.voiceStage == VoiceStage.LISTENING_WAKE -> primaryAccent
        else -> palette.muted
    }

    val statusLabel = when {
        state.teachingModeActive -> "TEACHING ${state.teachingStepCount}"
        state.micGuardPaused && state.micGuardReason == MicPauseReason.CALL -> "CALL PAUSE"
        state.micGuardPaused && state.micGuardReason == MicPauseReason.MEDIA -> "MEDIA PAUSE"
        state.liveConnecting -> "LINKING"
        state.liveSpeaking || state.voiceStage == VoiceStage.SPEAKING -> "SPEAKING"
        state.status == AgentStatus.THINKING || state.voiceStage == VoiceStage.THINKING -> "THINKING"
        state.status == AgentStatus.ACTING || state.status == AgentStatus.PLANNING -> "WORKING"
        state.status == AgentStatus.PAUSED -> "PAUSED"
        state.status == AgentStatus.ERROR || state.voiceStage == VoiceStage.ERROR -> "ERROR"
        state.liveConnected -> "LISTENING"
        else -> "OFF"
    }

    // Pause rotating ring while the deck is animating for smoother frames
    val shouldAnimateRing = !settings.reduceMotion && settings.bubbleAnimationEnabled && !deckAnimating && (isAssistantOn || state.teachingModeActive)
    val ringPhase = if (shouldAnimateRing) {
        val inf = rememberInfiniteTransition(label = "lead_ring")
        val p by inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = when {
                        state.teachingModeActive -> 1600
                        state.liveSpeaking -> 1800
                        state.status == AgentStatus.ACTING -> 2400
                        else -> 4200
                    },
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "deg"
        )
        p
    } else 0f

    val suggestions = remember(state.currentForegroundPackage) {
        val pkg = state.currentForegroundPackage.lowercase()
        when {
            pkg.contains("youtube") || pkg.contains("instagram") -> listOf("scroll down", "fling down", "double tap")
            pkg.contains("chrome") || pkg.contains("browser") -> listOf("scroll down", "read screen", "scroll to top")
            pkg.contains("maps") -> listOf("zoom in", "zoom out", "rotate")
            else -> listOf("scroll down", "go back", "read screen")
        }
    }

    BoxWithConstraints {
        val adaptiveWidth = (maxWidth - 20.dp).coerceIn(OverlayDimens.DeckMinWidth, OverlayDimens.DeckMaxWidth)
        val adaptiveMaxHeight = (maxHeight * OverlayDimens.DeckMaxHeightFraction).coerceIn(320.dp, 620.dp)

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(4.dp)
        ) {
            // Hard-locked confirmation card (ALWAYS above everything)
            state.pendingConfirmation?.let { req ->
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(OverlayDimens.CardCorner),
                    border = BorderStroke(1.5.dp, palette.danger.copy(alpha = 0.9f)),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .widthIn(min = 260.dp, max = adaptiveWidth)
                        .testTag("overlay_confirm_card")
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            req.title,
                            color = palette.text,
                            fontFamily = SpaceGroteskFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            req.summary,
                            color = palette.muted,
                            fontFamily = InterFamily,
                            fontSize = 12.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { onConfirm(false) },
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("overlay_confirm_no")
                            ) { Text("Nahi", color = palette.danger, fontWeight = FontWeight.Bold) }
                            Button(
                                onClick = { onConfirm(true) },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.success, contentColor = Color.Black),
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("overlay_confirm_yes")
                            ) { Text("Haan", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            // A5: Optional RL active feedback prompt (never blocks confirmation card)
            state.rlActiveFeedbackPrompt?.let { prompt ->
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(OverlayDimens.CardCorner),
                    border = BorderStroke(1.dp, primaryAccent.copy(alpha = 0.6f)),
                    shadowElevation = 3.dp,
                    modifier = Modifier
                        .widthIn(min = 230.dp, max = adaptiveWidth)
                        .testTag("overlay_rl_feedback_card")
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            prompt,
                            color = palette.text,
                            fontFamily = InterFamily,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { onCommand("__rl_feedback_pos__") },
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("overlay_rl_feedback_up")
                            ) { Text("👍", fontSize = 14.sp) }
                            OutlinedButton(
                                onClick = { onCommand("__rl_feedback_neg__") },
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("overlay_rl_feedback_down")
                            ) { Text("👎", fontSize = 14.sp) }
                            OutlinedButton(
                                onClick = { onCommand("__rl_feedback_dismiss__") },
                                modifier = Modifier.minimumInteractiveComponentSize().testTag("overlay_rl_feedback_dismiss")
                            ) { Text("×", color = palette.muted) }
                        }
                    }
                }
            }

            // Actionable Error Card (Retry + Ask Vayu to fix it)
            state.lastErrorCard?.let { err ->
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(OverlayDimens.CardCorner),
                    border = BorderStroke(1.2.dp, palette.amber.copy(alpha = 0.85f)),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .widthIn(min = 260.dp, max = adaptiveWidth)
                        .testTag("overlay_error_card")
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Warning, contentDescription = "Error", tint = palette.amber, modifier = Modifier.size(16.dp))
                            Text(err.whatFailed, color = palette.text, fontFamily = SpaceGroteskFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(err.why, color = palette.muted, fontFamily = InterFamily, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { onCommand("__retry_step__") },
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("error_card_retry_btn")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", fontSize = 10.sp)
                            }
                            Button(
                                onClick = {
                                    onCommand("Fix this error: ${err.whatFailed} (${err.why})")
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = primaryAccent, contentColor = Color.Black),
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("error_card_ask_vayu_btn")
                            ) {
                                Text("Ask Vayu", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Floating Teach Mode quick stop pill
            if (state.teachingModeActive && !expanded) {
                Surface(
                    color = Color(0xEE310A16),
                    shape = RoundedCornerShape(OverlayDimens.PillCorner),
                    border = BorderStroke(1.dp, palette.danger),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { onCommand("__toggle_teach__") }
                        .testTag("overlay_teach_stop_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.FiberManualRecord, contentDescription = "Recording", tint = palette.danger, modifier = Modifier.size(12.dp))
                        Text(
                            "Recording ${state.teachingStepCount} steps • Tap to Save",
                            color = Color.White,
                            fontFamily = InterFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Agent is browsing indicator chip with Show button
            if (state.isAgentBrowsing) {
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(OverlayDimens.PillCorner),
                    border = BorderStroke(1.dp, primaryAccent.copy(alpha = 0.85f)),
                    modifier = Modifier.testTag("overlay_browsing_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(primaryAccent))
                        Text(
                            "Agent is browsing",
                            color = palette.text,
                            fontFamily = InterFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Button(
                            onClick = { onCommand("__browser_show__") },
                            colors = ButtonDefaults.buttonColors(containerColor = primaryAccent, contentColor = Color.Black),
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("overlay_browsing_show_btn")
                        ) {
                            Text("Show", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Expanded 5-Tab Aurora Glass Command Deck — pure graphicsLayer animation (zero per-frame relayout)
            if (deckMounted) {
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(OverlayDimens.DeckCorner),
                    border = BorderStroke(1.2.dp, primaryAccent.copy(alpha = 0.65f)),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .width(adaptiveWidth)
                        .heightIn(max = adaptiveMaxHeight)
                        .graphicsLayer {
                            val p = deckProgress.value
                            alpha = p
                            scaleX = 0.94f + 0.06f * p
                            scaleY = 0.94f + 0.06f * p
                            translationY = (1f - p) * 24f
                            transformOrigin = TransformOrigin(1f, 1f)
                        }
                        .testTag("floating_lead_deck")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Header + Live Status Line
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(statusColor)
                                )
                                Column {
                                    Text(
                                        "Vayu Lead • ${settings.voiceName}",
                                        color = palette.text,
                                        fontFamily = SpaceGroteskFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val meta = "${state.voiceStage.badge} • ${state.activeMicRoute.label}→${state.audioOutputRouteLabel} • Key:${state.lastKeyStatusLabel}"
                                    Text(
                                        meta,
                                        color = palette.muted,
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 9.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row {
                                IconButton(onClick = { onFeedback(true) }, modifier = Modifier.testTag("lead_feedback_up")) {
                                    Icon(Icons.Rounded.ThumbUp, contentDescription = "Good action (RL +)", tint = palette.success, modifier = Modifier.size(16.dp))
                                }
                                IconButton(onClick = { onFeedback(false) }, modifier = Modifier.testTag("lead_feedback_down")) {
                                    Icon(Icons.Rounded.ThumbDown, contentDescription = "Wrong action (RL -)", tint = palette.danger, modifier = Modifier.size(16.dp))
                                }
                                IconButton(onClick = onOpenApp, modifier = Modifier.testTag("lead_open_app")) {
                                    Icon(Icons.Rounded.OpenInNew, contentDescription = "Open Vayu app", tint = primaryAccent, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { expanded = false }, modifier = Modifier.testTag("lead_collapse")) {
                                    Icon(Icons.Rounded.ExpandMore, contentDescription = "Collapse deck", tint = palette.muted, modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        // 5-Tab Floating Segmented Bar
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                            LeadTabSegment("Home", Icons.Rounded.Home, selectedTab == 0, primaryAccent, palette, "lead_tab_home", Modifier.weight(1f)) { selectedTab = 0 }
                            LeadTabSegment("Auto", Icons.Rounded.AutoAwesome, selectedTab == 1, primaryAccent, palette, "lead_tab_auto", Modifier.weight(1f)) { selectedTab = 1 }
                            LeadTabSegment("Gestures", Icons.Rounded.TouchApp, selectedTab == 2, primaryAccent, palette, "lead_tab_gestures", Modifier.weight(1f)) { selectedTab = 2 }
                            LeadTabSegment("Clip", Icons.Rounded.ContentCopy, selectedTab == 3, primaryAccent, palette, "lead_tab_clip", Modifier.weight(1f)) { selectedTab = 3 }
                            LeadTabSegment("Settings", Icons.Rounded.Settings, selectedTab == 4, primaryAccent, palette, "lead_tab_settings", Modifier.weight(1f)) { selectedTab = 4 }
                        }

                        // Scrollable Body
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (selectedTab) {
                                0 -> LeadHomeTab(
                                    state = state,
                                    settings = settings,
                                    palette = palette,
                                    accent = primaryAccent,
                                    statusColor = statusColor,
                                    isAssistantOn = isAssistantOn,
                                    onPauseToggle = onPauseToggle,
                                    onSkipStep = { onCommand("__skip_step__") },
                                    onRetryStep = { onCommand("__retry_step__") },
                                    onStop = onStop,
                                    onUpdateSettings = onUpdateSettings
                                )
                                1 -> LeadAutoTab(
                                    state = state,
                                    settings = settings,
                                    palette = palette,
                                    accent = primaryAccent,
                                    onCommand = onCommand,
                                    onCollapse = { expanded = false }
                                )
                                2 -> LeadGesturesTab(
                                    state = state,
                                    palette = palette,
                                    accent = primaryAccent,
                                    onCommand = onCommand
                                )
                                3 -> LeadClipTab(
                                    state = state,
                                    settings = settings,
                                    palette = palette,
                                    accent = primaryAccent,
                                    onCommand = onCommand,
                                    onCopyCustomText = onCopyCustomText
                                )
                                else -> LeadSettingsTab(
                                    state = state,
                                    settings = settings,
                                    palette = palette,
                                    accent = primaryAccent,
                                    statusColor = statusColor,
                                    isAssistantOn = isAssistantOn,
                                    onBubblePrimaryTap = onBubblePrimaryTap,
                                    onToggleScreenShare = onToggleScreenShare,
                                    onToggleMute = onToggleMute,
                                    onUpdateSettings = onUpdateSettings,
                                    onCommand = onCommand,
                                    onOpenApp = onOpenApp,
                                    onCloseOverlay = onCloseOverlay
                                )
                            }
                        }

                        // App-aware suggestions + Last 5 command chips + Repeat Last
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = false,
                                onClick = { onCommand("repeat last") },
                                label = { Text("Repeat", fontSize = 10.sp) },
                                leadingIcon = { Icon(Icons.Rounded.Replay, contentDescription = "Repeat last", modifier = Modifier.size(13.dp)) },
                                modifier = Modifier.testTag("lead_repeat_last_chip")
                            )
                            (state.recentUserCommands.take(5) + suggestions).distinct().take(6).forEach { chip ->
                                FilterChip(
                                    selected = false,
                                    onClick = { onCommand(chip) },
                                    label = { Text(chip.take(18), fontSize = 10.sp, maxLines = 1) }
                                )
                            }
                        }

                        // Bottom Command Bar (Mic + Text + Send)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            IconButton(
                                onClick = onBubblePrimaryTap,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(statusColor.copy(alpha = 0.2f))
                                    .testTag("lead_mic_button")
                            ) {
                                Icon(
                                    if (state.assistantMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                    contentDescription = "Push to talk",
                                    tint = statusColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            OutlinedTextField(
                                value = commandText,
                                onValueChange = { commandText = it },
                                placeholder = { Text("Command bolo ya likho...", color = palette.muted, fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("lead_command_input")
                            )
                            IconButton(
                                onClick = {
                                    if (commandText.isNotBlank()) {
                                        onCommand(commandText.trim())
                                        commandText = ""
                                    }
                                },
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(primaryAccent)
                                    .testTag("lead_send_command")
                            ) {
                                Icon(Icons.Rounded.Send, contentDescription = "Send command", tint = Color.Black, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            // Edge-hidden mini tab (when swiped to edge with floatingEdgeHide enabled)
            if (edgeHidden && !expanded) {
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
                    border = BorderStroke(1.2.dp, primaryAccent.copy(alpha = 0.8f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { edgeHidden = false }
                        .testTag("floating_lead_edge_tab")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.ExpandLess, contentDescription = "Restore Vayu pill", tint = primaryAccent, modifier = Modifier.size(18.dp))
                    }
                }
            } else {
                // Collapsed 3D Aurora Glass Floating Lead Pill
                Surface(
                    color = palette.bg,
                    shape = RoundedCornerShape(OverlayDimens.PillCorner),
                    shadowElevation = 4.dp,
                    border = BorderStroke(
                        width = 1.3.dp,
                        brush = Brush.horizontalGradient(listOf(statusColor.copy(alpha = 0.9f), palette.violet.copy(alpha = 0.72f)))
                    ),
                    modifier = Modifier
                        .then(
                            if (state.orbTouchEnabled) {
                                Modifier.pointerInput(settings.overlayLocked, expanded, settings.floatingEdgeHide, state.orbTouchEnabled) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val downTime = System.currentTimeMillis()
                                        pressed = true
                                        var dragged = false
                                        var longPressed = false
                                        var totalX = 0f
                                        var totalY = 0f
                                        var lastDx = 0f
                                        do {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            val delta = change.positionChange()
                                            totalX += abs(delta.x)
                                            totalY += abs(delta.y)
                                            lastDx = delta.x
                                            if (!dragged && System.currentTimeMillis() - downTime > 520L) {
                                                longPressed = true
                                            }
                                            if (totalX > tapSlopPx || totalY > tapSlopPx) {
                                                dragged = true
                                                change.consume()
                                                tiltY = (delta.x * 0.45f).coerceIn(-12f, 12f)
                                                tiltX = (-delta.y * 0.45f).coerceIn(-12f, 12f)
                                                onDragBy(delta.x, delta.y)
                                            }
                                        } while (event.changes.any { it.pressed })
                                        pressed = false
                                        tiltX = 0f
                                        tiltY = 0f
                                        when {
                                            dragged -> {
                                                if (settings.floatingEdgeHide && abs(lastDx) > 28f) {
                                                    edgeHidden = true
                                                }
                                                onDragEnd()
                                            }
                                            longPressed -> {
                                                expanded = !expanded
                                            }
                                            else -> {
                                                val now = System.currentTimeMillis()
                                                if (now - lastTapMs in 80L..300L) {
                                                    lastTapMs = 0L
                                                    onPauseToggle()
                                                } else {
                                                    lastTapMs = now
                                                    onBubblePrimaryTap()
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                Modifier
                            }
                        )
                        .graphicsLayer {
                            cameraDistance = 12f * density.density
                            scaleX = pressScale
                            scaleY = pressScale
                            rotationX = if (settings.reduceMotion) 0f else animTiltX
                            rotationY = if (settings.reduceMotion) 0f else animTiltY
                            alpha = if (isAssistantOn || expanded) settings.bubbleOpacity else settings.bubbleIdleOpacity.coerceAtLeast(0.78f)
                        }
                        .testTag("floating_lead_pill")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                    ) {
                        // Rotating Aurora ring + attention dot
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(36.dp)) {
                            Canvas(modifier = Modifier.size(36.dp)) {
                                rotate(ringPhase) {
                                    drawArc(
                                        brush = Brush.sweepGradient(listOf(statusColor, palette.violet, statusColor)),
                                        startAngle = 0f,
                                        sweepAngle = 290f,
                                        useCenter = false,
                                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                }
                            }
                            Icon(
                                imageVector = when {
                                    state.teachingModeActive -> Icons.Rounded.FiberManualRecord
                                    state.assistantMuted -> Icons.Rounded.MicOff
                                    else -> Icons.Rounded.Mic
                                },
                                contentDescription = "Vayu status: $statusLabel",
                                tint = statusColor,
                                modifier = Modifier.size(16.dp)
                            )
                            if (needsAttention) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(palette.danger)
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                statusLabel,
                                color = palette.text,
                                fontFamily = SpaceGroteskFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (isAssistantOn || state.teachingModeActive) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    LeadPillVoiceBars(
                                        voiceTelemetryFlow = voiceTelemetryFlow,
                                        fallbackUser = state.userSpectrum,
                                        fallbackReply = state.replySpectrum,
                                        color = statusColor,
                                        muted = state.assistantMuted,
                                        reduceMotion = settings.reduceMotion,
                                        isReply = state.liveSpeaking
                                    )
                                    val sub = when {
                                        state.teachingModeActive -> "${state.teachingStepCount}s"
                                        state.maxSteps > 0 && state.stepIndex > 0 -> "${state.stepIndex}/${state.maxSteps}"
                                        else -> state.voiceStage.badge
                                    }
                                    Text(sub, color = palette.muted, fontFamily = JetBrainsMonoFamily, fontSize = 9.sp)
                                }
                            }
                        }

                        IconButton(
                            onClick = { expanded = !expanded },
                            enabled = true,
                            modifier = Modifier.testTag("floating_lead_expand_btn")
                        ) {
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                                contentDescription = if (expanded) "Hide deck" else "Open deck",
                                tint = primaryAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LeadPillVoiceBars(
    voiceTelemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.core.VoiceTelemetry>?,
    fallbackUser: List<Float>,
    fallbackReply: List<Float>,
    color: Color,
    muted: Boolean,
    reduceMotion: Boolean,
    isReply: Boolean
) {
    val bands = if (voiceTelemetryFlow != null) {
        val t by voiceTelemetryFlow.collectAsState()
        if (isReply) t.replySpectrum else t.userSpectrum
    } else {
        if (isReply) fallbackReply else fallbackUser
    }
    VoiceBars(
        bands = bands,
        color = color,
        barHeight = 10.dp,
        barWidth = 2.dp,
        spacing = 1.5.dp,
        muted = muted,
        reduceMotion = reduceMotion,
        isReply = isReply
    )
}
