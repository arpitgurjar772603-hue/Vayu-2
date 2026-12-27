package com.example

import android.app.Application
import android.os.Build
import android.os.PowerManager
import androidx.room.Room
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.ai.LiveStandbyPool
import com.example.ai.ModelClient
import com.example.assistant.ReminderScheduler
import com.example.browser.AgentBrowser
import com.example.capture.ScreenCaptureManager
import com.example.core.AgentStateHolder
import com.example.core.MicGuard
import com.example.core.PauseForMediaMode
import com.example.core.SettingsRepository
import com.example.data.KeystoreSecretStorage
import com.example.data.MemoryStore
import com.example.data.VaultCrypto
import com.example.data.VayuDatabase
import com.example.explorer.ExplorerEngine
import com.example.features.LifeLogTracker
import com.example.features.PhoneWatcher
import com.example.features.ResearchEngine
import com.example.input.SafeTerminalExecutor
import com.example.input.UniversalClipboardManager
import com.example.keys.KeyManager
import com.example.rl.ReinforcementLearningEngine
import com.example.rl.RlNightlyConsolidationWorker
import com.example.service.AgentServiceBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class VayuApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var stateHolder: AgentStateHolder
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var secretStorage: KeystoreSecretStorage
        private set
    lateinit var keyManager: KeyManager
        private set
    lateinit var modelClient: ModelClient
        private set
    lateinit var database: VayuDatabase
        private set
    lateinit var memoryStore: MemoryStore
        private set
    lateinit var rlEngine: ReinforcementLearningEngine
        private set
    lateinit var screenCaptureManager: ScreenCaptureManager
        private set

    // Ultimate Upgrade engines
    lateinit var vaultCrypto: VaultCrypto
        private set
    lateinit var clipboardManager: UniversalClipboardManager
        private set
    lateinit var explorerEngine: ExplorerEngine
        private set
    lateinit var reminderScheduler: ReminderScheduler
        private set
    lateinit var phoneWatcher: PhoneWatcher
        private set
    lateinit var lifeLogTracker: LifeLogTracker
        private set
    lateinit var researchEngine: ResearchEngine
        private set
    lateinit var standbyPool: LiveStandbyPool
        private set
    lateinit var agentBrowser: AgentBrowser
        private set
    lateinit var micGuard: MicGuard
        private set
    @Volatile
    var vayuUsingCommMode: Boolean = false
    @Volatile
    private var browserClearOnExit: Boolean = false
    @Volatile
    private var browserDesktopMode: Boolean = false
    val terminalExecutor: SafeTerminalExecutor = SafeTerminalExecutor

    @Volatile
    var serviceBridge: AgentServiceBridge? = null

    @Volatile
    var openScreenRequest: String? = null

    override fun onCreate() {
        super.onCreate()
        stateHolder = AgentStateHolder()
        settingsRepository = SettingsRepository(this)
        secretStorage = KeystoreSecretStorage(this)
        keyManager = KeyManager(secretStorage)
        modelClient = ModelClient(keyManager)
        vaultCrypto = VaultCrypto(this)

        database = Room.databaseBuilder(
            this,
            VayuDatabase::class.java,
            "vayu_agent.db"
        ).addMigrations(
            VayuDatabase.MIGRATION_1_2,
            VayuDatabase.MIGRATION_2_3,
            VayuDatabase.MIGRATION_3_4,
            VayuDatabase.MIGRATION_4_5,
            VayuDatabase.MIGRATION_5_6
        ).build()

        memoryStore = MemoryStore(
            dao = database.memoryDao(),
            logDao = database.actionLogDao(),
            vaultDao = database.permanentVaultDao()
        )
        rlEngine = ReinforcementLearningEngine(database.rlDao())
        scheduleNightlyRlConsolidation()
        screenCaptureManager = ScreenCaptureManager(this)
        // Part 12: Register Shizuku listeners & auto-check status on start
        com.example.terminal.ShizukuBridge.registerListeners { granted ->
            if (granted) {
                appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val hasWriteSecure = checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (!hasWriteSecure) {
                            com.example.terminal.ShizukuBridge.selfGrantWriteSecureSettings(this@VayuApplication)
                        }
                    }
                }
            }
        }
        runCatching { com.example.terminal.ShizukuBridge.checkStatus(this) }

        clipboardManager = UniversalClipboardManager(
            context = this,
            onCatalogSave = { title, content, source ->
                memoryStore.saveCatalogItem(title, content, source, tag = "Clipboard")
            }
        )
        explorerEngine = ExplorerEngine(
            context = this,
            memoryStore = memoryStore,
            stateHolder = stateHolder,
            onEdgeDiscovered = { pkg, fromScreen, actionKey, toScreen ->
                rlEngine.seedFromAppMap(pkg, fromScreen, actionKey, toScreen, packageName)
            }
        )
        reminderScheduler = ReminderScheduler(this, memoryStore)
        phoneWatcher = PhoneWatcher(this, memoryStore, stateHolder)
        lifeLogTracker = LifeLogTracker(this, memoryStore).also { tracker ->
            tracker.setActivityListener { activity ->
                stateHolder.update { it.copy(currentActivityLabel = activity) }
            }
        }

        val sharedHttp = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
        agentBrowser = AgentBrowser(
            appContext = this,
            clearOnExitProvider = { browserClearOnExit },
            desktopModeProvider = { browserDesktopMode }
        )
        micGuard = MicGuard(
            context = this,
            vayuSetCommModeProvider = { vayuUsingCommMode || stateHolder.state.value.liveSpeaking }
        ).also { guard ->
            guard.start()
        }
        researchEngine = ResearchEngine(
            httpClient = sharedHttp,
            memoryStore = memoryStore,
            context = this,
            agentBrowserProvider = { agentBrowser }
        )
        standbyPool = LiveStandbyPool(sharedHttp) { stats ->
            stateHolder.update {
                it.copy(
                    standbyReadyCount = stats.readyCount,
                    standbyCoolingCount = stats.coolingCount
                )
            }
        }
        appScope.launch {
            agentBrowser.state.collect { bs ->
                stateHolder.update {
                    it.copy(isAgentBrowsing = bs.isBrowsing, browsingUrl = bs.currentUrl)
                }
            }
        }
        appScope.launch {
            micGuard.state.collect { ms ->
                stateHolder.update {
                    it.copy(
                        micGuardPaused = ms.paused,
                        micGuardReason = ms.reason,
                        orbTouchEnabled = ms.orbTouchEnabled
                    )
                }
            }
        }

        appScope.launch {
            var lastWatcherCfg: Triple<Boolean, Boolean, Int>? = null
            var lastLifeLogCfg: Triple<Boolean, Boolean, Int>? = null
            var lastBriefCfg: Triple<Boolean, Int, Int>? = null
            var lastStandbyTarget: Int? = null
            settingsRepository.settingsFlow.collect { s ->
                val standbyTarget = if (s.standbyEnabled) s.standbyPoolCount else 0
                if (standbyTarget != lastStandbyTarget) {
                    lastStandbyTarget = standbyTarget
                    standbyPool.updateTargetSize(standbyTarget)
                }
                browserClearOnExit = s.browserClearOnExit
                browserDesktopMode = s.browserDesktopMode
                agentBrowser.setDesktopMode(s.browserDesktopMode)
                micGuard.updateSettings(
                    mode = if (s.autoPauseForMediaEnabled) s.pauseForMediaMode else PauseForMediaMode.NEVER,
                    autoResume = s.autoResumeMicEnabled
                )
                val thermalHot = isDeviceThermalHot()
                val exploreMode = runCatching {
                    com.example.rl.RlExplorationMode.valueOf(s.rlExplorationMode)
                }.getOrDefault(com.example.rl.RlExplorationMode.CAREFUL)
                rlEngine.updateConfig(
                    com.example.rl.RlConfig(
                        enabled = s.rlLearningEnabled,
                        explorationMode = exploreMode,
                        shadowModeEnabled = s.rlShadowModeEnabled,
                        shadowEpisodesPerApp = s.rlShadowEpisodesPerApp.coerceIn(1, 15),
                        gamma = s.rlGamma.toDouble().coerceIn(0.50, 0.99),
                        learningRate = s.rlLearningRate.toDouble(),
                        learnOnlyApprovedResults = s.rlLearnOnlyApproved,
                        pauseLearningUseOnly = s.rlPauseLearningUseOnly,
                        nStep = s.rlNStep.coerceIn(1, 5),
                        batterySaveMode = s.batteryMode == com.example.core.BatteryMode.POWER_SAVING,
                        thermalHot = thermalHot,
                        debugLogging = s.debugLoggingEnabled
                    )
                )
                val unread = memoryStore.getUnreadMessages(99).size
                stateHolder.update {
                    it.copy(
                        mode = s.defaultMode,
                        maxSteps = s.maxStepsPerTask,
                        vaultUnlocked = !vaultCrypto.isPasswordConfigured() || vaultCrypto.isUnlocked(),
                        unreadMessagesCount = unread,
                        rlThermalHot = thermalHot
                    )
                }
                val watcherCfg = Triple(
                    s.phoneWatcherEnabled && s.batteryMode != com.example.core.BatteryMode.POWER_SAVING,
                    s.autoLowBatterySave,
                    s.autoPowerSavingPercent
                )
                if (watcherCfg != lastWatcherCfg) {
                    lastWatcherCfg = watcherCfg
                    if (watcherCfg.first) {
                        phoneWatcher.start(
                            scope = appScope,
                            lowBatteryThresholdPercent = watcherCfg.third
                        ) {
                            memoryStore.saveLifeLog("battery", "Low battery auto-save", "Switching to Power Saving cleanly.")
                            if (watcherCfg.second) {
                                settingsRepository.update { cur ->
                                    if (cur.batteryMode == com.example.core.BatteryMode.POWER_SAVING) cur
                                    else cur.copy(
                                        batteryMode = com.example.core.BatteryMode.POWER_SAVING,
                                        standbyEnabled = true,
                                        standbyPoolCount = 1,
                                        liveSendsScreenFrames = true,
                                        continuousLocationEnabled = false,
                                        lifeLogEnabled = false,
                                        backgroundResearchEnabled = false,
                                        reduceMotion = true,
                                        explorerPowerSavePause = true
                                    )
                                }
                            }
                        }
                    } else {
                        phoneWatcher.stop()
                    }
                }
                val lifeLogCfg = Triple(s.lifeLogEnabled, s.continuousLocationEnabled, s.lifeLogIntervalMin)
                if (lifeLogCfg != lastLifeLogCfg) {
                    lastLifeLogCfg = lifeLogCfg
                    if (s.lifeLogEnabled || s.continuousLocationEnabled) {
                        lifeLogTracker.start(appScope, if (s.continuousLocationEnabled) minOf(s.lifeLogIntervalMin, 5) else s.lifeLogIntervalMin)
                    } else {
                        lifeLogTracker.stop()
                    }
                }
                val briefCfg = Triple(s.morningBriefEnabled, s.morningBriefHour, s.morningBriefMinute)
                if (briefCfg != lastBriefCfg) {
                    lastBriefCfg = briefCfg
                    if (s.morningBriefEnabled) {
                        reminderScheduler.scheduleMorningBriefAlarm(s.morningBriefHour, s.morningBriefMinute)
                    } else {
                        reminderScheduler.cancelMorningBriefAlarm()
                    }
                }
            }
        }
    }

    fun isDeviceThermalHot(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return false
            pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        }.getOrDefault(false)
    }

    private fun scheduleNightlyRlConsolidation() {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .build()
            val work = PeriodicWorkRequestBuilder<RlNightlyConsolidationWorker>(1, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                RlNightlyConsolidationWorker.UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                work
            )
        }
    }
}
