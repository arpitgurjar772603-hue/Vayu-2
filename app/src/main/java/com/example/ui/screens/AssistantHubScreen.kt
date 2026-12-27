package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.assistant.ReminderScheduler
import com.example.data.MemoryStore
import com.example.input.SafeTerminalExecutor
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantHubScreen(
    memoryStore: MemoryStore,
    reminderScheduler: ReminderScheduler,
    onBack: () -> Unit,
    onOpenBrowser: () -> Unit = {},
    onOpenDialer: () -> Unit = {}
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()

    val reminders by (memoryStore.remindersFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    val nicknames by (memoryStore.nicknamesFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    val history by (memoryStore.actionHistoryFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    val skills by (memoryStore.skillsFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())

    var tab by remember { mutableStateOf("Reminders") }
    var reminderTitle by remember { mutableStateOf("") }
    var reminderMins by remember { mutableStateOf("30") }
    var aliasInput by remember { mutableStateOf("") }
    var realNameInput by remember { mutableStateOf("") }
    var termInput by remember { mutableStateOf("getprop ro.product.model") }
    var termOutput by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Jarvis Hub") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("assistant_hub_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("Reminders", "History", "Names", "Terminal").forEach { t ->
                    com.example.ui.components.LiquidGlassChip(
                        label = t,
                        selected = tab == t,
                        onClick = { tab = t }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                androidx.compose.material3.OutlinedButton(
                    onClick = onOpenBrowser,
                    modifier = Modifier.weight(1f).testTag("hub_open_browser_btn")
                ) { Text("Agent Browser") }
                androidx.compose.material3.OutlinedButton(
                    onClick = onOpenDialer,
                    modifier = Modifier.weight(1f).testTag("hub_open_dialer_btn")
                ) { Text("Dialer") }
            }

            when (tab) {
                "Reminders" -> {
                    var briefText by remember { mutableStateOf("") }
                    Button(
                        onClick = { scope.launch { briefText = reminderScheduler.buildMorningBrief() } },
                        modifier = Modifier.fillMaxWidth().testTag("morning_brief_button")
                    ) { Text("Generate Morning Brief") }
                    if (briefText.isNotBlank()) {
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                            Text(briefText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = reminderTitle,
                            onValueChange = { reminderTitle = it },
                            placeholder = { Text("Reminder...") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = reminderMins,
                            onValueChange = { reminderMins = it.filter(Char::isDigit) },
                            label = { Text("Min") },
                            singleLine = true,
                            modifier = Modifier.weight(0.32f)
                        )
                        Button(
                            onClick = {
                                val mins = reminderMins.toLongOrNull()?.coerceAtLeast(1L) ?: 10L
                                val t = reminderTitle.trim()
                                if (t.isNotBlank()) {
                                    scope.launch {
                                        reminderScheduler.scheduleReminder(t, System.currentTimeMillis() + mins * 60_000L)
                                        reminderTitle = ""
                                    }
                                }
                            }
                        ) { Icon(Icons.Filled.Add, contentDescription = "Add reminder") }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(reminders, key = { it.id }) { rem ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(rem.title, fontWeight = FontWeight.SemiBold)
                                        Text("Nudges: ${rem.nudgeCount} • ${if (rem.done) "Done" else "Pending"}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (!rem.done) {
                                        IconButton(onClick = { scope.launch { memoryStore.markReminderDone(rem.id) } }) {
                                            Icon(Icons.Filled.Check, contentDescription = "Done")
                                        }
                                    }
                                    IconButton(onClick = { scope.launch { memoryStore.deleteReminder(rem.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                                    }
                                }
                            }
                        }
                    }
                }

                "History" -> {
                    val hubContext = androidx.compose.ui.platform.LocalContext.current
                    var skillName by remember { mutableStateOf("") }
                    var undoStatus by remember { mutableStateOf("") }
                    var teachingActive by remember { mutableStateOf(com.example.assistant.TeachingRecorder.isRecording) }
                    var taughtCount by remember { mutableStateOf(com.example.assistant.TeachingRecorder.stepCount()) }
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Show & Teach Mode (सिखाओ)", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Ek baar kaam karke dikhao — Vayu normalized 0–1 steps save karega (password, OTP, card aur message body kabhi record nahi honge).",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = {
                                        if (teachingActive) {
                                            val steps = com.example.assistant.TeachingRecorder.stop()
                                            teachingActive = false
                                            taughtCount = steps.size
                                            if (steps.isNotEmpty()) {
                                                val pkg = com.example.assistant.TeachingRecorder.rootPackageName
                                                val name = skillName.trim().ifBlank { "Taught ${pkg.substringAfterLast('.').ifBlank { "Skill" }} (${steps.size})" }
                                                val json = com.example.assistant.TeachingRecorder.toStepsJson(steps)
                                                scope.launch {
                                                    memoryStore.saveSkill(name, pkg, json)
                                                    val app = hubContext.applicationContext as? com.example.VayuApplication
                                                    val actionKeys = steps.map { st ->
                                                        com.example.rl.RlStateEncoder.normalizeActionKey(
                                                            actionName = st.action,
                                                            targetLabel = st.label
                                                        )
                                                    }
                                                    runCatching {
                                                        app?.rlEngine?.seedFromTeaching(
                                                            packageName = pkg,
                                                            screenType = "general_ui",
                                                            actionKeys = actionKeys,
                                                            ownPackageName = hubContext.packageName
                                                        )
                                                    }
                                                    skillName = ""
                                                    undoStatus = "Saved taught skill '$name' (${steps.size} steps)"
                                                }
                                            } else {
                                                undoStatus = "Teach mode stopped (0 steps recorded)"
                                            }
                                        } else {
                                            com.example.assistant.TeachingRecorder.start { c -> taughtCount = c }
                                            teachingActive = true
                                            taughtCount = 0
                                            undoStatus = "Recording... app mein kaam karke wapas Stop dabao."
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("teach_mode_toggle_btn")
                                ) {
                                    Text(if (teachingActive) "Stop & Save Skill ($taughtCount steps)" else "Start Teach Mode (सिखाना शुरू करें)")
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                val ok = com.example.accessibility.VayuAccessibilityService.instance?.performGlobal("back") == true
                                undoStatus = if (ok) "Undo sent: navigated back." else "Accessibility service not ready for Undo."
                            },
                            modifier = Modifier.testTag("history_undo_button")
                        ) { Text("Undo Last") }
                        OutlinedTextField(
                            value = skillName,
                            onValueChange = { skillName = it },
                            placeholder = { Text("Save as skill...") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val clean = skillName.trim()
                                if (clean.isNotBlank() && history.isNotEmpty()) {
                                    val steps = history.take(5).reversed().joinToString(" -> ") { "${it.actionName}:${it.targetLabel}" }
                                    val pkg = history.first().packageName
                                    scope.launch {
                                        memoryStore.saveSkill(clean, pkg, steps)
                                        val app = hubContext.applicationContext as? com.example.VayuApplication
                                        val actionKeys = history.take(5).reversed().map { h ->
                                            com.example.rl.RlStateEncoder.normalizeActionKey(
                                                actionName = h.actionName,
                                                targetLabel = h.targetLabel
                                            )
                                        }
                                        runCatching {
                                            app?.rlEngine?.seedFromTeaching(
                                                packageName = pkg,
                                                screenType = "general_ui",
                                                actionKeys = actionKeys,
                                                ownPackageName = hubContext.packageName
                                            )
                                        }
                                        skillName = ""
                                        undoStatus = "Saved skill '$clean'"
                                    }
                                }
                            }
                        ) { Icon(Icons.Filled.Add, contentDescription = "Save skill") }
                    }
                    if (undoStatus.isNotBlank()) {
                        Text(undoStatus, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Text("Action History (${history.size}) • Saved Skills (${skills.size})", style = MaterialTheme.typography.labelLarge)
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(history, key = { it.id }) { h ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text("${h.actionName} ${h.targetLabel}", fontWeight = FontWeight.SemiBold)
                                    Text("${h.packageName} • ${h.result}", style = MaterialTheme.typography.bodySmall)
                                    if (h.undoHint.isNotBlank()) {
                                        Text("Undo hint: ${h.undoHint}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }

                "Names" -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = aliasInput,
                            onValueChange = { aliasInput = it },
                            placeholder = { Text("Nickname") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = realNameInput,
                            onValueChange = { realNameInput = it },
                            placeholder = { Text("Real name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            scope.launch {
                                memoryStore.saveNickname(aliasInput, realNameInput)
                                aliasInput = ""
                                realNameInput = ""
                            }
                        }) { Icon(Icons.Filled.Add, contentDescription = "Save") }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(nicknames, key = { it.alias }) { nn ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${nn.alias} → ${nn.realName}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { scope.launch { memoryStore.deleteNickname(nn.alias) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    Text(
                        "Safe Read-Only Terminal (allowlisted diagnostic commands only — destructive/reset commands hard-blocked).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = termInput,
                            onValueChange = { termInput = it },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("terminal_command_input")
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    val res = SafeTerminalExecutor.execute(termInput)
                                    termOutput = if (!res.allowed) "BLOCKED: ${res.error}"
                                    else if (res.error.isNotBlank()) "ERR (${res.exitCode}): ${res.error}"
                                    else res.output.ifBlank { "(exit ${res.exitCode}, empty output)" }
                                }
                            },
                            modifier = Modifier.testTag("terminal_run_button")
                        ) { Icon(Icons.Filled.Terminal, contentDescription = "Run") }
                    }
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text(
                            termOutput.ifBlank { "Try: getprop ro.product.model | uname -a | date | dumpsys battery | df -h" },
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }
    }
}
