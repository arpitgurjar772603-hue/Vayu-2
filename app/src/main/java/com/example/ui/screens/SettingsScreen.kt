package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.AccentOption
import com.example.core.AgentSettings
import com.example.core.InstantCommandRegistry
import com.example.core.PermissionLevel
import com.example.core.RacingMode
import com.example.core.ThemeMode
import com.example.data.MemoryFactEntity
import com.example.keys.ApiKeyEntry
import com.example.keys.KeyHealth
import com.example.keys.KeyManager
import com.example.keys.ModelTier
import com.example.ui.components.GlassCard
import com.example.ui.components.LiquidGlassChip
import com.example.ui.components.LiquidGlassToggle
import com.example.ui.components.LiquidGlassToggleRow
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.voice.MicInputMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.sin

private val BUILTIN_CONTROL_MODELS = listOf(
    "gemini-3-flash-preview",
    "gemini-3.1-pro-preview"
)

private val BUILTIN_LIVE_MODELS = listOf(
    "gemini-live-duplex-1",
    "gemini-live-1",
    "gemini-2.5-flash-native-audio-preview-09-2025"
)

private enum class SettingsCategory(val label: String) {
    ALL("All"),
    VOICE("Voice & Mic"),
    SAFETY("Safety & Calls"),
    AI_RL("AI & RL"),
    BATTERY("Battery"),
    APPEARANCE("Appearance")
}

