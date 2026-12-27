package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.AgentSettings
import com.example.core.AgentStateHolder
import com.example.core.BatteryMode
import com.example.core.ExplorerMode
import com.example.data.MemoryStore
import com.example.explorer.AppMapSerializer
import com.example.explorer.ExplorerEngine
import com.example.explorer.InstalledAppInfo
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorerScreen(
    explorerEngine: ExplorerEngine,
    memoryStore: MemoryStore,
    stateHolder: AgentStateHolder,
    settings: AgentSettings,
    onUpdateMode: (ExplorerMode) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val runtime by stateHolder.state.collectAsState()
    val maps by (memoryStore.appMapsFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())

    var statusText by remember { mutableStateOf("") }
    var importJson by remember { mutableStateOf("") }
    var updatedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var installedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var versionDiffs by remember { mutableStateOf<List<com.example.explorer.AppVersionDiff>>(emptyList()) }
    var appSearch by remember { mutableStateOf("") }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var onlyChangedScreens by remember { mutableStateOf(true) }

    LaunchedEffect(maps.size) {
        installedApps = explorerEngine.getInstalledApps()
        updatedApps = explorerEngine.findUpdatedAppsNeedingReExplore()
        versionDiffs = explorerEngine.getAppVersionDiffs()
    }

    val isPowerSaveBlocked = settings.explorerPowerSavePause && settings.batteryMode == BatteryMode.POWER_SAVING

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Phone Explorer & Maps") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("explorer_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Live Status & Counters
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Explore, contentDescription = null)
                        Text(
                            "Status: ${if (runtime.explorerRunning) "Deep Crawling" else if (runtime.explorerPausedForBattery) "Paused (Power Save)" else "Idle"}",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        runtime.explorerProgressText.ifBlank { "${maps.size} screens mapped permanently (no limits)" },
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (runtime.explorerRunning || runtime.explorerCurrentAppScreens > 0) {
                        Text(
                            "Current app: ${runtime.explorerCurrentAppScreens} screens • ${runtime.explorerCurrentAppButtons} buttons • Remaining: ${runtime.explorerAppsRemaining}/${runtime.explorerTotalApps} app(s)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (isPowerSaveBlocked) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.BatterySaver, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                            Text(
                                "Power Saving mode ON hai — Explorer background mein slow/pause rahega.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                    Text(
                        "Safety Lock: Factory Reset ALWAYS blocked. Final Payment Confirm ALWAYS asks.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            // TWO BIG UNIFIED TOP CHOICES
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !runtime.explorerRunning,
                    onClick = {
                        scope.launch {
                            explorerEngine.runFullExploration(
                                mode = settings.explorerMode,
                                allowPermissionController = settings.permissionControllerUnlocked,
                                customRiskyWords = settings.riskyActionKeywords.toList(),
                                resumeFromCheckpoint = explorerEngine.getCheckpoint().currentAppIndex > 0,
                                onlyChangedScreens = onlyChangedScreens,
                                isPowerSavingProvider = { settings.explorerPowerSavePause && settings.batteryMode == BatteryMode.POWER_SAVING },
                                onAskConfirmation = { _, _, _ -> false },
                                onStatus = { statusText = it }
                            )
                            versionDiffs = explorerEngine.getAppVersionDiffs()
                        }
                    },
                    modifier = Modifier.weight(1f).height(64.dp).testTag("explorer_full_phone_btn"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column {
                        Text(
                            if (explorerEngine.getCheckpoint().currentAppIndex > 0) "पूरा फ़ोन (Resume)" else "पूरा फ़ोन एक्सप्लोर करो",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text("Deep crawl • Unlimited", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Button(
                    enabled = selectedPackages.isNotEmpty() && !runtime.explorerRunning,
                    onClick = {
                        val targets = installedApps.filter { it.packageName in selectedPackages }
                        scope.launch {
                            explorerEngine.exploreSelectedApps(
                                targetApps = targets,
                                mode = settings.explorerMode,
                                allowPermissionController = settings.permissionControllerUnlocked,
                                customRiskyWords = settings.riskyActionKeywords.toList(),
                                onlyChangedScreens = onlyChangedScreens,
                                isPowerSavingProvider = { settings.explorerPowerSavePause && settings.batteryMode == BatteryMode.POWER_SAVING },
                                onAskConfirmation = { _, _, _ -> false },
                                onStatus = { statusText = it }
                            )
                            versionDiffs = explorerEngine.getAppVersionDiffs()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                    modifier = Modifier.weight(1f).height(64.dp).testTag("explorer_selected_apps_btn"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column {
                        Text(
                            if (selectedPackages.isEmpty()) "सिर्फ़ एक/कुछ ऐप" else "चयनित ऐप (${selectedPackages.size})",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text("Neeche se chuno", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // Playback controls
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { explorerEngine.pause() },
                    modifier = Modifier.weight(1f).testTag("explorer_pause_button")
                ) {
                    Icon(Icons.Filled.Pause, contentDescription = null)
                    Text(" Pause")
                }
                OutlinedButton(
                    onClick = { explorerEngine.stop() },
                    modifier = Modifier.weight(1f).testTag("explorer_stop_button")
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop")
                    Text(" Stop")
                }
                OutlinedButton(
                    onClick = { explorerEngine.resetCheckpoint() },
                    modifier = Modifier.testTag("explorer_reset_button")
                ) {
                    Text("Reset")
                }
            }

            Text("Explorer Mode", fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExplorerMode.entries.forEach { m ->
                    com.example.ui.components.LiquidGlassChip(
                        label = m.label,
                        selected = settings.explorerMode == m,
                        onClick = { onUpdateMode(m) }
                    )
                }
                com.example.ui.components.LiquidGlassChip(
                    label = if (onlyChangedScreens) "Changed Only" else "All Screens",
                    selected = onlyChangedScreens,
                    onClick = { onlyChangedScreens = !onlyChangedScreens }
                )
            }

            // Multi-App Selector with Search
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Apps, contentDescription = null)
                        Text("App Chuno (Single ya Multi-Select)", fontWeight = FontWeight.Bold)
                    }
                    OutlinedTextField(
                        value = appSearch,
                        onValueChange = { appSearch = it },
                        label = { Text("App khojo...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("single_app_search")
                    )
                    if (selectedPackages.isNotEmpty()) {
                        OutlinedButton(onClick = { selectedPackages = emptySet() }) {
                            Text("Clear selection (${selectedPackages.size})")
                        }
                    }
                    val filteredApps = remember(installedApps, appSearch) {
                        val q = appSearch.trim().lowercase()
                        installedApps.filter {
                            q.isBlank() || it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        filteredApps.forEach { app ->
                            val isSelected = app.packageName in selectedPackages
                            com.example.ui.components.LiquidGlassChip(
                                label = app.appName.take(20),
                                selected = isSelected,
                                onClick = {
                                    selectedPackages = if (isSelected) selectedPackages - app.packageName
                                    else selectedPackages + app.packageName
                                }
                            )
                        }
                    }
                }
            }

            if (versionDiffs.isNotEmpty()) {
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Mapped Apps (${versionDiffs.size})", fontWeight = FontWeight.SemiBold)
                        versionDiffs.forEach { diff ->
                            val badge = if (diff.isOutdated) "OUTDATED" else "MATCH"
                            Text(
                                "${diff.appName}: ${diff.savedScreenCount} screens • ${diff.savedButtonCount} buttons • v${diff.savedVersion} → v${diff.currentVersion} [$badge]",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (diff.isOutdated) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (updatedApps.isNotEmpty()) {
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("App updates detected (${updatedApps.size}) — purane maps सुरक्षित हैं", fontWeight = FontWeight.SemiBold)
                        Text(
                            updatedApps.joinToString(", ") { "${it.appName} v${it.versionName}" },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            if (statusText.isNotBlank()) {
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            Spacer(Modifier.height(4.dp))
            Text("App Map JSON Export / Import (PII stripped, relative 0–1)", fontWeight = FontWeight.SemiBold)
            Button(
                onClick = {
                    scope.launch {
                        val json = AppMapSerializer.exportToJson(memoryStore.getAllAppMaps())
                        clipboard.setText(AnnotatedString(json))
                        statusText = "Exported ${maps.size} screens as sanitized JSON to clipboard."
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("map_export_json_button")
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Text(" Export App Maps JSON to Clipboard")
            }

            OutlinedTextField(
                value = importJson,
                onValueChange = { importJson = it },
                label = { Text("Paste App Map JSON to import") },
                modifier = Modifier.fillMaxWidth().height(120.dp).testTag("map_import_json_input")
            )
            val importCtx = androidx.compose.ui.platform.LocalContext.current
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val (accepted, res) = AppMapSerializer.importFromJson(importJson) { pkg ->
                            explorerEngine.getInstalledVersion(pkg)
                        }
                        accepted.forEach { memoryStore.saveAppMap(it) }
                        val app = importCtx.applicationContext as? com.example.VayuApplication
                        if (app != null) {
                            accepted.forEach { ent ->
                                val parts = ent.screenName.split(">").map { it.trim() }
                                val toScr = parts.lastOrNull().orEmpty().ifBlank { "general_ui" }
                                val fromScr = parts.dropLast(1).lastOrNull().orEmpty().ifBlank { "general_ui" }
                                val actKey = com.example.rl.RlStateEncoder.normalizeActionKey("tap_text", targetLabel = toScr)
                                runCatching {
                                    app.rlEngine.seedFromAppMap(ent.packageName, fromScr, actKey, toScr, importCtx.packageName)
                                }
                            }
                        }
                        statusText = if (res.error.isNotBlank()) {
                            "Import error: ${res.error}"
                        } else {
                            "Imported ${res.importedScreens} screens. Skipped ${res.skippedVersionMismatchApps.size} version-mismatch apps."
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("map_import_json_button")
            ) {
                Text("Import JSON (Matching Versions Only)")
            }
        }
    }
}
