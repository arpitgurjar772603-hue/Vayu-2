package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.activity.compose.BackHandler
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.AgentRuntimeState
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import com.example.core.CustomizationPreset
import com.example.core.CustomizationSettings
import com.example.core.LongPressRippleStyle
import com.example.core.OrbStyle
import com.example.core.OrbTheme
import com.example.core.SwipeStreakStyle
import com.example.core.ThinkingStepsPosition
import com.example.core.ThinkingStepState
import com.example.core.ThinkingStepUi
import com.example.ui.components.AgentThinkingStepsStack
import com.example.ui.components.GlassCard
import com.example.ui.components.LiquidGlassChip
import com.example.ui.components.LiquidGlassToggle
import com.example.ui.components.ScreenEdgeGlow
import com.example.ui.components.VayuOrb
import com.example.ui.components.VoiceBars
import com.example.ui.customization.VisualFeatureRegistry
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.example.ui.threed.OrbAssetCatalog
import com.example.ui.threed.OrbCategory
import com.example.ui.threed.VayuOrb3DView
import kotlinx.coroutines.delay
import kotlin.math.sin

private val swatchHexes = listOf(
    0xFF00E5FFL,
    0xFF8B5CF6L,
    0xFF10B981L,
    0xFFF59E0BL,
    0xFFF43F5EL,
    0xFF38BDF8L
)

