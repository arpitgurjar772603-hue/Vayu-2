package com.example.core

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.voice.MicInputMode
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vayuSettingsStore by preferencesDataStore(name = "vayu_settings")

class SettingsRepository(private val context: Context) {

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val phraseMapType = Types.newParameterizedType(Map::class.java, String::class.java, String::class.java)
    private val phraseMapAdapter = moshi.adapter<Map<String, String>>(phraseMapType)
    private val customizationAdapter = moshi.adapter(CustomizationSettings::class.java)

    private object Keys {
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val DEFAULT_MODE = stringPreferencesKey("default_mode")
        val PERMISSION_LEVEL = stringPreferencesKey("permission_level")
        val RACING_MODE = stringPreferencesKey("racing_mode")
        val RACING_DELAY_MS = intPreferencesKey("racing_delay_ms")
        val MAX_STEPS = intPreferencesKey("max_steps")
        val MAX_SCREENSHOT_PX = intPreferencesKey("max_screenshot_px")
        val SCREENSHOT_QUALITY = intPreferencesKey("screenshot_quality")
        val MEMORY_DAYS = intPreferencesKey("memory_days")
        val MEMORY_LEARNING_ENABLED = booleanPreferencesKey("memory_learning_enabled")
        val RL_LEARNING_ENABLED = booleanPreferencesKey("rl_learning_enabled")
        val RL_EXPLORATION_MODE = stringPreferencesKey("rl_exploration_mode")
        val RL_SHADOW_MODE_ENABLED = booleanPreferencesKey("rl_shadow_mode_enabled")
        val RL_LEARNING_RATE = floatPreferencesKey("rl_learning_rate")
        val RL_LEARN_ONLY_APPROVED = booleanPreferencesKey("rl_learn_only_approved")
        val RL_PAUSE_LEARNING_USE_ONLY = booleanPreferencesKey("rl_pause_learning_use_only")
        val RL_NIGHTLY_REPLAY_ENABLED = booleanPreferencesKey("rl_nightly_replay_enabled")
        val RL_SHADOW_EPISODES_PER_APP = intPreferencesKey("rl_shadow_episodes_per_app")
        val RL_GAMMA = floatPreferencesKey("rl_gamma")
        val RL_N_STEP = intPreferencesKey("rl_n_step")
        val ASK_BEFORE_SAVING_MEMORY = booleanPreferencesKey("ask_before_saving_memory")
        val RESUME_AFTER_MODEL_SWITCH = booleanPreferencesKey("resume_after_model_switch")
        val SPEAK_PLAN_STEPS = booleanPreferencesKey("speak_plan_steps")
        val HANDS_FREE = booleanPreferencesKey("hands_free")
        val DEBUG_LOGGING = booleanPreferencesKey("debug_logging")
        val PINNED_CONTROL_MODEL = stringPreferencesKey("pinned_control_model")
        val PINNED_PLANNER_MODEL = stringPreferencesKey("pinned_planner_model")
        val PINNED_LIVE_MODEL = stringPreferencesKey("pinned_live_model")
        val AUTO_FAILOVER_ENABLED = booleanPreferencesKey("auto_failover_enabled")
        val PREEMPTIVE_LIMIT_BUFFER = intPreferencesKey("preemptive_limit_buffer")
        val GEMINI_3_ONLY_ENABLED = booleanPreferencesKey("gemini_3_only_enabled")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT_OPTION = stringPreferencesKey("accent_option")
        val REDUCE_MOTION = booleanPreferencesKey("reduce_motion")
        val GLOBAL_ANIM_SPEED = floatPreferencesKey("global_anim_speed")
        val SHOW_TAP_VISUALS = booleanPreferencesKey("show_tap_visuals")
        val SHOW_GESTURE_VISUALS = booleanPreferencesKey("show_gesture_visuals")
        val HIDE_ALL_VISUALS = booleanPreferencesKey("hide_all_visuals")
        val SHOW_CAPTIONS = booleanPreferencesKey("show_captions")
        val LIVE_SCREEN_CAPTURE = booleanPreferencesKey("live_screen_capture")
        val LIVE_SENDS_SCREEN_FRAMES = booleanPreferencesKey("live_sends_screen_frames")
        val OVERLAY_X = intPreferencesKey("overlay_x")
        val OVERLAY_Y = intPreferencesKey("overlay_y")
        val OVERLAY_LOCKED = booleanPreferencesKey("overlay_locked")
        val BUBBLE_ANIM_ENABLED = booleanPreferencesKey("bubble_anim_enabled")
        val BUBBLE_HINT_SEEN = booleanPreferencesKey("bubble_hint_seen")
        val BUBBLE_SIZE_DP = floatPreferencesKey("bubble_size_dp")
        val BUBBLE_OPACITY = floatPreferencesKey("bubble_opacity")
        val BUBBLE_IDLE_OPACITY = floatPreferencesKey("bubble_idle_opacity")
        val BUBBLE_ACCENT_HEX = longPreferencesKey("bubble_accent_hex")
        val ASSISTANT_MUTED = booleanPreferencesKey("assistant_muted")
        val MIC_INPUT_MODE = stringPreferencesKey("mic_input_mode")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val WAKE_WORD = stringPreferencesKey("wake_word")
        val CUSTOMIZATION_JSON = stringPreferencesKey("customization_json")
        val VISUAL_3D_V4_MIGRATED = booleanPreferencesKey("visual_3d_v4_migrated")
        val INSTANT_COMMANDS_ENABLED = booleanPreferencesKey("instant_commands_enabled")
        val DISABLED_INSTANT_CMD_IDS = stringSetPreferencesKey("disabled_instant_cmd_ids")
        val CUSTOM_INSTANT_PHRASES_JSON = stringPreferencesKey("custom_instant_phrases_json")
        // Legacy key used ONLY once to migrate existing users to voiceName, then deleted
        val LEGACY_VOICE_GENDER = stringPreferencesKey("voice_gender")
        val VOICE_NAME = stringPreferencesKey("voice_name")
        val UNKNOWN_VOICE_OVERRIDES_JSON = stringPreferencesKey("unknown_voice_overrides_json")
        val INTERRUPT_SENSITIVITY = floatPreferencesKey("interrupt_sensitivity")
        val STANDBY_POOL_COUNT = intPreferencesKey("standby_pool_count")
        val ACTION_TEXT_DURATION_MS = intPreferencesKey("action_text_duration_ms")
        val BUBBLE_ANIM_SPEED = floatPreferencesKey("bubble_anim_speed")
        val ENABLED_BUBBLE_OPTIONS = stringSetPreferencesKey("enabled_bubble_options")
        val BATTERY_MODE = stringPreferencesKey("battery_mode")
        val AUTO_LOW_BATTERY_SAVE = booleanPreferencesKey("auto_low_battery_save")
        val EXPLORER_MODE = stringPreferencesKey("explorer_mode")
        val PERM_CONTROLLER_UNLOCKED = booleanPreferencesKey("perm_controller_unlocked")
        val RISKY_ACTION_KEYWORDS = stringSetPreferencesKey("risky_action_keywords")
        val TRANSCRIPT_PII_FILTER = booleanPreferencesKey("transcript_pii_filter")
        val EVENING_SUMMARY_ENABLED = booleanPreferencesKey("evening_summary_enabled")
        val EVENING_SUMMARY_HOUR = intPreferencesKey("evening_summary_hour")
        val EVENING_SUMMARY_MINUTE = intPreferencesKey("evening_summary_minute")
        val MESSAGES_LISTENER_ENABLED = booleanPreferencesKey("messages_listener_enabled")
        val PHONE_WATCHER_ENABLED = booleanPreferencesKey("phone_watcher_enabled")
        val BACKGROUND_RESEARCH_ENABLED = booleanPreferencesKey("background_research_enabled")
        val LIFE_LOG_ENABLED = booleanPreferencesKey("life_log_enabled")
        val LIFE_LOG_INTERVAL_MIN = intPreferencesKey("life_log_interval_min")
        val VAULT_PASSWORD_ENABLED = booleanPreferencesKey("vault_password_enabled")
        val LAST_DAILY_SUMMARY_DAY = stringPreferencesKey("last_daily_summary_day")
        val ALLOWED_OTP_APPS = stringSetPreferencesKey("allowed_otp_apps")
        val CLIPBOARD_CATALOG_AUTO_SAVE = booleanPreferencesKey("clipboard_catalog_auto_save")
        val STANDBY_CONTEXT_DEPTH = intPreferencesKey("standby_context_depth")
        val MORNING_BRIEF_ENABLED = booleanPreferencesKey("morning_brief_enabled")
        val MORNING_BRIEF_HOUR = intPreferencesKey("morning_brief_hour")
        val MORNING_BRIEF_MINUTE = intPreferencesKey("morning_brief_minute")
        val LAST_MORNING_BRIEF_DAY = stringPreferencesKey("last_morning_brief_day")
        val CONTINUOUS_LOCATION_ENABLED = booleanPreferencesKey("continuous_location_enabled")
        val STANDBY_ENABLED = booleanPreferencesKey("standby_enabled")
        val EXPLORER_POWER_SAVE_PAUSE = booleanPreferencesKey("explorer_power_save_pause")
        val AUTO_POWER_SAVING_PERCENT = intPreferencesKey("auto_power_saving_percent")
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val GRID_ROWS = intPreferencesKey("grid_rows")
        val DEBUG_TAP_MARKER_ENABLED = booleanPreferencesKey("debug_tap_marker_enabled")
        val ASK_BEFORE_RUNNING_SKILL = booleanPreferencesKey("ask_before_running_skill")
        val SKILL_REPLAY_SPEED = floatPreferencesKey("skill_replay_speed")
        val KEEP_VOICE_TRANSCRIPTS = booleanPreferencesKey("keep_voice_transcripts")
        val TRANSCRIPT_MAX_COUNT = intPreferencesKey("transcript_max_count")
        val RECORD_AUDIO_ENABLED = booleanPreferencesKey("record_audio_enabled")
        val FLOATING_THEME = stringPreferencesKey("floating_theme")
        val ONE_HAND_MODE = booleanPreferencesKey("one_hand_mode")
        val FLOATING_EDGE_HIDE = booleanPreferencesKey("floating_edge_hide")
        val WAKE_WORD_SENSITIVITY = stringPreferencesKey("wake_word_sensitivity")
        val WAKE_WORD_VARIANTS = stringSetPreferencesKey("wake_word_variants")
        val WAKE_WORD_LOW_BATTERY_PCT = intPreferencesKey("wake_word_low_battery_pct")
        val WAKE_WORD_ALWAYS_LISTEN = booleanPreferencesKey("wake_word_always_listen")
        val WAKE_WORD_FOLLOW_UP_SEC = intPreferencesKey("wake_word_follow_up_sec")
        val BROWSER_BACKGROUND_ENABLED = booleanPreferencesKey("browser_background_enabled")
        val BROWSER_DEFAULT_VISIBLE = booleanPreferencesKey("browser_default_visible")
        val BROWSER_CLEAR_ON_EXIT = booleanPreferencesKey("browser_clear_on_exit")
        val BROWSER_DESKTOP_MODE = booleanPreferencesKey("browser_desktop_mode")
        val CALL_CONFIRM_MODE = stringPreferencesKey("call_confirm_mode")
        val DEFAULT_SIM_SLOT = stringPreferencesKey("default_sim_slot")
        val INCOMING_CALL_ANNOUNCE = booleanPreferencesKey("incoming_call_announce")
        val AUTO_PAUSE_FOR_MEDIA = booleanPreferencesKey("auto_pause_for_media")
        val PAUSE_FOR_MEDIA_MODE = stringPreferencesKey("pause_for_media_mode")
        val AUTO_RESUME_MIC = booleanPreferencesKey("auto_resume_mic")
    }

