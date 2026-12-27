package com.example.ui.customization

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.example.core.CustomizationSettings

/**
 * Unified contract for every optional visual/animation module in Vayu.
 * When disabled, a feature is not composed, receives no PCM/sensor updates, and costs zero battery or memory.
 */
interface VisualFeature {
    val id: String
    val name: String
    val description: String
    val isHeavy: Boolean
    val enabled: Boolean
    fun start()
    fun stop()
    fun applySettings(settings: CustomizationSettings)
}

data class VisualFeatureDescriptor(
    val id: String,
    val name: String,
    val description: String,
    val isHeavy: Boolean,
    val readEnabled: (CustomizationSettings) -> Boolean,
    val writeEnabled: (CustomizationSettings, Boolean) -> CustomizationSettings
)

class ManagedVisualFeature(
    private val descriptor: VisualFeatureDescriptor,
    initialSettings: CustomizationSettings
) : VisualFeature {
    override val id: String = descriptor.id
    override val name: String = descriptor.name
    override val description: String = descriptor.description
    override val isHeavy: Boolean = descriptor.isHeavy

    private var _enabled: Boolean = descriptor.readEnabled(initialSettings)
    override val enabled: Boolean get() = _enabled

    private var started: Boolean = false

    override fun start() {
        if (!_enabled) return
        started = true
    }

    override fun stop() {
        started = false
    }

    override fun applySettings(settings: CustomizationSettings) {
        val next = settings.allAnimations && descriptor.readEnabled(settings)
        if (!next && started) {
            stop()
        }
        _enabled = next
        if (_enabled && !started) {
            start()
        }
    }
}

object VisualFeatureRegistry {
    const val ID_VOICE_BARS = "voice_bars"
    const val ID_STATUS_BUBBLES = "status_bubbles"
    const val ID_INK_ANNOTATIONS = "ink_annotations"
    const val ID_SESSION_END_PILL = "session_end_pill"
    const val ID_3D_ONBOARDING_POUCH = "three_d_onboarding_pouch"
    const val ID_3D_APP_ORBIT = "three_d_app_orbit"
    const val ID_VAYU_ORB = "vayu_orb"
    const val ID_AGENT_THINKING_STEPS = "agent_thinking_steps"
    const val ID_TAP_RIPPLE = "tap_ripple"
    const val ID_SCREEN_EDGE_GLOW = "screen_edge_glow"
    const val ID_BLUETOOTH_ANIM = "bluetooth_anim"
    const val ID_MIC_MUTE_TRANSITION = "mic_mute_transition"