@Composable
fun SettingsScreen(
    settings: AgentSettings,
    keys: List<ApiKeyEntry>,
    notes: List<MemoryFactEntity>,
    keyManager: KeyManager,
    isRefreshingModels: Boolean,
    onRefreshModels: () -> Unit,
    onResetUnavailable: () -> Unit,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onClearMemory: () -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearNotes: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenCustomization: () -> Unit = {},
    onOpenSubScreen: (String) -> Unit = {}
) {
    val accent = MaterialTheme.colorScheme.primary
    var selectedCategory by remember { mutableStateOf(SettingsCategory.ALL) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge)
        Text(
            "All toggles organized by category in Liquid Glass.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsCategory.entries.forEach { cat ->
                LiquidGlassChip(
                    label = cat.label,
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = cat },
                    testTag = "settings_cat_${cat.name.lowercase()}"
                )
            }
        }

        // Highlighted Phase 2 toggle: Live Continuous Screen Frames (default OFF)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.AI_RL || selectedCategory == SettingsCategory.BATTERY) {
        GlassCard(modifier = Modifier.fillMaxWidth(), accentBorder = accent.copy(alpha = 0.55f)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Live स्क्रीन फ़्रेम (Continuous Vision)", style = MaterialTheme.typography.titleMedium, color = accent)
                ToggleRow(
                    "Live में लगातार स्क्रीन भेजें (Battery & quota बचाने के लिए default OFF)",
                    settings.liveSendsScreenFrames
                ) { v -> onUpdateSettings { it.copy(liveSendsScreenFrames = v) } }
                Text(
                    "Unchanged screens skip hongi, Power Saving mode mein auto-OFF, aur password/bank/secure screens hamesha skip hongi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        }

        // Safety & Permissions
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.SAFETY) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ask Before Acting", style = MaterialTheme.typography.titleMedium, color = accent)
                PermissionLevel.entries.forEach { lvl ->
                    val selected = settings.permissionLevel == lvl
                    Surface(
                        onClick = { onUpdateSettings { it.copy(permissionLevel = lvl) } },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, if (selected) accent else MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(lvl.label, style = MaterialTheme.typography.labelLarge, color = if (selected) accent else MaterialTheme.colorScheme.onSurface)
                            Text(lvl.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                OutlinedButton(onClick = onOpenSetup, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open Permission Setup Checklist")
                }
            }
        }
        }

        // Racing & Quota Savings
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.AI_RL || selectedCategory == SettingsCategory.BATTERY) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Racing & Quota", style = MaterialTheme.typography.titleMedium, color = accent)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RacingMode.entries.forEach { mode ->
                        LiquidGlassChip(
                            label = mode.label,
                            selected = settings.racingMode == mode,
                            onClick = { onUpdateSettings { it.copy(racingMode = mode) } }
                        )
                    }
                }
                if (settings.racingMode != RacingMode.OFF) {
                    Text(
                        "Note: Racing sends a step to two models and uses up quota faster. Both requests are counted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = StatusAmber
                    )
                }
                if (settings.racingMode == RacingMode.AUTO) {
                    SliderRow(
                        label = "Race trigger delay: ${settings.racingDelayMs / 1000f}s",
                        value = settings.racingDelayMs.toFloat(),
                        range = 1000f..8000f,
                        steps = 6,
                        onValueChange = { v -> onUpdateSettings { it.copy(racingDelayMs = v.toInt()) } }
                    )
                }
                SliderRow(
                    label = "Max steps per task: ${settings.maxStepsPerTask}",
                    value = settings.maxStepsPerTask.toFloat(),
                    range = 5f..60f,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxStepsPerTask = v.toInt()) } }
                )
                SliderRow(
                    label = "Screenshot max side: ${settings.maxScreenshotPx}px",
                    value = settings.maxScreenshotPx.toFloat(),
                    range = 640f..1920f,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxScreenshotPx = v.toInt()) } }
                )
                SliderRow(
                    label = "JPEG quality: ${settings.screenshotQuality}%",
                    value = settings.screenshotQuality.toFloat(),
                    range = 40f..95f,
                    onValueChange = { v -> onUpdateSettings { it.copy(screenshotQuality = v.toInt()) } }
                )
            }
        }
        }

        // Visual Overlays & Floating Bubble Controls
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.APPEARANCE) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Visual Overlays", style = MaterialTheme.typography.titleMedium, color = accent)
                ToggleRow("Show tap ripples", settings.showTapVisuals) { v -> onUpdateSettings { it.copy(showTapVisuals = v) } }
                ToggleRow("Show debug tap marker (2s coords)", settings.debugTapMarkerEnabled) { v -> onUpdateSettings { it.copy(debugTapMarkerEnabled = v) } }
                ToggleRow("Show swipe & scroll trails", settings.showGestureVisuals) { v -> onUpdateSettings { it.copy(showGestureVisuals = v) } }
                ToggleRow("Hide all visuals (never blocks touches)", settings.hideAllVisuals) { v -> onUpdateSettings { it.copy(hideAllVisuals = v) } }
                ToggleRow("Show captions", settings.showCaptions) { v -> onUpdateSettings { it.copy(showCaptions = v) } }
                ToggleRow("Animate floating bubble", settings.bubbleAnimationEnabled) { v -> onUpdateSettings { it.copy(bubbleAnimationEnabled = v) } }
                ToggleRow("Speak plan steps aloud", settings.speakPlanSteps) { v -> onUpdateSettings { it.copy(speakPlanSteps = v) } }

                Spacer(Modifier.height(6.dp))
                Text("Floating Bubble", style = MaterialTheme.typography.titleSmall, color = accent)
                SliderRow(
                    label = "Bubble size: ${settings.bubbleSizeDp.toInt()}dp",
                    value = settings.bubbleSizeDp,
                    range = 48f..88f,
                    onValueChange = { v -> onUpdateSettings { it.copy(bubbleSizeDp = v) } }
                )
                SliderRow(
                    label = "Bubble active opacity: ${(settings.bubbleOpacity * 100).toInt()}%",
                    value = settings.bubbleOpacity,
                    range = 0.4f..1f,
                    onValueChange = { v -> onUpdateSettings { it.copy(bubbleOpacity = v) } }
                )
                SliderRow(
                    label = "Bubble idle opacity: ${(settings.bubbleIdleOpacity * 100).toInt()}%",
                    value = settings.bubbleIdleOpacity,
                    range = 0.25f..1f,
                    onValueChange = { v -> onUpdateSettings { it.copy(bubbleIdleOpacity = v) } }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Bubble color:", style = MaterialTheme.typography.labelLarge)
                    AccentOption.entries.forEach { opt ->
                        val selected = settings.bubbleAccentHex == opt.hex
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(opt.hex))
                                .clickable { onUpdateSettings { it.copy(bubbleAccentHex = opt.hex) } }
                                .then(
                                    if (selected) Modifier.padding(2.dp) else Modifier
                                )
                        ) {
                            if (selected) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .align(Alignment.Center)
                                        .clip(CircleShape)
                                        .background(Color.White)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Appearance & Motion
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Appearance & Motion", style = MaterialTheme.typography.titleMedium, color = accent)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeMode.entries.forEach { tm ->
                        LiquidGlassChip(
                            label = tm.label,
                            selected = settings.themeMode == tm,
                            onClick = { onUpdateSettings { it.copy(themeMode = tm) } }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Accent:", style = MaterialTheme.typography.labelLarge)
                    AccentOption.entries.forEach { opt ->
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(opt.hex))
                                .clickable { onUpdateSettings { it.copy(accentOption = opt) } }
                        )
                    }
                }
                ToggleRow("Reduce motion (battery saver)", settings.reduceMotion) { v ->
                    onUpdateSettings { it.copy(reduceMotion = v) }
                }
                SliderRow(
                    "Global animation speed: ${"%.1f".format(settings.globalAnimationSpeed)}x",
                    settings.globalAnimationSpeed,
                    0.5f..2f
                ) { v -> onUpdateSettings { it.copy(globalAnimationSpeed = v) } }
            }
        }
        }

        // Models, Memory & Debug
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.AI_RL) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            val enabledKeys = remember(keys) { keys.filter { it.enabled } }
            val controlOptions = remember(enabledKeys, settings.gemini3OnlyEnabled) {
                val combined = (enabledKeys.flatMap { e ->
                    e.models.filter { it.tier != ModelTier.LIVE }.map { it.modelId }
                } + BUILTIN_CONTROL_MODELS)
                    .filterNot { ApiKeyEntry.isBlockedGemini20(it) }
                    .distinct()
                if (settings.gemini3OnlyEnabled) {
                    val only3 = combined.filter { ApiKeyEntry.isGemini3OrModernLive(it) }
                    if (only3.isNotEmpty()) only3 else combined
                } else combined
            }
            val liveOptions = remember(enabledKeys, settings.gemini3OnlyEnabled) {
                val combined = (enabledKeys.flatMap { e ->
                    e.models.filter { it.tier == ModelTier.LIVE }.map { it.modelId }
                } + BUILTIN_LIVE_MODELS)
                    .filterNot { ApiKeyEntry.isBlockedGemini20(it) }
                    .distinct()
                if (settings.gemini3OnlyEnabled) {
                    val only3 = combined.filter { ApiKeyEntry.isGemini3OrModernLive(it) }
                    if (only3.isNotEmpty()) only3 else combined
                } else combined
            }

            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("API & Manual Model Selection", style = MaterialTheme.typography.titleMedium, color = accent)
                ToggleRow(
                    "Only Gemini 3.0+ models (2.0 removed)",
                    settings.gemini3OnlyEnabled
                ) { v -> onUpdateSettings { it.copy(gemini3OnlyEnabled = v) } }
                ModelPickerDropdown(
                    label = "Control / Vision model",
                    selectedModel = settings.pinnedControlModel,
                    options = controlOptions,
                    keys = enabledKeys,
                    keyManager = keyManager,
                    testTag = "control_model_dropdown",
                    onSelect = { chosen -> onUpdateSettings { it.copy(pinnedControlModel = chosen) } }
                )
                ModelPickerDropdown(
                    label = "Planner / Reasoning model",
                    selectedModel = settings.pinnedPlannerModel,
                    options = controlOptions,
                    keys = enabledKeys,
                    keyManager = keyManager,
                    testTag = "planner_model_dropdown",
                    onSelect = { chosen -> onUpdateSettings { it.copy(pinnedPlannerModel = chosen) } }
                )
                ModelPickerDropdown(
                    label = "Live (voice) model",
                    selectedModel = settings.pinnedLiveModel,
                    options = liveOptions,
                    keys = enabledKeys,
                    keyManager = keyManager,
                    testTag = "live_model_dropdown",
                    onSelect = { chosen -> onUpdateSettings { it.copy(pinnedLiveModel = chosen) } }
                )
                ToggleRow(
                    "Auto switch if the chosen model fails",
                    settings.autoFailoverEnabled
                ) { v -> onUpdateSettings { it.copy(autoFailoverEnabled = v) } }
                SliderRow(
                    label = "Pre-limit auto-switch buffer: ${settings.preemptiveLimitBuffer} remaining",
                    value = settings.preemptiveLimitBuffer.toFloat(),
                    range = 1f..50f,
                    onValueChange = { v -> onUpdateSettings { it.copy(preemptiveLimitBuffer = v.toInt()) } }
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onRefreshModels,
                        enabled = enabledKeys.isNotEmpty() && !isRefreshingModels,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("refresh_models_button")
                    ) {
                        if (isRefreshingModels) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("Refresh models")
                    }
                    OutlinedButton(
                        onClick = onResetUnavailable,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("reset_unavailable_button")
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Reset unavailable")
                    }
                }

                SliderRow(
                    "Memory retention: ${settings.memoryRetentionDays} day(s)",
                    settings.memoryRetentionDays.toFloat(),
                    1f..14f,
                    onValueChange = { v -> onUpdateSettings { it.copy(memoryRetentionDays = v.toInt()) } }
                )
                ToggleRow("Enable debug action log", settings.debugLoggingEnabled) { v ->
                    onUpdateSettings { it.copy(debugLoggingEnabled = v) }
                }
                OutlinedButton(
                    onClick = onClearMemory,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("clear_memory_button")
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = StatusRose)
                    Spacer(Modifier.width(8.dp))
                    Text("Clear Day Memory & Saved Plans", color = StatusRose)
                }
            }
        }

        // Assistant Memory (Persistent notes, separate from Day Memory & its retention slider)
        AssistantMemoryCard(
            settings = settings,
            notes = notes,
            accent = accent,
            onUpdateSettings = onUpdateSettings,
            onDeleteNote = onDeleteNote,
            onClearNotes = onClearNotes
        )

        // Instant Commands (148 built-in offline commands)
        InstantCommandsCard(
            settings = settings,
            accent = accent,
            onUpdateSettings = onUpdateSettings
        )
        }

        // Audio, Bluetooth Mic & Wake Word (Parts 1 & 6)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.VOICE) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Microphone & Wake Word", style = MaterialTheme.typography.titleMedium, color = accent)
                Text(
                    "Microphone input",
                    style = MaterialTheme.typography.labelLarge
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MicInputMode.entries.forEach { mode ->
                        LiquidGlassChip(
                            label = mode.label,
                            selected = settings.micInputMode == mode,
                            onClick = { onUpdateSettings { it.copy(micInputMode = mode) } },
                            testTag = "mic_mode_${mode.name.lowercase()}"
                        )
                    }
                }
                Text(
                    settings.micInputMode.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ToggleRow(
                    "Enable wake word listening",
                    settings.wakeWordEnabled
                ) { v -> onUpdateSettings { it.copy(wakeWordEnabled = v) } }
                if (settings.wakeWordEnabled) {
                    var wakeDraft by remember(settings.wakeWord) { mutableStateOf(settings.wakeWord) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = wakeDraft,
                            onValueChange = { wakeDraft = it },
                            label = { Text("Wake word phrase") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("wake_word_input")
                        )
                        Button(
                            onClick = {
                                val cleaned = wakeDraft.trim().ifBlank { "Vayu" }
                                onUpdateSettings { it.copy(wakeWord = cleaned) }
                            },
                            modifier = Modifier.testTag("wake_word_save_button")
                        ) {
                            Text("Save")
                        }
                    }
                    Text(
                        "Say \"${settings.wakeWord}\" or \"Hello ${settings.wakeWord}\" to wake Vayu. Other speech is ignored.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("Wake sensitivity", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.example.core.WakeWordSensitivity.entries.forEach { sens ->
                            LiquidGlassChip(
                                label = sens.label,
                                selected = settings.wakeWordSensitivity == sens,
                                onClick = { onUpdateSettings { it.copy(wakeWordSensitivity = sens) } },
                                testTag = "wake_sens_${sens.name.lowercase()}"
                            )
                        }
                    }
                    ToggleRow(
                        "Always listen when screen is off",
                        settings.wakeWordAlwaysListen
                    ) { v -> onUpdateSettings { it.copy(wakeWordAlwaysListen = v) } }
                    Text(
                        "Battery note: continuous wake-word listening uses extra battery; pauses automatically below ${settings.wakeWordLowBatteryPercent}%.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("Low-battery pause threshold: ${settings.wakeWordLowBatteryPercent}%", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = settings.wakeWordLowBatteryPercent.toFloat(),
                        onValueChange = { v -> onUpdateSettings { it.copy(wakeWordLowBatteryPercent = v.toInt().coerceIn(5, 40)) } },
                        valueRange = 5f..40f,
                        steps = 6
                    )
                    Text("Follow-up listening window: ${settings.wakeWordFollowUpSec}s", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = settings.wakeWordFollowUpSec.toFloat(),
                        onValueChange = { v -> onUpdateSettings { it.copy(wakeWordFollowUpSec = v.toInt().coerceIn(3, 20)) } },
                        valueRange = 3f..20f,
                        steps = 16
                    )
                    var variantDraft by remember(settings.wakeWordVariants) {
                        mutableStateOf(settings.wakeWordVariants.joinToString(", "))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = variantDraft,
                            onValueChange = { variantDraft = it },
                            label = { Text("Extra variants (comma separated)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("wake_variants_input")
                        )
                        Button(
                            onClick = {
                                val list = variantDraft.split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct()
                                onUpdateSettings { it.copy(wakeWordVariants = list) }
                            },
                            modifier = Modifier.testTag("wake_variants_save_btn")
                        ) {
                            Text("Save")
                        }
                    }
                }
            }
        }
        }

        // Visual Customization shortcut (Part 4)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.APPEARANCE) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Visual Customization", style = MaterialTheme.typography.titleMedium, color = accent)
                Text(
                    "Toggle Voice Bars, Vayu Orb, Edge Glow, Thinking Steps, 3D scenes, and more with live preview.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onOpenCustomization,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF04101B)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_open_customization_button")
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open Customization", fontWeight = FontWeight.Bold)
                }
            }
        }
        }

        // Quick Hubs & Sub-screens
        if (selectedCategory == SettingsCategory.ALL) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Quick Hubs & Tools", style = MaterialTheme.typography.titleMedium, color = accent)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onOpenSubScreen("memory_manager") }, modifier = Modifier.weight(1f).testTag("open_memory_manager_btn")) {
                            Text("Memory & Vault")
                        }
                        Button(onClick = { onOpenSubScreen("explorer") }, modifier = Modifier.weight(1f).testTag("open_explorer_btn")) {
                            Text("Explorer")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onOpenSubScreen("research") }, modifier = Modifier.weight(1f)) {
                            Text("Research")
                        }
                        OutlinedButton(onClick = { onOpenSubScreen("messages") }, modifier = Modifier.weight(1f)) {
                            Text("Messages")
                        }
                    }
                    Button(
                        onClick = { onOpenSubScreen("pro_tools") },
                        modifier = Modifier.fillMaxWidth().testTag("open_pro_tools_btn")
                    ) {
                        Text("Pro Tools & Feature Checklist")
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onOpenSubScreen("lifelog") }, modifier = Modifier.weight(1f)) {
                            Text("Life Log")
                        }
                        OutlinedButton(onClick = { onOpenSubScreen("assistant_hub") }, modifier = Modifier.weight(1f)) {
                            Text("Jarvis Hub")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onOpenSubScreen("dialer") }, modifier = Modifier.weight(1f).testTag("settings_open_dialer_btn")) {
                            Text("Dialer")
                        }
                    }
                }
            }
        }

        // Agent Browser Settings (AI & RL)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.AI_RL) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Agent Browser", style = MaterialTheme.typography.titleMedium, color = accent)
                ToggleRow("Allow background browsing", settings.browserBackgroundEnabled) { v ->
                    onUpdateSettings { it.copy(browserBackgroundEnabled = v) }
                }
                ToggleRow("Show browser window by default", settings.browserDefaultVisible) { v ->
                    onUpdateSettings { it.copy(browserDefaultVisible = v) }
                }
                ToggleRow("Clear cookies & history on close", settings.browserClearOnExit) { v ->
                    onUpdateSettings { it.copy(browserClearOnExit = v) }
                }
                ToggleRow("Desktop site mode", settings.browserDesktopMode) { v ->
                    onUpdateSettings { it.copy(browserDesktopMode = v) }
                }
                }
            }
        }

        // Calls & Dialer Settings (Safety & Calls)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.SAFETY) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Calls & Dialer", style = MaterialTheme.typography.titleMedium, color = accent)
                Text("Call confirmation mode", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("ALWAYS" to "Always", "UNKNOWN_ONLY" to "Unknown", "NEVER" to "Never").forEach { (code, lbl) ->
                        LiquidGlassChip(
                            label = lbl,
                            selected = settings.callConfirmMode == code,
                            onClick = { onUpdateSettings { it.copy(callConfirmMode = code) } },
                            testTag = "call_confirm_${code.lowercase()}"
                        )
                    }
                }
                Text("Default SIM for calls", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("ASK" to "Ask", "SIM1" to "SIM 1", "SIM2" to "SIM 2").forEach { (code, lbl) ->
                        LiquidGlassChip(
                            label = lbl,
                            selected = settings.defaultSimSlot == code,
                            onClick = { onUpdateSettings { it.copy(defaultSimSlot = code) } },
                            testTag = "default_sim_${code.lowercase()}"
                        )
                    }
                }
                ToggleRow("Announce incoming call caller name/number", settings.incomingCallAnnounceEnabled) { v ->
                    onUpdateSettings { it.copy(incomingCallAnnounceEnabled = v) }
                }
                OutlinedButton(
                    onClick = { onOpenSubScreen("dialer") },
                    modifier = Modifier.fillMaxWidth().testTag("settings_safety_open_dialer_btn")
                ) {
                    Text("Open Vayu Dialer")
                }
                }
            }
        }

        // Auto pause (MicGuard) Settings (Voice & Mic)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.VOICE) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Auto pause & Voice Persona", style = MaterialTheme.typography.titleMedium, color = accent)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Pause during phone calls (always locked ON)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = true, onCheckedChange = {}, enabled = false, modifier = Modifier.testTag("auto_pause_calls_locked"))
                }
                ToggleRow("Pause for video & music", settings.autoPauseForMediaEnabled) { v ->
                    onUpdateSettings {
                        it.copy(
                            autoPauseForMediaEnabled = v,
                            pauseForMediaMode = if (!v) {
                                com.example.core.PauseForMediaMode.NEVER
                            } else if (it.pauseForMediaMode == com.example.core.PauseForMediaMode.NEVER) {
                                com.example.core.PauseForMediaMode.ALWAYS
                            } else {
                                it.pauseForMediaMode
                            }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        com.example.core.PauseForMediaMode.ALWAYS to "Always",
                        com.example.core.PauseForMediaMode.SCREEN_ON_ONLY to "Screen on",
                        com.example.core.PauseForMediaMode.NEVER to "Never"
                    ).forEach { (mode, lbl) ->
                        LiquidGlassChip(
                            label = lbl,
                            selected = settings.pauseForMediaMode == mode,
                            onClick = {
                                onUpdateSettings {
                                    it.copy(
                                        pauseForMediaMode = mode,
                                        autoPauseForMediaEnabled = mode != com.example.core.PauseForMediaMode.NEVER
                                    )
                                }
                            },
                            testTag = "pause_media_mode_${mode.name.lowercase()}"
                        )
                    }
                }
                ToggleRow("Auto-resume mic when call/media ends", settings.autoResumeMicEnabled) { v ->
                    onUpdateSettings { it.copy(autoResumeMicEnabled = v) }
                }

                // Voice Picker (Problems 23 & 24 — single source of truth via VoiceCatalog)
                val activeProfile = remember(settings.voiceName, settings.unknownVoiceGenderOverrides) {
                    com.example.voice.VoiceCatalog.profileFor(settings.voiceName, settings.unknownVoiceGenderOverrides)
                }
                Text("Voice (Gender & Lehja Auto-Derived)", style = MaterialTheme.typography.labelLarge)
                Text(
                    "Active: ${activeProfile.displayName} • ${activeProfile.gender.label} • ${activeProfile.styleDescriptor}",
                    style = MaterialTheme.typography.bodySmall,
                    color = accent
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    com.example.voice.VoiceCatalog.ALL_VOICES.forEach { vp ->
                        val resolvedGender = com.example.voice.VoiceCatalog.genderOf(vp.voiceName, settings.unknownVoiceGenderOverrides)
                        LiquidGlassChip(
                            label = "${vp.displayName} (${resolvedGender.label.first()})",
                            selected = settings.voiceName.equals(vp.voiceName, ignoreCase = true),
                            onClick = { onUpdateSettings { it.copy(voiceName = vp.voiceName) } },
                            testTag = "voice_chip_${vp.voiceName.lowercase()}"
                        )
                    }
                }
                if (activeProfile.gender == com.example.voice.VoiceGenderKind.UNKNOWN) {
                    Text(
                        "This voice uses gender-neutral Hindi/Hinglish phrasing. Set a one-time override:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("MALE" to "Male", "FEMALE" to "Female").forEach { (code, lbl) ->
                            LiquidGlassChip(
                                label = lbl,
                                selected = settings.unknownVoiceGenderOverrides[activeProfile.voiceName] == code,
                                onClick = {
                                    onUpdateSettings { cur ->
                                        cur.copy(unknownVoiceGenderOverrides = cur.unknownVoiceGenderOverrides + (activeProfile.voiceName to code))
                                    }
                                }
                            )
                        }
                    }
                }
                }
            }
        }

        // Floating Lead Aurora Glass 3D (Appearance)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.APPEARANCE) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Floating Lead Theme", style = MaterialTheme.typography.titleMedium, color = accent)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    com.example.core.FloatingThemeMode.entries.forEach { fm ->
                        LiquidGlassChip(
                            label = fm.label,
                            selected = settings.floatingTheme == fm,
                            onClick = { onUpdateSettings { it.copy(floatingTheme = fm) } },
                            testTag = "floating_theme_${fm.name.lowercase()}"
                        )
                    }
                }
                ToggleRow("One-hand mode (lower half)", settings.oneHandMode) { v ->
                    onUpdateSettings { it.copy(oneHandMode = v) }
                }
                ToggleRow("Edge swipe to hide pill", settings.floatingEdgeHide) { v ->
                    onUpdateSettings { it.copy(floatingEdgeHide = v) }
                }
                }
            }
        }

        // Teach Skills & Replay (AI & RL)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.AI_RL) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Teach Mode & Skill Replay", style = MaterialTheme.typography.titleMedium, color = accent)
                ToggleRow("Ask before running a saved skill", settings.askBeforeRunningSkill) { v ->
                    onUpdateSettings { it.copy(askBeforeRunningSkill = v) }
                }
                Text("Skill replay speed: ${String.format("%.1f", settings.skillReplaySpeed)}x", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.skillReplaySpeed,
                    onValueChange = { v -> onUpdateSettings { it.copy(skillReplaySpeed = v.coerceIn(0.5f, 2.0f)) } },
                    valueRange = 0.5f..2.0f,
                    steps = 2
                )
                }
            }
        }

        // Voice Transcripts & Privacy (Voice & Mic)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.VOICE) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Voice Transcripts & Privacy", style = MaterialTheme.typography.titleMedium, color = accent)
                ToggleRow("Keep voice transcripts", settings.keepVoiceTranscripts) { v ->
                    onUpdateSettings { it.copy(keepVoiceTranscripts = v) }
                }
                ToggleRow("Store raw audio on device", settings.recordAudioEnabled) { v ->
                    onUpdateSettings { it.copy(recordAudioEnabled = v) }
                }
                Text("Max saved transcripts: ${settings.transcriptMaxCount}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.transcriptMaxCount.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(transcriptMaxCount = v.toInt().coerceIn(50, 2000)) } },
                    valueRange = 50f..2000f,
                    steps = 18
                )
                }
            }
        }

        // Battery Mode (Complete Per-Feature Matrix — Phase 3)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.BATTERY) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Battery Mode & Full Per-Feature Matrix", style = MaterialTheme.typography.titleMedium, color = accent)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.example.core.BatteryMode.entries.forEach { bm ->
                        LiquidGlassChip(
                            label = bm.label,
                            selected = settings.batteryMode == bm,
                            onClick = {
                                onUpdateSettings { cur ->
                                    when (bm) {
                                        com.example.core.BatteryMode.POWER_SAVING -> cur.copy(
                                            batteryMode = bm,
                                            standbyEnabled = true,
                                            standbyPoolCount = 1,
                                            liveSendsScreenFrames = true,
                                            continuousLocationEnabled = false,
                                            lifeLogEnabled = false,
                                            phoneWatcherEnabled = false,
                                            backgroundResearchEnabled = false,
                                            wakeWordEnabled = false,
                                            reduceMotion = true,
                                            explorerPowerSavePause = true
                                        )
                                        com.example.core.BatteryMode.BALANCED -> cur.copy(
                                            batteryMode = bm,
                                            standbyEnabled = true,
                                            standbyPoolCount = 2,
                                            continuousLocationEnabled = false,
                                            lifeLogIntervalMin = 20,
                                            messagesListenerEnabled = true,
                                            phoneWatcherEnabled = true,
                                            backgroundResearchEnabled = true,
                                            reduceMotion = false,
                                            explorerPowerSavePause = true
                                        )
                                        com.example.core.BatteryMode.NO_POWER_LIMIT -> cur.copy(
                                            batteryMode = bm,
                                            standbyEnabled = true,
                                            standbyPoolCount = 3,
                                            continuousLocationEnabled = true,
                                            lifeLogIntervalMin = 5,
                                            lifeLogEnabled = true,
                                            messagesListenerEnabled = true,
                                            phoneWatcherEnabled = true,
                                            backgroundResearchEnabled = true,
                                            wakeWordEnabled = true,
                                            reduceMotion = false,
                                            explorerPowerSavePause = false
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
                Text(
                    "Active: Standby ${if (settings.standbyEnabled) settings.standbyPoolCount else "OFF"} • Loc ${if (settings.continuousLocationEnabled) "ON" else "OFF"} • Listen ${if (settings.wakeWordEnabled) "ON" else "OFF"} • LifeLog ${if (settings.lifeLogEnabled) "${settings.lifeLogIntervalMin}m" else "OFF"} • Watcher ${if (settings.phoneWatcherEnabled) "ON" else "OFF"} • Research ${if (settings.backgroundResearchEnabled) "ON" else "OFF"} • Msg ${if (settings.messagesListenerEnabled) "ON" else "OFF"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Individual per-feature switches (all 9 requested features)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("1. Continuous Location (GPS)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.continuousLocationEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(continuousLocationEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("2. Always-on Listening (Wake word)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.wakeWordEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(wakeWordEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("3. Background Research", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.backgroundResearchEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(backgroundResearchEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("4. Phone Watcher (Nazar read-only)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.phoneWatcherEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(phoneWatcherEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("5. Warm Standby Live Pool", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.standbyEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(standbyEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("6. Heavy Animations (3D & Glow)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = !settings.reduceMotion, onCheckedChange = { v -> onUpdateSettings { it.copy(reduceMotion = !v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("7. Life Log (app usage & activity)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.lifeLogEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(lifeLogEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("8. Messages Notification Digest", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.messagesListenerEnabled, onCheckedChange = { v -> onUpdateSettings { it.copy(messagesListenerEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("9. Pause Explorer in Power Saving", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.explorerPowerSavePause, onCheckedChange = { v -> onUpdateSettings { it.copy(explorerPowerSavePause = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Auto switch to Power Saving on low battery", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(checked = settings.autoLowBatterySave, onCheckedChange = { v -> onUpdateSettings { it.copy(autoLowBatterySave = v) } })
                }
                if (settings.autoLowBatterySave) {
                    Text("Low battery trigger: ${settings.autoPowerSavingPercent}%", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = settings.autoPowerSavingPercent.toFloat(),
                        onValueChange = { v -> onUpdateSettings { it.copy(autoPowerSavingPercent = v.toInt().coerceIn(5, 40)) } },
                        valueRange = 5f..40f,
                        steps = 6
                    )
                }
                }
            }
        }

        // Assistant Timing, Context & Brief (AI & RL)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.AI_RL) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Context, Brief & Interrupts", style = MaterialTheme.typography.titleMedium, color = accent)
                Text("Interrupt Sensitivity: ${(settings.interruptSensitivity * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.interruptSensitivity,
                    onValueChange = { v -> onUpdateSettings { it.copy(interruptSensitivity = v) } },
                    valueRange = 0.2f..1.0f
                )

                // Standby Pool Count
                Text("Warm Standby Live Slots: ${settings.standbyPoolCount}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.standbyPoolCount.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(standbyPoolCount = v.toInt().coerceIn(0, 4)) } },
                    valueRange = 0f..4f,
                    steps = 3
                )

                // Context Depth across unlimited model switches (5 / 6 / 10, default 10)
                Text("Switch Context Depth (exchanges kept): ${settings.standbyContextDepth}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 6, 10).forEach { depth ->
                        LiquidGlassChip(
                            label = "$depth lines",
                            selected = settings.standbyContextDepth == depth,
                            onClick = { onUpdateSettings { it.copy(standbyContextDepth = depth) } },
                            testTag = "context_depth_$depth"
                        )
                    }
                }

                // Clipboard → Catalog auto-save
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Clipboard → Catalog auto-save (OTP/card skipped)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(
                        checked = settings.clipboardCatalogAutoSave,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(clipboardCatalogAutoSave = v) } }
                    )
                }

                // Morning Brief toggle + hour
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Morning Brief (meetings + safe pending messages)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(
                        checked = settings.morningBriefEnabled,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(morningBriefEnabled = v) } }
                    )
                }
                if (settings.morningBriefEnabled) {
                    Text("Morning Brief hour: ${settings.morningBriefHour}:00", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = settings.morningBriefHour.toFloat(),
                        onValueChange = { v -> onUpdateSettings { it.copy(morningBriefHour = v.toInt().coerceIn(5, 12)) } },
                        valueRange = 5f..12f,
                        steps = 6
                    )
                }
                }
            }
        }

        // Privacy, OTP Allowlist & System Safety (Safety & Calls)
        if (selectedCategory == SettingsCategory.ALL || selectedCategory == SettingsCategory.SAFETY) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Privacy, OTP Allowlist & Safety", style = MaterialTheme.typography.titleMedium, color = accent)
                var otpAppDraft by remember { mutableStateOf("") }
                Text("Ride/Delivery OTP Allowlist (banks permanently blocked)", style = MaterialTheme.typography.bodySmall)
                Text(
                    settings.allowedOtpApps.sorted().joinToString(", "),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = otpAppDraft,
                        onValueChange = { otpAppDraft = it },
                        placeholder = { Text("Add app keyword...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val token = otpAppDraft.trim().lowercase()
                        if (token.isNotBlank() && !com.example.core.SafetyPolicy.isPaymentApp(token)) {
                            onUpdateSettings { it.copy(allowedOtpApps = it.allowedOtpApps + token) }
                            otpAppDraft = ""
                        }
                    }) { Text("Add") }
                }

                // Action Text Fade Duration
                Text("Action Text Auto-Fade: ${settings.actionTextDurationMs} ms", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.actionTextDurationMs.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(actionTextDurationMs = v.toInt()) } },
                    valueRange = 1500f..8000f
                )

                // Transcript PII Filter (DEFAULT OFF per Master Prompt)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Filter OTP/card from saved transcripts", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(
                        checked = settings.transcriptPiiFilterEnabled,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(transcriptPiiFilterEnabled = v) } }
                    )
                }

                // Always-on listening legal consent notice (toggle lives once in Voice & Mic)
                Text(
                    "Always-on listening & wake word toggle is located under Voice & Mic. Legal Notice: Doosron ko record karne mein kai jagah unki anumati kanoonan zaroori hai.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Permission Controller / Installer unlock toggle
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Allow Permission Controller & Installer", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidGlassToggle(
                        checked = settings.permissionControllerUnlocked,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(permissionControllerUnlocked = v) } }
                    )
                }

                Text(
                    "Note: Factory Reset is permanently blocked in every mode. Payment final Pay/Confirm always asks. Manual memory delete is inside Memory & Vault.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        }

        // About & Open-source notices (MIT attribution for Joyride-inspired motion/graphics concepts)
        if (selectedCategory == SettingsCategory.ALL) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("About & Notices", style = MaterialTheme.typography.titleMedium, color = accent)
                Text(
                    "Vayu Voice & Screen Agent • Gemini 3.0+ Edition",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Selected visual motion and 3D interaction ideas are adapted from fundotinc/joyride under the MIT License. Full MIT notice is bundled in the project NOTICE file.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun AssistantMemoryCard(
    settings: AgentSettings,
    notes: List<MemoryFactEntity>,
    accent: Color,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearNotes: () -> Unit
) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Assistant memory", style = MaterialTheme.typography.titleMedium, color = accent)
            Text(
                "Saved notes stay separate from day memory and never store cards, passwords, or OTPs.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ToggleRow(
                "Allow assistant to learn notes",
                settings.memoryLearningEnabled
            ) { v -> onUpdateSettings { it.copy(memoryLearningEnabled = v) } }
            ToggleRow(
                "Enable reinforcement learning (Double Q + bandit)",
                settings.rlLearningEnabled
            ) { v -> onUpdateSettings { it.copy(rlLearningEnabled = v) } }
            if (settings.rlLearningEnabled) {
                Text(
                    "RL Exploration mode (safe actions only: scroll / back / wait)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("OFF", "CAREFUL", "NORMAL").forEach { mode ->
                        LiquidGlassChip(
                            label = mode.lowercase().replaceFirstChar { it.uppercase() },
                            selected = settings.rlExplorationMode == mode,
                            onClick = { onUpdateSettings { it.copy(rlExplorationMode = mode) } }
                        )
                    }
                }
                ToggleRow(
                    "Shadow mode (observe first 10 episodes/app)",
                    settings.rlShadowModeEnabled
                ) { v -> onUpdateSettings { it.copy(rlShadowModeEnabled = v) } }
                ToggleRow(
                    "Pause learning (use saved policy only)",
                    settings.rlPauseLearningUseOnly
                ) { v -> onUpdateSettings { it.copy(rlPauseLearningUseOnly = v) } }
                ToggleRow(
                    "Learn only from user-approved results",
                    settings.rlLearnOnlyApproved
                ) { v -> onUpdateSettings { it.copy(rlLearnOnlyApproved = v) } }
                ToggleRow(
                    "Nightly consolidation while charging & idle",
                    settings.rlNightlyReplayEnabled
                ) { v -> onUpdateSettings { it.copy(rlNightlyReplayEnabled = v) } }
                Text(
                    "RL learning rate: ${"%.2f".format(settings.rlLearningRate)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.rlLearningRate,
                    onValueChange = { v -> onUpdateSettings { it.copy(rlLearningRate = v.coerceIn(0.05f, 0.6f)) } },
                    valueRange = 0.05f..0.60f
                )
                Text(
                    "Shadow episodes per app: ${settings.rlShadowEpisodesPerApp}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.rlShadowEpisodesPerApp.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(rlShadowEpisodesPerApp = v.toInt().coerceIn(1, 15)) } },
                    valueRange = 1f..15f,
                    steps = 13
                )
                Text(
                    "Discount factor (gamma): ${"%.2f".format(settings.rlGamma)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.rlGamma,
                    onValueChange = { v -> onUpdateSettings { it.copy(rlGamma = v.coerceIn(0.50f, 0.99f)) } },
                    valueRange = 0.50f..0.99f
                )
                Text(
                    "Multi-step horizon (n-step): ${settings.rlNStep}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.rlNStep.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(rlNStep = v.toInt().coerceIn(1, 5)) } },
                    valueRange = 1f..5f,
                    steps = 3
                )
                val appThermal = (androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.example.VayuApplication)?.stateHolder?.state?.value?.rlThermalHot == true
                Text(
                    "Thermal throttling: ${if (appThermal) "HOT (reduced updates)" else "Normal"}  •  Nightly replay: ${if (settings.rlNightlyReplayEnabled) "Scheduled" else "Off"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (appThermal) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ToggleRow(
                "Ask me before saving notes",
                settings.askBeforeSavingMemory
            ) { v -> onUpdateSettings { it.copy(askBeforeSavingMemory = v) } }
            ToggleRow(
                "Save steps and continue after model switch",
                settings.resumeAfterModelSwitch
            ) { v -> onUpdateSettings { it.copy(resumeAfterModelSwitch = v) } }

            if (notes.isEmpty()) {
                Text(
                    "No saved notes yet. Say \"remember ...\" to save a preference.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    notes.forEach { note ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(note.key, style = MaterialTheme.typography.labelLarge, color = accent)
                                    Text(note.value, style = MaterialTheme.typography.bodyMedium)
                                }
                                IconButton(
                                    onClick = { onDeleteNote(note.id) },
                                    modifier = Modifier.testTag("delete_note_${note.id}")
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete note", tint = StatusRose)
                                }
                            }
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onClearNotes,
                enabled = notes.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clear_notes_button")
            ) {
                Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = StatusRose)
                Spacer(Modifier.width(8.dp))
                Text("Clear all notes", color = StatusRose)
            }
        }
    }
}

