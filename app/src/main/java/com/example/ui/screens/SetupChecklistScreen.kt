package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import com.example.terminal.ShizukuBridge
import com.example.terminal.TermuxExecutor
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.accessibility.VayuAccessibilityService
import com.example.capture.MediaProjectionRequestActivity
import com.example.ui.components.GlassCard
import com.example.ui.theme.StatusEmerald

@Composable
fun SetupChecklistScreen(
    accent: Color,
    mediaProjectionReady: Boolean,
    onContinue: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    val btLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    val calendarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    val phonePermsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshTick++ }

    val contactsPermsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshTick++ }

    val accGranted = remember(refreshTick) { VayuAccessibilityService.instance != null }
    val overlayGranted = remember(refreshTick) { Settings.canDrawOverlays(context) }
    val micGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val btNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val btGranted = remember(refreshTick) {
        if (btNeeded) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
    }
    val notifGranted = remember(refreshTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }
    val calendarGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    }
    val phoneGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }
    val contactsGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }
    val batteryUnrestricted = remember(refreshTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }
    val shizukuStatus = remember(refreshTick) { ShizukuBridge.checkStatus(context) }
    val termuxStatus = remember(refreshTick) { TermuxExecutor.checkSetup(context) }

    val itemsCount = if (btNeeded) 9 else 8
    val doneCount = buildList {
        add(accGranted)
        add(overlayGranted)
        add(micGranted)
        if (btNeeded) add(btGranted)
        add(notifGranted)
        add(calendarGranted)
        add(phoneGranted)
        add(contactsGranted)
        add(mediaProjectionReady)
    }.count { it }
    val progress by animateFloatAsState(doneCount.toFloat() / itemsCount, tween(450), label = "ring")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Setup Checklist", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "Grant permissions to let Vayu see and control your screen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box(modifier = Modifier.size(66.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawArc(
                        color = accent.copy(alpha = 0.2f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = if (doneCount == itemsCount) StatusEmerald else accent,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
                Text("$doneCount/$itemsCount", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
        }

        ChecklistRow(
            icon = Icons.Rounded.Accessibility,
            title = "Accessibility Service",
            subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                "Sideloaded on Android 13+? First open App Info → ⋮ → Allow restricted settings, then enable Vayu."
            } else {
                "Required to read the UI tree and perform taps and swipes."
            },
            granted = accGranted,
            accent = accent,
            actionLabel = if (accGranted) "Enabled" else "Open Settings",
            onAction = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            secondaryLabel = if (!accGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) "App Info" else null,
            onSecondary = {
                openAppInfo(context)
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.Layers,
            title = "Display Over Other Apps",
            subtitle = "Shows the floating bubble, live orb, and Stop button.",
            granted = overlayGranted,
            accent = accent,
            actionLabel = if (overlayGranted) "Allowed" else "Allow",
            onAction = {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                context.startActivity(intent)
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.Mic,
            title = "Microphone",
            subtitle = "Lets you speak commands in English, Hindi, or Hinglish.",
            granted = micGranted,
            accent = accent,
            actionLabel = if (micGranted) "Granted" else "Grant",
            onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        )

        if (btNeeded) {
            ChecklistRow(
                icon = Icons.Rounded.BluetoothAudio,
                title = "Bluetooth Headset Mic",
                subtitle = "Optional. Allows Vayu to use your Bluetooth headset microphone during Live voice.",
                granted = btGranted,
                accent = accent,
                actionLabel = if (btGranted) "Granted" else "Allow",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        btLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                }
            )
        }

        ChecklistRow(
            icon = Icons.Rounded.Notifications,
            title = "Notifications",
            subtitle = "Keeps the persistent session bar with Stop visible.",
            granted = notifGranted,
            accent = accent,
            actionLabel = if (notifGranted) "Granted" else "Grant",
            onAction = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.CalendarMonth,
            title = "Calendar (Morning Brief)",
            subtitle = "Optional. Lets Vayu read today's meetings for your scheduled morning brief.",
            granted = calendarGranted,
            accent = accent,
            actionLabel = if (calendarGranted) "Granted" else "Grant",
            onAction = { calendarLauncher.launch(Manifest.permission.READ_CALENDAR) }
        )

        ChecklistRow(
            icon = Icons.Rounded.Call,
            title = "Phone and calls",
            subtitle = "Direct calls, call log, dual SIM, call controls, and auto-pause mic during calls.",
            granted = phoneGranted,
            accent = accent,
            actionLabel = if (phoneGranted) "Granted" else "Allow",
            onAction = {
                val req = buildList {
                    add(Manifest.permission.CALL_PHONE)
                    add(Manifest.permission.READ_PHONE_STATE)
                    add(Manifest.permission.READ_CALL_LOG)
                    add(Manifest.permission.WRITE_CALL_LOG)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        add(Manifest.permission.ANSWER_PHONE_CALLS)
                    }
                    add(Manifest.permission.SEND_SMS)
                    add(Manifest.permission.READ_SMS)
                }.toTypedArray()
                phonePermsLauncher.launch(req)
            },
            secondaryLabel = if (!phoneGranted) "App Settings" else null,
            onSecondary = { openAppInfo(context) }
        )

        ChecklistRow(
            icon = Icons.Rounded.Contacts,
            title = "Contacts",
            subtitle = "Lets Vayu resolve names in Hindi/English (Rahul, Mummy, Papa) and save contacts.",
            granted = contactsGranted,
            accent = accent,
            actionLabel = if (contactsGranted) "Granted" else "Allow",
            onAction = {
                contactsPermsLauncher.launch(
                    arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
                )
            },
            secondaryLabel = if (!contactsGranted) "App Settings" else null,
            onSecondary = { openAppInfo(context) }
        )

        ChecklistRow(
            icon = Icons.Rounded.Assistant,
            title = "Default Digital Assistant",
            subtitle = "Optional. Set Vayu as your default assistant for power-button long-press and assist gestures.",
            granted = false,
            accent = accent,
            actionLabel = "Open Assistant Settings",
            onAction = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                }.onFailure {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                }
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.Screenshot,
            title = "Screen Capture (Fallback)",
            subtitle = "Optional on Android 11+ (Accessibility handles it), useful for older devices or Live capture.",
            granted = mediaProjectionReady,
            accent = accent,
            actionLabel = if (mediaProjectionReady) "Ready" else "Enable",
            onAction = {
                context.startActivity(Intent(context, MediaProjectionRequestActivity::class.java))
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.BatterySaver,
            title = "Unrestricted Battery (Background)",
            subtitle = "Optional. Prevents Android from killing Vayu Live voice or overlay during long tasks.",
            granted = batteryUnrestricted,
            accent = accent,
            actionLabel = if (batteryUnrestricted) "Unrestricted" else "Ignore Optimization",
            onAction = {
                runCatching {
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                }.onFailure {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.Security,
            title = "Shizuku (Elevated Fallback)",
            subtitle = if (shizukuStatus.serviceRunning && shizukuStatus.permissionGranted) {
                "Active & granted: IME auto-switch, tap/swipe & Enter fallbacks ready."
            } else {
                "${shizukuStatus.summary} Start via Wireless Debugging inside Shizuku app."
            },
            granted = shizukuStatus.serviceRunning && shizukuStatus.permissionGranted,
            accent = accent,
            actionLabel = if (shizukuStatus.permissionGranted && shizukuStatus.serviceRunning) "Ready" else "Grant Shizuku",
            onAction = {
                ShizukuBridge.requestPermission()
                refreshTick++
            },
            secondaryLabel = "Open Shizuku",
            onSecondary = {
                ShizukuBridge.openShizukuApp(context)
            }
        )

        ChecklistRow(
            icon = Icons.Rounded.Terminal,
            title = "Termux & Termux:API",
            subtitle = if (termuxStatus.ready) {
                "Ready (RUN_COMMAND granted; ensure allow-external-apps=true in ~/.termux/termux.properties)."
            } else {
                "${termuxStatus.message} • RUN_COMMAND=${if (termuxStatus.permissionGranted) "yes" else "no"}"
            },
            granted = termuxStatus.ready,
            accent = accent,
            actionLabel = if (termuxStatus.ready) "Ready" else "App Info",
            onAction = { openAppInfo(context) }
        )

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onContinue,
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = accent),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .testTag("setup_continue_button")
        ) {
            Text(
                if (doneCount == itemsCount) "Finish Setup" else "Continue to Vayu",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    accent: Color,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null
) {
    val iconColor by animateColorAsState(if (granted) StatusEmerald else accent, label = "chk_c")
    GlassCard(accentBorder = if (granted) StatusEmerald.copy(alpha = 0.55f) else null) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(26.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (granted) "Granted" else "Not granted",
                    tint = iconColor
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (secondaryLabel != null && onSecondary != null) {
                    OutlinedButton(onClick = onSecondary, modifier = Modifier.weight(1f)) {
                        Text(secondaryLabel)
                    }
                }
                Button(
                    onClick = onAction,
                    enabled = !granted,
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(actionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun openAppInfo(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    context.startActivity(intent)
}