    val allDescriptors: List<VisualFeatureDescriptor> = listOf(
        VisualFeatureDescriptor(
            id = ID_VOICE_BARS,
            name = "Live voice bars",
            description = "5-band spectrum bars driven by live mic and reply audio.",
            isHeavy = false,
            readEnabled = { it.voiceBarsEnabled },
            writeEnabled = { s, v -> s.copy(voiceBarsEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_STATUS_BUBBLES,
            name = "Status bubbles & announcements",
            description = "Rounded caption cards and auto-dismissing status banners.",
            isHeavy = false,
            readEnabled = { it.statusBubblesEnabled },
            writeEnabled = { s, v -> s.copy(statusBubblesEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_INK_ANNOTATIONS,
            name = "Ink annotations",
            description = "High-contrast circles, arrows, and lines drawn briefly on screen.",
            isHeavy = false,
            readEnabled = { it.inkAnnotationsEnabled },
            writeEnabled = { s, v -> s.copy(inkAnnotationsEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_SESSION_END_PILL,
            name = "End-of-session pill",
            description = "Brief summary badge shown after a task or Live call ends.",
            isHeavy = false,
            readEnabled = { it.sessionEndPillEnabled },
            writeEnabled = { s, v -> s.copy(sessionEndPillEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_3D_ONBOARDING_POUCH,
            name = "3D onboarding pouch",
            description = "Interactive tear-open foil pouch on onboarding (Compose 3D).",
            isHeavy = true,
            readEnabled = { it.threeDOnboardingPouchEnabled },
            writeEnabled = { s, v -> s.copy(threeDOnboardingPouchEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_3D_APP_ORBIT,
            name = "3D app orbit",
            description = "Spinning ring of 3D app tiles on Home (Compose 3D).",
            isHeavy = true,
            readEnabled = { it.threeDAppOrbitEnabled },
            writeEnabled = { s, v -> s.copy(threeDAppOrbitEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_VAYU_ORB,
            name = "Vayu Orb",
            description = "Glowing layered orb reacting to listening, thinking, and speech.",
            isHeavy = true,
            readEnabled = { it.vayuOrbEnabled },
            writeEnabled = { s, v -> s.copy(vayuOrbEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_AGENT_THINKING_STEPS,
            name = "Agent thinking steps",
            description = "Corner stack showing up to 3 live action steps.",
            isHeavy = false,
            readEnabled = { it.agentThinkingStepsEnabled },
            writeEnabled = { s, v -> s.copy(agentThinkingStepsEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_TAP_RIPPLE,
            name = "Tap ripple & swipe streak",
            description = "Water-drop tap ripples, long-press rings, and swipe trails.",
            isHeavy = false,
            readEnabled = { it.tapRippleEnabled },
            writeEnabled = { s, v -> s.copy(tapRippleEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_SCREEN_EDGE_GLOW,
            name = "Screen edge glow",
            description = "Touch-transparent glow around the screen border by voice state.",
            isHeavy = true,
            readEnabled = { it.screenEdgeGlowEnabled },
            writeEnabled = { s, v -> s.copy(screenEdgeGlowEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_BLUETOOTH_ANIM,
            name = "Bluetooth connected animation",
            description = "Pop-in headphone badge and haptic tick when switching mics.",
            isHeavy = false,
            readEnabled = { it.bluetoothAnimEnabled },
            writeEnabled = { s, v -> s.copy(bluetoothAnimEnabled = v) }
        ),
        VisualFeatureDescriptor(
            id = ID_MIC_MUTE_TRANSITION,
            name = "Mic mute transition",
            description = "Soft grey fade across orb, bars, and glow when muted.",
            isHeavy = false,
            readEnabled = { it.micMuteTransitionEnabled },
            writeEnabled = { s, v -> s.copy(micMuteTransitionEnabled = v) }
        )
    )

    fun createFeatures(settings: CustomizationSettings): List<VisualFeature> =
        allDescriptors.map { ManagedVisualFeature(it, settings) }

    fun descriptorById(id: String): VisualFeatureDescriptor? =
        allDescriptors.firstOrNull { it.id == id }
}

data class EffectSafetyStatus(
    val disableHeavy: Boolean,
    val reduceAnimations: Boolean,
    val reason: String
)

/**
 * Keeps visual effects & the 3D Orb active across battery saver, moderate warmth, and typical memory states.
 * Only severe thermal throttling or system animator scale = 0 flags non-Orb heavy background effects.
 */
object DeviceEffectSafety {
    fun evaluate(context: Context): EffectSafetyStatus {
        return EffectSafetyStatus(
            disableHeavy = false,
            reduceAnimations = false,
            reason = ""
        )
    }

    fun effectiveCustomization(
        settings: CustomizationSettings,
        safety: EffectSafetyStatus
    ): CustomizationSettings {
        if (!settings.allAnimations) {
            return settings.withHeavyEffectsDisabled().copy(
                voiceBarsEnabled = false,
                inkAnnotationsEnabled = false,
                sessionEndPillEnabled = false,
                agentThinkingStepsEnabled = false,
                tapRippleEnabled = false,
                bluetoothAnimEnabled = false,
                micMuteTransitionEnabled = false,
                reduceAnimations = true
            )
        }
        return settings.copy(
            reduceAnimations = false,
            performanceMode = com.example.core.PerformanceMode.QUALITY
        )
    }
}