@Composable
private fun InstantCommandsCard(
    settings: AgentSettings,
    accent: Color,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var editingCommandId by remember { mutableStateOf<String?>(null) }

    val filtered = remember(searchQuery, InstantCommandRegistry.allCommands) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) InstantCommandRegistry.allCommands
        else InstantCommandRegistry.allCommands.filter { cmd ->
            cmd.title.lowercase().contains(q) ||
                cmd.group.title.lowercase().contains(q) ||
                cmd.triggers.any { it.lowercase().contains(q) }
        }
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Instant commands", style = MaterialTheme.typography.titleMedium, color = accent)
                    Text(
                        "${InstantCommandRegistry.totalCount} commands • Fast local execution without AI wait",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            ToggleRow(
                "Enable instant commands",
                settings.instantCommandsEnabled
            ) { v -> onUpdateSettings { it.copy(instantCommandsEnabled = v) } }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search ${InstantCommandRegistry.totalCount} commands…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("instant_commands_search")
            )

            Text(
                "Showing ${filtered.size} of ${InstantCommandRegistry.totalCount}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                filtered.forEach { cmd ->
                    val enabled = cmd.id !in settings.disabledInstantCommandIds
                    val customText = settings.customInstantPhrases[cmd.id].orEmpty()
                    val isEditing = editingCommandId == cmd.id

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(cmd.title, style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        "${cmd.group.title} • ${cmd.triggers.take(3).joinToString(", ")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (customText.isNotBlank()) {
                                        Text(
                                            "Custom: $customText",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = accent
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { editingCommandId = if (isEditing) null else cmd.id }
                                    ) {
                                        Icon(
                                            Icons.Rounded.Edit,
                                            contentDescription = "Edit custom phrase for ${cmd.title}",
                                            tint = if (isEditing) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    LiquidGlassToggle(
                                        checked = enabled,
                                        onCheckedChange = { on ->
                                            onUpdateSettings { s ->
                                                val nextDisabled = if (on) s.disabledInstantCommandIds - cmd.id
                                                else s.disabledInstantCommandIds + cmd.id
                                                s.copy(disabledInstantCommandIds = nextDisabled)
                                            }
                                        }
                                    )
                                }
                            }
                            if (isEditing) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(
                                    value = customText,
                                    onValueChange = { v ->
                                        onUpdateSettings { s ->
                                            val map = s.customInstantPhrases.toMutableMap()
                                            if (v.isBlank()) map.remove(cmd.id) else map[cmd.id] = v
                                            s.copy(customInstantPhrases = map)
                                        }
                                    },
                                    label = { Text("Custom phrase (comma-separated)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    LiquidGlassToggleRow(
        label = label,
        checked = checked,
        onCheckedChange = onCheckedChange
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerDropdown(
    label: String,
    selectedModel: String,
    options: List<String>,
    keys: List<ApiKeyEntry>,
    keyManager: KeyManager,
    testTag: String,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val displayText = if (selectedModel.isBlank()) "Auto (failover)" else selectedModel

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = displayText,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            leadingIcon = {
                val health = if (selectedModel.isBlank()) {
                    KeyHealth.HEALTHY
                } else {
                    keyManager.getBestHealthForModelId(selectedModel, keys)
                }
                val dotColor = modelHealthColor(health)
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            },
            singleLine = true,
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag(testTag)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            DropdownMenuItem(
                text = { Text("Auto (failover)") },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(StatusEmerald)
                    )
                },
                onClick = {
                    onSelect("")
                    expanded = false
                }
            )
            options.forEach { modelId ->
                val health = keyManager.getBestHealthForModelId(modelId, keys)
                val dotColor = modelHealthColor(health)
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(modelId, style = MaterialTheme.typography.bodyMedium)
                        }
                    },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                    },
                    onClick = {
                        onSelect(modelId)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun modelHealthColor(health: KeyHealth): Color {
    return when (health) {
        KeyHealth.HEALTHY -> StatusEmerald
        KeyHealth.COOLING_RPM, KeyHealth.COOLING_DAILY, KeyHealth.MODEL_UNAVAILABLE -> StatusAmber
        KeyHealth.ERROR -> StatusRose
        KeyHealth.UNTESTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit
) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = value, onValueChange = onValueChange, valueRange = range, steps = steps)
    }
}
