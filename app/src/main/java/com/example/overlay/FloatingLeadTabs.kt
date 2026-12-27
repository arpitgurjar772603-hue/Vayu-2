package com.example.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.AgentRuntimeState
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import com.example.core.BubbleMenuOption
import com.example.core.FloatingThemeMode
import com.example.ui.components.VayuOrb
import com.example.ui.theme.InterFamily
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.SpaceGroteskFamily
import com.example.voice.VoiceCatalog

@Composable
internal fun LeadHomeTab(
    state: AgentRuntimeState,
    settings: AgentSettings,
    palette: LeadPalette,
    accent: Color,
    statusColor: Color,
    isAssistantOn: Boolean,
    onPauseToggle: () -> Unit,
    onSkipStep: () -> Unit,
    onRetryStep: () -> Unit,
    onStop: () -> Unit,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit
) {
    val audioLevel = if (state.liveSpeaking) {
        state.replySpectrum.maxOrNull() ?: 0.6f
    } else {
        state.micAmplitude.coerceIn(0f, 1f)
    }

    // Status Card with live VayuOrb and progress
    Surface(
        color = palette.card,
        shape = RoundedCornerShape(OverlayDimens.CardCorner),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            VayuOrb(
                status = state.status,
                liveSpeaking = state.liveSpeaking,
                audioLevel = audioLevel,
                muted = state.assistantMuted,
                style = settings.customization.orbStyle,
                theme = settings.customization.orbTheme,
                sizeDp = 46.dp,
                reduceMotion = settings.reduceMotion
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = state.statusMessage.ifBlank { state.status.name },
                    color = palette.text,
                    fontFamily = SpaceGroteskFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        if (state.currentForegroundPackage.isNotBlank()) {
                            append(state.currentForegroundPackage.substringAfterLast('.'))
                        } else {
                            append("No target app")
                        }
                        if (state.maxSteps > 0 && state.stepIndex > 0) {
                            append(" • Step ${state.stepIndex}/${state.maxSteps}")
                        }
                    },
                    color = palette.muted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.maxSteps > 0 && state.stepIndex > 0) {
                    LinearProgressIndicator(
                        progress = { (state.stepIndex.toFloat() / state.maxSteps.toFloat()).coerceIn(0f, 1f) },
                        color = accent,
                        trackColor = palette.border,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .padding(top = 2.dp)
                    )
                }
            }
        }
    }

    // Primary Control Actions: Pause/Resume, Skip, Retry, Stop
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = onPauseToggle,
            modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .testTag("lead_home_pause_btn")
        ) {
            Icon(
                if (state.status == AgentStatus.PAUSED) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                contentDescription = if (state.status == AgentStatus.PAUSED) "Resume" else "Pause",
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(3.dp))
            Text(
                if (state.status == AgentStatus.PAUSED) "Resume" else "Pause",
                fontSize = 10.sp,
                fontFamily = InterFamily,
                maxLines = 1
            )
        }
        OutlinedButton(
            onClick = onSkipStep,
            modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .testTag("lead_home_skip_btn")
        ) {
            Icon(Icons.Rounded.SkipNext, contentDescription = "Skip step", modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(2.dp))
            Text("Skip", fontSize = 10.sp, fontFamily = InterFamily, maxLines = 1)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = onRetryStep,
            modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .testTag("lead_home_retry_btn")
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "Retry step", modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(3.dp))
            Text("Retry", fontSize = 10.sp, fontFamily = InterFamily, maxLines = 1)
        }
        Button(
            onClick = onStop,
            colors = ButtonDefaults.buttonColors(containerColor = palette.danger, contentColor = Color.White),
            enabled = isAssistantOn || state.teachingModeActive,
            modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .testTag("lead_home_stop_btn")
        ) {
            Icon(Icons.Rounded.Stop, contentDescription = "Stop", modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(3.dp))
            Text("Stop", fontSize = 10.sp, fontFamily = InterFamily, fontWeight = FontWeight.Bold)
        }
    }

    // Last 3 Spoken Lines (labeled USER / VAYU)
    val recentLines = state.captions.takeLast(3)
    if (recentLines.isNotEmpty() || state.captionText.isNotBlank()) {
        Surface(
            color = palette.card,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "RECENT TRANSCRIPT",
                    color = palette.muted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (recentLines.isEmpty()) {
                    Text(
                        state.captionText,
                        color = palette.text,
                        fontFamily = InterFamily,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    recentLines.forEach { entry ->
                        val role = if (entry.fromUser) "USER" else "VAYU"
                        val roleColor = if (role == "USER") accent else palette.violet
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                role,
                                color = roleColor,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                entry.text,
                                color = palette.text,
                                fontFamily = InterFamily,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }

    LeadToggleRow("Live Captions", settings.showCaptions, accent, palette) { v ->
        onUpdateSettings { it.copy(showCaptions = v) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LeadAutoTab(
    state: AgentRuntimeState,
    settings: AgentSettings,
    palette: LeadPalette,
    accent: Color,
    onCommand: (String) -> Unit,
    onCollapse: () -> Unit
) {
    // Big Teach button
    Button(
        onClick = { onCommand("__toggle_teach__") },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (state.teachingModeActive) palette.danger else accent,
            contentColor = if (state.teachingModeActive) Color.White else Color(0xFF04101B)
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("lead_auto_teach_btn")
    ) {
        Icon(
            if (state.teachingModeActive) Icons.Rounded.FiberManualRecord else Icons.Rounded.School,
            contentDescription = "Teach mode",
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            if (state.teachingModeActive) "Recording ${state.teachingStepCount} steps • Stop & Save"
            else "Teach Mode (सिखाओ)",
            fontFamily = SpaceGroteskFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )
    }

    // Saved Skills
    Text(
        "SAVED SKILLS",
        color = palette.muted,
        fontFamily = JetBrainsMonoFamily,
        fontSize = 9.sp,
        fontWeight = FontWeight.SemiBold
    )
    if (state.lastSkillNames.isEmpty()) {
        Surface(
            color = palette.card,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "No saved skills yet. Tap Teach Mode above to record a demonstration.",
                color = palette.muted,
                fontFamily = InterFamily,
                fontSize = 11.sp,
                modifier = Modifier.padding(10.dp)
            )
        }
    } else {
        state.lastSkillNames.take(6).forEachIndexed { idx, skillName ->
            Surface(
                color = palette.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        skillName,
                        color = palette.text,
                        fontFamily = InterFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onCommand("__run_skill__:$skillName") },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.success, contentColor = Color.Black),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("lead_run_skill_$idx")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Run $skillName", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("Run", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // Recent Command History (Run again)
    if (state.recentUserCommands.isNotEmpty()) {
        Text(
            "HISTORY (RUN AGAIN)",
            color = palette.muted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            state.recentUserCommands.take(6).forEach { cmd ->
                FilterChip(
                    selected = false,
                    onClick = { onCommand(cmd) },
                    label = { Text(cmd.take(22), fontSize = 10.sp, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(14.dp)) }
                )
            }
        }
    }

    // Quick Hub Shortcuts
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (BubbleMenuOption.EXPLORER.id in settings.enabledBubbleOptions) {
            FilterChip(
                selected = false,
                onClick = { onCommand("__open_explorer__"); onCollapse() },
                label = { Text("Explorer", fontSize = 10.sp) },
                leadingIcon = { Icon(Icons.Rounded.Explore, null, Modifier.size(14.dp)) }
            )
        }
        if (BubbleMenuOption.REMINDERS.id in settings.enabledBubbleOptions) {
            FilterChip(
                selected = false,
                onClick = { onCommand("__open_reminders__"); onCollapse() },
                label = { Text("Jarvis", fontSize = 10.sp) },
                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(14.dp)) }
            )
        }
        if (BubbleMenuOption.RESEARCH.id in settings.enabledBubbleOptions) {
            FilterChip(
                selected = false,
                onClick = { onCommand("__open_research__"); onCollapse() },
                label = { Text("Research", fontSize = 10.sp) },
                leadingIcon = { Icon(Icons.Rounded.TravelExplore, null, Modifier.size(14.dp)) }
            )
        }
        if (BubbleMenuOption.MEMORY.id in settings.enabledBubbleOptions) {
            FilterChip(
                selected = false,
                onClick = { onCommand("__open_memory__"); onCollapse() },
                label = { Text("Memory", fontSize = 10.sp) },
                leadingIcon = { Icon(Icons.Rounded.Memory, null, Modifier.size(14.dp)) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LeadGesturesTab(
    state: AgentRuntimeState,
    palette: LeadPalette,
    accent: Color,
    onCommand: (String) -> Unit
) {
    var distFrac by remember { mutableFloatStateOf(0.38f) }
    var durMs by remember { mutableFloatStateOf(360f) }

    Text(
        "DISTANCE ${(distFrac * 100).toInt()}% • DURATION ${durMs.toInt()}ms",
        color = palette.muted,
        fontFamily = JetBrainsMonoFamily,
        fontSize = 10.sp
    )
    Slider(
        value = distFrac,
        onValueChange = { distFrac = it.coerceIn(0.05f, 0.9f) },
        valueRange = 0.05f..0.9f,
        modifier = Modifier.testTag("lead_gesture_dist_slider")
    )
    Slider(
        value = durMs,
        onValueChange = { durMs = it.coerceIn(80f, 2000f) },
        valueRange = 80f..2000f,
        modifier = Modifier.testTag("lead_gesture_dur_slider")
    )

    val buttons = listOf(
        "tap" to "Tap",
        "double_tap" to "2× Tap",
        "long_press" to "Long Press",
        "swipe_up" to "Swipe ↑",
        "swipe_down" to "Swipe ↓",
        "swipe_left" to "Swipe ←",
        "swipe_right" to "Swipe →",
        "scroll_down" to "Scroll ↓",
        "fling_down" to "Fling ↓",
        "edge_left" to "Edge Back",
        "pinch_in" to "Pinch In",
        "pinch_out" to "Pinch Out",
        "circle" to "Circle ○",
        "two_finger_scroll" to "2F Scroll",
        "three_finger_swipe" to "3F Swipe",
        "rotate" to "Rotate 90°",
        "scale_last" to "Scale Last",
        "undo_last" to "Undo Last"
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        buttons.forEach { (id, label) ->
            FilterChip(
                selected = false,
                onClick = { onCommand("__gesture__:$id|${String.format("%.2f", distFrac)}|${durMs.toInt()}") },
                label = { Text(label, fontSize = 10.sp, fontFamily = InterFamily) },
                leadingIcon = { Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(13.dp)) },
                modifier = Modifier.testTag("lead_gesture_btn_$id")
            )
        }
    }

    if (state.statusMessage.isNotBlank()) {
        Surface(
            color = palette.card,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "Result: ${state.statusMessage}",
                color = palette.text,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 10.sp,
                modifier = Modifier.padding(8.dp)
            )
        }
    }
}

@Composable
internal fun LeadClipTab(
    state: AgentRuntimeState,
    settings: AgentSettings,
    palette: LeadPalette,
    accent: Color,
    onCommand: (String) -> Unit,
    onCopyCustomText: (String) -> Unit
) {
    var clipDraft by remember { mutableStateOf("") }

    Surface(
        color = palette.card,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("CLIPBOARD PREVIEW (OTP/card hidden)", color = palette.muted, fontFamily = JetBrainsMonoFamily, fontSize = 9.sp)
            Text(
                text = state.lastClipboardPreview.ifBlank { "Empty or protected content" },
                color = palette.text,
                fontFamily = InterFamily,
                fontSize = 12.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = { onCommand("__copy_screen__") },
            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("lead_copy_screen")
        ) {
            Icon(Icons.Rounded.Screenshot, contentDescription = "Copy screen", modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text("Copy Screen", fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Button(
            onClick = { onCommand("__paste_clip__") },
            colors = ButtonDefaults.buttonColors(containerColor = palette.violet, contentColor = Color.White),
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("lead_paste_here")
        ) {
            Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste here", modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text("Paste Here", fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
    }
    OutlinedTextField(
        value = clipDraft,
        onValueChange = { clipDraft = it },
        placeholder = { Text("Text likh kar copy karein...", color = palette.muted, fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = {
                if (clipDraft.isNotBlank()) {
                    onCopyCustomText(clipDraft)
                    clipDraft = ""
                }
            },
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("lead_copy_text_btn")
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy text", modifier = Modifier.size(14.dp), tint = accent)
            Spacer(Modifier.width(4.dp))
            Text("Copy Text", fontSize = 10.sp, color = palette.text)
        }
        OutlinedButton(
            onClick = { onCommand("__clear_clip__") },
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("lead_clear_clip")
        ) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear clipboard", modifier = Modifier.size(14.dp), tint = palette.danger)
            Spacer(Modifier.width(4.dp))
            Text("Clear", fontSize = 10.sp, color = palette.danger)
        }
    }
    Text(
        "Catalog auto-save: ${if (settings.clipboardCatalogAutoSave) "ON" else "OFF"}",
        color = palette.muted,
        fontFamily = JetBrainsMonoFamily,
        fontSize = 10.sp
    )
}

@Composable
internal fun LeadSettingsTab(
    state: AgentRuntimeState,
    settings: AgentSettings,
    palette: LeadPalette,
    accent: Color,
    statusColor: Color,
    isAssistantOn: Boolean,
    onBubblePrimaryTap: () -> Unit,
    onToggleScreenShare: (Boolean) -> Unit,
    onToggleMute: () -> Unit,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onCommand: (String) -> Unit,
    onOpenApp: () -> Unit,
    onCloseOverlay: () -> Unit
) {
    LeadToggleRow("Assistant / Live", isAssistantOn, statusColor, palette) { onBubblePrimaryTap() }
    LeadToggleRow("Screen Share", settings.liveScreenCaptureEnabled, accent, palette) { onToggleScreenShare(it) }
    LeadToggleRow("Live Video Frames", settings.liveSendsScreenFrames, palette.violet, palette) { v ->
        onUpdateSettings { it.copy(liveSendsScreenFrames = v) }
    }
    LeadToggleRow("Mic Active", !state.assistantMuted, palette.success, palette) { onToggleMute() }
    LeadToggleRow("Auto-Fade Captions", settings.showCaptions, accent, palette) { v ->
        onUpdateSettings { it.copy(showCaptions = v) }
    }
    LeadToggleRow("Clip → Catalog Save", settings.clipboardCatalogAutoSave, palette.violet, palette) { v ->
        onUpdateSettings { it.copy(clipboardCatalogAutoSave = v) }
    }
    LeadToggleRow("Edge Glow", settings.customization.screenEdgeGlowEnabled, accent, palette) { v ->
        onUpdateSettings { it.copy(customization = it.customization.copy(screenEdgeGlowEnabled = v)) }
    }
    LeadToggleRow("One-Hand Mode", settings.oneHandMode, accent, palette) { v ->
        onUpdateSettings { it.copy(oneHandMode = v) }
    }
    LeadToggleRow("Edge Swipe Hide", settings.floatingEdgeHide, accent, palette) { v ->
        onUpdateSettings { it.copy(floatingEdgeHide = v) }
    }
    LeadToggleRow("Lock Position", settings.overlayLocked, palette.amber, palette) { v ->
        onUpdateSettings { it.copy(overlayLocked = v) }
    }
    LeadToggleRow("Reduce Motion", settings.reduceMotion, palette.muted, palette) { v ->
        onUpdateSettings { it.copy(reduceMotion = v) }
    }

    // Theme Picker
    Text("GLASS THEME", color = palette.muted, fontFamily = JetBrainsMonoFamily, fontSize = 9.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        FloatingThemeMode.entries.forEach { mode ->
            FilterChip(
                selected = settings.floatingTheme == mode,
                onClick = { onUpdateSettings { it.copy(floatingTheme = mode) } },
                label = { Text(mode.label, fontSize = 10.sp) }
            )
        }
    }

    // Quick Voice Picker (single source of truth via VoiceCatalog)
    Text("VOICE (${settings.voiceName})", color = palette.muted, fontFamily = JetBrainsMonoFamily, fontSize = 9.sp)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        VoiceCatalog.ALL_VOICES.take(8).forEach { vp ->
            FilterChip(
                selected = settings.voiceName.equals(vp.voiceName, ignoreCase = true),
                onClick = { onUpdateSettings { it.copy(voiceName = vp.voiceName) } },
                label = { Text("${vp.displayName} (${vp.gender.label.first()})", fontSize = 10.sp) }
            )
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = onOpenApp,
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
        ) {
            Text("Full App", color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        OutlinedButton(
            onClick = onCloseOverlay,
            modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
        ) {
            Icon(Icons.Rounded.Close, contentDescription = "Close overlay", modifier = Modifier.size(15.dp), tint = palette.danger)
            Spacer(Modifier.width(4.dp))
            Text("Close", color = palette.danger, fontSize = 11.sp)
        }
    }
}

@Composable
internal fun LeadToggleRow(
    label: String,
    checked: Boolean,
    accent: Color,
    palette: LeadPalette,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        color = palette.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (checked) accent.copy(alpha = 0.45f) else palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                label,
                color = palette.text,
                fontFamily = InterFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = accent
                )
            )
        }
    }
}

@Composable
internal fun LeadTabSegment(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    accent: Color,
    palette: LeadPalette,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) accent.copy(alpha = 0.22f) else palette.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (selected) accent else palette.border),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(tag)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (selected) accent else palette.muted,
                modifier = Modifier.size(16.dp)
            )
            Text(
                label,
                color = if (selected) palette.text else palette.muted,
                fontFamily = InterFamily,
                fontSize = 9.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

internal object OverlayDimens {
    val DeckMinWidth = 280.dp
    val DeckMaxWidth = 380.dp
    val DeckCorner = 26.dp
    val CardCorner = 20.dp
    val PillCorner = 99.dp
    val MinTouchTarget = 48.dp
    const val DeckMaxHeightFraction = 0.80f
}

internal data class LeadPalette(
    val bg: Color,
    val card: Color,
    val border: Color,
    val highlight: Color,
    val text: Color,
    val muted: Color,
    val violet: Color,
    val success: Color,
    val amber: Color,
    val danger: Color
) {
    companion object {
        fun forTheme(mode: FloatingThemeMode): LeadPalette = when (mode) {
            FloatingThemeMode.DARK_GLASS -> LeadPalette(
                bg = Color(0xE8090D18),
                card = Color(0xCC121A2B),
                border = Color(0x28FFFFFF),
                highlight = Color(0x33FFFFFF),
                text = Color(0xFFF3F7FF),
                muted = Color(0xFFA0AEC8),
                violet = Color(0xFF8B5CF6),
                success = Color(0xFF2EE59D),
                amber = Color(0xFFFFC145),
                danger = Color(0xFFFF4D6D)
            )
            FloatingThemeMode.AMOLED_BLACK -> LeadPalette(
                bg = Color(0xF5000000),
                card = Color(0xFF0B0E14),
                border = Color(0x24FFFFFF),
                highlight = Color(0x22FFFFFF),
                text = Color(0xFFFFFFFF),
                muted = Color(0xFF94A3B8),
                violet = Color(0xFF9B6DFF),
                success = Color(0xFF2EE59D),
                amber = Color(0xFFFFC145),
                danger = Color(0xFFFF4D6D)
            )
            FloatingThemeMode.LIGHT_GLASS -> LeadPalette(
                bg = Color(0xEDF4F7FC),
                card = Color(0xEEFFFFFF),
                border = Color(0x220F172A),
                highlight = Color(0x88FFFFFF),
                text = Color(0xFF0F172A),
                muted = Color(0xFF475569),
                violet = Color(0xFF7C3AED),
                success = Color(0xFF059669),
                amber = Color(0xFFD97706),
                danger = Color(0xFFE11D48)
            )
        }
    }
}
