package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.MemoryStore
import com.example.features.ResearchEngine
import com.example.ui.components.LiquidGlassChip
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResearchScreen(
    researchEngine: ResearchEngine,
    memoryStore: MemoryStore,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val researchItems by (memoryStore.researchFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    val catalogItems by (memoryStore.catalogFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())

    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf("Research") }
    var savePhotoLocally by remember { mutableStateOf(true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Research & Catalog") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("research_back_button")) {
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Topic to research in background...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("research_query_input")
                )
                Button(
                    enabled = !busy && query.isNotBlank(),
                    onClick = {
                        val q = query.trim()
                        query = ""
                        busy = true
                        scope.launch {
                            runCatching { researchEngine.runResearch(q, savePhotoLocally = savePhotoLocally) }
                            busy = false
                        }
                    },
                    modifier = Modifier.testTag("research_go_button")
                ) {
                    Icon(Icons.Filled.Search, contentDescription = "Research")
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                listOf("Research", "Vayu ne kiya").forEach { label ->
                    LiquidGlassChip(
                        label = label,
                        selected = tab == label,
                        onClick = { tab = label },
                        testTag = "research_tab_${label.lowercase().replace(" ", "_")}"
                    )
                }
                LiquidGlassChip(
                    label = "Save photo",
                    selected = savePhotoLocally,
                    onClick = { savePhotoLocally = !savePhotoLocally },
                    testTag = "research_save_photo_chip"
                )
            }

            Spacer(Modifier.height(4.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == "Research") {
                    items(researchItems, key = { it.id }) { item ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.query, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    IconButton(onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.sourceUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        }
                                    }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open link") }
                                    IconButton(onClick = { scope.launch { memoryStore.deleteResearch(item.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                                    }
                                }
                                Text(item.summary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else {
                    items(catalogItems, key = { it.id }) { item ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(item.title, fontWeight = FontWeight.SemiBold)
                                        Text("${item.tag} • ${item.source}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    if (item.sourceUrl.isNotBlank()) {
                                        IconButton(onClick = {
                                            runCatching {
                                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.sourceUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                            }
                                        }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open") }
                                    }
                                    IconButton(onClick = { scope.launch { memoryStore.deleteCatalogItem(item.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                                    }
                                }
                                Text(item.content.take(300), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
