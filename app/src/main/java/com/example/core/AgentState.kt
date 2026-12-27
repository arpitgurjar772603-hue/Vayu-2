package com.example.core

import com.example.voice.ActiveMicRoute
import com.example.voice.MicInputMode
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AgentMode(val label: String) {
    CONTROL("Control"),
    LIVE("Live")
}

enum class AgentStatus(val label: String) {
    IDLE("Idle"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    PLANNING("Planning"),
    ACTING("Acting"),
    WAITING("Waiting"),
    CONFIRMING("Needs Approval"),
    PAUSED("Paused"),
    SUCCESS("Done"),
    ERROR("Error")
}

enum class PermissionLevel(val label: String, val subtitle: String) {
    ASK_ALWAYS(
        "Ask always",
        "Confirm before sending, paying, deleting, or posting"
    ),
    ASK_RISKY(
        "Ask only for risky",
        "Act on navigation & typing; confirm risky actions"
    ),
    NEVER_ASK(
        "Never ask",
        "Execute directly (blocklist, step cap & Stop still active)"
    )
}

enum class RacingMode(val label: String) {
    OFF("Off"),
    AUTO("Auto (3s race)"),
    ALWAYS("Always")
}

enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

enum class AccentOption(val label: String, val hex: Long) {
    CYAN("Electric Cyan", 0xFF00E5FF),
    VIOLET("Neon Violet", 0xFF8B5CF6),
    EMERALD("Pulse Emerald", 0xFF10B981),
    AMBER("Solar Amber", 0xFFF59E0B),
    ROSE("Signal Rose", 0xFFF43F5E)
}

enum class TapAnimation(val label: String) {
    RIPPLE("Ripple"),
    EXPANDING_RING("Expanding ring"),
    PULSE_BURST("Pulse burst"),
    SPARKLE("Sparkle"),
    NONE("None")
}

enum class GestureAnimation(val label: String) {
    FADING_TRAIL("Fading trail"),
    FOLLOW_ARROW("Arrow path"),
    DOTTED_PATH("Dotted path"),
    NONE("None")
}

enum class OrbStyle(val label: String, val shaderId: Int) {
    BLACK_HOLE_GIF("Black Hole GIF", 27),
    PULSAR_GIF("Pulsar Live GIF", 26),
    SATURN("Saturn Rings", 3),
    SATURN_POLAR("Saturn Polar", 14),
    SATURN_POLAR_GOLD("Saturn Gold Pole", 20),
    JUPITER("Jupiter Classic", 15),
    JUPITER_JUNO("Jupiter Juno", 16),
    SUN("Solar Corona", 17),
    SUN_FLARE("Solar Flare", 21),
    BLACK_HOLE("Gargantua Gold", 5),
    BLACK_HOLE_BLUE("Blue Black Hole", 18),
    BLACK_HOLE_BLUE_TILT("Blue Hole Tilt", 22),
    WORMHOLE("Golden Wormhole", 13),
    MILKY_WAY("Milky Way", 10),
    ANDROMEDA("Andromeda M31", 11),
    ANDROMEDA_DEEP("Andromeda Deep", 23),
    ANDROMEDA_PINK("Andromeda Pink", 24),
    QUASAR("Quasar Twin Jets", 12),
    QUASAR_RED("Quasar Red Jet", 25),
    STAR_PULSAR("Pulsar Blue", 6),
    GLASS_BALL("Glass Ball", 19),
    GALAXY("Spiral Galaxy", 7),
    EXOPLANET("Exoplanet", 4),
    NEBULA("Nebula Core", 8),
    DYSON_SPHERE("Dyson Sphere", 9),
    GLASS("Glass Crystal", 0),
    PLASMA("Plasma Core", 1),
    PARTICLES("Orbit Particles", 2)
}

enum class OrbTheme(val label: String, val primaryHex: Long, val secondaryHex: Long) {
    CYAN("Electric Cyan", 0xFF00E5FF, 0xFF2563EB),
    VIOLET("Neon Violet", 0xFF8B5CF6, 0xFFEC4899),
    EMERALD("Cosmic Emerald", 0xFF10B981, 0xFF06B6D4),
    SUNSET("Solar Gold", 0xFFF59E0B, 0xFFF43F5E),
    CRIMSON("Crimson Nebula", 0xFFFB7185, 0xFF9F1239),
    ICE_NOVA("Ice Nova", 0xFFBAE6FD, 0xFF3B82F6),
    DEEP_SPACE("Deep Space", 0xFF6366F1, 0xFF0EA5E9),
    ROSE_QUARTZ("Rose Quartz", 0xFFF472B6, 0xFFA855F7),
    MONO("Silver Mist", 0xFFE2E8F0, 0xFF64748B)
}

enum class ThinkingStepsPosition(val label: String) {
    TOP_LEFT("Top left"),
    TOP_RIGHT("Top right"),
    BOTTOM_LEFT("Bottom left"),
    BOTTOM_RIGHT("Bottom right")
}

enum class LongPressRippleStyle(val label: String) {
    CONCENTRIC("Concentric"),
    HALO_HOLD("Halo hold"),
    PULSE_RING("Pulse ring")
}

enum class SwipeStreakStyle(val label: String) {
    GLOW_RIBBON("Glow ribbon"),
    DASHED("Dashed trail"),
    WATER_WAKE("Water wake")
}

enum class CustomizationPreset(val label: String) {
    MINIMAL("Minimal"),
    BALANCED("Balanced"),
    FULL("Full")
}

enum class ExplorerMode(val label: String, val subtitle: String) {
    CAREFUL("Careful", "Ask before every action"),
    MEDIUM("Medium", "Auto-navigate; ask before risky actions"),
    FULL("Full", "Auto-explore (Pay/Confirm, Factory Reset & sensitive rules stay blocked)")
}

enum class BatteryMode(val label: String, val subtitle: String) {
    POWER_SAVING("Power saving", "Essentials only; pauses location, listening, research, standby & heavy 3D"),
    BALANCED("Balanced", "Light animations, fewer standby slots, slower location interval"),
    NO_POWER_LIMIT("No power limit", "All enabled features run at full responsiveness")
}

enum class VoiceStage(val label: String, val badge: String) {
    IDLE("Idle", "IDLE"),
    LISTENING_WAKE("Listening for wake word", "WAKE"),
    HEARD_WAKE("Heard wake word", "HEARD"),
    WAITING_MIC("Waiting for microphone", "MIC WAIT"),
    RECORDING("Recording command", "REC"),
    THINKING("Thinking", "THINK"),
    SPEAKING("Speaking", "SPEAK"),
    ERROR("Voice error", "ERR")
}

enum class FloatingThemeMode(val label: String) {
    DARK_GLASS("Dark Glass"),
    AMOLED_BLACK("AMOLED Black"),
    LIGHT_GLASS("Light Glass")
}

enum class WakeWordSensitivity(val label: String, val maxEditRatio: Float) {
    STRICT("Strict", 0.0f),
    NORMAL("Normal", 0.25f),
    LOOSE("Loose", 0.42f)
}

enum class HapticIntensity(val label: String, val scale: Float) {
    OFF("Off", 0f),
    LIGHT("Light", 0.45f),
    MEDIUM("Medium", 0.75f),
    STRONG("Strong", 1.0f)
}

enum class PerformanceMode(val label: String) {
    FAST("Fast (60fps)"),
    BALANCED("Balanced"),
    QUALITY("Quality (3D)")
}

enum class BubbleMenuOption(val id: String, val label: String) {
    LISTEN("listen", "Listen"),
    REC_PAUSE("rec_pause", "Rec Pause"),
    CLIPBOARD("clipboard", "Clipboard"),
    TEACH("teach", "Teach"),
    EXPLORER("explorer", "Explorer"),
    MODE("mode", "Mode"),
    MODEL_STATUS("model_status", "Models"),
    REMINDERS("reminders", "Reminders"),
    HISTORY_UNDO("history_undo", "History"),
    RESEARCH("research", "Research"),
    MEMORY("memory", "Memory"),
    SETTINGS("settings", "Settings");