    private fun readSettings(prefs: Preferences): AgentSettings {
        val phrasesJson = prefs[Keys.CUSTOM_INSTANT_PHRASES_JSON]
        val parsedPhrases = if (!phrasesJson.isNullOrBlank()) {
            runCatching { phraseMapAdapter.fromJson(phrasesJson) }.getOrNull().orEmpty()
        } else emptyMap()

        val customJson = prefs[Keys.CUSTOMIZATION_JSON]
        val rawCustomization = if (!customJson.isNullOrBlank()) {
            runCatching { customizationAdapter.fromJson(customJson) }.getOrNull()
        } else null
        val migrated3d = prefs[Keys.VISUAL_3D_V4_MIGRATED] ?: false
        val parsedCustomization = if (rawCustomization != null && !migrated3d) {
            rawCustomization.copy(
                allAnimations = true,
                reduceAnimations = false,
                threeDOnboardingPouchEnabled = true,
                threeDAppOrbitEnabled = true,
                threeDOrbitAutoSpin = true,
                vayuOrbEnabled = true,
                orbOverlayEnabled = true,
                screenEdgeGlowEnabled = true,
                threeDIntensity = 1.0f,
                performanceMode = PerformanceMode.QUALITY
            )
        } else rawCustomization

        return AgentSettings(
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            defaultMode = enumOrDefault(prefs[Keys.DEFAULT_MODE], AgentMode.LIVE),
            permissionLevel = enumOrDefault(prefs[Keys.PERMISSION_LEVEL], PermissionLevel.ASK_RISKY),
            racingMode = enumOrDefault(prefs[Keys.RACING_MODE], RacingMode.AUTO),
            racingDelayMs = (prefs[Keys.RACING_DELAY_MS] ?: 3000).coerceIn(1000, 10000),
            maxStepsPerTask = (prefs[Keys.MAX_STEPS] ?: 25).coerceIn(5, 60),
            maxScreenshotPx = (prefs[Keys.MAX_SCREENSHOT_PX] ?: 1500).coerceIn(640, 2048),
            screenshotQuality = (prefs[Keys.SCREENSHOT_QUALITY] ?: 85).coerceIn(30, 95),
            memoryRetentionDays = (prefs[Keys.MEMORY_DAYS] ?: 1).coerceIn(1, 30),
            memoryLearningEnabled = prefs[Keys.MEMORY_LEARNING_ENABLED] ?: true,
            rlLearningEnabled = prefs[Keys.RL_LEARNING_ENABLED] ?: true,
            rlExplorationMode = prefs[Keys.RL_EXPLORATION_MODE] ?: "CAREFUL",
            rlShadowModeEnabled = prefs[Keys.RL_SHADOW_MODE_ENABLED] ?: true,
            rlLearningRate = (prefs[Keys.RL_LEARNING_RATE] ?: 0.35f).coerceIn(0.05f, 0.6f),
            rlLearnOnlyApproved = prefs[Keys.RL_LEARN_ONLY_APPROVED] ?: false,
            rlPauseLearningUseOnly = prefs[Keys.RL_PAUSE_LEARNING_USE_ONLY] ?: false,
            rlNightlyReplayEnabled = prefs[Keys.RL_NIGHTLY_REPLAY_ENABLED] ?: true,
            rlShadowEpisodesPerApp = (prefs[Keys.RL_SHADOW_EPISODES_PER_APP] ?: 5).coerceIn(1, 15),
            rlGamma = (prefs[Keys.RL_GAMMA] ?: 0.85f).coerceIn(0.50f, 0.99f),
            rlNStep = (prefs[Keys.RL_N_STEP] ?: 3).coerceIn(1, 5),
            askBeforeSavingMemory = prefs[Keys.ASK_BEFORE_SAVING_MEMORY] ?: false,
            resumeAfterModelSwitch = prefs[Keys.RESUME_AFTER_MODEL_SWITCH] ?: true,
            speakPlanSteps = prefs[Keys.SPEAK_PLAN_STEPS] ?: true,
            handsFreeListening = prefs[Keys.HANDS_FREE] ?: false,
            debugLoggingEnabled = prefs[Keys.DEBUG_LOGGING] ?: true,
            pinnedControlModel = prefs[Keys.PINNED_CONTROL_MODEL] ?: "",
            pinnedPlannerModel = prefs[Keys.PINNED_PLANNER_MODEL] ?: "",
            pinnedLiveModel = prefs[Keys.PINNED_LIVE_MODEL] ?: "",
            autoFailoverEnabled = prefs[Keys.AUTO_FAILOVER_ENABLED] ?: true,
            preemptiveLimitBuffer = (prefs[Keys.PREEMPTIVE_LIMIT_BUFFER] ?: 10).coerceIn(1, 50),
            gemini3OnlyEnabled = prefs[Keys.GEMINI_3_ONLY_ENABLED] ?: true,
            themeMode = enumOrDefault(prefs[Keys.THEME_MODE], ThemeMode.DARK),
            accentOption = enumOrDefault(prefs[Keys.ACCENT_OPTION], AccentOption.CYAN),
            reduceMotion = prefs[Keys.REDUCE_MOTION] ?: false,
            globalAnimationSpeed = (prefs[Keys.GLOBAL_ANIM_SPEED] ?: 1.0f).coerceIn(0.4f, 2.0f),
            showTapVisuals = prefs[Keys.SHOW_TAP_VISUALS] ?: true,
            showGestureVisuals = prefs[Keys.SHOW_GESTURE_VISUALS] ?: true,
            hideAllVisuals = prefs[Keys.HIDE_ALL_VISUALS] ?: false,
            showCaptions = prefs[Keys.SHOW_CAPTIONS] ?: true,
            liveScreenCaptureEnabled = prefs[Keys.LIVE_SCREEN_CAPTURE] ?: true,
            liveSendsScreenFrames = prefs[Keys.LIVE_SENDS_SCREEN_FRAMES] ?: true,
            overlayBubbleX = prefs[Keys.OVERLAY_X] ?: -1,
            overlayBubbleY = prefs[Keys.OVERLAY_Y] ?: 320,
            overlayLocked = prefs[Keys.OVERLAY_LOCKED] ?: false,
            bubbleAnimationEnabled = prefs[Keys.BUBBLE_ANIM_ENABLED] ?: true,
            bubbleHintSeen = prefs[Keys.BUBBLE_HINT_SEEN] ?: false,
            bubbleSizeDp = (prefs[Keys.BUBBLE_SIZE_DP] ?: 64f).coerceIn(48f, 88f),
            bubbleOpacity = (prefs[Keys.BUBBLE_OPACITY] ?: 0.96f).coerceIn(0.4f, 1.0f),
            bubbleIdleOpacity = (prefs[Keys.BUBBLE_IDLE_OPACITY] ?: 0.65f).coerceIn(0.25f, 1.0f),
            bubbleAccentHex = prefs[Keys.BUBBLE_ACCENT_HEX] ?: 0xFF00E5FF,
            assistantMuted = prefs[Keys.ASSISTANT_MUTED] ?: false,
            micInputMode = enumOrDefault(prefs[Keys.MIC_INPUT_MODE], MicInputMode.AUTO),
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            wakeWord = prefs[Keys.WAKE_WORD]?.takeIf { it.isNotBlank() } ?: "Vayu",
            customization = parsedCustomization ?: CustomizationSettings.balanced(),
            instantCommandsEnabled = prefs[Keys.INSTANT_COMMANDS_ENABLED] ?: true,
            disabledInstantCommandIds = prefs[Keys.DISABLED_INSTANT_CMD_IDS] ?: emptySet(),
            customInstantPhrases = parsedPhrases,
            voiceName = prefs[Keys.VOICE_NAME]?.takeIf { it.isNotBlank() }
                ?: com.example.voice.VoiceCatalog.migrateLegacyGender(prefs[Keys.LEGACY_VOICE_GENDER]),
            unknownVoiceGenderOverrides = prefs[Keys.UNKNOWN_VOICE_OVERRIDES_JSON]?.takeIf { it.isNotBlank() }?.let { raw ->
                runCatching { phraseMapAdapter.fromJson(raw) }.getOrNull()
            }.orEmpty(),
            interruptSensitivity = (prefs[Keys.INTERRUPT_SENSITIVITY] ?: 0.65f).coerceIn(0.15f, 1.0f),
            standbyPoolCount = (prefs[Keys.STANDBY_POOL_COUNT] ?: 2).coerceIn(0, 4),
            actionTextDurationMs = (prefs[Keys.ACTION_TEXT_DURATION_MS] ?: 3200).coerceIn(1200, 12000),
            bubbleAnimSpeed = (prefs[Keys.BUBBLE_ANIM_SPEED] ?: 1.0f).coerceIn(0.4f, 2.0f),
            enabledBubbleOptions = prefs[Keys.ENABLED_BUBBLE_OPTIONS] ?: BubbleMenuOption.DEFAULT_IDS,
            batteryMode = enumOrDefault(prefs[Keys.BATTERY_MODE], BatteryMode.BALANCED),
            autoLowBatterySave = prefs[Keys.AUTO_LOW_BATTERY_SAVE] ?: true,
            explorerMode = enumOrDefault(prefs[Keys.EXPLORER_MODE], ExplorerMode.CAREFUL),
            permissionControllerUnlocked = prefs[Keys.PERM_CONTROLLER_UNLOCKED] ?: false,
            riskyActionKeywords = prefs[Keys.RISKY_ACTION_KEYWORDS] ?: AgentSettings.defaultRiskyKeywords(),
            transcriptPiiFilterEnabled = prefs[Keys.TRANSCRIPT_PII_FILTER] ?: false,
            eveningSummaryEnabled = prefs[Keys.EVENING_SUMMARY_ENABLED] ?: true,
            eveningSummaryHour = (prefs[Keys.EVENING_SUMMARY_HOUR] ?: 21).coerceIn(0, 23),
            eveningSummaryMinute = (prefs[Keys.EVENING_SUMMARY_MINUTE] ?: 0).coerceIn(0, 59),
            messagesListenerEnabled = prefs[Keys.MESSAGES_LISTENER_ENABLED] ?: false,
            phoneWatcherEnabled = prefs[Keys.PHONE_WATCHER_ENABLED] ?: false,
            backgroundResearchEnabled = prefs[Keys.BACKGROUND_RESEARCH_ENABLED] ?: true,
            lifeLogEnabled = prefs[Keys.LIFE_LOG_ENABLED] ?: false,
            lifeLogIntervalMin = (prefs[Keys.LIFE_LOG_INTERVAL_MIN] ?: 10).coerceIn(1, 120),
            vaultPasswordEnabled = prefs[Keys.VAULT_PASSWORD_ENABLED] ?: false,
            lastDailySummaryDay = prefs[Keys.LAST_DAILY_SUMMARY_DAY] ?: "",
            allowedOtpApps = prefs[Keys.ALLOWED_OTP_APPS] ?: SafetyPolicy.defaultAllowedOtpApps,
            clipboardCatalogAutoSave = prefs[Keys.CLIPBOARD_CATALOG_AUTO_SAVE] ?: true,
            standbyContextDepth = (prefs[Keys.STANDBY_CONTEXT_DEPTH] ?: 10).let { if (it in setOf(5, 6, 10)) it else 10 },
            morningBriefEnabled = prefs[Keys.MORNING_BRIEF_ENABLED] ?: true,
            morningBriefHour = (prefs[Keys.MORNING_BRIEF_HOUR] ?: 8).coerceIn(0, 23),
            morningBriefMinute = (prefs[Keys.MORNING_BRIEF_MINUTE] ?: 0).coerceIn(0, 59),
            lastMorningBriefDay = prefs[Keys.LAST_MORNING_BRIEF_DAY] ?: "",
            continuousLocationEnabled = prefs[Keys.CONTINUOUS_LOCATION_ENABLED] ?: false,
            standbyEnabled = prefs[Keys.STANDBY_ENABLED] ?: true,
            explorerPowerSavePause = prefs[Keys.EXPLORER_POWER_SAVE_PAUSE] ?: true,
            autoPowerSavingPercent = (prefs[Keys.AUTO_POWER_SAVING_PERCENT] ?: 15).coerceIn(5, 40),
            gridColumns = (prefs[Keys.GRID_COLUMNS] ?: 4).coerceIn(2, 8),
            gridRows = (prefs[Keys.GRID_ROWS] ?: 6).coerceIn(3, 12),
            debugTapMarkerEnabled = prefs[Keys.DEBUG_TAP_MARKER_ENABLED] ?: false,
            askBeforeRunningSkill = prefs[Keys.ASK_BEFORE_RUNNING_SKILL] ?: true,
            skillReplaySpeed = (prefs[Keys.SKILL_REPLAY_SPEED] ?: 1.0f).coerceIn(0.5f, 2.0f),
            keepVoiceTranscripts = prefs[Keys.KEEP_VOICE_TRANSCRIPTS] ?: true,
            transcriptMaxCount = (prefs[Keys.TRANSCRIPT_MAX_COUNT] ?: 500).coerceIn(50, 5000),
            recordAudioEnabled = prefs[Keys.RECORD_AUDIO_ENABLED] ?: false,
            floatingTheme = enumOrDefault(prefs[Keys.FLOATING_THEME], FloatingThemeMode.DARK_GLASS),
            oneHandMode = prefs[Keys.ONE_HAND_MODE] ?: false,
            floatingEdgeHide = prefs[Keys.FLOATING_EDGE_HIDE] ?: false,
            wakeWordSensitivity = enumOrDefault(prefs[Keys.WAKE_WORD_SENSITIVITY], WakeWordSensitivity.NORMAL),
            wakeWordVariants = prefs[Keys.WAKE_WORD_VARIANTS]?.toList().orEmpty(),
            wakeWordLowBatteryPercent = (prefs[Keys.WAKE_WORD_LOW_BATTERY_PCT] ?: 15).coerceIn(5, 40),
            wakeWordAlwaysListen = prefs[Keys.WAKE_WORD_ALWAYS_LISTEN] ?: false,
            wakeWordFollowUpSec = (prefs[Keys.WAKE_WORD_FOLLOW_UP_SEC] ?: 8).coerceIn(3, 30),
            browserBackgroundEnabled = prefs[Keys.BROWSER_BACKGROUND_ENABLED] ?: true,
            browserDefaultVisible = prefs[Keys.BROWSER_DEFAULT_VISIBLE] ?: false,
            browserClearOnExit = prefs[Keys.BROWSER_CLEAR_ON_EXIT] ?: false,
            browserDesktopMode = prefs[Keys.BROWSER_DESKTOP_MODE] ?: false,
            callConfirmMode = prefs[Keys.CALL_CONFIRM_MODE] ?: "UNKNOWN_ONLY",
            defaultSimSlot = prefs[Keys.DEFAULT_SIM_SLOT] ?: "ASK",
            incomingCallAnnounceEnabled = prefs[Keys.INCOMING_CALL_ANNOUNCE] ?: false,
            autoPauseForMediaEnabled = prefs[Keys.AUTO_PAUSE_FOR_MEDIA] ?: true,
            pauseForMediaMode = enumOrDefault(prefs[Keys.PAUSE_FOR_MEDIA_MODE], PauseForMediaMode.ALWAYS),
            autoResumeMicEnabled = prefs[Keys.AUTO_RESUME_MIC] ?: true
        )
    }

