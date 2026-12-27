package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.MemoryStore
import com.example.data.VaultCrypto
import com.example.rl.ReinforcementLearningEngine
import com.example.rl.RlStatsSnapshot
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryManagerScreen(
    memoryStore: MemoryStore,
    vaultCrypto: VaultCrypto,
    onBack: () -> Unit,
    rlEngine: ReinforcementLearningEngine? = null
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(rlEngine) {
        rlEngine?.ensureLoaded()
    }

    val facts by memoryStore.factsFlow.collectAsState(initial = emptyList())
    val lessons by (memoryStore.lessonsFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    val appMaps by (memoryStore.appMapsFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    val transcripts by (memoryStore.transcriptsFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    val rlStats by (rlEngine?.statsFlow ?: flowOf(RlStatsSnapshot())).collectAsState(initial = RlStatsSnapshot())
    val rlQEntries by (rlEngine?.qEntriesFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    val rlBanditArms by (rlEngine?.banditArmsFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    val rlEpisodes by (rlEngine?.episodesFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    val rlSnapshots by (rlEngine?.snapshotsFlow ?: flowOf(emptyList())).collectAsState(initial = emptyList())
    var rlEvalReport by remember { mutableStateOf<com.example.rl.RlOfflineEvalReport?>(null) }
    var rlLessonSuggestions by remember { mutableStateOf<List<com.example.rl.RlLessonSuggestion>>(emptyList()) }
    var rlAppStatuses by remember { mutableStateOf<Map<String, com.example.rl.RlAppStatus>>(emptyMap()) }
    var rlTopRecs by remember { mutableStateOf<List<com.example.rl.RlRecommendation>>(emptyList()) }
    var rlDebugLogs by remember { mutableStateOf<List<String>>(emptyList()) }
    var rlLiveStatusLine by remember { mutableStateOf("") }
    var rlLiveInfluence by remember { mutableStateOf(false) }
    var rlLiveEps by remember { mutableStateOf(0.0) }
    var rlFeatureUsage by remember { mutableStateOf<List<com.example.rl.FeatureUsageEntry>>(emptyList()) }
    var rlTopQCheck by remember { mutableStateOf<Double?>(null) }

    var selectedTab by remember { mutableStateOf("Notes") }
    var searchQuery by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf("") }
    var confirmClearAll by remember { mutableStateOf(false) }
    var confirmResetRl by remember { mutableStateOf(false) }
    var confirmResetPkg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedTab, rlStats.totalEpisodes, rlStats.totalStateActions) {
        if (selectedTab == "RL Policy" && rlEngine != null) {
            val report = rlEngine.buildOfflineEvalReport()
            rlEvalReport = report
            rlLessonSuggestions = rlEngine.suggestLessonsFromPolicy()
            val statusMap = mutableMapOf<String, com.example.rl.RlAppStatus>()
            report.perApp.forEach { sum ->
                statusMap[sum.packageName] = rlEngine.getAppRlStatus(sum.packageName)
            }
            rlAppStatuses = statusMap
            val frontPkg = com.example.accessibility.VayuAccessibilityService.instance
                ?.readScreenSnapshot()?.packageName?.takeIf { it.isNotBlank() }
                ?: report.perApp.firstOrNull()?.packageName.orEmpty()
            rlLiveStatusLine = if (frontPkg.isNotBlank()) {
                "$frontPkg: ${rlEngine.getAppStatusLine(frontPkg)}"
            } else {
                "No foreground app detected yet"
            }
            rlLiveInfluence = if (frontPkg.isNotBlank()) rlEngine.isInfluenceActiveForApp(frontPkg) else false
            rlLiveEps = rlEngine.currentEpsilon()
            val topPkg = report.perApp.firstOrNull()?.packageName.orEmpty()
            rlTopRecs = if (topPkg.isNotBlank()) {
                val sampleState = com.example.rl.RlState(
                    packageName = topPkg,
                    goalIntent = "general",
                    screenType = "general_ui",
                    keyboardOpen = false,
                    stuckBucket = "s0",
                    elementCountBucket = "m",
                    screenFingerprint = ""
                )
                val recs = rlEngine.getRecommendations(sampleState, topK = 5)
                rlTopQCheck = recs.firstOrNull()?.let { rlEngine.getQValueSnapshot(sampleState.key, it.actionKey) }
                recs
            } else {
                rlTopQCheck = null
                emptyList()
            }
            rlFeatureUsage = rlEngine.getFeatureUsageSnapshot()
            rlDebugLogs = rlEngine.getRecentDebugLogs(20)
        }
    }

    var vaultConfigured by remember { mutableStateOf(vaultCrypto.isPasswordConfigured()) }
    var vaultUnlocked by remember { mutableStateOf(!vaultConfigured || vaultCrypto.isUnlocked()) }
    var passwordInput by remember { mutableStateOf("") }
    var showBackupDialog by remember { mutableStateOf(false) }
    var backupPass by remember { mutableStateOf("") }
    var backupImportText by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Memory & Vault") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("memory_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (vaultConfigured) {
                        IconButton(
                            onClick = {
                                if (vaultUnlocked) {
                                    vaultCrypto.lock()
                                    vaultUnlocked = false
                                    statusMsg = "Vault locked"
                                } else {
                                    statusMsg = "Enter password below to unlock"
                                }
                            },
                            modifier = Modifier.testTag("vault_lock_toggle")
                        ) {
                            Icon(
                                if (vaultUnlocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                                contentDescription = "Toggle Vault Lock"
                            )
                        }
                    }
                    IconButton(
                        onClick = { confirmClearAll = true },
                        modifier = Modifier.testTag("memory_delete_all_button")
                    ) {
                        Icon(Icons.Filled.DeleteForever, contentDescription = "Clear all memory manually")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            if (statusMsg.isNotBlank()) {
                Text(
                    text = statusMsg,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            // Vault unlock / setup card
            if (!vaultUnlocked) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Vault Locked", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Enter your password to view permanent notes, lessons & maps. After phone restart, recording and reminders wait until you unlock Vayu.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Warning: Agar aap password bhool gaye to encrypted data wapas nahi khulega.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it },
                            label = { Text("Password") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("vault_password_input")
                        )
                        Button(
                            onClick = {
                                if (vaultCrypto.unlock(passwordInput)) {
                                    vaultUnlocked = true
                                    passwordInput = ""
                                    statusMsg = "Vault unlocked for this session"
                                } else {
                                    statusMsg = "Wrong password"
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("vault_unlock_button")
                        ) {
                            Text("Unlock Vayu")
                        }
                    }
                }
                return@Scaffold
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("Search notes, lessons, maps, transcripts...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("memory_search_input")
            )

            Spacer(Modifier.height(8.dp))

            // Tab chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("Notes", "Lessons", "Maps", "Transcripts", "RL Policy").forEach { tab ->
                    com.example.ui.components.LiquidGlassChip(
                        label = tab,
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        testTag = "memory_tab_${tab.lowercase().replace(" ", "_")}"
                    )
                }
            }

            // Vault & Encrypted Backup action row
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { showBackupDialog = true },
                    modifier = Modifier.weight(1f).testTag("memory_backup_button")
                ) {
                    Icon(Icons.Filled.Upload, contentDescription = null)
                    Text(" Backup", style = MaterialTheme.typography.labelMedium)
                }
                if (!vaultConfigured) {
                    OutlinedButton(
                        onClick = { showBackupDialog = true },
                        modifier = Modifier.weight(1f).testTag("vault_setup_button")
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null)
                        Text(" Set Password", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            val q = searchQuery.trim().lowercase()
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (selectedTab) {
                    "Notes" -> {
                        val filtered = facts.filter { q.isBlank() || it.key.lowercase().contains(q) || it.value.lowercase().contains(q) }
                        if (filtered.isEmpty()) {
                            item { Text("No permanent notes saved yet.", modifier = Modifier.padding(12.dp)) }
                        }
                        items(filtered, key = { it.id }) { f ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(f.key, fontWeight = FontWeight.SemiBold)
                                        Text(f.value, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = { scope.launch { memoryStore.removeFact(f.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete note")
                                    }
                                }
                            }
                        }
                    }

                    "Lessons" -> {
                        val filtered = lessons.filter { q.isBlank() || it.packageName.lowercase().contains(q) || it.lessonText.lowercase().contains(q) }
                        if (filtered.isEmpty()) {
                            item { Text("No app lessons saved yet.", modifier = Modifier.padding(12.dp)) }
                        }
                        items(filtered, key = { it.id }) { l ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${l.packageName} • ${l.source}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                                        Text(l.lessonText, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = { scope.launch { memoryStore.deleteLesson(l.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete lesson")
                                    }
                                }
                            }
                        }
                    }

                    "Maps" -> {
                        val grouped = appMaps.groupBy { it.packageName }
                            .filter { (pkg, list) -> q.isBlank() || pkg.lowercase().contains(q) || list.any { it.appName.lowercase().contains(q) } }
                        if (grouped.isEmpty()) {
                            item { Text("No app maps saved yet. Run Explorer Mode!", modifier = Modifier.padding(12.dp)) }
                        }
                        items(grouped.entries.toList(), key = { it.key }) { (pkg, screens) ->
                            val first = screens.first()
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${first.appName} (v${first.versionName})", fontWeight = FontWeight.SemiBold)
                                        Text("$pkg • ${screens.size} screens", style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = { scope.launch { memoryStore.deleteAppMapsForPackage(pkg) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete app map")
                                    }
                                }
                            }
                        }
                    }

                    "RL Policy" -> {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("On-Device RL Summary (Double Q + Bandits)", fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Episodes: ${rlStats.totalEpisodes} (Today: ${rlStats.episodesToday})  •  Win: ${(rlStats.successRate * 100).toInt()}%  •  Avg Steps: ${"%.1f".format(rlStats.averageStepsToSuccess)}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        "State-Actions: ${rlStats.totalStateActions}  •  Eps: ${"%.2f".format(rlLiveEps.takeIf { it > 0.0 } ?: rlStats.currentEpsilon)} (Actual ${(rlStats.actualExplorationRate * 100).toInt()}%)  •  Replay: ${rlStats.replayBufferSize}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        "Est. time saved: ${rlStats.estimatedTimeSavedSec}s  •  RL changed Gemini: ${rlStats.rlChangedGeminiCount} (helped ${rlStats.rlChangeHelpedCount})",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    if (rlLiveStatusLine.isNotBlank()) {
                                        Text(
                                            "$rlLiveStatusLine${if (rlLiveInfluence) " [active]" else ""}${rlTopQCheck?.let { " • topQ=${"%.2f".format(it)}" } ?: ""}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (rlLiveInfluence) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.testTag("rl_live_status_line")
                                        )
                                    }
                                    rlEngine?.getLastExplanation()?.let { exp ->
                                        Text(
                                            "Last why: ${exp.actionKey} (${exp.lookupLevel.label}, Q=${"%.2f".format(exp.qValue)}, n=${exp.visits}) — ${exp.reasons.take(2).joinToString(", ")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (rlEngine != null) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        rlEngine.savePolicySnapshot("manual_${rlSnapshots.size + 1}")
                                                        statusMsg = "RL snapshot saved (keeps last 5 snapshots)."
                                                    }
                                                },
                                                modifier = Modifier.weight(1f).testTag("rl_save_snapshot_button")
                                            ) {
                                                Text("Save Snapshot")
                                            }
                                            OutlinedButton(
                                                onClick = { confirmResetRl = true },
                                                modifier = Modifier.weight(1f).testTag("rl_reset_button")
                                            ) {
                                                Icon(Icons.Filled.Delete, contentDescription = null)
                                                Text(" Reset All")
                                            }
                                        }
                                        Text(
                                            "Snapshots kept: ${rlSnapshots.size}/5 (older snapshots auto-trimmed; learned tables are permanent).",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        if (rlSnapshots.isNotEmpty() && rlEngine != null) {
                            item {
                                Text(
                                    "Policy Snapshots (${rlSnapshots.size}/5)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                            items(rlSnapshots, key = { "snap_${it.id}" }) { snap ->
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(snap.label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                                            val rawBytes = if (snap.payloadSizeBytes > 0) snap.payloadSizeBytes else snap.payloadJson.length
                                            val sizeLabel = if (rawBytes >= 1024) "${"%.1f".format(rawBytes / 1024.0)} KB" else "$rawBytes B"
                                            val fmtLabel = if (snap.isCompressed) "gzip" else "legacy"
                                            Text("$sizeLabel ($fmtLabel) • Tap Rollback to restore", style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(onClick = {
                                            scope.launch {
                                                val ok = rlEngine.restoreSnapshot(snap)
                                                statusMsg = if (ok) "Restored snapshot '${snap.label}'." else "Snapshot restore failed."
                                                rlEvalReport = rlEngine.buildOfflineEvalReport()
                                            }
                                        }) {
                                            Text("Rollback")
                                        }
                                    }
                                }
                            }
                        }

                        val evalApps = rlEvalReport?.perApp.orEmpty().filter {
                            q.isBlank() || it.packageName.lowercase().contains(q)
                        }
                        if (evalApps.isNotEmpty()) {
                            item {
                                Text(
                                    "Per-App Learning & Trends (${evalApps.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                            items(evalApps, key = { "app_${it.packageName}" }) { appSum ->
                                val statusEnum = rlAppStatuses[appSum.packageName]
                                val statusLabel = statusEnum?.label ?: when {
                                    appSum.regressionGuarded -> "Regression Guarded"
                                    appSum.inShadowMode -> "Shadow Mode"
                                    else -> "Active"
                                }
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    "${appSum.packageName} [$statusLabel]",
                                                    fontWeight = FontWeight.SemiBold,
                                                    style = MaterialTheme.typography.labelLarge
                                                )
                                                Text(
                                                    "Win ${(appSum.winRate * 100).toInt()}% (Recent ${(appSum.recentWinRate * 100).toInt()}% vs Earlier ${(appSum.earlierWinRate * 100).toInt()}%) • n=${appSum.totalEpisodes} • Saved ${appSum.timeSavedSec}s",
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                            IconButton(onClick = { confirmResetPkg = appSum.packageName }) {
                                                Icon(Icons.Filled.Delete, contentDescription = "Reset app RL data")
                                            }
                                        }
                                        if (appSum.bestActions.isNotEmpty()) {
                                            Text("Best: ${appSum.bestActions.joinToString(", ") { "${it.actionKey}(${"%.1f".format(it.qValue)})" }}", style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (appSum.worstActions.isNotEmpty()) {
                                            Text("Avoid: ${appSum.worstActions.joinToString(", ") { "${it.actionKey}(${"%.1f".format(it.qValue)})" }}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }

                        if (rlTopRecs.isNotEmpty()) {
                            item {
                                Card(Modifier.fillMaxWidth().padding(top = 6.dp), shape = RoundedCornerShape(12.dp)) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Top Policy Recommendations", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                        rlTopRecs.forEach { rec ->
                                            Text(
                                                "${rec.actionKey}: Q=${"%.2f".format(rec.qValue)} win=${(rec.winRate * 100).toInt()}% n=${rec.visits} (${rec.lookupLevel.label})",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (rlDebugLogs.isNotEmpty()) {
                            item {
                                Card(
                                    Modifier.fillMaxWidth().padding(top = 6.dp).testTag("rl_recent_decisions_card"),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Recent RL Decisions (${rlDebugLogs.size.coerceAtMost(20)})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                        rlDebugLogs.takeLast(20).asReversed().forEach { line ->
                                            Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }

                        if (rlFeatureUsage.isNotEmpty()) {
                            item {
                                val fmt = remember { java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()) }
                                Card(
                                    Modifier.fillMaxWidth().padding(top = 6.dp).testTag("rl_features_alive_card"),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        val aliveCount = rlFeatureUsage.count { it.useCount > 0 }
                                        Text(
                                            "Features alive ($aliveCount/${rlFeatureUsage.size})",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        rlFeatureUsage.forEach { entry ->
                                            val lastUsed = if (entry.lastUsedMs > 0L) fmt.format(java.util.Date(entry.lastUsedMs)) else "Never"
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    entry.label,
                                                    modifier = Modifier.weight(1f),
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                                if (entry.useCount == 0) {
                                                    Text(
                                                        "Not connected",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.error
                                                    )
                                                } else {
                                                    Text(
                                                        "$lastUsed • ${entry.useCount}x",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (rlLessonSuggestions.isNotEmpty()) {
                            item {
                                Text(
                                    "Suggested Permanent Lessons (${rlLessonSuggestions.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                            items(rlLessonSuggestions.take(6), key = { "sug_${it.packageName}_${it.actionKey}" }) { sug ->
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(sug.packageName, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                                            Text(sug.lessonText, style = MaterialTheme.typography.bodySmall)
                                        }
                                        TextButton(onClick = {
                                            scope.launch {
                                                memoryStore.saveAppLesson(sug.packageName, sug.lessonText, source = "rl_bridge")
                                                statusMsg = "Saved permanent lesson for ${sug.packageName}."
                                            }
                                        }) { Text("Save") }
                                    }
                                }
                            }
                        }

                        val filteredQ = rlQEntries.filter {
                            q.isBlank() || it.packageName.lowercase().contains(q) ||
                                it.stateKey.lowercase().contains(q) ||
                                it.actionKey.lowercase().contains(q)
                        }
                        item {
                            Text(
                                "Learned Q-Table (${filteredQ.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        if (filteredQ.isEmpty()) {
                            item {
                                Text(
                                    "No Q-table entries yet. Run tasks with RL enabled to learn.",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        } else {
                            items(filteredQ.take(50), key = { "q_${it.stateKey}_${it.actionKey}" }) { entry ->
                                val winPct = if (entry.visitCount > 0) (entry.successCount * 100) / entry.visitCount else 0
                                val meanQ = 0.5 * (entry.qValue + entry.qValueB)
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text("${entry.packageName} • ${entry.actionKey}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                                            Text(entry.stateKey, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(
                                                "Q=${"%.2f".format(meanQ)} (A=${"%.1f".format(entry.qValue)}, B=${"%.1f".format(entry.qValueB)}) • Win ${winPct}% • n=${entry.visitCount}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                        if (rlEngine != null) {
                                            IconButton(onClick = {
                                                scope.launch {
                                                    rlEngine.deleteQEntryManually(entry.stateKey, entry.actionKey)
                                                    statusMsg = "Deleted entry '${entry.actionKey}'."
                                                }
                                            }) {
                                                Icon(Icons.Filled.Delete, contentDescription = "Delete Q entry")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val filteredArms = rlBanditArms.filter {
                            q.isBlank() || it.contextKey.lowercase().contains(q) || it.armKey.lowercase().contains(q)
                        }
                        item {
                            Text(
                                "Model Tier Bandit (${filteredArms.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        if (filteredArms.isEmpty()) {
                            item {
                                Text("No bandit pulls recorded yet.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                            }
                        } else {
                            items(filteredArms.take(30), key = { "arm_${it.contextKey}_${it.armKey}" }) { arm ->
                                val avg = if (arm.pullCount > 0) arm.totalReward / arm.pullCount.toDouble() else 0.0
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("${arm.armKey}  •  ${arm.contextKey}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                                        Text("Avg Reward=${"%.2f".format(avg)}  •  Pulls=${arm.pullCount}", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }

                        val filteredEpisodes = rlEpisodes.filter {
                            q.isBlank() || it.packageName.lowercase().contains(q) || it.goalIntent.lowercase().contains(q)
                        }
                        item {
                            Text(
                                "Recent Episodes (${filteredEpisodes.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        if (filteredEpisodes.isEmpty()) {
                            item {
                                Text("No episodes recorded yet.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                            }
                        } else {
                            items(filteredEpisodes.take(30), key = { "ep_${it.id}" }) { ep ->
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            "${ep.packageName} • ${ep.goalIntent} • ${if (ep.succeeded) "OK" else "FAIL"}",
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Text(
                                            "Steps=${ep.steps}  •  Return=${"%.2f".format(ep.discountedReturn)}  •  Total r=${"%.2f".format(ep.totalReward)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        val filtered = transcripts.filter { q.isBlank() || it.text.lowercase().contains(q) }
                        if (filtered.isEmpty()) {
                            item { Text("No transcripts saved yet.", modifier = Modifier.padding(12.dp)) }
                        }
                        items(filtered, key = { it.id }) { t ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${t.speaker.uppercase()} • ${t.dayKey}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                        Text(t.text, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = { scope.launch { memoryStore.deleteTranscript(t.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete transcript")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Delete ALL permanent memory?") },
            text = { Text("This manually deletes all notes, app lessons, maps, transcripts, history, research, and logs. This cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            memoryStore.clearEverythingManually()
                            statusMsg = "All memory deleted manually."
                        }
                        confirmClearAll = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete Everything") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmResetRl) {
        AlertDialog(
            onDismissRequest = { confirmResetRl = false },
            title = { Text("Reset RL policy data?") },
            text = { Text("This manually clears the learned Q-table, model-tier bandit arms, replay buffer, and RL episode history. It does not delete notes, lessons, or maps.") },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            rlEngine?.resetAllManually()
                            statusMsg = "RL policy data reset manually."
                        }
                        confirmResetRl = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Reset RL") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetRl = false }) { Text("Cancel") }
            }
        )
    }

    confirmResetPkg?.let { pkgToReset ->
        AlertDialog(
            onDismissRequest = { confirmResetPkg = null },
            title = { Text("Reset RL for $pkgToReset?") },
            text = { Text("Clears learned RL entries, routines, and episodes ONLY for $pkgToReset.") },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            rlEngine?.resetPackageManually(pkgToReset)
                            rlEvalReport = rlEngine?.buildOfflineEvalReport()
                            statusMsg = "Reset RL data for $pkgToReset."
                        }
                        confirmResetPkg = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Reset App") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetPkg = null }) { Text("Cancel") }
            }
        )
    }

    if (showBackupDialog) {
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            title = { Text("Vault Password & Encrypted Backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Warning: Password bhoolne par encrypted data aur backup wapas nahi khulega. Ise safe jagah yaad rakhein.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    OutlinedTextField(
                        value = backupPass,
                        onValueChange = { backupPass = it },
                        label = { Text("Vault / Backup Password (min 4)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val (_, msg) = vaultCrypto.setupPassword(backupPass)
                            vaultConfigured = vaultCrypto.isPasswordConfigured()
                            vaultUnlocked = vaultCrypto.isUnlocked()
                            statusMsg = msg
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Set Session Vault Password") }
                    Button(
                        onClick = {
                            scope.launch {
                                runCatching {
                                    val rlJson = rlEngine?.exportRlJson().orEmpty()
                                    val json = memoryStore.exportBackupJson(rlJson)
                                    val enc = vaultCrypto.encryptBackup(json, backupPass)
                                    clipboard.setText(AnnotatedString(enc))
                                    statusMsg = "Encrypted backup (incl. RL policy) copied to clipboard!"
                                }.onFailure { statusMsg = "Export failed: ${it.message}" }
                                showBackupDialog = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Text(" Export Encrypted Backup to Clipboard")
                    }
                    OutlinedTextField(
                        value = backupImportText,
                        onValueChange = { backupImportText = it },
                        label = { Text("Paste encrypted backup to restore") },
                        modifier = Modifier.fillMaxWidth().height(90.dp)
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                runCatching {
                                    val plain = vaultCrypto.decryptBackup(backupImportText, backupPass)
                                    val (_, msg) = memoryStore.importBackupJson(plain) { rlJson ->
                                        rlEngine?.importRlJsonMerge(rlJson) == true
                                    }
                                    statusMsg = msg
                                }.onFailure { statusMsg = "Import failed: ${it.message}" }
                                showBackupDialog = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Restore Encrypted Backup") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBackupDialog = false }) { Text("Close") }
            }
        )
    }
}
