package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CallLog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallMissed
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.Call
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.CallLogEntry
import com.example.core.ContactResolver
import com.example.core.DirectPhoneController
import com.example.core.ResolvedContact
import com.example.ui.components.GlassCard
import com.example.ui.components.LiquidGlassChip
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DialerScreen(
    accent: Color,
    defaultSimSlot: String,
    onVoiceCall: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var tab by remember { mutableStateOf("Keypad") }
    var dialNumber by remember { mutableStateOf("") }
    var selectedSim by remember { mutableStateOf(if (defaultSimSlot == "ASK") "SIM 1" else defaultSimSlot) }
    var searchQuery by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    var selectedContact by remember { mutableStateOf<ResolvedContact?>(null) }
    var menuCallEntry by remember { mutableStateOf<CallLogEntry?>(null) }

    val simSlots = remember(refreshTick) { ContactResolver.listSimSlots(context) }
    val recents = remember(refreshTick) { ContactResolver.readCallLog(context, limit = 40) }
    val favorites = remember(refreshTick) { ContactResolver.listFavorites(context, limit = 24) }
    val contacts = remember(refreshTick, searchQuery) { ContactResolver.searchContacts(context, searchQuery, limit = 80) }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Vayu Dialer") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("dialer_back_btn")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onVoiceCall, modifier = Modifier.testTag("dialer_voice_btn")) {
                        Icon(Icons.Rounded.Mic, contentDescription = "Voice call command", tint = accent)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (statusBanner.isNotBlank()) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        statusBanner,
                        style = MaterialTheme.typography.bodySmall,
                        color = accent,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                listOf("Keypad", "Recents", "Favorites", "Contacts").forEach { t ->
                    LiquidGlassChip(
                        label = t,
                        selected = tab == t,
                        onClick = { tab = t; refreshTick++ },
                        testTag = "dialer_tab_${t.lowercase()}"
                    )
                }
            }

            when (tab) {
                "Keypad" -> {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                dialNumber.ifBlank { "Enter number" },
                                style = MaterialTheme.typography.headlineMedium,
                                color = if (dialNumber.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { if (dialNumber.isNotEmpty()) dialNumber = dialNumber.dropLast(1) },
                                modifier = Modifier.testTag("dialer_backspace_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = "Delete digit")
                            }
                        }
                    }

                    if (simSlots.size >= 2) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            simSlots.take(2).forEachIndexed { idx, sim ->
                                val tag = "SIM ${idx + 1}"
                                LiquidGlassChip(
                                    label = sim.label.take(12),
                                    selected = selectedSim == tag || selectedSim == "SIM${idx + 1}",
                                    onClick = { selectedSim = tag },
                                    testTag = "dialer_sim_${idx + 1}"
                                )
                            }
                        }
                    }

                    val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(keys) { digit ->
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .height(64.dp)
                                    .clickable { dialNumber += digit }
                                    .testTag("dialer_key_$digit")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(digit, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (dialNumber.isNotBlank()) {
                                val res = DirectPhoneController.callPhone(
                                    context = context,
                                    target = dialNumber,
                                    simHint = selectedSim,
                                    confirmMode = "NEVER"
                                )
                                statusBanner = res.message
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = StatusEmerald, contentColor = Color.Black),
                        shape = RoundedCornerShape(99.dp),
                        modifier = Modifier.fillMaxWidth().height(56.dp).testTag("dialer_call_btn")
                    ) {
                        Icon(Icons.Rounded.Call, contentDescription = "Call")
                        Spacer(Modifier.width(8.dp))
                        Text("Call", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                }

                "Recents" -> {
                    if (!ContactResolver.hasCallLogPermission(context)) {
                        Text(
                            "Call log permission missing. Grant it in Setup Checklist → Phone and calls.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            items(recents, key = { it.id }) { entry ->
                                val timeStr = remember(entry.dateMs) {
                                    SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(entry.dateMs))
                                }
                                GlassCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = {
                                                val res = DirectPhoneController.callPhone(context, entry.number, simHint = selectedSim, confirmMode = "NEVER")
                                                statusBanner = res.message
                                            },
                                            onLongClick = { menuCallEntry = entry }
                                        )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Icon(
                                            when (entry.type) {
                                                CallLog.Calls.MISSED_TYPE -> Icons.AutoMirrored.Rounded.CallMissed
                                                CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Rounded.CallMade
                                                else -> Icons.AutoMirrored.Rounded.CallReceived
                                            },
                                            contentDescription = entry.typeLabel,
                                            tint = if (entry.type == CallLog.Calls.MISSED_TYPE) StatusRose else accent
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(entry.name.ifBlank { entry.number }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${entry.typeLabel} • $timeStr • ${entry.durationSec}s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Icon(Icons.Rounded.Call, contentDescription = "Call back", tint = StatusEmerald)
                                    }
                                }
                            }
                        }
                    }
                }

                "Favorites" -> {
                    if (!ContactResolver.hasContactsPermission(context)) {
                        Text("Contacts permission missing. Grant READ_CONTACTS in Setup Checklist.")
                    } else if (favorites.isEmpty()) {
                        Text("No starred contacts yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(favorites, key = { "${it.contactId}_${it.normalizedNumber}" }) { c ->
                                GlassCard(
                                    modifier = Modifier.clickable {
                                        val res = DirectPhoneController.callPhone(context, c.number, simHint = selectedSim, confirmMode = "NEVER")
                                        statusBanner = res.message
                                    }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp).fillMaxWidth(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(shape = CircleShape, color = accent.copy(alpha = 0.2f), modifier = Modifier.size(48.dp)) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(Icons.Rounded.Star, contentDescription = null, tint = accent)
                                            }
                                        }
                                        Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(c.typeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search Hindi/English name or number...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("dialer_contact_search")
                    )
                    if (!ContactResolver.hasContactsPermission(context)) {
                        Text("Contacts permission missing. Grant READ_CONTACTS in Setup Checklist.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            items(contacts, key = { "${it.contactId}_${it.normalizedNumber}" }) { c ->
                                GlassCard(modifier = Modifier.fillMaxWidth().clickable { selectedContact = c }) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Icon(Icons.Rounded.Person, contentDescription = null, tint = accent)
                                        Column(Modifier.weight(1f)) {
                                            Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${c.typeLabel} • ${c.number}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        IconButton(onClick = {
                                            val res = DirectPhoneController.callPhone(context, c.number, simHint = selectedSim, confirmMode = "NEVER")
                                            statusBanner = res.message
                                        }) {
                                            Icon(Icons.Rounded.Call, contentDescription = "Call ${c.name}", tint = StatusEmerald)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedContact?.let { c ->
        AlertDialog(
            onDismissRequest = { selectedContact = null },
            title = { Text(c.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${c.typeLabel}: ${c.number}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            statusBanner = DirectPhoneController.callPhone(context, c.number, simHint = selectedSim, confirmMode = "NEVER").message
                            selectedContact = null
                        }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Call")
                        }
                        OutlinedButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${c.number}")))
                            }
                            selectedContact = null
                        }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Rounded.Message, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("SMS")
                        }
                    }
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, ContactResolver.contactLookupUri(c.contactId)))
                        }
                        selectedContact = null
                    }) { Text("Open in Google Contacts") }
                }
            },
            confirmButton = { TextButton(onClick = { selectedContact = null }) { Text("Close") } }
        )
    }

    menuCallEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { menuCallEntry = null },
            title = { Text(entry.name.ifBlank { entry.number }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${entry.number}"))) }
                        menuCallEntry = null
                    }) { Text("Send Message") }
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Phone", entry.number))
                        statusBanner = "Copied number"
                        menuCallEntry = null
                    }) { Text("Copy Number") }
                    TextButton(onClick = {
                        val ok = ContactResolver.addContact(context, entry.name.ifBlank { entry.number }, entry.number)
                        statusBanner = if (ok) "Added to contacts" else "Grant WRITE_CONTACTS to add contact"
                        menuCallEntry = null
                    }) { Text("Add to Contacts") }
                    TextButton(onClick = {
                        val ok = ContactResolver.deleteCallLogEntry(context, entry.id)
                        statusBanner = if (ok) "Deleted call log entry" else "Grant WRITE_CALL_LOG to delete"
                        refreshTick++
                        menuCallEntry = null
                    }) { Text("Delete from Recents", color = StatusRose) }
                }
            },
            confirmButton = { TextButton(onClick = { menuCallEntry = null }) { Text("Cancel") } }
        )
    }
}