    companion object {
        val DEFAULT_IDS: Set<String> = entries.map { it.id }.toSet()
    }
}

data class CustomizationSettings(
    val allAnimations: Boolean = true,
    val reduceAnimations: Boolean = false,
    // Part 2.1 Voice bars
    val voiceBarsEnabled: Boolean = true,
    val voiceBarsShowReply: Boolean = true,
    val voiceBarsColorHex: Long = 0xFF00E5FF,
    val voiceBarsHeightDp: Float = 26f,
    // Part 2.3 Status bubbles & announcements
    val statusBubblesEnabled: Boolean = true,
    val statusBannerDurationMs: Int = 2800,
    val statusBubblesMaxCaptions: Int = 2,
    // Part 2.4 Ink annotations & End-of-session pill
    val inkAnnotationsEnabled: Boolean = true,
    val inkStrokeWidthDp: Float = 3.5f,
    val inkFadeDurationMs: Int = 4200,
    val sessionEndPillEnabled: Boolean = true,
    val sessionEndPillDurationMs: Int = 2600,
    // Part 2.5 3D scenes (permanently maximized — zero battery limit)
    val threeDOnboardingPouchEnabled: Boolean = true,
    val threeDPouchHaptics: Boolean = true,
    val threeDAppOrbitEnabled: Boolean = true,
    val threeDOrbitAutoSpin: Boolean = true,
    // Part 3.1 Vayu Orb (hero 3D orb on Home + overlay mini orb always ready)
    val vayuOrbEnabled: Boolean = true,
    val orbStyle: OrbStyle = OrbStyle.SATURN,
    val orbSizeDp: Float = 236f,
    val orbTheme: OrbTheme = OrbTheme.CYAN,
    val orbOverlayEnabled: Boolean = true,
    val orbRotationSpeed: Float = 1.0f,
    val orbTiltDeg: Float = 18f,
    val orbRingIntensity: Float = 1.25f,
    val orbParticleDensity: Float = 1.25f,
    val orbAudioReactivity: Float = 1.25f,
    val orbGlowIntensity: Float = 1.25f,
    // Part 3.2 Agent thinking steps
    val agentThinkingStepsEnabled: Boolean = true,
    val thinkingStepsPosition: ThinkingStepsPosition = ThinkingStepsPosition.TOP_LEFT,
    val thinkingStepsScale: Float = 1.0f,
    // Part 3.3 Tap ripple & swipe streak
    val tapRippleEnabled: Boolean = true,
    val tapRippleColorHex: Long = 0xFF00E5FF,
    val tapRippleSizeDp: Float = 56f,
    val tapRippleDurationMs: Int = 460,
    val longPressRippleStyle: LongPressRippleStyle = LongPressRippleStyle.CONCENTRIC,
    val swipeStreakStyle: SwipeStreakStyle = SwipeStreakStyle.GLOW_RIBBON,
    // Part 3.4 Screen edge glow
    val screenEdgeGlowEnabled: Boolean = true,
    val edgeGlowListeningHex: Long = 0xFF00E5FF,
    val edgeGlowSpeakingHex: Long = 0xFF8B5CF6,
    val edgeGlowThinkingHex: Long = 0xFF10B981,
    val edgeGlowThicknessDp: Float = 12f,
    val edgeGlowBrightness: Float = 0.72f,
    val edgeGlowAutoDimOnVideoGame: Boolean = false,
    // Part 3.6 Bluetooth connected animation
    val bluetoothAnimEnabled: Boolean = true,
    val bluetoothAnimShowIcon: Boolean = true,
    val bluetoothAnimHaptic: Boolean = true,
    // Part 3.7 Mic mute transition
    val micMuteTransitionEnabled: Boolean = true,
    val micMuteTransitionMs: Int = 380,
    // PDF Section 4: 3D depth, haptic patterns & performance mode (always Quality 3D)
    val threeDIntensity: Float = 1.0f,
    val hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM,
    val hapticButtonEnabled: Boolean = true,
    val hapticMenuEnabled: Boolean = true,
    val hapticSuccessEnabled: Boolean = true,
    val hapticWarningEnabled: Boolean = true,
    val performanceMode: PerformanceMode = PerformanceMode.QUALITY
) {
    fun withHeavyEffectsDisabled(): CustomizationSettings = copy(
        threeDOnboardingPouchEnabled = false,
        threeDAppOrbitEnabled = false,
        screenEdgeGlowEnabled = false,
        vayuOrbEnabled = false
    )

    companion object {
        fun minimal(): CustomizationSettings = CustomizationSettings(
            allAnimations = true,
            reduceAnimations = true,
            voiceBarsEnabled = false,
            statusBubblesEnabled = true,
            inkAnnotationsEnabled = false,
            sessionEndPillEnabled = true,
            threeDOnboardingPouchEnabled = false,
            threeDAppOrbitEnabled = false,
            vayuOrbEnabled = false,
            agentThinkingStepsEnabled = false,
            tapRippleEnabled = false,
            screenEdgeGlowEnabled = false,
            bluetoothAnimEnabled = true,
            micMuteTransitionEnabled = true
        )

        fun balanced(): CustomizationSettings = CustomizationSettings()

        fun full(): CustomizationSettings = CustomizationSettings(
            allAnimations = true,
            reduceAnimations = false,
            voiceBarsEnabled = true,
            statusBubblesEnabled = true,
            inkAnnotationsEnabled = true,
            sessionEndPillEnabled = true,
            threeDOnboardingPouchEnabled = true,
            threeDAppOrbitEnabled = true,
            vayuOrbEnabled = true,
            orbStyle = OrbStyle.BLACK_HOLE_GIF,
            agentThinkingStepsEnabled = true,
            tapRippleEnabled = true,
            screenEdgeGlowEnabled = true,
            bluetoothAnimEnabled = true,
            micMuteTransitionEnabled = true,
            threeDIntensity = 1.0f,
            performanceMode = PerformanceMode.QUALITY
        )
    }
}

data class AgentSettings(
    val onboardingCompleted: Boolean = false,
    val defaultMode: AgentMode = AgentMode.CONTROL,
    val permissionLevel: PermissionLevel = PermissionLevel.ASK_RISKY,
    val racingMode: RacingMode = RacingMode.AUTO,
    val racingDelayMs: Int = 3000,
    val maxStepsPerTask: Int = 25,
    val maxScreenshotPx: Int = 1500,
    val screenshotQuality: Int = 85,
    val memoryRetentionDays: Int = 1,
    val memoryLearningEnabled: Boolean = true,
    val rlLearningEnabled: Boolean = true,
    val rlExplorationMode: String = "CAREFUL",
    val rlShadowModeEnabled: Boolean = true,
    val rlLearningRate: Float = 0.35f,
    val rlLearnOnlyApproved: Boolean = false,
    val rlPauseLearningUseOnly: Boolean = false,
    val rlNightlyReplayEnabled: Boolean = true,
    val rlShadowEpisodesPerApp: Int = 5,
    val rlGamma: Float = 0.85f,
    val rlNStep: Int = 3,
    val askBeforeSavingMemory: Boolean = false,
    val resumeAfterModelSwitch: Boolean = true,
    val speakPlanSteps: Boolean = true,
    val handsFreeListening: Boolean = false,
    val debugLoggingEnabled: Boolean = true,
    val pinnedControlModel: String = "",
    val pinnedPlannerModel: String = "",
    val pinnedLiveModel: String = "",
    val autoFailoverEnabled: Boolean = true,
    val preemptiveLimitBuffer: Int = 10,
    val gemini3OnlyEnabled: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentOption: AccentOption = AccentOption.CYAN,
    val reduceMotion: Boolean = false,
    val globalAnimationSpeed: Float = 1.0f,
    val showTapVisuals: Boolean = true,
    val showGestureVisuals: Boolean = true,
    val hideAllVisuals: Boolean = false,
    val showCaptions: Boolean = true,
    val liveScreenCaptureEnabled: Boolean = true,
    val liveSendsScreenFrames: Boolean = true,
    val overlayBubbleX: Int = -1,
    val overlayBubbleY: Int = 320,
    val overlayLocked: Boolean = false,
    val bubbleAnimationEnabled: Boolean = true,
    val bubbleHintSeen: Boolean = false,
    val bubbleSizeDp: Float = 64f,
    val bubbleOpacity: Float = 0.96f,
    val bubbleIdleOpacity: Float = 0.65f,
    val bubbleAccentHex: Long = 0xFF00E5FF,
    val assistantMuted: Boolean = false,
    val micInputMode: MicInputMode = MicInputMode.AUTO,
    val wakeWordEnabled: Boolean = false,
    val wakeWord: String = "Vayu",
    val customization: CustomizationSettings = CustomizationSettings.balanced(),
    val instantCommandsEnabled: Boolean = true,
    val disabledInstantCommandIds: Set<String> = emptySet(),
    val customInstantPhrases: Map<String, String> = emptyMap(),
    // Problem 23/24: Single voice source of truth (gender & style derived automatically from voiceName)
    val voiceName: String = com.example.voice.VoiceCatalog.DEFAULT_MALE_VOICE,
    val unknownVoiceGenderOverrides: Map<String, String> = emptyMap(),
    val interruptSensitivity: Float = 0.65f,
    val standbyPoolCount: Int = 2,
    val actionTextDurationMs: Int = 3200,
    val bubbleAnimSpeed: Float = 1.0f,
    val enabledBubbleOptions: Set<String> = BubbleMenuOption.DEFAULT_IDS,
    val batteryMode: BatteryMode = BatteryMode.BALANCED,
    val autoLowBatterySave: Boolean = true,
    val explorerMode: ExplorerMode = ExplorerMode.CAREFUL,
    val permissionControllerUnlocked: Boolean = false,
    val riskyActionKeywords: Set<String> = defaultRiskyKeywords(),
    val transcriptPiiFilterEnabled: Boolean = false,
    val eveningSummaryEnabled: Boolean = true,
    val eveningSummaryHour: Int = 21,
    val eveningSummaryMinute: Int = 0,
    val messagesListenerEnabled: Boolean = false,
    val phoneWatcherEnabled: Boolean = false,
    val backgroundResearchEnabled: Boolean = true,
    val lifeLogEnabled: Boolean = false,
    val lifeLogIntervalMin: Int = 10,
    val vaultPasswordEnabled: Boolean = false,
    val lastDailySummaryDay: String = "",
    // Phases 2-8 additions
    val allowedOtpApps: Set<String> = SafetyPolicy.defaultAllowedOtpApps,
    val clipboardCatalogAutoSave: Boolean = true,
    val standbyContextDepth: Int = 10,
    val morningBriefEnabled: Boolean = true,
    val morningBriefHour: Int = 8,
    val morningBriefMinute: Int = 0,
    val lastMorningBriefDay: String = "",
    // Phases 1–9 agentic upgrade settings
    val continuousLocationEnabled: Boolean = false,
    val standbyEnabled: Boolean = true,
    val explorerPowerSavePause: Boolean = true,
    val autoPowerSavingPercent: Int = 15,
    val gridColumns: Int = 4,
    val gridRows: Int = 6,
    val debugTapMarkerEnabled: Boolean = false,
    // Problem 21: Skill replay settings
    val askBeforeRunningSkill: Boolean = true,
    val skillReplaySpeed: Float = 1.0f,
    // Problem 22: Voice transcript controls
    val keepVoiceTranscripts: Boolean = true,
    val transcriptMaxCount: Int = 500,
    val recordAudioEnabled: Boolean = false,
    // Problem 25: Floating Lead Aurora Glass 3D settings
    val floatingTheme: FloatingThemeMode = FloatingThemeMode.DARK_GLASS,
    val oneHandMode: Boolean = false,
    val floatingEdgeHide: Boolean = false,
    // Problem 26: Wake word settings
    val wakeWordSensitivity: WakeWordSensitivity = WakeWordSensitivity.NORMAL,
    val wakeWordVariants: List<String> = emptyList(),
    val wakeWordLowBatteryPercent: Int = 15,
    val wakeWordAlwaysListen: Boolean = false,
    val wakeWordFollowUpSec: Int = 8,
    // In-app agent browser settings
    val browserBackgroundEnabled: Boolean = true,
    val browserDefaultVisible: Boolean = false,
    val browserClearOnExit: Boolean = false,
    val browserDesktopMode: Boolean = false,
    // Calls & dialer settings
    val callConfirmMode: String = "UNKNOWN_ONLY", // ALWAYS, UNKNOWN_ONLY, NEVER
    val defaultSimSlot: String = "ASK", // ASK, SIM1, SIM2
    val incomingCallAnnounceEnabled: Boolean = false,
    // Auto-pause mic settings (calls always locked ON)
    val autoPauseForMediaEnabled: Boolean = true,
    val pauseForMediaMode: PauseForMediaMode = PauseForMediaMode.ALWAYS,
    val autoResumeMicEnabled: Boolean = true
) {
    companion object {
        fun defaultRiskyKeywords(): Set<String> = setOf(
            "delete", "send", "post", "uninstall", "publish", "transfer",
            "remove", "network", "account", "lock screen", "bhej", "hatao", "mita"
        )
    }
}

enum class PlanStepStatus {
    PENDING,
    PLANNING,
    RUNNING,
    DONE,
    FAILED,
    SKIPPED
}

data class PlanStepUi(
    val number: Int,
    val goal: String,
    val app: String,
    val successCheck: String,
    val executionPath: String = "",
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val attempts: Int = 0
)

enum class ThinkingStepState {
    ACTIVE,
    DONE,
    FAILED
}

data class ThinkingStepUi(
    val id: Long,
    val label: String,
    val state: ThinkingStepState = ThinkingStepState.ACTIVE,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class CaptionEntry(
    val id: Long,
    val text: String,
    val fromUser: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class AnnouncementEntry(
    val id: Long,
    val text: String,
    val isConnecting: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val durationMs: Long = 2800L
)

data class PendingConfirmation(
    val id: String,
    val title: String,
    val summary: String,
    val actionName: String,
    val riskReason: String
)

data class FingerTrackVisual(
    val points: List<Pair<Float, Float>>,
    val colorHex: Long = 0xFF00E5FF
)

data class TouchVisualState(
    val tapEventId: Long = 0L,
    val tapX: Float = 0.5f,
    val tapY: Float = 0.5f,
    val isLongPress: Boolean = false,
    val isDoubleTap: Boolean = false,
    val holdDurationMs: Long = 650L,
    val gestureEventId: Long = 0L,
    val gestureDurationMs: Long = 450L,
    val gestureStartX: Float = 0.5f,
    val gestureStartY: Float = 0.5f,
    val gestureEndX: Float = 0.5f,
    val gestureEndY: Float = 0.5f,
    val gesturePoints: List<Pair<Float, Float>> = emptyList(),
    val multiFingerTracks: List<FingerTrackVisual> = emptyList()
)

data class LastGestureRecord(
    val action: String,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val direction: String? = null,
    val distanceNorm: Float = 0f,
    val durationMs: Long = 350L,
    val scale: Float = 1.0f,
    val angleDegrees: Float = 0f,
    val zoomIn: Boolean = true,
    val radiusNorm: Float = 0.12f,
    val easing: String = "linear",
    val curve: Float = 0f,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ErrorCardState(
    val whatFailed: String,
    val why: String,
    val originalCommand: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

enum class AnnotationShape { BOX, CIRCLE, ARROW, LINE, LABEL }

data class ScreenAnnotation(
    val id: String,
    val shape: AnnotationShape,
    val x1: Float,
    val y1: Float,
    val x2: Float = x1,
    val y2: Float = y1,
    val label: String = "",
    val colorHex: Long = 0xFF00E5FF,
    val createdAtMs: Long = System.currentTimeMillis(),
    val ttlMs: Long = 4500L
)

data class TaskSummary(
    val command: String,
    val result: String,
    val stepsCount: Int,
    val succeeded: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

data class AgentRuntimeState(
    val mode: AgentMode = AgentMode.CONTROL,
    val status: AgentStatus = AgentStatus.IDLE,
    val statusMessage: String = "Ready",
    val activeModelLabel: String = "Auto",
    val activeProviderLabel: String = "",
    val activeKeyLabel: String = "",
    val currentCommand: String = "",
    val captionText: String = "",
    val captions: List<CaptionEntry> = emptyList(),
    val announcements: List<AnnouncementEntry> = emptyList(),
    val thinkingSteps: List<ThinkingStepUi> = emptyList(),
    val sessionEndPillText: String = "",
    val sessionEndPillId: Long = 0L,
    val stepIndex: Int = 0,
    val maxSteps: Int = 25,
    val planSteps: List<PlanStepUi> = emptyList(),
    val planStreaming: Boolean = false,
    val planStatusLabel: String = "",
    val pendingConfirmation: PendingConfirmation? = null,
    val questionPrompt: String? = null,
    val lastTask: TaskSummary? = null,
    val lastAssistantAnswer: String = "",
    val liveConnected: Boolean = false,
    val liveConnecting: Boolean = false,
    val liveSpeaking: Boolean = false,
    val assistantMuted: Boolean = false,
    val screenSharePausedForSafety: Boolean = false,
    val micAmplitude: Float = 0f,
    val userSpectrum: List<Float> = emptyList(),
    val replySpectrum: List<Float> = emptyList(),
    val activeMicRoute: ActiveMicRoute = ActiveMicRoute.PHONE,
    val btAnimEventId: Long = 0L,
    val btAnimConnected: Boolean = false,
    val touchVisual: TouchVisualState = TouchVisualState(),
    val annotations: List<ScreenAnnotation> = emptyList(),
    val accessibilityConnected: Boolean = false,
    val overlayRunning: Boolean = false,
    val mediaProjectionReady: Boolean = false,
    val isSlowWarning: Boolean = false,
    val safetyAutoDisabledHeavy: Boolean = false,
    val safetyAutoDisabledReason: String = "",
    val wakeWordActive: Boolean = false,
    val currentForegroundPackage: String = "",
    val captionId: Long = 0L,
    val standbyReadyCount: Int = 0,
    val standbyCoolingCount: Int = 0,
    val explorerRunning: Boolean = false,
    val explorerProgressText: String = "",
    val recordingPaused: Boolean = false,
    val phoneWatcherAlertsCount: Int = 0,
    val unreadMessagesCount: Int = 0,
    val vaultUnlocked: Boolean = true,
    val lastClipboardPreview: String = "",
    val teachingModeActive: Boolean = false,
    val teachingStepCount: Int = 0,
    val lastSwapLatencyMs: Long = 0L,
    val lastSwapSource: String = "",
    val currentActivityLabel: String = "Unknown",
    val lastCaptureLatencyMs: Long = 0L,
    val routineSuggestions: List<String> = emptyList(),
    // Phases 1–9 runtime state
    val gridOverlayVisible: Boolean = false,
    val gridAskPromptActive: Boolean = false,
    val debugElementOverlayVisible: Boolean = false,
    val debugElementBoxes: List<com.example.tools.DebugOverlayBox> = emptyList(),
    val explorerCurrentAppScreens: Int = 0,
    val explorerCurrentAppButtons: Int = 0,
    val explorerAppsRemaining: Int = 0,
    val explorerTotalApps: Int = 0,
    val explorerPausedForBattery: Boolean = false,
    val assistantLockScreenMode: Boolean = false,
    val activeChecklistSummary: String = "",
    // Touch/verify debug marker & Live freshness telemetry
    val debugTapEventId: Long = 0L,
    val debugTapNormX: Float = 0.5f,
    val debugTapNormY: Float = 0.5f,
    val debugTapPxX: Float = 0f,
    val debugTapPxY: Float = 0f,
    val debugTapLabel: String = "",
    val debugTapTimestampMs: Long = 0L,
    val lastGoodFrameTimestampMs: Long = 0L,
    val lastGoodFrameSource: String = "",
    val recentUserCommands: List<String> = emptyList(),
    // Problems 18, 22, 25, 26 runtime state
    val lastGestureRecord: LastGestureRecord? = null,
    val voiceStage: VoiceStage = VoiceStage.IDLE,
    val voiceStageReason: String = "",
    val audioOutputRouteLabel: String = "Speaker",
    val lastErrorCard: ErrorCardState? = null,
    val lastKeyStatusLabel: String = "OK",
    val lastSkillNames: List<String> = emptyList(),
    val lastSkillSuggestion: String = "",
    val lastWakeWordRejectedInfo: String = "",
    // Browser & MicGuard runtime state
    val isAgentBrowsing: Boolean = false,
    val browsingUrl: String = "",
    val micGuardPaused: Boolean = false,
    val micGuardReason: MicPauseReason = MicPauseReason.NONE,
    val orbTouchEnabled: Boolean = true,
    // RL runtime feedback & status
    val rlActiveFeedbackPrompt: String? = null,
    val rlThermalHot: Boolean = false
)

class AgentStateHolder {
    private val _state = MutableStateFlow(AgentRuntimeState())
    val state: StateFlow<AgentRuntimeState> = _state.asStateFlow()

    private val eventSeq = AtomicLong(1L)

    fun update(transform: (AgentRuntimeState) -> AgentRuntimeState) {
        _state.update(transform)
    }

    fun setStatus(status: AgentStatus, message: String, isSlow: Boolean = false) {
        _state.update { it.copy(status = status, statusMessage = message, isSlowWarning = isSlow) }
    }

    fun emitDebugTapMarker(normX: Float, normY: Float, pxX: Float, pxY: Float, label: String) {
        val id = eventSeq.incrementAndGet()
        _state.update {
            it.copy(
                debugTapEventId = id,
                debugTapNormX = normX.coerceIn(0f, 1f),
                debugTapNormY = normY.coerceIn(0f, 1f),
                debugTapPxX = pxX,
                debugTapPxY = pxY,
                debugTapLabel = label.take(36),
                debugTapTimestampMs = System.currentTimeMillis()
            )
        }
    }

    fun recordUserCommand(cmd: String) {
        val clean = cmd.trim()
        if (clean.isBlank()) return
        _state.update {
            val next = (it.recentUserCommands + clean).takeLast(3)
            it.copy(recentUserCommands = next)
        }
    }

    fun emitTapRipple(
        x: Float,
        y: Float,
        isLongPress: Boolean = false,
        isDoubleTap: Boolean = false,
        holdDurationMs: Long = 650L
    ) {
        val targetId = eventSeq.incrementAndGet()
        _state.update {
            it.copy(
                touchVisual = it.touchVisual.copy(
                    tapEventId = targetId,
                    tapX = x.coerceIn(0f, 1f),
                    tapY = y.coerceIn(0f, 1f),
                    isLongPress = isLongPress,
                    isDoubleTap = isDoubleTap,
                    holdDurationMs = holdDurationMs.coerceIn(250L, 6000L)
                )
            )
        }
    }

    fun emitGesture(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 450L) {
        val targetId = eventSeq.incrementAndGet()
        _state.update {
            it.copy(
                touchVisual = it.touchVisual.copy(
                    gestureEventId = targetId,
                    gestureDurationMs = durationMs.coerceIn(120L, 8000L),
                    gestureStartX = startX.coerceIn(0f, 1f),
                    gestureStartY = startY.coerceIn(0f, 1f),
                    gestureEndX = endX.coerceIn(0f, 1f),
                    gestureEndY = endY.coerceIn(0f, 1f),
                    gesturePoints = emptyList(),
                    multiFingerTracks = emptyList()
                )
            )
        }
    }

    fun emitGesturePath(points: List<Pair<Float, Float>>, durationMs: Long = 500L) {
        if (points.size < 2) return
        val clamped = points.map { (x, y) -> x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) }
        val first = clamped.first()
        val last = clamped.last()
        val targetId = eventSeq.incrementAndGet()
        _state.update {
            it.copy(
                touchVisual = it.touchVisual.copy(
                    gestureEventId = targetId,
                    gestureDurationMs = durationMs.coerceIn(120L, 8000L),
                    gestureStartX = first.first,
                    gestureStartY = first.second,
                    gestureEndX = last.first,
                    gestureEndY = last.second,
                    gesturePoints = clamped,
                    multiFingerTracks = emptyList()
                )
            )
        }
    }

    fun emitMultiFingerGesture(tracks: List<FingerTrackVisual>, durationMs: Long = 480L) {
        val valid = tracks.filter { it.points.isNotEmpty() }.take(5).map { t ->
            t.copy(points = t.points.map { (x, y) -> x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) })
        }
        if (valid.isEmpty()) return
        val leadStart = valid.first().points.first()
        val leadEnd = valid.first().points.last()
        val targetId = eventSeq.incrementAndGet()
        _state.update {
            it.copy(
                touchVisual = it.touchVisual.copy(
                    gestureEventId = targetId,
                    gestureDurationMs = durationMs.coerceIn(120L, 8000L),
                    gestureStartX = leadStart.first,
                    gestureStartY = leadStart.second,
                    gestureEndX = leadEnd.first,
                    gestureEndY = leadEnd.second,
                    gesturePoints = emptyList(),
                    multiFingerTracks = valid
                )
            )
        }
    }

    fun setVoiceStage(stage: VoiceStage, reason: String = "") {
        _state.update {
            it.copy(voiceStage = stage, voiceStageReason = reason)
        }
    }

    fun recordLastGesture(record: LastGestureRecord) {
        _state.update { it.copy(lastGestureRecord = record) }
    }

    fun setErrorCard(card: ErrorCardState?) {
        _state.update { it.copy(lastErrorCard = card) }
    }

    fun addAnnotation(annotation: ScreenAnnotation) {
        val now = System.currentTimeMillis()
        _state.update {
            val active = it.annotations.filter { a -> now - a.createdAtMs < a.ttlMs }
            it.copy(annotations = (active + annotation).takeLast(MAX_ANNOTATIONS))
        }
    }

    fun pruneAnnotations() {
        val now = System.currentTimeMillis()
        _state.update {
            val active = it.annotations.filter { a -> now - a.createdAtMs < a.ttlMs }
            if (active.size == it.annotations.size) it else it.copy(annotations = active)
        }
    }

    fun pushCaption(text: String, fromUser: Boolean = false, maxCaptions: Int = MAX_CAPTIONS) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val limit = maxCaptions.coerceIn(1, MAX_CAPTIONS)
        val id = eventSeq.incrementAndGet()
        val entry = CaptionEntry(
            id = id,
            text = clean,
            fromUser = fromUser
        )
        _state.update {
            val next = (it.captions + entry).takeLast(limit)
            it.copy(captionText = clean, captionId = id, captions = next)
        }
    }

    fun clearCaptions() {
        _state.update { it.copy(captionText = "", captionId = 0L, captions = emptyList()) }
    }

    fun dismissCaption(id: Long) {
        _state.update {
            val remaining = it.captions.filterNot { c -> c.id == id }
            if (it.captionId == id) {
                it.copy(
                    captionText = remaining.lastOrNull()?.text.orEmpty(),
                    captionId = remaining.lastOrNull()?.id ?: 0L,
                    captions = remaining
                )
            } else {
                it.copy(captions = remaining)
            }
        }
    }

    fun pushAnnouncement(text: String, isConnecting: Boolean = false, durationMs: Long = 2800L) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val entry = AnnouncementEntry(
            id = eventSeq.incrementAndGet(),
            text = clean,
            isConnecting = isConnecting,
            durationMs = durationMs.coerceIn(800L, 12000L)
        )
        _state.update {
            val now = System.currentTimeMillis()
            val active = it.announcements.filter { a ->
                !a.isConnecting && (now - a.createdAtMs < a.durationMs)
            }
            it.copy(announcements = (active + entry).takeLast(2))
        }
    }

    fun dismissAnnouncement(id: Long) {
        _state.update {
            it.copy(announcements = it.announcements.filterNot { a -> a.id == id })
        }
    }

    fun pruneAnnouncements() {
        val now = System.currentTimeMillis()
        _state.update {
            val active = it.announcements.filter { a ->
                // Hard safety ceiling of 25s even for connecting banners so they never stick forever.
                (a.isConnecting && now - a.createdAtMs < 25_000L) || (!a.isConnecting && now - a.createdAtMs < a.durationMs)
            }
            if (active.size == it.announcements.size) it else it.copy(announcements = active)
        }
    }

    fun pushThinkingStep(label: String, stepState: ThinkingStepState = ThinkingStepState.ACTIVE) {
        val clean = label.trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        _state.update { current ->
            val updated = current.thinkingSteps.toMutableList()
            val existingIdx = updated.indexOfLast { it.label.equals(clean, ignoreCase = true) }
            if (existingIdx >= 0) {
                updated[existingIdx] = updated[existingIdx].copy(state = stepState, updatedAtMs = now)
            } else {
                // Mark previous active step as done when a new active step arrives.
                if (stepState == ThinkingStepState.ACTIVE) {
                    for (i in updated.indices) {
                        if (updated[i].state == ThinkingStepState.ACTIVE) {
                            updated[i] = updated[i].copy(state = ThinkingStepState.DONE, updatedAtMs = now)
                        }
                    }
                }
                updated.add(
                    ThinkingStepUi(
                        id = eventSeq.incrementAndGet(),
                        label = clean,
                        state = stepState,
                        updatedAtMs = now
                    )
                )
            }
            current.copy(thinkingSteps = updated.takeLast(MAX_THINKING_STEPS))
        }
    }

    fun clearThinkingSteps() {
        _state.update { if (it.thinkingSteps.isEmpty()) it else it.copy(thinkingSteps = emptyList()) }
    }

    fun emitBluetoothEvent(connected: Boolean) {
        _state.update {
            it.copy(
                activeMicRoute = if (connected) ActiveMicRoute.BLUETOOTH else ActiveMicRoute.PHONE,
                btAnimEventId = eventSeq.incrementAndGet(),
                btAnimConnected = connected
            )
        }
    }

    fun emitSessionEndPill(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _state.update {
            it.copy(
                sessionEndPillText = clean,
                sessionEndPillId = eventSeq.incrementAndGet()
            )
        }
    }

    private val _voiceTelemetry = MutableStateFlow(VoiceTelemetry())
    val voiceTelemetry: StateFlow<VoiceTelemetry> = _voiceTelemetry.asStateFlow()
    private val lastTelemetryEmitMs = AtomicLong(0L)

    fun updateMicAmplitude(amp: Float) {
        val now = System.currentTimeMillis()
        val prev = lastTelemetryEmitMs.get()
        if (amp > 0.01f && now - prev < VOICE_TELEMETRY_MIN_INTERVAL_MS) return
        lastTelemetryEmitMs.set(now)
        val clamped = amp.coerceIn(0f, 1f)
        _voiceTelemetry.update { it.copy(micAmplitude = clamped) }
    }

    fun updateSpectrum(user: List<Float>? = null, reply: List<Float>? = null, amp: Float? = null) {
        val now = System.currentTimeMillis()
        val isClearing = (user != null && user.isEmpty()) || (reply != null && reply.isEmpty()) || amp == 0f
        if (!isClearing && now - lastTelemetryEmitMs.get() < VOICE_TELEMETRY_MIN_INTERVAL_MS) return
        lastTelemetryEmitMs.set(now)
        _voiceTelemetry.update {
            it.copy(
                micAmplitude = amp?.coerceIn(0f, 1f) ?: it.micAmplitude,
                userSpectrum = user ?: it.userSpectrum,
                replySpectrum = reply ?: it.replySpectrum
            )
        }
    }

    fun clearVoiceTelemetry() {
        lastTelemetryEmitMs.set(0L)
        _voiceTelemetry.value = VoiceTelemetry()
    }

    companion object {
        const val MAX_CAPTIONS = 2
        const val MAX_ANNOTATIONS = 64
        const val MAX_THINKING_STEPS = 3
        const val VOICE_TELEMETRY_MIN_INTERVAL_MS = 50L // ~20 Hz cap
    }
}

@androidx.compose.runtime.Immutable
data class VoiceTelemetry(
    val micAmplitude: Float = 0f,
    val userSpectrum: List<Float> = emptyList(),
    val replySpectrum: List<Float> = emptyList()
)

