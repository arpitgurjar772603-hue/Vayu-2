package com.example.features

import android.annotation.SuppressLint
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.example.data.MemoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Tracks optional location dwell + foreground app usage stats into permanent Life Log.
 * Respects user pause toggle and configurable interval.
 */
class LifeLogTracker(
    private val context: Context,
    private val memoryStore: MemoryStore
) {
    private var trackerJob: Job? = null
    private var lastLocation: Location? = null
    private var lastDwellStartedMs: Long = 0L

    @Volatile
    var paused: Boolean = false

    @Volatile
    var currentActivity: String = "Stationary"
        private set

    private var onActivityChanged: ((String) -> Unit)? = null

    fun setActivityListener(listener: (String) -> Unit) {
        onActivityChanged = listener
    }

    fun start(scope: CoroutineScope, intervalMinutes: Int) {
        stop()
        val intervalMs = (intervalMinutes.coerceIn(5, 120)) * 60_000L
        trackerJob = scope.launch(Dispatchers.IO) {
            while (true) {
                if (!paused) {
                    recordLocationIfPermitted()
                    recordTopAppUsageIfPermitted()
                }
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        trackerJob?.cancel()
        trackerJob = null
    }

    @SuppressLint("MissingPermission")
    private suspend fun recordLocationIfPermitted() {
        val hasFine = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val loc = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .mapNotNull { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() }
            .maxByOrNull { it.time } ?: return

        val now = System.currentTimeMillis()
        val prev = lastLocation
        val movedMeters = if (prev != null) prev.distanceTo(loc) else 0f
        val dtSec = if (prev != null) ((loc.time - prev.time) / 1000f).coerceAtLeast(1f) else 60f
        val speedMps = if (loc.hasSpeed() && loc.speed > 0f) loc.speed else (movedMeters / dtSec)
        val activity = classifyActivity(speedMps, movedMeters, prev != null)
        currentActivity = activity
        onActivityChanged?.invoke(activity)

        val coords = "${"%.4f".format(loc.latitude)}, ${"%.4f".format(loc.longitude)}"
        if (prev != null && movedMeters < 50f) {
            val dwellMin = ((now - lastDwellStartedMs) / 60_000L).coerceAtLeast(0L)
            memoryStore.saveLifeLog(
                "location",
                "Stationary ($dwellMin min)",
                "Activity: $activity | Stayed $dwellMin min near $coords (acc ${loc.accuracy.roundToInt()}m)"
            )
        } else {
            val prevDwellMin = if (prev != null && lastDwellStartedMs > 0L) {
                ((now - lastDwellStartedMs) / 60_000L).coerceAtLeast(0L)
            } else 0L
            lastLocation = loc
            lastDwellStartedMs = now
            val speedKmh = (speedMps * 3.6f).roundToInt()
            val dwellNote = if (prevDwellMin > 0) " | Left prev place after ${prevDwellMin}m" else ""
            memoryStore.saveLifeLog(
                "location",
                "$activity (${movedMeters.roundToInt()}m)",
                "Speed ~${speedKmh} km/h | Near $coords$dwellNote"
            )
        }
    }

    private suspend fun recordTopAppUsageIfPermitted() {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return
        val now = System.currentTimeMillis()
        val stats = runCatching {
            usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 30 * 60_000L, now)
        }.getOrNull().orEmpty()
        val top = stats.filter { it.totalTimeInForeground > 15_000L }
            .sortedByDescending { it.totalTimeInForeground }
            .take(4)
        if (top.isEmpty()) return
        val summary = top.joinToString(", ") {
            val mins = (it.totalTimeInForeground / 60_000L).coerceAtLeast(1L)
            "${it.packageName.substringAfterLast('.')} (${mins}m)"
        }
        memoryStore.saveLifeLog("app_usage", "Recent app activity", summary)
    }

    companion object {
        /**
         * Classifies user motion strictly from location speed/displacement without needing extra Play Services SDKs.
         */
        fun classifyActivity(speedMps: Float, movedMeters: Float, hasPreviousFix: Boolean): String {
            if (!hasPreviousFix) return "Stationary"
            return when {
                movedMeters < 50f && speedMps < 0.8f -> "Stationary"
                speedMps >= 3.5f -> "In Vehicle"
                else -> "Walking"
            }
        }
    }
}
