package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.core.AgentMode
import com.example.core.AgentSettings
import com.example.keys.ProviderType
import com.example.overlay.OverlayService
import com.example.service.AgentForegroundService
import com.example.ui.components.AuroraBackground
import com.example.ui.components.LiquidGlassNavDock
import com.example.ui.screens.AssistantHubScreen
import com.example.ui.screens.CustomizationScreen
import com.example.ui.screens.DialerScreen
import com.example.ui.screens.ExplorerScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.HubScreen
import com.example.ui.screens.KeysScreen
import com.example.ui.screens.LifeLogScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.MemoryManagerScreen
import com.example.ui.screens.MessagesScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.ProToolsChecklistScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SetupChecklistScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.theme.VayuTheme
import kotlinx.coroutines.launch

private enum class AppFlowStage {
    SPLASH,
    ONBOARDING,
    SETUP,
    MAIN
}

private enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    STUDIO("Studio", Icons.Rounded.AutoAwesome),
    HUB("Hub", Icons.Rounded.GridView),
    KEYS("Keys", Icons.Rounded.Key),
    SETTINGS("Settings", Icons.Rounded.Settings),
    LOGS("Logs", Icons.AutoMirrored.Rounded.ReceiptLong)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as VayuApplication

        setContent {
            val settings by app.settingsRepository.settingsFlow.collectAsState(initial = AgentSettings())
            val state by app.stateHolder.state.collectAsState()
            val keys by app.keyManager.keysFlow.collectAsState()
            val notes by app.memoryStore.factsFlow.collectAsState(initial = emptyList())
            val logs by app.memoryStore.logsFlow.collectAsState(initial = emptyList())
            val scope = rememberCoroutineScope()
            val context = LocalContext.current

            var stage by remember { mutableStateOf(AppFlowStage.SPLASH) }
            var currentTab by remember { mutableStateOf(MainTab.HOME) }
            var activeSubScreen by remember { mutableStateOf<String?>(null) }
            var btPromptedOnce by remember { mutableStateOf(false) }
            var isTestingKeys by remember { mutableStateOf(false) }
            var isRefreshingModels by remember { mutableStateOf(false) }

            androidx.compose.runtime.LaunchedEffect(app.openScreenRequest) {
                val req = app.openScreenRequest
                if (!req.isNullOrBlank()) {
                    activeSubScreen = req
                    stage = AppFlowStage.MAIN
                    app.openScreenRequest = null
                }
            }

            val voicePermsLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                // Continue on phone mic even if BLUETOOTH_CONNECT is denied — never block Live.
                if (micGranted) {
                    AgentForegroundService.sendAction(context, AgentForegroundService.ACTION_TOGGLE_ASSISTANT)
                }
            }

            VayuTheme(
                themeMode = settings.themeMode,
                accentOption = settings.accentOption
            ) {
                val accent = MaterialTheme.colorScheme.primary
                AuroraBackground(
                    accent = accent,
                    reduceMotion = settings.reduceMotion,
                    animationSpeed = settings.globalAnimationSpeed
                ) {
                    AnimatedContent(
                        targetState = stage,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "flow_stage"
                    ) { activeStage ->
                        when (activeStage) {
                            AppFlowStage.SPLASH -> {
                                SplashScreen(
                                    accent = accent,
                                    onFinished = {
                                        stage = if (settings.onboardingCompleted) AppFlowStage.MAIN else AppFlowStage.ONBOARDING
                                    }
                                )
                            }

                            AppFlowStage.ONBOARDING -> {
                                OnboardingScreen(
                                    accent = accent,
                                    reduceMotion = settings.reduceMotion || settings.customization.reduceAnimations,
                                    showThreeDPouch = settings.customization.allAnimations &&
                                        settings.customization.threeDOnboardingPouchEnabled &&
                                        !state.safetyAutoDisabledHeavy,
                                    onComplete = { stage = AppFlowStage.SETUP }
                                )
                            }

                            AppFlowStage.SETUP -> {
                                BackHandler { stage = AppFlowStage.MAIN }
                                SetupChecklistScreen(
                                    accent = accent,
                                    mediaProjectionReady = state.mediaProjectionReady,
                                    onContinue = {
                                        scope.launch {
                                            app.settingsRepository.update { it.copy(onboardingCompleted = true) }
                                        }
                                        stage = AppFlowStage.MAIN
                                    }
                                )
                            }

                            AppFlowStage.MAIN -> {
                                if (activeSubScreen != null) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .windowInsetsPadding(WindowInsets.safeDrawing)
                                    ) {
                                        when (activeSubScreen) {
                                            "memory_manager" -> MemoryManagerScreen(
                                                memoryStore = app.memoryStore,
                                                vaultCrypto = app.vaultCrypto,
                                                rlEngine = app.rlEngine,
                                                onBack = { activeSubScreen = null }
                                            )
                                            "pro_tools" -> ProToolsChecklistScreen(
                                                onBack = { activeSubScreen = null }
                                            )
                                            "explorer" -> ExplorerScreen(
                                                explorerEngine = app.explorerEngine,
                                                memoryStore = app.memoryStore,
                                                stateHolder = app.stateHolder,
                                                settings = settings,
                                                onUpdateMode = { m ->
                                                    scope.launch { app.settingsRepository.update { it.copy(explorerMode = m) } }
                                                },
                                                onBack = { activeSubScreen = null }
                                            )
                                            "research" -> ResearchScreen(
                                                researchEngine = app.researchEngine,
                                                memoryStore = app.memoryStore,
                                                onBack = { activeSubScreen = null }
                                            )
                                            "messages" -> MessagesScreen(
                                                memoryStore = app.memoryStore,
                                                onBack = { activeSubScreen = null }
                                            )
                                            "lifelog" -> LifeLogScreen(
                                                lifeLogTracker = app.lifeLogTracker,
                                                phoneWatcher = app.phoneWatcher,
                                                memoryStore = app.memoryStore,
                                                onBack = { activeSubScreen = null }
                                            )
                                            "assistant_hub" -> AssistantHubScreen(
                                                memoryStore = app.memoryStore,
                                                reminderScheduler = app.reminderScheduler,
                                                onBack = { activeSubScreen = null },
                                                onOpenBrowser = { app.agentBrowser.show(useOverlay = false) },
                                                onOpenDialer = { activeSubScreen = "dialer" }
                                            )
                                            "dialer" -> DialerScreen(
                                                accent = accent,
                                                defaultSimSlot = settings.defaultSimSlot,
                                                onVoiceCall = {
                                                    activeSubScreen = null
                                                    AgentForegroundService.sendAction(
                                                        context,
                                                        AgentForegroundService.ACTION_TOGGLE_ASSISTANT
                                                    )
                                                },
                                                onBack = { activeSubScreen = null }
                                            )
                                        }
                                    }
                                } else {
                                if (currentTab != MainTab.HOME) {
                                    BackHandler { currentTab = MainTab.HOME }
                                }
                                MainShell(
                                    currentTab = currentTab,
                                    onSelectTab = { currentTab = it },
                                    content = { mod ->
                                        Box(modifier = mod) {
                                            AnimatedContent(
                                                targetState = currentTab,
                                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                                label = "tab_content"
                                            ) { tab ->
                                                when (tab) {
                                                    MainTab.HOME -> HomeScreen(
                                                        state = state,
                                                        settings = settings,
                                                        hasKeys = keys.any { it.enabled },
                                                        onStartVoice = {
                                                            val micOk = ContextCompat.checkSelfPermission(
                                                                context, Manifest.permission.RECORD_AUDIO
                                                            ) == PackageManager.PERMISSION_GRANTED
                                                            val needsBt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                                                ContextCompat.checkSelfPermission(
                                                                    context, Manifest.permission.BLUETOOTH_CONNECT
                                                                ) != PackageManager.PERMISSION_GRANTED
                                                            if (micOk && (!needsBt || btPromptedOnce)) {
                                                                AgentForegroundService.sendAction(
                                                                    context,
                                                                    AgentForegroundService.ACTION_TOGGLE_ASSISTANT
                                                                )
                                                            } else if (micOk && needsBt) {
                                                                // Ask once opportunistically without blocking phone-mic use.
                                                                btPromptedOnce = true
                                                                voicePermsLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
                                                            } else {
                                                                btPromptedOnce = true
                                                                val req = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                                                    arrayOf(
                                                                        Manifest.permission.RECORD_AUDIO,
                                                                        Manifest.permission.BLUETOOTH_CONNECT
                                                                    )
                                                                } else {
                                                                    arrayOf(Manifest.permission.RECORD_AUDIO)
                                                                }
                                                                voicePermsLauncher.launch(req)
                                                            }
                                                        },
                                                        onStop = {
                                                            AgentForegroundService.sendAction(
                                                                context, AgentForegroundService.ACTION_STOP
                                                            )
                                                        },
                                                        onSubmitText = { cmd ->
                                                            AgentForegroundService.sendAction(
                                                                context,
                                                                AgentForegroundService.ACTION_COMMAND,
                                                                cmd
                                                            )
                                                        },
                                                        onRlFeedback = { positive ->
                                                            scope.launch {
                                                                app.rlEngine.recordUserFeedback(positive)
                                                            }
                                                        },
                                                        onToggleOverlay = {
                                                            if (!Settings.canDrawOverlays(context)) {
                                                                context.startActivity(
                                                                    Intent(
                                                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                                        Uri.parse("package:${context.packageName}")
                                                                    )
                                                                )
                                                            } else if (state.overlayRunning) {
                                                                OverlayService.stop(context)
                                                            } else {
                                                                OverlayService.start(context)
                                                            }
                                                        },
                                                        onOpenKeys = { currentTab = MainTab.KEYS },
                                                        onOpenAccessibility = {
                                                            runCatching {
                                                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                                            }.onFailure {
                                                                stage = AppFlowStage.SETUP
                                                            }
                                                        },
                                                        onInterruptLive = { app.serviceBridge?.interruptLive() },
                                                        onOpenCustomization = { currentTab = MainTab.STUDIO },
                                                        onOpenSubScreen = { route -> activeSubScreen = route },
                                                        onToggleRecordingPause = {
                                                            val nowPaused = !state.recordingPaused
                                                            app.stateHolder.update { it.copy(recordingPaused = nowPaused) }
                                                            app.lifeLogTracker.paused = nowPaused
                                                            app.stateHolder.pushAnnouncement(if (nowPaused) "Recording paused" else "Recording resumed")
                                                        },
                                                        onOpenBrowser = { app.agentBrowser.show(useOverlay = false) }
                                                    )

                                                    MainTab.STUDIO -> CustomizationScreen(
                                                        settings = settings,
                                                        runtimeState = state,
                                                        onUpdateSettings = { transform ->
                                                            scope.launch { app.settingsRepository.update(transform) }
                                                        },
                                                        onBack = { currentTab = MainTab.HOME }
                                                    )

                                                    MainTab.HUB -> HubScreen(
                                                        settings = settings,
                                                        onUpdateSettings = { transform ->
                                                            scope.launch { app.settingsRepository.update(transform) }
                                                        },
                                                        onOpenSubScreen = { route -> activeSubScreen = route },
                                                        onOpenBrowser = { app.agentBrowser.show(useOverlay = false) },
                                                        onOpenStudio = { currentTab = MainTab.STUDIO }
                                                    )

                                                    MainTab.KEYS -> KeysScreen(
                                                        keys = keys,
                                                        keyManager = app.keyManager,
                                                        isTestingAll = isTestingKeys,
                                                        pinnedControlModel = settings.pinnedControlModel,
                                                        pinnedLiveModel = settings.pinnedLiveModel,
                                                        onPinModel = { modelId, isLive ->
                                                            scope.launch {
                                                                app.settingsRepository.update {
                                                                    if (isLive) it.copy(pinnedLiveModel = modelId)
                                                                    else it.copy(pinnedControlModel = modelId)
                                                                }
                                                            }
                                                        },
                                                        onSetKeyRole = { id, role -> app.keyManager.updateKeyRole(id, role) },
                                                        onAddBulkKeys = { parsed -> app.keyManager.addKeys(parsed) },
                                                        onTestAll = {
                                                            isTestingKeys = true
                                                            scope.launch {
                                                                keys.forEach { entry ->
                                                                    val (ok, msg) = app.modelClient.testKey(entry)
                                                                    app.keyManager.updateTestResult(entry.id, ok, msg)
                                                                }
                                                                isTestingKeys = false
                                                            }
                                                        },
                                                        onMoveKey = { id, up -> app.keyManager.moveEntry(id, up) },
                                                        onDeleteKey = { id -> app.keyManager.deleteEntry(id) },
                                                        onResetCooldowns = { app.keyManager.resetCooldowns() }
                                                    )

                                                    MainTab.SETTINGS -> SettingsScreen(
                                                        settings = settings,
                                                        keys = keys,
                                                        notes = notes,
                                                        keyManager = app.keyManager,
                                                        isRefreshingModels = isRefreshingModels,
                                                        onRefreshModels = {
                                                            isRefreshingModels = true
                                                            scope.launch {
                                                                keys.filter { it.enabled && it.provider == ProviderType.GEMINI }.forEach { entry ->
                                                                    val discovery = app.modelClient.discoverGeminiModels(entry)
                                                                    if (discovery.ok && discovery.models.isNotEmpty()) {
                                                                        app.keyManager.updateDiscoveredModels(
                                                                            entry.id,
                                                                            discovery.models,
                                                                            discovery.liveApiVersion
                                                                        )
                                                                    }
                                                                }
                                                                isRefreshingModels = false
                                                            }
                                                        },
                                                        onResetUnavailable = { app.keyManager.resetCooldowns() },
                                                        onUpdateSettings = { transform ->
                                                            scope.launch { app.settingsRepository.update(transform) }
                                                        },
                                                        onClearMemory = {
                                                            // Manual delete only inside Memory & Vault Manager
                                                            activeSubScreen = "memory_manager"
                                                        },
                                                        onDeleteNote = { id ->
                                                            scope.launch { app.memoryStore.removeFact(id) }
                                                        },
                                                        onClearNotes = {
                                                            // Manual delete only inside Memory & Vault Manager
                                                            activeSubScreen = "memory_manager"
                                                        },
                                                        onOpenSetup = { stage = AppFlowStage.SETUP },
                                                        onOpenCustomization = { currentTab = MainTab.STUDIO },
                                                        onOpenSubScreen = { route -> activeSubScreen = route }
                                                    )

                                                    MainTab.LOGS -> LogsScreen(
                                                        logs = logs,
                                                        loggingEnabled = settings.debugLoggingEnabled,
                                                        onToggleLogging = { enabled ->
                                                            scope.launch {
                                                                app.settingsRepository.update {
                                                                    it.copy(debugLoggingEnabled = enabled)
                                                                }
                                                            }
                                                        },
                                                        onClearLogs = {
                                                            scope.launch { app.memoryStore.clearLogs() }
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainShell(
    currentTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        if (useRail) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                com.example.ui.components.LiquidGlassCard(
                    modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
                ) {
                    NavigationRail(containerColor = Color.Transparent) {
                        MainTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = currentTab == tab,
                                onClick = { onSelectTab(tab) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
                content(Modifier.weight(1f).fillMaxSize())
            }
        } else {
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    LiquidGlassNavDock(
                        items = MainTab.entries,
                        selectedItem = currentTab,
                        labelOf = { it.label },
                        iconOf = { it.icon },
                        onSelect = onSelectTab,
                        tagOf = { "nav_tab_${it.name.lowercase()}" }
                    )
                }
            ) { innerPadding ->
                content(Modifier.fillMaxSize().padding(innerPadding))
            }
        }
    }
}
