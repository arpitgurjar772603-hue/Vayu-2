package com.example.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.telephony.TelephonyManager
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.UiElement
import kotlin.math.max

/**
 * Box metadata used by the click-through Set-of-Mark element debug overlay.
 */
data class DebugOverlayBox(
    val index: Int,
    val label: String,
    val leftNorm: Float,
    val topNorm: Float,
    val rightNorm: Float,
    val bottomNorm: Float,
    val kind: String // "click", "edit", "scroll"
)

object DebugElementOverlayBuilder {
    internal fun isScrollable(el: UiElement): Boolean {
        val c = el.className.lowercase()
        return c.contains("scroll") || c.contains("recycler") || c.contains("listview") || c.contains("viewpager")
    }

    fun fromSnapshot(snapshot: ScreenSnapshot, maxBoxes: Int = 80): List<DebugOverlayBox> {
        val w = snapshot.widthPx.coerceAtLeast(1).toFloat()
        val h = snapshot.heightPx.coerceAtLeast(1).toFloat()
        val boxes = mutableListOf<DebugOverlayBox>()
        snapshot.elements.forEach { el ->
            val scroll = isScrollable(el)
            if (!el.clickable && !el.editable && !scroll) return@forEach
            if (el.bounds.width() <= 4 || el.bounds.height() <= 4) return@forEach
            val kind = when {
                el.editable -> "edit"
                scroll -> "scroll"
                else -> "click"
            }
            boxes.add(
                DebugOverlayBox(
                    index = el.index,
                    label = el.label.take(18),
                    leftNorm = (el.bounds.left / w).coerceIn(0f, 1f),
                    topNorm = (el.bounds.top / h).coerceIn(0f, 1f),
                    rightNorm = (el.bounds.right / w).coerceIn(0f, 1f),
                    bottomNorm = (el.bounds.bottom / h).coerceIn(0f, 1f),
                    kind = kind
                )
            )
            if (boxes.size >= maxBoxes) return@forEach
        }
        return boxes
    }
}

/**
 * Portal-inspired UI tree filter: removes tiny (<1% screen area) or non-interactive decorative
 * nodes by default to save tokens, while allowing [fullTree] = true on demand.
 */
object FilteredTreeBuilder {
    data class Result(
        val elements: List<UiElement>,
        val droppedCount: Int,
        val totalCount: Int,
        val filtered: Boolean
    )

    fun filter(
        snapshot: ScreenSnapshot,
        minAreaFraction: Float = 0.01f,
        fullTree: Boolean = false
    ): Result {
        val total = snapshot.elements.size
        if (fullTree || snapshot.widthPx <= 0 || snapshot.heightPx <= 0) {
            return Result(snapshot.elements, 0, total, filtered = false)
        }
        val screenArea = (snapshot.widthPx.toFloat() * snapshot.heightPx.toFloat()).coerceAtLeast(1f)
        val kept = snapshot.elements.filter { el ->
            // Always keep editable, clickable with text, or scrollable containers
            if (el.editable || DebugElementOverlayBuilder.isScrollable(el)) return@filter true
            val areaFrac = (el.bounds.width().coerceAtLeast(0).toFloat() * el.bounds.height().coerceAtLeast(0).toFloat()) / screenArea
            val hasMeaningfulLabel = el.label.isNotBlank() && el.label.length >= 2
            (el.clickable && (areaFrac >= minAreaFraction * 0.25f || hasMeaningfulLabel)) ||
                (areaFrac >= minAreaFraction && hasMeaningfulLabel)
        }
        return Result(
            elements = kept,
            droppedCount = (total - kept.size).coerceAtLeast(0),
            totalCount = total,
            filtered = true
        )
    }

    fun toCompactText(snapshot: ScreenSnapshot, fullTree: Boolean = false): String {
        val res = filter(snapshot, fullTree = fullTree)
        val header = if (res.filtered) {
            "TREE (filtered ${res.elements.size}/${res.totalCount}, dropped ${res.droppedCount} tiny/decorative; use get_full_tree if needed)"
        } else {
            "TREE (full ${res.totalCount} elements)"
        }
        val lines = res.elements.joinToString("\n") { el ->
            val flags = buildString {
                if (el.clickable) append("C")
                if (el.editable) append("E")
                if (DebugElementOverlayBuilder.isScrollable(el)) append("S")
            }
            val cx = if (snapshot.widthPx > 0) "%.2f".format(el.bounds.centerX().toFloat() / snapshot.widthPx) else "0"
            val cy = if (snapshot.heightPx > 0) "%.2f".format(el.bounds.centerY().toFloat() / snapshot.heightPx) else "0"
            "#${el.index} [$flags] (${cx},${cy}) ${el.label.take(60)}"
        }
        return "$header\n$lines"
    }
}

/**
 * Portal-inspired structured phone state snapshot separate from the element tree.
 */
data class PhoneStateSnapshot(
    val foregroundPackage: String,
    val focusedElement: String,
    val keyboardOpen: Boolean,
    val screenInteractive: Boolean,
    val orientation: String,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val networkConnected: Boolean,
    val mediaPlaying: Boolean,
    val inCall: Boolean,
    val imeActive: Boolean
) {
    fun toPromptLine(): String =
        "PHONE_STATE pkg=$foregroundPackage focused=\"${focusedElement.take(40)}\" " +
            "kb=$keyboardOpen awake=$screenInteractive orient=$orientation " +
            "bat=${batteryPercent}%${if (isCharging) "+" else ""} net=$networkConnected " +
            "media=$mediaPlaying call=$inCall vayuIme=$imeActive"
}

object PhoneStateProvider {
    fun capture(
        context: Context,
        snapshot: ScreenSnapshot?,
        keyboardOpen: Boolean,
        vayuImeActive: Boolean
    ): PhoneStateSnapshot {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        val batIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val netOk = runCatching {
            val net = cm?.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)

        val orient = when (context.resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> "landscape"
            else -> "portrait"
        }
        val focused = snapshot?.elements?.firstOrNull { it.editable }?.label.orEmpty()
        @Suppress("DEPRECATION")
        val inCall = runCatching {
            am?.mode == AudioManager.MODE_IN_CALL || tm?.callState == TelephonyManager.CALL_STATE_OFFHOOK
        }.getOrDefault(false)
        val media = runCatching { am?.isMusicActive == true }.getOrDefault(false)

        return PhoneStateSnapshot(
            foregroundPackage = snapshot?.packageName.orEmpty().ifBlank { "unknown" },
            focusedElement = focused,
            keyboardOpen = keyboardOpen,
            screenInteractive = runCatching { pm?.isInteractive != false }.getOrDefault(true),
            orientation = orient,
            batteryPercent = pct,
            isCharging = charging,
            networkConnected = netOk,
            mediaPlaying = media,
            inCall = inCall,
            imeActive = vayuImeActive
        )
    }
}

/**
 * Keep-screen-awake watchdog for long tasks so Android never locks or sleeps mid-execution.
 */
class ScreenAwakeWatchdog(private val context: Context) {
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile var isHolding: Boolean = false
        private set

    fun acquire(timeoutMs: Long = 10 * 60_000L) {
        val safeTimeout = max(30_000L, timeoutMs.coerceAtMost(30 * 60_000L))
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (wakeLock == null) {
                @Suppress("DEPRECATION")
                wakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "Vayu:LongTaskWatchdog"
                ).apply { setReferenceCounted(false) }
            }
            wakeLock?.acquire(safeTimeout)
            isHolding = true
        }
    }

    fun release() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        isHolding = false
    }
}
