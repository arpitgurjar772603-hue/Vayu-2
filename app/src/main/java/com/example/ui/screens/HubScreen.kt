package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.AgentSettings
import com.example.core.InstantCommandRegistry
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.LiquidGlassToggle
import com.example.ui.components.LiquidGlassToggleRow

/**
 * Dedicated Hub tab organizing all Vayu tools, sub-screens, Agent Browser,
 * Skill Replay controls, and 148 searchable Instant Commands in Apple Liquid Glass.
 */
@Composable
fun HubScreen(
    settings: AgentSettings,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onOpenSubScreen: (String) -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenStudio: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    var searchQuery by remember { mutableStateOf("") }
    var editingCommandId by remember { mutableStateOf<String?>(null) }

    val filteredCommands = remember(searchQuery, InstantCommandRegistry.allCommands) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) InstantCommandRegistry.allCommands
        else InstantCommandRegistry.allCommands.filter { cmd ->
            cmd.title.lowercase().contains(q) ||
                cmd.group.title.lowercase().contains(q) ||
                cmd.triggers.any { it.lowercase().contains(q) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Hub", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(
                "All tools, browser, skills & ${InstantCommandRegistry.totalCount} instant commands.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Quick 2-column Liquid Glass Tool Grid
        val hubItems = listOf(
            HubTile("Memory & Vault", "Notes, RL & vault", Icons.Rounded.Memory, "memory_manager", Color(0xFF38BDF8)),
            HubTile("Pro Tools", "Termux, Server & checks", Icons.Rounded.Build, "pro_tools", Color(0xFF34D399)),
            HubTile("Explorer", "App maps & routes", Icons.Rounded.Explore, "explorer", Color(0xFFA78BFA)),
            HubTile("Research", "Deep web briefs", Icons.Rounded.Search, "research", Color(0xFFFBBF24)),
            HubTile("Messages", "Digest & replies", Icons.AutoMirrored.Rounded.Message, "messages", Color(0xFFFB7185)),
            HubTile("Life Log", "Activity & watcher", Icons.Rounded.History, "lifelog", Color(0xFF60A5FA)),
            HubTile("Jarvis Hub", "Reminders & daily", Icons.Rounded.AutoAwesome, "assistant_hub", Color(0xFFF472B6)),
            HubTile("Dialer", "Quick voice calls", Icons.Rounded.Call, "dialer", Color(0xFF2DD4BF))
        )

        hubItems.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                pair.forEach { tile ->
                    HubGlassTile(
                        tile = tile,
                        onClick = { onOpenSubScreen(tile.route) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("hub_tile_${tile.route}")
                    )
                }
            }
        }

        // Browser & 3D Studio shortcuts
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HubGlassTile(
                tile = HubTile("In-App Browser", "Live WebView session", Icons.Rounded.Public, "browser", accent),
                onClick = onOpenBrowser,
                modifier = Modifier.weight(1f).testTag("hub_open_browser_btn")
            )
            HubGlassTile(
                tile = HubTile("3D Orb Studio", "Galaxies & glass UI", Icons.Rounded.Language, "studio", Color(0xFF818CF8)),
                onClick = onOpenStudio,
                modifier = Modifier.weight(1f).testTag("hub_open_studio_btn")
            )
        }

        // In-App Agent Browser toggles (all 3D Liquid Glass toggles!)
        LiquidGlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Agent Browser", style = MaterialTheme.typography.titleMedium, color = accent, fontWeight = FontWeight.Bold)
                LiquidGlassToggleRow(
                    "Allow background browsing",
                    settings.browserBackgroundEnabled,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(browserBackgroundEnabled = v) } },
                    subtitle = "Load & extract pages off-screen while other apps stay in front"
                )
                LiquidGlassToggleRow(
                    "Show browser window by default",
                    settings.browserDefaultVisible,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(browserDefaultVisible = v) } }
                )
                LiquidGlassToggleRow(
                    "Clear cookies & history on close",
                    settings.browserClearOnExit,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(browserClearOnExit = v) } }
                )
                LiquidGlassToggleRow(
                    "Desktop site mode",
                    settings.browserDesktopMode,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(browserDesktopMode = v) } }
                )
            }
        }

        // Teach Mode & Skill Replay
        LiquidGlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Teach Mode & Skill Replay", style = MaterialTheme.typography.titleMedium, color = accent, fontWeight = FontWeight.Bold)
                LiquidGlassToggleRow(
                    "Ask before running a saved skill",
                    settings.askBeforeRunningSkill,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(askBeforeRunningSkill = v) } }
                )
                Text(
                    "Skill replay speed: ${String.format("%.1f", settings.skillReplaySpeed)}x",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.skillReplaySpeed,
                    onValueChange = { v -> onUpdateSettings { it.copy(skillReplaySpeed = v.coerceIn(0.5f, 2.0f)) } },
                    valueRange = 0.5f..2.0f,
                    steps = 2
                )
                LiquidGlassToggleRow(
                    "Clipboard → Catalog auto-save",
                    settings.clipboardCatalogAutoSave,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(clipboardCatalogAutoSave = v) } },
                    subtitle = "OTP & card numbers are always skipped"
                )
            }
        }

        // Instant Commands (148 built-in offline commands)
        LiquidGlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Instant Commands (${InstantCommandRegistry.totalCount})",
                    style = MaterialTheme.typography.titleMedium,
                    color = accent,
                    fontWeight = FontWeight.Bold
                )
                LiquidGlassToggleRow(
                    "Enable instant commands",
                    settings.instantCommandsEnabled,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(instantCommandsEnabled = v) } },
                    subtitle = "Zero-wait local execution without calling Gemini"
                )
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search ${InstantCommandRegistry.totalCount} commands…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("instant_commands_search")
                )
                Text(
                    "Showing ${filteredCommands.size} of ${InstantCommandRegistry.totalCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    filteredCommands.forEach { cmd ->
                        val enabled = cmd.id !in settings.disabledInstantCommandIds
                        val customText = settings.customInstantPhrases[cmd.id].orEmpty()
                        val isEditing = editingCommandId == cmd.id

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
                            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                        Text(cmd.title, style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            "${cmd.group.title} • ${cmd.triggers.take(3).joinToString(", ")}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (customText.isNotBlank()) {
                                            Text("Custom: $customText", style = MaterialTheme.typography.labelSmall, color = accent)
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { editingCommandId = if (isEditing) null else cmd.id }) {
                                            Icon(
                                                Icons.Rounded.Edit,
                                                contentDescription = "Edit custom phrase for ${cmd.title}",
                                                tint = if (isEditing) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        LiquidGlassToggle(
                                            checked = enabled,
                                            enabled = settings.instantCommandsEnabled,
                                            onCheckedChange = { on ->
                                                onUpdateSettings { s ->
                                                    val nextDisabled = if (on) s.disabledInstantCommandIds - cmd.id
                                                    else s.disabledInstantCommandIds + cmd.id
                                                    s.copy(disabledInstantCommandIds = nextDisabled)
                                                }
                                            }
                                        )
                                    }
                                }
                                if (isEditing) {
                                    Spacer(Modifier.height(6.dp))
                                    OutlinedTextField(
                                        value = customText,
                                        onValueChange = { v ->
                                            onUpdateSettings { s ->
                                                val map = s.customInstantPhrases.toMutableMap()
                                                if (v.isBlank()) map.remove(cmd.id) else map[cmd.id] = v
                                                s.copy(customInstantPhrases = map)
                                            }
                                        },
                                        label = { Text("Custom phrase (comma-separated)") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

private data class HubTile(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val route: String,
    val tint: Color
)

@Composable
private fun HubGlassTile(
    tile: HubTile,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    LiquidGlassCard(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        accentBorder = tile.tint.copy(alpha = 0.35f),
        contentPadding = 14.dp
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(tile.tint.copy(alpha = 0.36f), tile.tint.copy(alpha = 0.14f))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(tile.icon, contentDescription = tile.title, tint = tile.tint, modifier = Modifier.size(20.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(tile.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    tile.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}