    val settingsFlow: Flow<AgentSettings> = context.vayuSettingsStore.data.map { readSettings(it) }

    suspend fun update(transform: (AgentSettings) -> AgentSettings) {
        context.vayuSettingsStore.edit { prefs ->
            val current = readSettings(prefs)
            val next = transform(current)
            prefs[Keys.ONBOARDING_DONE] = next.onboardingCompleted
            prefs[Keys.DEFAULT_MODE] = next.defaultMode.name
            prefs[Keys.PERMISSION_LEVEL] = next.permissionLevel.name
            prefs[Keys.RACING_MODE] = next.racingMode.name
            prefs[Keys.RACING_DELAY_MS] = next.racingDelayMs
            prefs[Keys.MAX_STEPS] = next.maxStepsPerTask
            prefs[Keys.MAX_SCREENSHOT_PX] = next.maxScreenshotPx
            prefs[Keys.SCREENSHOT_QUALITY] = next.screenshotQuality
            prefs[Keys.MEMORY_DAYS] = next.memoryRetentionDays
            prefs[Keys.MEMORY_LEARNING_ENABLED] = next.memoryLearningEnabled
            prefs[Keys.RL_LEARNING_ENABLED] = next.rlLearningEnabled
            prefs[Keys.RL_EXPLORATION_MODE] = next.rlExplorationMode
            prefs[Keys.RL_SHADOW_MODE_ENABLED] = next.rlShadowModeEnabled
            prefs[Keys.RL_LEARNING_RATE] = next.rlLearningRate.coerceIn(0.05f, 0.6f)
            prefs[Keys.RL_LEARN_ONLY_APPROVED] = next.rlLearnOnlyApproved
            prefs[Keys.RL_PAUSE_LEARNING_USE_ONLY] = next.rlPauseLearningUseOnly
            prefs[Keys.RL_NIGHTLY_REPLAY_ENABLED] = next.rlNightlyReplayEnabled
            prefs[Keys.RL_SHADOW_EPISODES_PER_APP] = next.rlShadowEpisodesPerApp.coerceIn(1, 15)
            prefs[Keys.RL_GAMMA] = next.rlGamma.coerceIn(0.50f, 0.99f)
            prefs[Keys.RL_N_STEP] = next.rlNStep.coerceIn(1, 5)
            prefs[Keys.ASK_BEFORE_SAVING_MEMORY] = next.askBeforeSavingMemory
            prefs[Keys.RESUME_AFTER_MODEL_SWITCH] = next.resumeAfterModelSwitch
            prefs[Keys.SPEAK_PLAN_STEPS] = next.speakPlanSteps
            prefs[Keys.HANDS_FREE] = next.handsFreeListening
            prefs[Keys.DEBUG_LOGGING] = next.debugLoggingEnabled
            prefs[Keys.PINNED_CONTROL_MODEL] = next.pinnedControlModel
            prefs[Keys.PINNED_PLANNER_MODEL] = next.pinnedPlannerModel
            prefs[Keys.PINNED_LIVE_MODEL] = next.pinnedLiveModel
            prefs[Keys.AUTO_FAILOVER_ENABLED] = next.autoFailoverEnabled
            prefs[Keys.PREEMPTIVE_LIMIT_BUFFER] = next.preemptiveLimitBuffer.coerceIn(1, 50)
            prefs[Keys.GEMINI_3_ONLY_ENABLED] = next.gemini3OnlyEnabled
            prefs[Keys.THEME_MODE] = next.themeMode.name
            prefs[Keys.ACCENT_OPTION] = next.accentOption.name
            prefs[Keys.REDUCE_MOTION] = next.reduceMotion
            prefs[Keys.GLOBAL_ANIM_SPEED] = next.globalAnimationSpeed
            prefs[Keys.SHOW_TAP_VISUALS] = next.showTapVisuals
            prefs[Keys.SHOW_GESTURE_VISUALS] = next.showGestureVisuals
            prefs[Keys.HIDE_ALL_VISUALS] = next.hideAllVisuals
            prefs[Keys.SHOW_CAPTIONS] = next.showCaptions
            prefs[Keys.LIVE_SCREEN_CAPTURE] = next.liveScreenCaptureEnabled
            prefs[Keys.LIVE_SENDS_SCREEN_FRAMES] = next.liveSendsScreenFrames
            prefs[Keys.OVERLAY_X] = next.overlayBubbleX
            prefs[Keys.OVERLAY_Y] = next.overlayBubbleY
            prefs[Keys.OVERLAY_LOCKED] = next.overlayLocked
            prefs[Keys.BUBBLE_ANIM_ENABLED] = next.bubbleAnimationEnabled
            prefs[Keys.BUBBLE_HINT_SEEN] = next.bubbleHintSeen
            prefs[Keys.BUBBLE_SIZE_DP] = next.bubbleSizeDp.coerceIn(48f, 88f)
            prefs[Keys.BUBBLE_OPACITY] = next.bubbleOpacity.coerceIn(0.4f, 1.0f)
            prefs[Keys.BUBBLE_IDLE_OPACITY] = next.bubbleIdleOpacity.coerceIn(0.25f, 1.0f)
            prefs[Keys.BUBBLE_ACCENT_HEX] = next.bubbleAccentHex
            prefs[Keys.ASSISTANT_MUTED] = next.assistantMuted
            prefs[Keys.MIC_INPUT_MODE] = next.micInputMode.name
            prefs[Keys.WAKE_WORD_ENABLED] = next.wakeWordEnabled
            prefs[Keys.WAKE_WORD] = next.wakeWord.trim().ifBlank { "Vayu" }
            prefs[Keys.CUSTOMIZATION_JSON] = customizationAdapter.toJson(next.customization)
            prefs[Keys.VISUAL_3D_V4_MIGRATED] = true
            prefs[Keys.INSTANT_COMMANDS_ENABLED] = next.instantCommandsEnabled
            prefs[Keys.DISABLED_INSTANT_CMD_IDS] = next.disabledInstantCommandIds
            prefs[Keys.CUSTOM_INSTANT_PHRASES_JSON] = phraseMapAdapter.toJson(next.customInstantPhrases)
            prefs[Keys.VOICE_NAME] = next.voiceName.ifBlank { com.example.voice.VoiceCatalog.DEFAULT_MALE_VOICE }
            prefs.remove(Keys.LEGACY_VOICE_GENDER)
            prefs[Keys.UNKNOWN_VOICE_OVERRIDES_JSON] = phraseMapAdapter.toJson(next.unknownVoiceGenderOverrides)
            prefs[Keys.INTERRUPT_SENSITIVITY] = next.interruptSensitivity.coerceIn(0.15f, 1.0f)
            prefs[Keys.STANDBY_POOL_COUNT] = next.standbyPoolCount.coerceIn(0, 4)
            prefs[Keys.ACTION_TEXT_DURATION_MS] = next.actionTextDurationMs.coerceIn(1200, 12000)
            prefs[Keys.BUBBLE_ANIM_SPEED] = next.bubbleAnimSpeed.coerceIn(0.4f, 2.0f)
            prefs[Keys.ENABLED_BUBBLE_OPTIONS] = next.enabledBubbleOptions
            prefs[Keys.BATTERY_MODE] = next.batteryMode.name
            prefs[Keys.AUTO_LOW_BATTERY_SAVE] = next.autoLowBatterySave
            prefs[Keys.EXPLORER_MODE] = next.explorerMode.name
            prefs[Keys.PERM_CONTROLLER_UNLOCKED] = next.permissionControllerUnlocked
            prefs[Keys.RISKY_ACTION_KEYWORDS] = next.riskyActionKeywords
            prefs[Keys.TRANSCRIPT_PII_FILTER] = next.transcriptPiiFilterEnabled
            prefs[Keys.EVENING_SUMMARY_ENABLED] = next.eveningSummaryEnabled
            prefs[Keys.EVENING_SUMMARY_HOUR] = next.eveningSummaryHour.coerceIn(0, 23)
            prefs[Keys.EVENING_SUMMARY_MINUTE] = next.eveningSummaryMinute.coerceIn(0, 59)
            prefs[Keys.MESSAGES_LISTENER_ENABLED] = next.messagesListenerEnabled
            prefs[Keys.PHONE_WATCHER_ENABLED] = next.phoneWatcherEnabled
            prefs[Keys.BACKGROUND_RESEARCH_ENABLED] = next.backgroundResearchEnabled
            prefs[Keys.LIFE_LOG_ENABLED] = next.lifeLogEnabled
            prefs[Keys.LIFE_LOG_INTERVAL_MIN] = next.lifeLogIntervalMin.coerceIn(1, 120)
            prefs[Keys.VAULT_PASSWORD_ENABLED] = next.vaultPasswordEnabled
            prefs[Keys.LAST_DAILY_SUMMARY_DAY] = next.lastDailySummaryDay
            prefs[Keys.ALLOWED_OTP_APPS] = next.allowedOtpApps
            prefs[Keys.CLIPBOARD_CATALOG_AUTO_SAVE] = next.clipboardCatalogAutoSave
            prefs[Keys.STANDBY_CONTEXT_DEPTH] = next.standbyContextDepth.let { if (it in setOf(5, 6, 10)) it else 10 }
            prefs[Keys.MORNING_BRIEF_ENABLED] = next.morningBriefEnabled
            prefs[Keys.MORNING_BRIEF_HOUR] = next.morningBriefHour.coerceIn(0, 23)
            prefs[Keys.MORNING_BRIEF_MINUTE] = next.morningBriefMinute.coerceIn(0, 59)
            prefs[Keys.LAST_MORNING_BRIEF_DAY] = next.lastMorningBriefDay
            prefs[Keys.CONTINUOUS_LOCATION_ENABLED] = next.continuousLocationEnabled
            prefs[Keys.STANDBY_ENABLED] = next.standbyEnabled
            prefs[Keys.EXPLORER_POWER_SAVE_PAUSE] = next.explorerPowerSavePause
            prefs[Keys.AUTO_POWER_SAVING_PERCENT] = next.autoPowerSavingPercent.coerceIn(5, 40)
            prefs[Keys.GRID_COLUMNS] = next.gridColumns.coerceIn(2, 8)
            prefs[Keys.GRID_ROWS] = next.gridRows.coerceIn(3, 12)
            prefs[Keys.DEBUG_TAP_MARKER_ENABLED] = next.debugTapMarkerEnabled
            prefs[Keys.ASK_BEFORE_RUNNING_SKILL] = next.askBeforeRunningSkill
            prefs[Keys.SKILL_REPLAY_SPEED] = next.skillReplaySpeed.coerceIn(0.5f, 2.0f)
            prefs[Keys.KEEP_VOICE_TRANSCRIPTS] = next.keepVoiceTranscripts
            prefs[Keys.TRANSCRIPT_MAX_COUNT] = next.transcriptMaxCount.coerceIn(50, 5000)
            prefs[Keys.RECORD_AUDIO_ENABLED] = next.recordAudioEnabled
            prefs[Keys.FLOATING_THEME] = next.floatingTheme.name
            prefs[Keys.ONE_HAND_MODE] = next.oneHandMode
            prefs[Keys.FLOATING_EDGE_HIDE] = next.floatingEdgeHide
            prefs[Keys.WAKE_WORD_SENSITIVITY] = next.wakeWordSensitivity.name
            prefs[Keys.WAKE_WORD_VARIANTS] = next.wakeWordVariants.toSet()
            prefs[Keys.WAKE_WORD_LOW_BATTERY_PCT] = next.wakeWordLowBatteryPercent.coerceIn(5, 40)
            prefs[Keys.WAKE_WORD_ALWAYS_LISTEN] = next.wakeWordAlwaysListen
            prefs[Keys.WAKE_WORD_FOLLOW_UP_SEC] = next.wakeWordFollowUpSec.coerceIn(3, 30)
            prefs[Keys.BROWSER_BACKGROUND_ENABLED] = next.browserBackgroundEnabled
            prefs[Keys.BROWSER_DEFAULT_VISIBLE] = next.browserDefaultVisible
            prefs[Keys.BROWSER_CLEAR_ON_EXIT] = next.browserClearOnExit
            prefs[Keys.BROWSER_DESKTOP_MODE] = next.browserDesktopMode
            prefs[Keys.CALL_CONFIRM_MODE] = next.callConfirmMode
            prefs[Keys.DEFAULT_SIM_SLOT] = next.defaultSimSlot
            prefs[Keys.INCOMING_CALL_ANNOUNCE] = next.incomingCallAnnounceEnabled
            prefs[Keys.AUTO_PAUSE_FOR_MEDIA] = next.autoPauseForMediaEnabled
            prefs[Keys.PAUSE_FOR_MEDIA_MODE] = next.pauseForMediaMode.name
            prefs[Keys.AUTO_RESUME_MIC] = next.autoResumeMicEnabled
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
        if (raw == null) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }
}
