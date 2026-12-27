package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.data.ActionLogEntity
import com.example.ui.components.GlassCard
import com.example.ui.components.LiquidGlassToggle
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    logs: List<ActionLogEntity>,
    loggingEnabled: Boolean,
    onToggleLogging: (Boolean) -> Unit,
    onClearLogs: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Action Log", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "Keys and tokens are automatically redacted.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiquidGlassToggle(checked = loggingEnabled, onCheckedChange = onToggleLogging)
                IconButton(onClick = onClearLogs) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear logs", tint = StatusRose)
                }
            }
        }

        if (logs.isEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (loggingEnabled) "No actions recorded yet. Run a voice or text command to see trace steps here."
                    else "Debug logging is turned off.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp)
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 18.dp)
            ) {
                items(logs, key = { it.id }) { item ->
                    val lvlColor = when (item.level) {
                        "WARN" -> StatusAmber
                        "ERROR" -> StatusRose
                        else -> StatusEmerald
                    }
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val isInstant = item.tag.equals("INSTANT", ignoreCase = true) ||
                                item.modelLabel.equals("instant", ignoreCase = true)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("${item.tag} • ${item.level}", style = MaterialTheme.typography.labelSmall, color = lvlColor)
                                    if (isInstant) {
                                        androidx.compose.material3.Surface(
                                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                            color = StatusEmerald.copy(alpha = 0.2f),
                                            border = androidx.compose.foundation.BorderStroke(0.75.dp, StatusEmerald.copy(alpha = 0.7f))
                                        ) {
                                            Text(
                                                "instant",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = StatusEmerald,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                                Text(fmt.format(Date(item.timestampMs)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(item.message, style = MaterialTheme.typography.bodyMedium)
                            if (item.modelLabel.isNotBlank() && !isInstant) {
                                Text(item.modelLabel, style = MaterialTheme.typography.labelSmall, color = accent)
                            }
                        }
                    }
                }
            }
        }
    }
}
