package com.example.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.keys.ApiKeyEntry
import com.example.keys.KeyHealth
import com.example.keys.KeyManager
import com.example.keys.KeyParser
import com.example.keys.KeyRole
import com.example.keys.ModelTier
import com.example.keys.ParsedBulkKey
import com.example.ui.components.GlassCard
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeysScreen(
    keys: List<ApiKeyEntry>,
    keyManager: KeyManager,
    isTestingAll: Boolean,
    pinnedControlModel: String,
    pinnedLiveModel: String,
    onPinModel: (modelId: String, isLive: Boolean) -> Unit,
    onSetKeyRole: (entryId: String, role: KeyRole) -> Unit,
    onAddBulkKeys: (List<ParsedBulkKey>) -> Unit,
    onTestAll: () -> Unit,
    onMoveKey: (String, Boolean) -> Unit,
    onDeleteKey: (String) -> Unit,
    onResetCooldowns: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    var bulkText by remember { mutableStateOf("") }
    var reviewList by remember { mutableStateOf<List<ParsedBulkKey>>(emptyList()) }
    var keyFeedbackBanner by remember { mutableStateOf<String?>(null) }
    val saveError by keyManager.lastSaveErrorFlow.collectAsState()
    val poolSummary = remember(keys, keyManager.usageFlow.collectAsState().value) { keyManager.getRolePoolSummary() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 20.dp, end = 20.dp, top = 14.dp, bottom = 26.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("API Keys", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "Stored in EncryptedSharedPreferences. Never backed up or logged.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Bulk key paste entry
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Bulk Add Keys (5–7 at once)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Paste one per line: key, OR provider, project label, key",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = bulkText,
                        onValueChange = { bulkText = it },
                        placeholder = {
                            Text(
                                "gemini, proj-a, AIza...\nopenrouter, proj-b, sk-or-...\nollama, local, http://127.0.0.1:11434",
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bulk_keys_input")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val parsed = KeyParser.parseBulkText(bulkText)
                                if (parsed.isNotEmpty()) reviewList = parsed
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("parse_bulk_keys_button")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Review (${bulkText.lines().count { it.isNotBlank() }})")
                        }
                        OutlinedButton(
                            onClick = onTestAll,
                            enabled = keys.isNotEmpty() && !isTestingAll,
                            modifier = Modifier.testTag("test_all_keys_button")
                        ) {
                            if (isTestingAll) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Test All")
                        }
                    }
                }
            }
        }

        // Review parsed keys before saving
        if (reviewList.isNotEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), accentBorder = accent.copy(alpha = 0.6f)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Review ${reviewList.size} Parsed Keys", style = MaterialTheme.typography.titleMedium, color = accent)
                        reviewList.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(item.provider.label, style = MaterialTheme.typography.labelSmall, color = accent)
                                OutlinedTextField(
                                    value = item.projectLabel,
                                    onValueChange = { newLabel ->
                                        reviewList = reviewList.toMutableList().apply {
                                            this[idx] = item.copy(projectLabel = newLabel)
                                        }
                                    },
                                    label = { Text("Project") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { reviewList = emptyList() }, modifier = Modifier.weight(1f)) {
                                Text("Cancel")
                            }
                            Button(
                                onClick = {
                                    val res = keyManager.addKeys(reviewList)
                                    keyFeedbackBanner = when {
                                        res.saveError != null -> "Save failed: ${res.saveError}"
                                        res.skippedDuplicates > 0 -> "Added ${res.added}, skipped ${res.skippedDuplicates} duplicate(s)."
                                        else -> "Added ${res.added} key(s)."
                                    }
                                    reviewList = emptyList()
                                    bulkText = ""
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = StatusEmerald, contentColor = MaterialTheme.colorScheme.onPrimary),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("save_reviewed_keys_button")
                            ) {
                                Text("Save All", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // R9c.7: Duplicate skipped or save error feedback
        if (!keyFeedbackBanner.isNullOrBlank() || !saveError.isNullOrBlank()) {
            item {
                val isErr = !saveError.isNullOrBlank() || keyFeedbackBanner?.startsWith("Save failed") == true
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (!saveError.isNullOrBlank()) "Save error: $saveError" else keyFeedbackBanner.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isErr) StatusRose else StatusEmerald,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            keyFeedbackBanner = null
                            keyManager.clearSaveError()
                        }) { Text("OK") }
                    }
                }
            }
        }

        // R9c.1 & R9c.6: Role pool summary, low-spare warnings, Suggest Roles & Reset Cooldowns
        if (keys.isNotEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Voice ready ${poolSummary.voiceReady} • Vision ready ${poolSummary.visionReady} • Research ready ${poolSummary.researchReady} • Auto ${poolSummary.autoReady}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        poolSummary.warnings.forEach { warn ->
                            Text(
                                "⚠ $warn",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusAmber
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${keys.size} Keys", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            if (keys.size >= 3) {
                                OutlinedButton(
                                    onClick = {
                                        val changed = keyManager.suggestRoles()
                                        keyFeedbackBanner = "Suggested roles applied to $changed key(s)."
                                    },
                                    modifier = Modifier.testTag("suggest_roles_button")
                                ) {
                                    Text("Suggest roles")
                                }
                            }
                            OutlinedButton(onClick = onResetCooldowns) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Reset")
                            }
                        }
                    }
                }
            }
        }

        // Empty state
        if (keys.isEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = accent, modifier = Modifier.size(40.dp))
                        Text("No keys yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Paste one or more API keys above to enable automatic failover and quota tracking.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(keys, key = { it.id }) { entry ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val keyDotColor = when (entry.lastTestOk) {
                                    true -> StatusEmerald
                                    false -> StatusRose
                                    null -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(keyDotColor))
                                Text(entry.provider.label, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "• ${entry.projectLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accent
                                )
                            }
                            Text(
                                "${entry.maskedKey()}  ${entry.lastTestMessage}".trim(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row {
                            IconButton(onClick = { onMoveKey(entry.id, true) }) {
                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { onMoveKey(entry.id, false) }) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { onDeleteKey(entry.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete key", tint = StatusRose, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    // Role assignment (Auto / Voice / Vision)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Role:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        KeyRole.entries.forEach { role ->
                            com.example.ui.components.LiquidGlassChip(
                                label = role.label,
                                selected = entry.role == role,
                                onClick = { onSetKeyRole(entry.id, role) },
                                testTag = "key_role_${entry.id}_${role.name.lowercase()}"
                            )
                        }
                    }

                    // Per-model usage counters, health colors, and tap/long-press to pin
                    entry.models.filterNot { ApiKeyEntry.isBlockedGemini20(it.modelId) }.forEach { model ->
                        val snap = keyManager.getUsageSnapshot(entry, model)
                        val dotColor = when {
                            snap.health == KeyHealth.HEALTHY && snap.isNearLimit -> StatusAmber
                            snap.health == KeyHealth.HEALTHY -> StatusEmerald
                            snap.health == KeyHealth.COOLING_RPM || snap.health == KeyHealth.MODEL_UNAVAILABLE -> StatusAmber
                            snap.health == KeyHealth.COOLING_DAILY || snap.health == KeyHealth.ERROR -> StatusRose
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val isLiveModel = model.tier == ModelTier.LIVE
                        val isPinned = if (isLiveModel) {
                            pinnedLiveModel.equals(model.modelId, ignoreCase = true)
                        } else {
                            pinnedControlModel.equals(model.modelId, ignoreCase = true)
                        }
                        var menuExpanded by remember(entry.id, model.modelId, model.tier) { mutableStateOf(false) }

                        Box(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .combinedClickable(
                                        onClick = { menuExpanded = true },
                                        onLongClick = { menuExpanded = true }
                                    )
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                                    Text(
                                        model.modelId,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (isPinned) {
                                        Icon(
                                            Icons.Rounded.PushPin,
                                            contentDescription = if (isLiveModel) "Pinned Live model" else "Pinned Control model",
                                            tint = accent,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                                Text(
                                    when {
                                        snap.health == KeyHealth.MODEL_UNAVAILABLE -> "Model unavailable"
                                        snap.health == KeyHealth.COOLING_DAILY -> if (snap.resetTimeFormatted.isNotBlank()) "Out for today until ${snap.resetTimeFormatted}" else "Out for today"
                                        snap.cooldownSecondsLeft > 0 -> "${snap.health.label} (${snap.cooldownSecondsLeft}s)"
                                        snap.isNearLimit -> "Near limit (~${snap.remainingEstimate} left)"
                                        else -> "${snap.usedToday} used • ~${snap.remainingEstimate} left"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = dotColor
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (isLiveModel) "Use this model (Live)" else "Use this model (Control)"
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(18.dp))
                                    },
                                    onClick = {
                                        onPinModel(model.modelId, isLiveModel)
                                        menuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}
