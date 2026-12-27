package com.example.features

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import com.example.core.AgentStateHolder
import com.example.data.MemoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class PhoneHealthSnapshot(
    val batteryPercent: Int,
    val isCharging: Boolean,
    val batteryTempC: Float,
    val freeStorageGb: Float,
    val availableRamMb: Long,
    val networkOnline: Boolean,
    val alerts: List<String>
)

/**
 * Read-only Phone Watcher ("Phone Nazar").
 * Monitors battery, temperature, storage, RAM, and network status without altering device settings.
 */
class PhoneWatcher(
    private val context: Context,
    private val memoryStore: MemoryStore,
    private val stateHolder: AgentStateHolder
) {
    private var watchJob: Job? = null

    fun snapshot(): PhoneHealthSnapshot {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100 / scale) else 100
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = tempTenths / 10f

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024f * 1024f * 1024f)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val availRamMb = mi.availMem / (1024L * 1024L)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNet = cm?.activeNetwork
        val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        val alerts = buildList {
            if (batteryPct <= 15 && !charging) add("Low battery ($batteryPct%) — auto-saving state")
            if (tempC >= 43f) add("High device temperature (${"%.1f".format(tempC)}°C)")
            if (freeGb < 2.0f) add("Low storage (${"%.1f".format(freeGb)} GB free)")
            if (availRamMb < 400L) add("Low available RAM (${availRamMb} MB)")
            if (!online) add("No internet connection")
        }

        return PhoneHealthSnapshot(
            batteryPercent = batteryPct,
            isCharging = charging,
            batteryTempC = tempC,
            freeStorageGb = freeGb,
            availableRamMb = availRamMb,
            networkOnline = online,
            alerts = alerts
        )
    }

    fun start(
        scope: CoroutineScope,
        intervalMs: Long = 120_000L,
        lowBatteryThresholdPercent: Int = 15,
        onLowBatteryAutoSave: (suspend () -> Unit)? = null
    ) {
        stop()
        watchJob = scope.launch(Dispatchers.IO) {
            while (true) {
                val snap = snapshot()
                stateHolder.update { it.copy(phoneWatcherAlertsCount = snap.alerts.size) }
                if (snap.alerts.isNotEmpty()) {
                    memoryStore.saveLifeLog(
                        eventType = "phone_alert",
                        label = "Phone Nazar (${snap.alerts.size} alerts)",
                        details = snap.alerts.joinToString(" | ")
                    )
                }
                if (snap.batteryPercent <= lowBatteryThresholdPercent && !snap.isCharging) {
                    onLowBatteryAutoSave?.invoke()
                }
                delay(intervalMs.coerceAtLeast(30_000L))
            }
        }
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
    }
}