@Composable
fun CustomizationScreen(
    settings: AgentSettings,
    runtimeState: AgentRuntimeState,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onBack: () -> Unit
) {
    val cust = settings.customization
    val accent = MaterialTheme.colorScheme.primary
    val expandedMap = remember { mutableStateMapOf<String, Boolean>() }
    val previewMuted = remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf(OrbCategory.ALL) }

    // Drive gentle synthetic preview bars only while on the Customization screen
    var previewTick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(cust.allAnimations, cust.reduceAnimations) {
        if (cust.allAnimations && !cust.reduceAnimations) {
            while (true) {
                previewTick += 0.22f
                delay(70L)
            }
        }
    }
    val previewBands = remember(previewTick, previewMuted.value) {
        if (previewMuted.value) List(5) { 0f }
        else List(5) { i -> (0.28f + 0.58f * ((sin(previewTick + i * 0.9f) + 1f) / 2f)).coerceIn(0f, 1f) }
    }

    BackHandler(onBack = onBack)

    fun updateCust(transform: (CustomizationSettings) -> CustomizationSettings) {
        onUpdateSettings { s -> s.copy(customization = transform(s.customization)) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("customization_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("3D Orb Studio", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "${OrbStyle.entries.size} real cosmic photos, animated GIFs & 3D effects (MAX Quality)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Dark Aurora 3D, Haptics & Performance controls (Master Prompt Phase 2)
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("3D Effects, Haptics & Performance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = accent)
                    OptionSlider("3D Effect Intensity", cust.threeDIntensity, 0f..1f, "${(cust.threeDIntensity * 100).toInt()}%") { v ->
                        updateCust { it.copy(threeDIntensity = v) }
                    }
                    OptionChips(
                        "Performance Mode",
                        com.example.core.PerformanceMode.entries,
                        cust.performanceMode,
                        { it.label }
                    ) { v -> updateCust { it.copy(performanceMode = v) } }
                    OptionChips(
                        "Haptic Intensity",
                        com.example.core.HapticIntensity.entries,
                        cust.hapticIntensity,
                        { it.label }
                    ) { v -> updateCust { it.copy(hapticIntensity = v) } }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiquidGlassChip(
                            label = "Btn",
                            selected = cust.hapticButtonEnabled,
                            onClick = { updateCust { it.copy(hapticButtonEnabled = !it.hapticButtonEnabled) } }
                        )
                        LiquidGlassChip(
                            label = "Menu",
                            selected = cust.hapticMenuEnabled,
                            onClick = { updateCust { it.copy(hapticMenuEnabled = !it.hapticMenuEnabled) } }
                        )
                        LiquidGlassChip(
                            label = "OK",
                            selected = cust.hapticSuccessEnabled,
                            onClick = { updateCust { it.copy(hapticSuccessEnabled = !it.hapticSuccessEnabled) } }
                        )
                        LiquidGlassChip(
                            label = "Warn",
                            selected = cust.hapticWarningEnabled,
                            onClick = { updateCust { it.copy(hapticWarningEnabled = !it.hapticWarningEnabled) } }
                        )
                    }
                }
            }
        }

        // Live preview box — spacious hero layout with zero overlapping labels
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(248.dp)
                    .testTag("customization_live_preview"),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF060E1E),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (cust.allAnimations && cust.screenEdgeGlowEnabled) {
                        ScreenEdgeGlow(
                            status = AgentStatus.LISTENING,
                            liveConnected = true,
                            liveSpeaking = false,
                            muted = previewMuted.value,
                            listeningColor = Color(cust.edgeGlowListeningHex),
                            speakingColor = Color(cust.edgeGlowSpeakingHex),
                            thinkingColor = Color(cust.edgeGlowThinkingHex),
                            thicknessDp = cust.edgeGlowThicknessDp.dp,
                            brightness = cust.edgeGlowBrightness,
                            muteFadeMs = cust.micMuteTransitionMs,
                            reduceMotion = false,
                            autoDim = false
                        )
                    }
                    // Centered hero 3D cosmic photo / GIF orb
                    VayuOrb3DView(
                        status = AgentStatus.LISTENING,
                        liveSpeaking = false,
                        audioLevel = previewBands.maxOrNull() ?: 0.35f,
                        muted = previewMuted.value,
                        style = cust.orbStyle,
                        theme = cust.orbTheme,
                        sizeDp = 186.dp,
                        rotationSpeed = cust.orbRotationSpeed,
                        tiltDeg = cust.orbTiltDeg,
                        ringIntensity = cust.orbRingIntensity,
                        particleDensity = cust.orbParticleDensity,
                        audioReactivity = cust.orbAudioReactivity,
                        glowIntensity = cust.orbGlowIntensity,
                        interactiveOrbit = true,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = 14.dp)
                    )
                    // Compact voice bars bottom-right
                    if (cust.allAnimations && cust.voiceBarsEnabled) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 12.dp, bottom = 10.dp)
                        ) {
                            VoiceBars(
                                bands = previewBands,
                                color = Color(cust.voiceBarsColorHex),
                                barHeight = 20.dp,
                                muted = previewMuted.value,
                                muteFadeMs = cust.micMuteTransitionMs,
                                reduceMotion = false
                            )
                        }
                    }
                    Surface(
                        onClick = { previewMuted.value = !previewMuted.value },
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0xAA1E293B),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                    ) {
                        Text(
                            if (previewMuted.value) "Unmute" else "Test mute",
                            color = Color.White,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0x990B1120),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    ) {
                        Text(
                            "MAX 3D • ${cust.orbStyle.label}",
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0x990B1120),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                    ) {
                        Text(
                            "Drag 360° • Double-tap reset • ${OrbStyle.entries.size} styles",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // Visual Cosmic Gallery with Category Filters & real transparent photo thumbnails
        item {
            GlassCard(modifier = Modifier.fillMaxWidth(), accentBorder = accent.copy(alpha = 0.38f)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Cosmic 3D Gallery (${OrbStyle.entries.size} live assets)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                    Text(
                        "Tap any real planet, black hole, galaxy, pulsar or live GIF to apply instantly with no black background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // Category filter bar
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OrbCategory.entries.forEach { cat ->
                            LiquidGlassChip(
                                label = cat.label,
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat }
                            )
                        }
                    }
                    // Visual thumbnail cards row
                    val filteredStyles = remember(selectedCategory) {
                        OrbAssetCatalog.stylesInCategory(selectedCategory)
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        filteredStyles.forEach { style ->
                            val isSelected = cust.orbStyle == style
                            val spec = remember(style) { OrbAssetCatalog.specFor(style) }
                            Surface(
                                onClick = { updateCust { it.copy(orbStyle = style, vayuOrbEnabled = true) } },
                                shape = RoundedCornerShape(16.dp),
                                color = if (isSelected) accent.copy(alpha = 0.22f) else Color(0xFF0A1426),
                                border = BorderStroke(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) accent else Color.White.copy(alpha = 0.14f)
                                ),
                                modifier = Modifier
                                    .size(width = 92.dp, height = 104.dp)
                                    .testTag("orb_style_${style.name.lowercase()}")
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize().padding(6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Box(
                                        modifier = Modifier.size(60.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        when {
                                            spec.drawableRes != null -> Image(
                                                painter = painterResource(spec.drawableRes),
                                                contentDescription = style.label,
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            spec.gifAssetDir != null -> {
                                                // Clean mini animated preview badge for GIF items
                                                VayuOrb3DView(
                                                    status = AgentStatus.IDLE,
                                                    liveSpeaking = false,
                                                    audioLevel = 0.15f,
                                                    muted = false,
                                                    style = style,
                                                    theme = cust.orbTheme,
                                                    sizeDp = 56.dp,
                                                    interactiveOrbit = false
                                                )
                                            }
                                            else -> VayuOrb(
                                                status = AgentStatus.IDLE,
                                                liveSpeaking = false,
                                                audioLevel = 0.2f,
                                                muted = false,
                                                style = style,
                                                theme = cust.orbTheme,
                                                sizeDp = 52.dp,
                                                reduceMotion = true
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (spec.gifAssetDir != null) "GIF • ${style.label.replace(" GIF", "").replace(" Live", "")}" else style.label,
                                        fontSize = 10.sp,
                                        lineHeight = 11.sp,
                                        maxLines = 2,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) accent else Color.White.copy(alpha = 0.88f)
                                    )
                                }
                            }
                        }
                    }
                    // Accent theme chips
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OrbTheme.entries.forEach { theme ->
                            LiquidGlassChip(
                                label = theme.label,
                                selected = cust.orbTheme == theme,
                                onClick = { updateCust { it.copy(orbTheme = theme) } },
                                testTag = "orb_theme_${theme.name.lowercase()}"
                            )
                        }
                    }
                }
            }
        }

        // Safety-net banner
        if (runtimeState.safetyAutoDisabledHeavy) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0x33F59E0B),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = Color(0xFFFBBF24))
                        Text(
                            "Heavy effects auto-paused (${runtimeState.safetyAutoDisabledReason}).",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFDE68A)
                        )
                    }
                }
            }
        }

        // Quick presets & Master controls
        item {
            GlassCard {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = accent)
                        Text("Presets & Master Controls", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CustomizationPreset.entries.forEach { preset ->
                            val isSelected = when (preset) {
                                CustomizationPreset.MINIMAL -> cust == CustomizationSettings.minimal()
                                CustomizationPreset.BALANCED -> cust == CustomizationSettings.balanced()
                                CustomizationPreset.FULL -> cust == CustomizationSettings.full()
                            }
                            LiquidGlassChip(
                                label = preset.label,
                                selected = isSelected,
                                onClick = {
                                    updateCust {
                                        when (preset) {
                                            CustomizationPreset.MINIMAL -> CustomizationSettings.minimal()
                                            CustomizationPreset.BALANCED -> CustomizationSettings.balanced()
                                            CustomizationPreset.FULL -> CustomizationSettings.full()
                                        }
                                    }
                                },
                                testTag = "preset_${preset.name.lowercase()}"
                            )
                        }
                    }
                    MasterSwitchRow(
                        title = "All animations",
                        subtitle = "Master switch for every optional visual module",
                        checked = cust.allAnimations,
                        onCheckedChange = { v -> updateCust { it.copy(allAnimations = v) } },
                        testTag = "master_all_animations"
                    )
                    MasterSwitchRow(
                        title = "Reduce animations",
                        subtitle = "Softens motion and skips 3D scenes",
                        checked = cust.reduceAnimations,
                        onCheckedChange = { v ->
                            onUpdateSettings { s ->
                                s.copy(reduceMotion = v, customization = s.customization.copy(reduceAnimations = v))
                            }
                        },
                        testTag = "master_reduce_animations"
                    )
                    OutlinedButton(
                        onClick = { updateCust { CustomizationSettings.balanced() } },
                        modifier = Modifier.fillMaxWidth().testTag("reset_customization_button"),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = accent)
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Reset to defaults")
                    }
                }
            }
        }

        // Individual feature toggles + expandable options (all 14 features)
        items(VisualFeatureRegistry.allDescriptors.size) { idx ->
            val desc = VisualFeatureRegistry.allDescriptors[idx]
            val enabled = desc.readEnabled(cust)
            val expanded = expandedMap[desc.id] == true
            GlassCard(
                accentBorder = if (enabled && cust.allAnimations) accent.copy(alpha = 0.28f) else null
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedMap[desc.id] = !expanded },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(desc.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (desc.isHeavy) {
                                    Surface(
                                        shape = RoundedCornerShape(99.dp),
                                        color = Color(0x33F59E0B)
                                    ) {
                                        Text(
                                            "Heavy",
                                            fontSize = 10.sp,
                                            color = Color(0xFFFBBF24),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                desc.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LiquidGlassToggle(
                            checked = enabled,
                            onCheckedChange = { v -> updateCust { desc.writeEnabled(it, v) } },
                            modifier = Modifier.testTag("toggle_${desc.id}")
                        )
                        Icon(
                            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "Collapse options" else "Expand options"
                        )
                    }

                    AnimatedVisibility(visible = expanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                            FeatureOptionsContent(
                                featureId = desc.id,
                                cust = cust,
                                onUpdate = ::updateCust
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LiquidGlassToggle(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.testTag(testTag))
    }
}

@Composable
private fun FeatureOptionsContent(
    featureId: String,
    cust: CustomizationSettings,
    onUpdate: ((CustomizationSettings) -> CustomizationSettings) -> Unit
) {
    when (featureId) {
        VisualFeatureRegistry.ID_VOICE_BARS -> {
            OptionSwitch("Show reply audio bars", cust.voiceBarsShowReply) { v ->
                onUpdate { it.copy(voiceBarsShowReply = v) }
            }
            OptionSlider("Bar height", cust.voiceBarsHeightDp, 16f..40f, "${cust.voiceBarsHeightDp.toInt()} dp") { v ->
                onUpdate { it.copy(voiceBarsHeightDp = v) }
            }
            OptionColorSwatches("Bar color", cust.voiceBarsColorHex) { hex ->
                onUpdate { it.copy(voiceBarsColorHex = hex) }
            }
        }

        VisualFeatureRegistry.ID_STATUS_BUBBLES -> {
            OptionSlider(
                "Banner duration",
                cust.statusBannerDurationMs.toFloat(),
                1200f..6000f,
                "${cust.statusBannerDurationMs} ms"
            ) { v -> onUpdate { it.copy(statusBannerDurationMs = v.toInt()) } }
            OptionSlider(
                "Max captions",
                cust.statusBubblesMaxCaptions.toFloat(),
                1f..2f,
                "${cust.statusBubblesMaxCaptions}"
            ) { v -> onUpdate { it.copy(statusBubblesMaxCaptions = v.toInt()) } }
        }

        VisualFeatureRegistry.ID_INK_ANNOTATIONS -> {
            OptionSlider("Stroke width", cust.inkStrokeWidthDp, 2f..8f, "${String.format("%.1f", cust.inkStrokeWidthDp)} dp") { v ->
                onUpdate { it.copy(inkStrokeWidthDp = v) }
            }
            OptionSlider("Fade duration", cust.inkFadeDurationMs.toFloat(), 1500f..8000f, "${cust.inkFadeDurationMs} ms") { v ->
                onUpdate { it.copy(inkFadeDurationMs = v.toInt()) }
            }
        }

        VisualFeatureRegistry.ID_SESSION_END_PILL -> {
            OptionSlider("Display time", cust.sessionEndPillDurationMs.toFloat(), 1200f..5000f, "${cust.sessionEndPillDurationMs} ms") { v ->
                onUpdate { it.copy(sessionEndPillDurationMs = v.toInt()) }
            }
        }

        VisualFeatureRegistry.ID_3D_ONBOARDING_POUCH -> {
            OptionSwitch("Tear haptic ticks", cust.threeDPouchHaptics) { v ->
                onUpdate { it.copy(threeDPouchHaptics = v) }
            }
        }

        VisualFeatureRegistry.ID_3D_APP_ORBIT -> {
            OptionSwitch("Gentle auto-spin", cust.threeDOrbitAutoSpin) { v ->
                onUpdate { it.copy(threeDOrbitAutoSpin = v) }
            }
        }

        VisualFeatureRegistry.ID_VAYU_ORB -> {
            OptionChips("3D Cosmic Preset", OrbStyle.entries, cust.orbStyle, { it.label }) { v ->
                onUpdate { it.copy(orbStyle = v) }
            }
            OptionChips("Color Theme", OrbTheme.entries, cust.orbTheme, { it.label }) { v ->
                onUpdate { it.copy(orbTheme = v) }
            }
            OptionSlider("Home orb size", cust.orbSizeDp, 196f..276f, "${cust.orbSizeDp.toInt()} dp") { v ->
                onUpdate { it.copy(orbSizeDp = v) }
            }
            OptionSlider("Rotation speed", cust.orbRotationSpeed, 0.1f..4.0f, "${String.format("%.1f", cust.orbRotationSpeed)}×") { v ->
                onUpdate { it.copy(orbRotationSpeed = v) }
            }
            OptionSlider("Axial tilt", cust.orbTiltDeg, -60f..60f, "${cust.orbTiltDeg.toInt()}°") { v ->
                onUpdate { it.copy(orbTiltDeg = v) }
            }
            OptionSlider("Rings / jets intensity", cust.orbRingIntensity, 0f..1.6f, "${(cust.orbRingIntensity * 100).toInt()}%") { v ->
                onUpdate { it.copy(orbRingIntensity = v) }
            }
            OptionSlider("Particles / star density", cust.orbParticleDensity, 0.1f..1.6f, "${(cust.orbParticleDensity * 100).toInt()}%") { v ->
                onUpdate { it.copy(orbParticleDensity = v) }
            }
            OptionSlider("Audio reactivity", cust.orbAudioReactivity, 0f..1.6f, "${(cust.orbAudioReactivity * 100).toInt()}%") { v ->
                onUpdate { it.copy(orbAudioReactivity = v) }
            }
            OptionSlider("Glow / corona intensity", cust.orbGlowIntensity, 0.2f..1.8f, "${(cust.orbGlowIntensity * 100).toInt()}%") { v ->
                onUpdate { it.copy(orbGlowIntensity = v) }
            }
            OptionSwitch("Show mini orb on overlay", cust.orbOverlayEnabled) { v ->
                onUpdate { it.copy(orbOverlayEnabled = v) }
            }
        }

        VisualFeatureRegistry.ID_AGENT_THINKING_STEPS -> {
            OptionChips("Corner position", ThinkingStepsPosition.entries, cust.thinkingStepsPosition, { it.label }) { v ->
                onUpdate { it.copy(thinkingStepsPosition = v) }
            }
            OptionSlider("Text scale", cust.thinkingStepsScale, 0.8f..1.3f, "${(cust.thinkingStepsScale * 100).toInt()}%") { v ->
                onUpdate { it.copy(thinkingStepsScale = v) }
            }
        }

        VisualFeatureRegistry.ID_TAP_RIPPLE -> {
            OptionColorSwatches("Ripple color", cust.tapRippleColorHex) { hex ->
                onUpdate { it.copy(tapRippleColorHex = hex) }
            }
            OptionSlider("Ripple size", cust.tapRippleSizeDp, 32f..96f, "${cust.tapRippleSizeDp.toInt()} dp") { v ->
                onUpdate { it.copy(tapRippleSizeDp = v) }
            }
            OptionSlider("Duration", cust.tapRippleDurationMs.toFloat(), 240f..900f, "${cust.tapRippleDurationMs} ms") { v ->
                onUpdate { it.copy(tapRippleDurationMs = v.toInt()) }
            }
            OptionChips("Long-press style", LongPressRippleStyle.entries, cust.longPressRippleStyle, { it.label }) { v ->
                onUpdate { it.copy(longPressRippleStyle = v) }
            }
            OptionChips("Swipe streak", SwipeStreakStyle.entries, cust.swipeStreakStyle, { it.label }) { v ->
                onUpdate { it.copy(swipeStreakStyle = v) }
            }
        }

        VisualFeatureRegistry.ID_SCREEN_EDGE_GLOW -> {
            OptionColorSwatches("Listening glow", cust.edgeGlowListeningHex) { hex ->
                onUpdate { it.copy(edgeGlowListeningHex = hex) }
            }
            OptionColorSwatches("Speaking glow", cust.edgeGlowSpeakingHex) { hex ->
                onUpdate { it.copy(edgeGlowSpeakingHex = hex) }
            }
            OptionColorSwatches("Thinking glow", cust.edgeGlowThinkingHex) { hex ->
                onUpdate { it.copy(edgeGlowThinkingHex = hex) }
            }
            OptionSlider("Thickness", cust.edgeGlowThicknessDp, 6f..28f, "${cust.edgeGlowThicknessDp.toInt()} dp") { v ->
                onUpdate { it.copy(edgeGlowThicknessDp = v) }
            }
            OptionSlider("Brightness", cust.edgeGlowBrightness, 0.2f..1.0f, "${(cust.edgeGlowBrightness * 100).toInt()}%") { v ->
                onUpdate { it.copy(edgeGlowBrightness = v) }
            }
            OptionSwitch("Auto-dim on video/games", cust.edgeGlowAutoDimOnVideoGame) { v ->
                onUpdate { it.copy(edgeGlowAutoDimOnVideoGame = v) }
            }
        }

        VisualFeatureRegistry.ID_BLUETOOTH_ANIM -> {
            OptionSwitch("Show pop-in badge icon", cust.bluetoothAnimShowIcon) { v ->
                onUpdate { it.copy(bluetoothAnimShowIcon = v) }
            }
            OptionSwitch("Short haptic tick on switch", cust.bluetoothAnimHaptic) { v ->
                onUpdate { it.copy(bluetoothAnimHaptic = v) }
            }
        }

        VisualFeatureRegistry.ID_MIC_MUTE_TRANSITION -> {
            OptionSlider("Transition speed", cust.micMuteTransitionMs.toFloat(), 150f..800f, "${cust.micMuteTransitionMs} ms") { v ->
                onUpdate { it.copy(micMuteTransitionMs = v.toInt()) }
            }
        }
    }
}

@Composable
private fun OptionSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        LiquidGlassToggle(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun OptionSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(valueText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun <T> OptionChips(
    label: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { opt ->
                LiquidGlassChip(
                    label = labelOf(opt),
                    selected = opt == selected,
                    onClick = { onSelect(opt) }
                )
            }
        }
    }
}

@Composable
private fun OptionColorSwatches(label: String, selectedHex: Long, onSelect: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            swatchHexes.forEach { hex ->
                val active = hex == selectedHex
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .clickable { onSelect(hex) },
                    contentAlignment = Alignment.Center
                ) {
                    if (active) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }
                }
            }
        }
    }
}
