package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.MemoryStore
import com.example.features.LifeLogTracker
import com.example.features.PhoneWatcher
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LifeLogScreen(
    lifeLogTracker: LifeLogTracker,
    phoneWatcher: PhoneWatcher,
    memoryStore: MemoryStore,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val logs by (memoryStore.lifeLogsFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    var paused by remember { mutableStateOf(lifeLogTracker.paused) }
    val health = remember(logs.size) { phoneWatcher.snapshot() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Life Log & Phone Nazar") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("lifelog_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Read-only Phone Nazar card
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Phone Nazar (Read-only)", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Battery: ${health.batteryPercent}%${if (health.isCharging) " (Charging)" else ""} • Temp: ${"%.1f".format(health.batteryTempC)}°C • Free: ${"%.1f".format(health.freeStorageGb)} GB • RAM: ${health.availableRamMb} MB",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (health.alerts.isNotEmpty()) {
                        Text(health.alerts.joinToString(" | "), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    paused = !paused
                    lifeLogTracker.paused = paused
                },
                modifier = Modifier.fillMaxWidth().testTag("lifelog_pause_button")
            ) {
                Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = null)
                Text(if (paused) " Resume Life Log" else " Pause Life Log")
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(logs, key = { it.id }) { log ->
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${log.eventType.uppercase()} • ${log.label}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                                Text(log.details, style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { scope.launch { memoryStore.deleteLifeLog(log.id) } }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}
