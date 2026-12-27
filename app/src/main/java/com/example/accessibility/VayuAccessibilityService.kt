package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.Surface
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.VayuApplication
import com.example.assistant.TeachingRecorder
import com.example.core.FingerTrackVisual
import com.example.core.SafetyPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.hypot

data class UiElement(
    val index: Int,
    val text: String,
    val contentDesc: String,
    val viewId: String,
    val className: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val password: Boolean,
    val focused: Boolean,
    val checked: Boolean = false,
    val checkable: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val windowId: Int = -1,
    val windowLabel: String = "",
    val stableKey: String = ""
) {
    val label: String
        get() = text.ifBlank { contentDesc }.ifBlank { className.substringAfterLast('.') }

    fun toIndexedElement(packageName: String): IndexedElement = IndexedElement(
        index = index,
        label = label,
        text = text,
        contentDesc = contentDesc,
        viewId = viewId,
        bounds = ElementBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
        clickable = clickable,
        editable = editable,
        packageName = packageName,
        checked = checked,
        checkable = checkable,
        selected = selected,
        enabled = enabled,
        focused = focused,
        stableKey = stableKey,
        windowTitle = windowLabel
    )
}

object ScreenSnapshotHelpers {
    const val EMPTY_ELEMENTS_NOTE = "no accessibility elements on this screen, use the screenshot only"

    fun computeStableElementKey(
        viewId: String,
        className: String,
        label: String,
        left: Int,
        top: Int,
        windowLabel: String = ""
    ): String {
        val shortId = viewId.substringAfterLast('/').trim().lowercase()
        val shortCls = className.substringAfterLast('.').trim().lowercase()
        val lblSlug = label.trim().lowercase().replace(Regex("\\s+"), "_").take(28)
        val winPrefix = if (windowLabel.isNotBlank()) "${windowLabel.lowercase().take(10)}:" else ""
        val base = when {
            shortId.isNotEmpty() && lblSlug.isNotEmpty() -> "${shortId}_${lblSlug}"
            shortId.isNotEmpty() -> shortId
            lblSlug.isNotEmpty() -> "${shortCls}_${lblSlug}"
            else -> {
                val rl = (left / 20) * 20
                val rt = (top / 20) * 20
                "${shortCls}_${rl}_${rt}"
            }
        }
        return "$winPrefix$base"
    }

    /**
     * Prevents double-tapping toggles: if ACTION_CLICK returned true on a checkable element
     * and the screen comparator hasn't confirmed a change yet, do NOT fire a second real tap.
     */
    fun shouldFallbackToGestureTap(
        nodeClickReturnedTrue: Boolean,
        isCheckable: Boolean,
        screenChanged: Boolean
    ): Boolean {
        if (!nodeClickReturnedTrue) return true
        if (isCheckable) return false
        return !screenChanged
    }

    fun isSnapshotFresh(expectedSnapshotId: String?, expectedTreeSig: Int?, currentSnapshot: ScreenSnapshot): Boolean {
        if (!expectedSnapshotId.isNullOrBlank()) {
            val expectedSig = expectedSnapshotId.substringBefore('_').toIntOrNull()
            return if (expectedSig != null) expectedSig == currentSnapshot.treeSignature else expectedSnapshotId == currentSnapshot.snapshotId
        }
        if (expectedTreeSig != null) {
            return expectedTreeSig == currentSnapshot.treeSignature
        }
        return true
    }

    fun sortElementsReadingOrder(elements: List<UiElement>): List<UiElement> {
        return elements
            .sortedWith(compareBy<UiElement>({ it.bounds.top }, { it.bounds.left }))
            .mapIndexed { newIdx, el -> el.copy(index = newIdx) }
    }
}

data class ScreenSnapshot(
    val packageName: String,
    val widthPx: Int,
    val heightPx: Int,
    val elements: List<UiElement>,
    val isBlockedApp: Boolean,
    val treeSignature: Int,
    val capturedAtMs: Long = 0L,
    val windowCount: Int = 1,
    val snapshotId: String = "${treeSignature}_${capturedAtMs}"
) {
    fun toIndexedElements(): List<IndexedElement> = elements.map { it.toIndexedElement(packageName) }

    fun toCompactPromptText(): String = buildString {
        val winNote = if (windowCount > 1) " windows=$windowCount" else ""
        appendLine("Active app: $packageName (${widthPx}x${heightPx}) snapshot=$snapshotId$winNote")
        if (isBlockedApp) {
            appendLine("blocked protected app")
            return@buildString
        }
        if (elements.isEmpty()) {
            appendLine(ScreenSnapshotHelpers.EMPTY_ELEMENTS_NOTE)
            return@buildString
        }
        elements.forEach { el ->
            val cx = ((el.bounds.centerX().toFloat() / widthPx.coerceAtLeast(1)) * 1000).toInt()
            val cy = ((el.bounds.centerY().toFloat() / heightPx.coerceAtLeast(1)) * 1000).toInt()
            val flags = buildList {
                if (el.clickable) add("click")
                if (el.editable) add("edit")
                if (el.password) add("PASSWORD")
                if (el.focused) add("focus")
                if (el.checkable) add(if (el.checked) "checked" else "unchecked")
                else if (el.checked) add("checked")
                if (el.selected) add("selected")
                if (!el.enabled) add("disabled")
                if (el.windowLabel.isNotBlank()) add("win:${el.windowLabel}")
            }.joinToString(",")
            val keyPart = if (el.stableKey.isNotBlank()) " key=${el.stableKey}" else ""
            appendLine("[${el.index}]$keyPart (${cx},${cy}) ${el.label} {$flags}")
        }
    }.trim()
}

data class GestureOutcome(
    val completed: Boolean,
    val cancelled: Boolean,
    val retried: Boolean,
    val screenChange: String = "",
    val warning: String = ""
)

data class TapExecutionResult(
    val success: Boolean,
    val normX: Float,
    val normY: Float,
    val hitLabel: String,
    val snapped: Boolean,
    val cancelled: Boolean = false,
    val usedNodeClick: Boolean = false,
    val screenChange: String = "",
    val candidates: List<String> = emptyList(),
    val pixelX: Float = 0f,
    val pixelY: Float = 0f,
    val displayWidth: Int = 0,
    val displayHeight: Int = 0,
    val captureWidth: Int = 0,
    val captureHeight: Int = 0,
    val screenChanged: Boolean = false,
    val warning: String = ""
)

data class DisplayGeometry(
    val widthPx: Int,
    val heightPx: Int,
    val cutoutLeft: Int = 0,
    val cutoutTop: Int = 0,
    val cutoutRight: Int = 0,
    val cutoutBottom: Int = 0,
    val rotationDegrees: Int = 0
)

class VayuAccessibilityService : AccessibilityService() {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var reindexJob: Job? = null
    private val reindexRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val reindexPending = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var lastReindexMs: Long = 0L

    val screenHistory = ScreenHistory(maxEntries = 10)

    @Volatile
    private var liveElementIndex: List<IndexedElement> = emptyList()

    @Volatile
    private var liveIndexPackage: String = ""

    @Volatile
    var lastKnownTreeSignature: Int = 0
        private set

    @Volatile
    var lastScreenChangeMs: Long = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        (application as? VayuApplication)?.stateHolder?.update {
            it.copy(accessibilityConnected = true)
        }
        scheduleReindex()
        logGesture("INFO", "ACC", "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastScreenChangeMs = System.currentTimeMillis()
                if (TeachingRecorder.isRecording && pkg.isNotBlank() && pkg != packageName) {
                    TeachingRecorder.recordAppSwitch(pkg)
                }
                scheduleReindex()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                lastScreenChangeMs = System.currentTimeMillis()
                scheduleReindex()
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                lastScreenChangeMs = System.currentTimeMillis()
                if (TeachingRecorder.isRecording && pkg != packageName) {
                    val dx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaX else 0
                    val dy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaY else 0
                    TeachingRecorder.recordScroll(pkg, dx, dy)
                }
                scheduleReindex()
            }
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                if (TeachingRecorder.isRecording && pkg != packageName) {
                    val src = event.source
                    val rect = Rect()
                    src?.getBoundsInScreen(rect)
                    val (w, h) = getFreshScreenSize()
                    val nx = if (w > 0 && !rect.isEmpty) rect.centerX() / w.toFloat() else 0.5f
                    val ny = if (h > 0 && !rect.isEmpty) rect.centerY() / h.toFloat() else 0.5f
                    val desc = src?.contentDescription?.toString() ?: event.contentDescription?.toString()
                    val label = src?.text?.toString().orEmpty().ifBlank { desc.orEmpty() }
                    TeachingRecorder.recordLongPress(pkg, label, nx, ny)
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (TeachingRecorder.isRecording && pkg != packageName) {
                    val src = event.source
                    val rect = Rect()
                    src?.getBoundsInScreen(rect)
                    val (w, h) = getFreshScreenSize()
                    val nx = if (w > 0 && !rect.isEmpty) rect.centerX() / w.toFloat() else 0.5f
                    val ny = if (h > 0 && !rect.isEmpty) rect.centerY() / h.toFloat() else 0.5f
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) src?.hintText?.toString() else null
                    val desc = src?.contentDescription?.toString() ?: event.contentDescription?.toString()
                    val label = src?.text?.toString().orEmpty().ifBlank { desc.orEmpty() }
                        .ifBlank { event.text?.joinToString(" ").orEmpty() }
                    val isSens = SafetyPolicy.isSensitiveInputField(
                        isPassword = src?.isPassword == true || event.isPassword,
                        hint = hint,
                        contentDescription = desc,
                        viewId = src?.viewIdResourceName
                    )
                    TeachingRecorder.recordTap(pkg, label, nx, ny, isSens)
                }
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                lastScreenChangeMs = System.currentTimeMillis()
                scheduleReindex()
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                lastScreenChangeMs = System.currentTimeMillis()
                scheduleReindex()
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                lastScreenChangeMs = System.currentTimeMillis()
                if (TeachingRecorder.isRecording && pkg != packageName) {
                    val src = event.source
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) src?.hintText?.toString() else null
                    val desc = src?.contentDescription?.toString() ?: event.contentDescription?.toString()
                    val typed = event.text?.joinToString("").orEmpty()
                    TeachingRecorder.recordSafeText(
                        packageName = pkg,
                        rawText = typed,
                        isPassword = src?.isPassword == true || event.isPassword,
                        hint = hint,
                        contentDescription = desc,
                        viewId = src?.viewIdResourceName
                    )
                }
                scheduleReindex()
            }
            else -> Unit
        }
    }

    /**
     * Throttle with max wait: waits ~100 ms after the last event, but forces a reindex
     * immediately if the last reindex is older than 250 ms. Never runs two reindex jobs at once.
     */
    private fun scheduleReindex() {
        val now = System.currentTimeMillis()
        val elapsedSinceLast = now - lastReindexMs
        if (elapsedSinceLast >= 250L) {
            reindexJob?.cancel()
            reindexJob = null
            if (reindexRunning.compareAndSet(false, true)) {
                serviceScope.launch {
                    runReindexLoop()
                }
            } else {
                reindexPending.set(true)
            }
            return
        }
        reindexJob?.cancel()
        reindexJob = serviceScope.launch {
            delay(100L)
            if (reindexRunning.compareAndSet(false, true)) {
                runReindexLoop()
            } else {
                reindexPending.set(true)
            }
        }
    }

    private fun runReindexLoop() {
        try {
            do {
                reindexPending.set(false)
                lastReindexMs = System.currentTimeMillis()
                refreshElementIndexInternal()
            } while (reindexPending.getAndSet(false))
        } finally {
            reindexRunning.set(false)
            if (reindexPending.getAndSet(false) && reindexRunning.compareAndSet(false, true)) {
                serviceScope.launch { runReindexLoop() }
            }
        }
    }

    private fun refreshElementIndexInternal() {
        val snap = runCatching { readScreenSnapshot() }.getOrNull() ?: return
        lastKnownTreeSignature = snap.treeSignature
        if (snap.isBlockedApp) {
            liveElementIndex = emptyList()
            liveIndexPackage = snap.packageName
            return
        }
        val indexed = snap.toIndexedElements()
        liveElementIndex = indexed
        liveIndexPackage = snap.packageName
        screenHistory.record(snap.packageName, indexed, ownPackageName = packageName)
    }

    fun getLiveElementIndex(): List<IndexedElement> = liveElementIndex

    fun getLiveIndexPackage(): String = liveIndexPackage

    fun clearScreenHistory() {
        screenHistory.clear()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) instance = null
        (application as? VayuApplication)?.stateHolder?.update {
            it.copy(accessibilityConnected = false)
        }
        screenHistory.clear()
        reindexJob?.cancel()
        serviceScope.cancel()
        screenshotExecutor.shutdownNow()
    }

    fun isForegroundPackageBlocked(): Boolean {
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        return SafetyPolicy.isPackageBlocked(pkg, packageName)
    }

    fun getForegroundPackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    fun getDisplayRotationDegrees(): Int {
        val dispMgr = getSystemService(DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        return when (dispMgr?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    /**
     * Single source of truth for real physical display dimensions, rotation & cutout insets
     * (safe for rotation, foldables, split-screen, and display cutouts).
     */
    fun getDisplayGeometry(): DisplayGeometry {
        val dm = resources.displayMetrics
        val rot = getDisplayRotationDegrees()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WINDOW_SERVICE) as? android.view.WindowManager
            val metrics = wm?.currentWindowMetrics
            val bounds = metrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                val cutout = metrics.windowInsets.displayCutout
                return DisplayGeometry(
                    widthPx = bounds.width(),
                    heightPx = bounds.height(),
                    cutoutLeft = cutout?.safeInsetLeft ?: 0,
                    cutoutTop = cutout?.safeInsetTop ?: 0,
                    cutoutRight = cutout?.safeInsetRight ?: 0,
                    cutoutBottom = cutout?.safeInsetBottom ?: 0,
                    rotationDegrees = rot
                )
            }
        }
        val dispMgr = getSystemService(DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        val display = dispMgr?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            val real = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(real)
            if (real.widthPixels > 0 && real.heightPixels > 0) {
                return DisplayGeometry(real.widthPixels, real.heightPixels, rotationDegrees = rot)
            }
        }
        return DisplayGeometry(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1), rotationDegrees = rot)
    }

    fun getFreshScreenSize(): Pair<Int, Int> {
        val g = getDisplayGeometry()
        return g.widthPx to g.heightPx
    }

    fun findWindowBounds(windowSelector: String?): Rect? {
        if (windowSelector.isNullOrBlank()) return null
        val sel = windowSelector.trim().lowercase()
        val appWindows = runCatching {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        }.getOrDefault(emptyList())
        if (appWindows.isEmpty()) return null
        val target = when (sel) {
            "primary", "active", "focused" -> appWindows.firstOrNull { it.isActive || it.isFocused } ?: appWindows.first()
            "secondary", "other" -> appWindows.firstOrNull { !it.isActive && !it.isFocused } ?: appWindows.getOrNull(1)
            "floating", "pip" -> appWindows.minByOrNull {
                val r = Rect(); it.getBoundsInScreen(r); r.width().toLong() * r.height().toLong()
            }
            else -> appWindows.firstOrNull { w ->
                w.root?.packageName?.toString()?.lowercase()?.contains(sel) == true
            }
        } ?: return null
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return if (rect.width() > 16 && rect.height() > 16) rect else null
    }

    private fun resolveNormToDisplayPx(normX: Float, normY: Float, windowSelector: String? = null): Pair<Float, Float> {
        val geom = getDisplayGeometry()
        val winRect = findWindowBounds(windowSelector)
        if (winRect != null) {
            val (px, py) = GridMath.mapNormToWindowPx(normX, normY, winRect.left, winRect.top, winRect.right, winRect.bottom)
            return px.coerceIn(1f, (geom.widthPx - 2).toFloat()) to py.coerceIn(1f, (geom.heightPx - 2).toFloat())
        }
        val conv = GridMath.convertNormalizedToDisplayPx(
            normX, normY, geom.widthPx, geom.heightPx, geom.widthPx, geom.heightPx,
            geom.cutoutLeft, geom.cutoutTop, geom.cutoutRight, geom.cutoutBottom
        )
        return conv.pixelX to conv.pixelY
    }

    private fun isPausedByUser(): Boolean =
        (application as? VayuApplication)?.stateHolder?.state?.value?.status == com.example.core.AgentStatus.PAUSED

    private fun emitGestureVisual(points: List<Pair<Float, Float>>, durationMs: Long) {
        (application as? VayuApplication)?.stateHolder?.emitGesturePath(points, durationMs)
    }

    private fun emitMultiVisual(tracks: List<FingerTrackVisual>, durationMs: Long) {
        (application as? VayuApplication)?.stateHolder?.emitMultiFingerGesture(tracks, durationMs)
    }

    fun isKeyboardOpen(): Boolean {
        return runCatching {
            windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
    }

    fun readScreenSnapshot(): ScreenSnapshot {
        val canSleep = android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
        var attempt = 0
        var lastSnap = readScreenSnapshotOnce()
        while (canSleep && attempt < 2 && !lastSnap.isBlockedApp && lastSnap.elements.size < 3) {
            attempt++
            runCatching { Thread.sleep(180L) }
            val nextSnap = readScreenSnapshotOnce()
            if (nextSnap.elements.size >= lastSnap.elements.size) {
                lastSnap = nextSnap
            }
            if (lastSnap.elements.size >= 3) break
        }
        return lastSnap
    }

    private fun readScreenSnapshotOnce(): ScreenSnapshot {
        val now = System.currentTimeMillis()
        val (rawW, rawH) = getFreshScreenSize()
        val width = rawW.coerceAtLeast(1)
        val height = rawH.coerceAtLeast(1)
        val activeRoot = rootInActiveWindow
        val activePkg = activeRoot?.packageName?.toString().orEmpty()
        val blocked = SafetyPolicy.isPackageBlocked(activePkg, packageName)
        if (blocked) {
            val sig = activePkg.hashCode()
            lastKnownTreeSignature = sig
            return ScreenSnapshot(
                packageName = activePkg,
                widthPx = width,
                heightPx = height,
                elements = emptyList(),
                isBlockedApp = true,
                treeSignature = sig,
                capturedAtMs = now,
                windowCount = 1,
                snapshotId = "${sig}_${now}"
            )
        }

        // Collect interactive windows (dialogs, popups, bottom sheets, permission prompts, split-screen)
        // skipping keyboard/IME windows and Vayu's own floating overlay window.
        val rootsToScan = mutableListOf<Triple<AccessibilityNodeInfo, Int, String>>()
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        if (allWindows.isNotEmpty()) {
            for (win in allWindows) {
                if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                val r = runCatching { win.root }.getOrNull() ?: continue
                val winPkg = r.packageName?.toString().orEmpty()
                if (winPkg == packageName && activePkg != packageName) continue
                if (SafetyPolicy.isPackageBlocked(winPkg, packageName)) {
                    val sig = winPkg.hashCode()
                    lastKnownTreeSignature = sig
                    return ScreenSnapshot(
                        packageName = winPkg,
                        widthPx = width,
                        heightPx = height,
                        elements = emptyList(),
                        isBlockedApp = true,
                        treeSignature = sig,
                        capturedAtMs = now,
                        windowCount = allWindows.size,
                        snapshotId = "${sig}_${now}"
                    )
                }
                val title = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    win.title?.toString()?.trim().orEmpty()
                } else ""
                val winLabel = when {
                    winPkg != activePkg && winPkg.isNotBlank() -> winPkg.substringAfterLast('.')
                    !win.isActive && title.isNotBlank() -> title.take(18)
                    title.isNotBlank() && allWindows.count { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } > 1 -> title.take(18)
                    else -> ""
                }
                rootsToScan.add(Triple(r, win.id, winLabel))
            }
        }
        if (rootsToScan.isEmpty() && activeRoot != null) {
            rootsToScan.add(Triple(activeRoot, activeRoot.windowId, ""))
        }

        if (rootsToScan.isEmpty()) {
            val sig = activePkg.hashCode()
            lastKnownTreeSignature = sig
            return ScreenSnapshot(
                packageName = activePkg,
                widthPx = width,
                heightPx = height,
                elements = emptyList(),
                isBlockedApp = false,
                treeSignature = sig,
                capturedAtMs = now,
                windowCount = 0,
                snapshotId = "${sig}_${now}"
            )
        }

        val collected = mutableListOf<UiElement>()
        val visited = HashSet<AccessibilityNodeInfo>(256)
        val maxDepth = 90
        val maxElements = 450
        val maxVisitedNodes = 2200
        fun traverse(node: AccessibilityNodeInfo?, depth: Int, winId: Int, winLabel: String) {
            if (node == null || depth > maxDepth || collected.size >= maxElements || visited.size >= maxVisitedNodes) return
            if (!visited.add(node)) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val inScreenBounds = rect.width() > 4 && rect.height() > 4 &&
                rect.right > 0 && rect.bottom > 0 && rect.left < width && rect.top < height
            val includeNode = node.isVisibleToUser || ((text.isNotEmpty() || desc.isNotEmpty()) && inScreenBounds)
            if (includeNode && inScreenBounds) {
                val clickable = node.isClickable
                val editable = node.isEditable
                val password = node.isPassword
                val checkable = node.isCheckable
                val checked = node.isChecked
                val selected = node.isSelected
                val enabled = node.isEnabled
                val viewId = node.viewIdResourceName.orEmpty()
                val cls = node.className?.toString().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty() || clickable || editable || password || checkable) {
                    val safeText = if (password) "••••" else text
                    val displayLabel = safeText.ifBlank { desc }.ifBlank { cls.substringAfterLast('.') }
                    val key = ScreenSnapshotHelpers.computeStableElementKey(
                        viewId = viewId,
                        className = cls,
                        label = displayLabel,
                        left = rect.left,
                        top = rect.top,
                        windowLabel = winLabel
                    )
                    collected.add(
                        UiElement(
                            index = 0,
                            text = safeText,
                            contentDesc = desc,
                            viewId = viewId,
                            className = cls,
                            bounds = rect,
                            clickable = clickable,
                            editable = editable,
                            password = password,
                            focused = node.isFocused,
                            checked = checked,
                            checkable = checkable,
                            selected = selected,
                            enabled = enabled,
                            windowId = winId,
                            windowLabel = winLabel,
                            stableKey = key
                        )
                    )
                }
            }
            for (i in 0 until node.childCount) {
                if (collected.size >= maxElements || visited.size >= maxVisitedNodes) break
                traverse(node.getChild(i), depth + 1, winId, winLabel)
            }
        }
        for ((rootNode, wId, wLabel) in rootsToScan) {
            traverse(rootNode, 0, wId, wLabel)
        }
        val sorted = ScreenSnapshotHelpers.sortElementsReadingOrder(collected)
        val sig = sorted.joinToString("|") {
            "${it.stableKey}:${it.label}:${it.bounds.left},${it.bounds.top}:${it.checked},${it.selected},${it.enabled},${it.focused}"
        }.hashCode()
        lastKnownTreeSignature = sig
        return ScreenSnapshot(
            packageName = activePkg.ifBlank { rootsToScan.first().first.packageName?.toString().orEmpty() },
            widthPx = width,
            heightPx = height,
            elements = sorted,
            isBlockedApp = false,
            treeSignature = sig,
            capturedAtMs = now,
            windowCount = rootsToScan.size,
            snapshotId = "${sig}_${now}"
        )
    }

    /**
     * Wait for the screen to settle: no accessibility tree change for ~300ms, hard cap 2000ms.
     */
    suspend fun waitForShortSettle(
        initialDelayMs: Long = 160L,
        quietWindowMs: Long = 300L,
        maxWaitMs: Long = 2000L
    ) {
        val start = System.currentTimeMillis()
        delay(initialDelayMs)
        while (System.currentTimeMillis() - start < maxWaitMs) {
            val sinceChange = System.currentTimeMillis() - lastScreenChangeMs
            if (sinceChange >= quietWindowMs) break
            delay(55L)
        }
    }

    suspend fun settleAndCompare(
        before: ScreenSnapshot,
        quietWindowMs: Long = 180L
    ): Pair<ScreenSnapshot, ScreenComparisonResult> {
        waitForShortSettle(quietWindowMs = quietWindowMs.coerceIn(90L, 1200L))
        val after = readScreenSnapshot()
        val afterIndexed = if (!after.isBlockedApp) {
            val idx = after.toIndexedElements()
            liveElementIndex = idx
            liveIndexPackage = after.packageName
            screenHistory.record(after.packageName, idx, ownPackageName = packageName)
            idx
        } else {
            emptyList()
        }
        val cmp = ScreenComparator.compareStates(
            beforePackage = before.packageName,
            beforeElements = before.toIndexedElements(),
            afterPackage = after.packageName,
            afterElements = afterIndexed
        )
        return after to cmp
    }

    @Volatile private var lastScreenshotAttemptMs: Long = 0L
    @Volatile private var screenshotBackoffUntilMs: Long = 0L
    @Volatile private var screenshotBackoffMs: Long = 350L
    @Volatile private var screenshotTotalAttempts: Int = 0
    @Volatile private var screenshotTotalFailures: Int = 0
    @Volatile private var lastScreenshotErrorCode: Int = 0

    fun captureDiagnosticsSummary(): String =
        "shots=$screenshotTotalAttempts fails=$screenshotTotalFailures lastErr=$lastScreenshotErrorCode backoffMs=$screenshotBackoffMs"

    /**
     * ALWAYS captures the FULL display (including status bar & navigation bar) using
     * takeScreenshot(Display.DEFAULT_DISPLAY) so screenshot coordinates ALWAYS match
     * physical display gesture coordinates. NEVER uses takeScreenshotOfWindow for AI vision.
     * Includes shared rate-limiter + exponential backoff prioritizing verification calls.
     */
    suspend fun captureBitmap(isVerificationPriority: Boolean = false): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val now = System.currentTimeMillis()
        val waitUntil = maxOf(
            lastScreenshotAttemptMs + if (isVerificationPriority) 180L else 380L,
            if (isVerificationPriority) 0L else screenshotBackoffUntilMs
        )
        val waitMs = (waitUntil - now).coerceIn(0L, 1600L)
        if (waitMs > 0L) delay(waitMs)
        lastScreenshotAttemptMs = System.currentTimeMillis()
        screenshotTotalAttempts++

        return suspendCancellableCoroutine { cont ->
            val callback = object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    screenshotBackoffMs = 350L
                    screenshotBackoffUntilMs = 0L
                    lastScreenshotErrorCode = 0
                    val bmp = runCatching {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        result.hardwareBuffer.close()
                        soft
                    }.getOrNull()
                    if (cont.isActive) cont.resume(bmp)
                }

                override fun onFailure(errorCode: Int) {
                    screenshotTotalFailures++
                    lastScreenshotErrorCode = errorCode
                    if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        screenshotBackoffMs = (screenshotBackoffMs * 2L).coerceAtMost(2400L)
                        screenshotBackoffUntilMs = System.currentTimeMillis() + screenshotBackoffMs
                    }
                    logGesture("WARN", "CAPTURE", "full-display takeScreenshot failed code=$errorCode backoff=${screenshotBackoffMs}ms")
                    if (cont.isActive) cont.resume(null)
                }
            }

            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, screenshotExecutor, callback)
            } catch (e: Exception) {
                screenshotTotalFailures++
                logGesture("WARN", "CAPTURE", "full-display takeScreenshot error: ${e.message}")
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    /**
     * Direct label-based element tap using the live debounced element index:
     * exact -> contains -> fuzzy (EN/HI/Hinglish), prefers ACTION_CLICK then
     * dispatchGesture fallback, returns candidate list on multiple matches,
     * and compares before/after screens (auto-retrying once with node click if unchanged).
     */
    fun findByStableKey(key: String, snapshot: ScreenSnapshot): UiElement? {
        if (key.isBlank()) return null
        return snapshot.elements.firstOrNull { it.stableKey == key }
            ?: snapshot.elements.firstOrNull { it.stableKey.endsWith(":$key") }
    }

    suspend fun tapByKey(key: String, snapshot: ScreenSnapshot): TapExecutionResult {
        val el = findByStableKey(key, snapshot)
            ?: return TapExecutionResult(false, 0.5f, 0.5f, "Element key not found: $key", false)
        return executeVerifiedElementTap(el.toIndexedElement(snapshot.packageName), snapshot)
    }

    suspend fun tapElement(label: String): TapExecutionResult {
        val before = readScreenSnapshot()
        if (before.isBlockedApp) {
            return TapExecutionResult(false, 0.5f, 0.5f, "Blocked protected app: ${before.packageName}", false)
        }
        val indexed = before.toIndexedElements()
        liveElementIndex = indexed
        liveIndexPackage = before.packageName

        val match = ElementMatcher.findMatch(label, indexed)
        val target = when (match) {
            is ElementMatchResult.Exact -> match.element
            is ElementMatchResult.Single -> match.element
            is ElementMatchResult.Multiple -> {
                val names = match.candidates.map { it.label }.distinct().take(6)
                return TapExecutionResult(
                    success = false,
                    normX = 0.5f,
                    normY = 0.5f,
                    hitLabel = "Multiple matches for '$label': ${names.joinToString(", ")}",
                    snapped = false,
                    candidates = names
                )
            }
            ElementMatchResult.NotFound -> {
                logGesture("WARN", "GESTURE", "tap_element '$label' not found")
                return TapExecutionResult(false, 0.5f, 0.5f, "Element not found: $label", false)
            }
        }
        return executeVerifiedElementTap(target, before)
    }

    private suspend fun executeVerifiedElementTap(target: IndexedElement, before: ScreenSnapshot): TapExecutionResult {
        val (fw, fh) = getFreshScreenSize()
        val w = fw.toFloat().coerceAtLeast(1f)
        val h = fh.toFloat().coerceAtLeast(1f)
        val cx = target.bounds.centerX.toFloat().coerceIn(1f, (w - 2f).coerceAtLeast(1f))
        val cy = target.bounds.centerY.toFloat().coerceIn(1f, (h - 2f).coerceAtLeast(1f))
        val normX = (cx / w).coerceIn(0f, 1f)
        val normY = (cy / h).coerceIn(0f, 1f)

        // Prefer ACTION_CLICK on matching node and verify state/screen change (especially for toggles!).
        var usedNodeClick = performNodeClickAt(target.bounds, target.viewId, target.text, target.contentDesc)
        var ok = usedNodeClick
        var cancelled = false

        var (afterNodeSnap, cmp) = if (usedNodeClick) {
            // Wait ~400 ms before deciding whether a checkable/clickable element actually responded.
            delay(400L)
            val after = readScreenSnapshot()
            val c = ScreenComparator.compareStates(
                beforePackage = before.packageName,
                beforeElements = before.toIndexedElements(),
                afterPackage = after.packageName,
                afterElements = after.toIndexedElements()
            )
            after to c
        } else {
            before to ScreenComparisonResult(changed = false, summary = "no visible change")
        }

        // Never double-tap a checkable toggle after ACTION_CLICK returned true!
        val shouldFallback = ScreenSnapshotHelpers.shouldFallbackToGestureTap(
            nodeClickReturnedTrue = usedNodeClick,
            isCheckable = target.checkable,
            screenChanged = cmp.changed
        )

        var warning = ""
        if (shouldFallback) {
            val outcome = dispatchTapWithRetry(cx, cy, durationMs = 55L)
            ok = outcome.completed
            cancelled = outcome.cancelled
            val (gAfter, gestureCmp) = settleAndCompare(before)
            afterNodeSnap = gAfter
            cmp = gestureCmp
            usedNodeClick = false
        } else if (usedNodeClick && target.checkable && !cmp.changed) {
            warning = "Toggle click accepted; skipped second tap to avoid flipping it back"
        }

        // Explicit toggle state feedback if checked state flipped
        val afterTarget = if (target.stableKey.isNotBlank()) {
            afterNodeSnap.elements.firstOrNull { it.stableKey == target.stableKey }
        } else null
        val summary = if (afterTarget != null && afterTarget.checked != target.checked) {
            val stateText = if (afterTarget.checked) "turned on" else "turned off"
            if (cmp.summary.contains(stateText)) cmp.summary else "state changed: '${target.label}' $stateText"
        } else {
            cmp.summary
        }

        val honestSuccess = ok && (cmp.changed || (usedNodeClick && target.checkable))
        logGesture(
            if (honestSuccess) "INFO" else "WARN",
            "GESTURE",
            "tap_element '${target.label}' key=${target.stableKey} px=(${cx.toInt()},${cy.toInt()}) disp=${fw}x${fh} nodeClick=$usedNodeClick dispatched=$ok changed=${cmp.changed} $summary"
        )
        return TapExecutionResult(
            success = honestSuccess,
            normX = normX,
            normY = normY,
            hitLabel = target.label,
            snapped = true,
            cancelled = cancelled,
            usedNodeClick = usedNodeClick,
            screenChange = summary,
            pixelX = cx,
            pixelY = cy,
            displayWidth = fw,
            displayHeight = fh,
            captureWidth = fw,
            captureHeight = fh,
            screenChanged = cmp.changed,
            warning = warning
        )
    }

    /**
     * Robust node matcher:
     * 1. viewId match + bounds overlap >= 0.5
     * 2. text + contentDesc match + bounds overlap >= 0.5
     * 3. highest bounds IoU >= 0.5
     * Climbs at most 2 clickable parents and rejects giant containers (>85% of screen area)
     * so we never accidentally click the wrong parent container.
     */
    private fun performNodeClickAt(
        targetBounds: ElementBounds,
        targetViewId: String = "",
        targetText: String = "",
        targetDesc: String = ""
    ): Boolean {
        val root = rootInActiveWindow ?: return false
        val geom = getDisplayGeometry()
        val screenArea = (geom.widthPx.toLong() * geom.heightPx.toLong()).coerceAtLeast(1L)
        val rect = Rect()

        var bestById: AccessibilityNodeInfo? = null
        var bestByText: AccessibilityNodeInfo? = null
        var bestByIoU: Pair<AccessibilityNodeInfo, Float>? = null

        val visited = HashSet<AccessibilityNodeInfo>(128)
        fun search(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || !visited.add(node)) return
            if (node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
                val iou = GridMath.computeBoundsIoU(
                    rect.left, rect.top, rect.right, rect.bottom,
                    targetBounds.left, targetBounds.top, targetBounds.right, targetBounds.bottom
                )
                if (iou >= 0.5f) {
                    val nid = node.viewIdResourceName.orEmpty()
                    val nt = node.text?.toString()?.trim().orEmpty()
                    val nd = node.contentDescription?.toString()?.trim().orEmpty()
                    if (targetViewId.isNotBlank() && nid == targetViewId && bestById == null) {
                        bestById = node
                    } else if ((targetText.isNotBlank() || targetDesc.isNotBlank()) &&
                        nt.equals(targetText, ignoreCase = true) &&
                        nd.equals(targetDesc, ignoreCase = true) &&
                        bestByText == null
                    ) {
                        bestByText = node
                    }
                    if (bestByIoU == null || iou > bestByIoU!!.second) {
                        bestByIoU = node to iou
                    }
                }
            }
            for (i in 0 until node.childCount) {
                search(node.getChild(i), depth + 1)
            }
        }
        val winRoots = runCatching {
            windows.filter {
                it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                    it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }.mapNotNull { runCatching { it.root }.getOrNull() }
        }.getOrNull().orEmpty()
        if (winRoots.isNotEmpty()) {
            val activePkg = root.packageName?.toString().orEmpty()
            for (wr in winRoots) {
                val winPkg = wr.packageName?.toString().orEmpty()
                if (winPkg == packageName && activePkg != packageName) continue
                search(wr, 0)
            }
        } else {
            search(root, 0)
        }

        var current: AccessibilityNodeInfo? = bestById ?: bestByText ?: bestByIoU?.first ?: return false
        var hops = 0
        while (current != null && hops < 2) {
            if (current.isClickable) {
                current.getBoundsInScreen(rect)
                val area = (rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong())
                if (area < screenArea * 0.85f) {
                    val clicked = runCatching {
                        current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }.getOrDefault(false)
                    if (clicked) return true
                }
            }
            current = current.parent
            hops++
        }
        return false
    }

    suspend fun tapNormalized(
        rawNormX: Float,
        rawNormY: Float,
        snapshot: ScreenSnapshot,
        captureWidth: Int = 0,
        captureHeight: Int = 0
    ): TapExecutionResult {
        val dm = resources.displayMetrics
        val geom = getDisplayGeometry()
        val conv = GridMath.convertNormalizedToDisplayPx(
            normX = rawNormX,
            normY = rawNormY,
            captureWidth = if (captureWidth > 0) captureWidth else geom.widthPx,
            captureHeight = if (captureHeight > 0) captureHeight else geom.heightPx,
            displayWidth = geom.widthPx,
            displayHeight = geom.heightPx,
            cutoutLeft = geom.cutoutLeft,
            cutoutTop = geom.cutoutTop,
            cutoutRight = geom.cutoutRight,
            cutoutBottom = geom.cutoutBottom
        )
        val snapRadiusPx = 8f * dm.density // Conservative 8dp radius ONLY if single clickable element
        val sideEdgePx = 24f * dm.density
        val nearSideEdge = conv.pixelX <= sideEdgePx || conv.pixelX >= (geom.widthPx - sideEdgePx)

        val candidates = snapshot.elements.map { el ->
            SnapCandidate(
                index = el.index,
                label = el.label,
                left = el.bounds.left,
                top = el.bounds.top,
                right = el.bounds.right,
                bottom = el.bounds.bottom,
                clickable = el.clickable,
                editable = el.editable
            )
        }
        val decision = GridMath.selectSnapTarget(conv.pixelX, conv.pixelY, candidates, snapRadiusPx)
        val finalX = decision.finalX.coerceIn(1f, (geom.widthPx - 2).toFloat().coerceAtLeast(1f))
        val finalY = decision.finalY.coerceIn(1f, (geom.heightPx - 2).toFloat().coerceAtLeast(1f))
        val hitEl = decision.candidate?.let { c -> snapshot.elements.firstOrNull { it.index == c.index } }
        val hitLabel = hitEl?.label ?: "screen (${(finalX / geom.widthPx * 100).toInt()}%, ${(finalY / geom.heightPx * 100).toInt()}%)"

        var usedNodeClick = false
        var usedShizukuFallback = false
        var ok = false
        var cancelled = false
        var retried = false

        // Prefer node click when near a side edge (24dp) so system back gesture never steals the tap
        if (nearSideEdge && hitEl != null && decision.insideBounds) {
            val tb = ElementBounds(hitEl.bounds.left, hitEl.bounds.top, hitEl.bounds.right, hitEl.bounds.bottom)
            usedNodeClick = performNodeClickAt(tb, hitEl.viewId, hitEl.text, hitEl.contentDesc)
            ok = usedNodeClick
        }
        if (!ok) {
            val outcome = dispatchTapWithRetry(finalX, finalY, durationMs = 55L)
            ok = outcome.completed
            cancelled = outcome.cancelled
            retried = outcome.retried
        }
        // Part 17(ङ): Elevated Shizuku input tap fallback if Accessibility gesture fails
        if (!ok && com.example.terminal.ShizukuBridge.checkStatus(this).permissionGranted) {
            val shizRes = com.example.terminal.ShizukuBridge.inputTap(this, finalX.toInt(), finalY.toInt())
            if (shizRes.ok) {
                ok = true
                usedShizukuFallback = true
            }
        }

        val logLine = GridMath.formatPixelSummary(
            conv, geom.widthPx, geom.heightPx,
            if (captureWidth > 0) captureWidth else geom.widthPx,
            if (captureHeight > 0) captureHeight else geom.heightPx
        )
        logGesture(
            if (ok) "INFO" else "WARN",
            "GESTURE",
            "tap $logLine snappedPx=(${finalX.toInt()},${finalY.toInt()}) inside=${decision.insideBounds} snapped=${decision.snappedToCenter} '$hitLabel' edgeNode=$usedNodeClick shizuku=$usedShizukuFallback ok=$ok cancelled=$cancelled retried=$retried aspectDiff=${"%.4f".format(conv.aspectRatioDiff)}"
        )
        return TapExecutionResult(
            success = ok,
            normX = (finalX / geom.widthPx.toFloat()).coerceIn(0f, 1f),
            normY = (finalY / geom.heightPx.toFloat()).coerceIn(0f, 1f),
            hitLabel = hitLabel,
            snapped = decision.snappedToCenter,
            cancelled = cancelled,
            usedNodeClick = usedNodeClick,
            pixelX = finalX,
            pixelY = finalY,
            displayWidth = geom.widthPx,
            displayHeight = geom.heightPx,
            captureWidth = if (captureWidth > 0) captureWidth else geom.widthPx,
            captureHeight = if (captureHeight > 0) captureHeight else geom.heightPx
        )
    }

    suspend fun tapByText(targetText: String, snapshot: ScreenSnapshot): TapExecutionResult {
        val indexed = snapshot.toIndexedElements()
        val match = ElementMatcher.findMatch(targetText, indexed)
        val el = when (match) {
            is ElementMatchResult.Exact -> match.element
            is ElementMatchResult.Single -> match.element
            is ElementMatchResult.Multiple -> {
                val names = match.candidates.map { it.label }.distinct().take(5)
                return TapExecutionResult(
                    success = false,
                    normX = 0.5f,
                    normY = 0.5f,
                    hitLabel = "Multiple matches: ${names.joinToString(", ")}",
                    snapped = false,
                    candidates = names
                )
            }
            ElementMatchResult.NotFound -> {
                logGesture("WARN", "GESTURE", "tap_text '$targetText' not found on screen")
                return TapExecutionResult(false, 0.5f, 0.5f, "Not found: $targetText", false)
            }
        }
        return executeVerifiedElementTap(el, snapshot)
    }

    suspend fun longPressElement(label: String): TapExecutionResult {
        val before = readScreenSnapshot()
        if (before.isBlockedApp) {
            return TapExecutionResult(false, 0.5f, 0.5f, "Blocked protected app: ${before.packageName}", false)
        }
        val indexed = before.elements.map { el ->
            IndexedElement(
                index = el.index,
                label = el.label,
                text = el.text,
                contentDesc = el.contentDesc,
                viewId = el.viewId,
                bounds = ElementBounds(el.bounds.left, el.bounds.top, el.bounds.right, el.bounds.bottom),
                clickable = el.clickable,
                editable = el.editable,
                packageName = before.packageName
            )
        }
        val target = when (val match = ElementMatcher.findMatch(label, indexed)) {
            is ElementMatchResult.Exact -> match.element
            is ElementMatchResult.Single -> match.element
            is ElementMatchResult.Multiple -> {
                val names = match.candidates.map { it.label }.distinct().take(6)
                return TapExecutionResult(false, 0.5f, 0.5f, "Multiple matches: ${names.joinToString(", ")}", false, candidates = names)
            }
            ElementMatchResult.NotFound -> {
                return TapExecutionResult(false, 0.5f, 0.5f, "Element not found: $label", false)
            }
        }
        val (fw, fh) = getFreshScreenSize()
        val w = fw.toFloat().coerceAtLeast(1f)
        val h = fh.toFloat().coerceAtLeast(1f)
        val nx = (target.bounds.centerX / w).coerceIn(0f, 1f)
        val ny = (target.bounds.centerY / h).coerceIn(0f, 1f)
        val ok = longPressNormalized(nx, ny)
        val (_, cmp) = settleAndCompare(before)
        return TapExecutionResult(ok, nx, ny, target.label, true, screenChange = cmp.summary)
    }

    suspend fun longPressNormalized(normX: Float, normY: Float, durationMs: Long = 650L): Boolean {
        if (isForegroundPackageBlocked() || isPausedByUser()) return false
        val dur = durationMs.coerceIn(200L, 8000L)
        val (px, py) = resolveNormToDisplayPx(normX, normY)
        val outcome = dispatchTapWithRetry(px, py, durationMs = dur)
        var ok = outcome.completed
        if (!ok && com.example.terminal.ShizukuBridge.checkStatus(this).permissionGranted) {
            ok = com.example.terminal.ShizukuBridge.inputSwipe(
                this, px.toInt(), py.toInt(), px.toInt(), py.toInt(), dur.toInt()
            ).ok
        }
        logGesture(
            if (ok) "INFO" else "WARN",
            "GESTURE",
            "long_press (${"%.2f".format(normX)}, ${"%.2f".format(normY)}) dur=${dur}ms ok=$ok cancelled=${outcome.cancelled} retried=${outcome.retried}"
        )
        return ok
    }

    suspend fun holdNormalized(normX: Float, normY: Float, durationMs: Long = 800L): Boolean =
        longPressNormalized(normX, normY, durationMs.coerceIn(100L, 8000L))

    suspend fun doubleTapNormalized(normX: Float, normY: Float, windowSelector: String? = null): Boolean {
        if (isForegroundPackageBlocked() || isPausedByUser()) return false
        val (x, y) = resolveNormToDisplayPx(normX, normY, windowSelector)
        (application as? VayuApplication)?.stateHolder?.emitTapRipple(normX, normY, isLongPress = false, isDoubleTap = true)
        val first = dispatchTapWithRetry(x, y, durationMs = 45L)
        delay(85L)
        val second = dispatchTapWithRetry(x, y, durationMs = 45L)
        var ok = first.completed && second.completed
        if (!ok && com.example.terminal.ShizukuBridge.checkStatus(this).permissionGranted) {
            val r1 = com.example.terminal.ShizukuBridge.inputTap(this, x.toInt(), y.toInt())
            delay(85L)
            val r2 = com.example.terminal.ShizukuBridge.inputTap(this, x.toInt(), y.toInt())
            ok = r1.ok && r2.ok
        }
        logGesture(if (ok) "INFO" else "WARN", "GESTURE", "double_tap (${"%.2f".format(normX)},${"%.2f".format(normY)}) ok=$ok")
        return ok
    }

    suspend fun doubleTapElement(label: String): TapExecutionResult {
        val target = resolveElementByLabel(label) ?: return TapExecutionResult(false, 0.5f, 0.5f, "Element not found: $label", false)
        if (target.isMultiple) return target.asResult()
        val before = readScreenSnapshot()
        val (fw, fh) = getFreshScreenSize()
        val nx = (target.element!!.bounds.centerX / fw.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = (target.element.bounds.centerY / fh.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ok = doubleTapNormalized(nx, ny)
        val (_, cmp) = settleAndCompare(before)
        return TapExecutionResult(ok, nx, ny, target.element.label, true, screenChange = cmp.summary, screenChanged = cmp.changed)
    }

    suspend fun swipeNormalized(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long? = null,
        edgeToEdge: Boolean = false,
        curve: Float = 0f,
        easing: String = "linear",
        speedWord: String? = null,
        preciseDrag: Boolean = false,
        windowSelector: String? = null
    ): Boolean {
        return swipeNormalizedWithOutcome(
            startX, startY, endX, endY, durationMs, edgeToEdge, curve, easing, speedWord, preciseDrag, windowSelector
        ).completed
    }

    suspend fun swipeNormalizedWithOutcome(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long? = null,
        edgeToEdge: Boolean = false,
        curve: Float = 0f,
        easing: String = "linear",
        speedWord: String? = null,
        preciseDrag: Boolean = false,
        windowSelector: String? = null
    ): GestureOutcome {
        if (isForegroundPackageBlocked() || isPausedByUser()) {
            return GestureOutcome(false, cancelled = false, retried = false, warning = "Blocked app or paused")
        }
        val dm = resources.displayMetrics
        val geom = getDisplayGeometry()
        val safeMarginPx = 24f * dm.density
        val winRect = findWindowBounds(windowSelector)
        val (psx, psy, pex, pey) = if (winRect != null) {
            val s = GridMath.mapNormToWindowPx(startX, startY, winRect.left, winRect.top, winRect.right, winRect.bottom)
            val e = GridMath.mapNormToWindowPx(endX, endY, winRect.left, winRect.top, winRect.right, winRect.bottom)
            listOf(s.first, s.second, e.first, e.second)
        } else {
            val px = GridMath.resolveSwipePixels(
                startNormX = startX, startNormY = startY, endNormX = endX, endNormY = endY,
                displayWidth = geom.widthPx, displayHeight = geom.heightPx,
                edgeToEdge = edgeToEdge, safeMarginPx = safeMarginPx
            )
            listOf(px.startX, px.startY, px.endX, px.endY)
        }
        val distPx = hypot(pex - psx, pey - psy)
        val normDist = distPx / maxOf(geom.widthPx, geom.heightPx).toFloat().coerceAtLeast(1f)
        val autoDuration = GridMath.computeAutoDurationMs(
            distancePx = distPx,
            speedWord = speedWord,
            explicitDurationMs = durationMs,
            normDistance = normDist,
            isTinySwipe = normDist < 0.08f
        )
        val sampled = GridMath.sampleCurvedLine(psx, psy, pex, pey, curve = curve, steps = 20, easing = easing)
        val path = Path().apply {
            moveTo(sampled.first().first, sampled.first().second)
            for (i in 1 until sampled.size) lineTo(sampled[i].first, sampled[i].second)
        }
        emitGestureVisual(sampled.map { (x, y) -> (x / geom.widthPx) to (y / geom.heightPx) }, autoDuration)

        val before = readScreenSnapshot()
        val outcome = if (preciseDrag) {
            // 120ms initial press + drag via continueStroke so lists/sliders register cleanly
            val holdPath = Path().apply { moveTo(psx, psy) }
            val holdStroke = GestureDescription.StrokeDescription(holdPath, 0L, 120L, true)
            val dragStroke = holdStroke.continueStroke(path, 0L, autoDuration.coerceIn(120L, 8000L), false)
            dispatchStrokes(listOf(dragStroke), safeToRetry = false, screenBefore = before)
        } else {
            dispatchGestureWithRetry(path, autoDuration)
        }
        val warning = if (normDist < 0.08f) "Tiny swipe slowed to ${autoDuration}ms for precision" else ""
        logGesture(
            if (outcome.completed) "INFO" else "WARN",
            "GESTURE",
            "swipe px=(${psx.toInt()},${psy.toInt()})->(${pex.toInt()},${pey.toInt()}) disp=${geom.widthPx}x${geom.heightPx} edge=$edgeToEdge drag=$preciseDrag curve=$curve easing=$easing dur=${autoDuration}ms ok=${outcome.completed} cancelled=${outcome.cancelled} retried=${outcome.retried}"
        )
        return outcome.copy(warning = warning)
    }

    suspend fun directionalSwipe(
        direction: String,
        distanceFraction: Float = 0.52f,
        startX: Float? = null,
        startY: Float? = null,
        edgeToEdge: Boolean = false,
        speedWord: String? = null,
        durationMs: Long? = null,
        curve: Float = 0f,
        easing: String = "linear",
        preciseDrag: Boolean = false
    ): GestureOutcome {
        if (isForegroundPackageBlocked() || isPausedByUser()) {
            return GestureOutcome(false, false, false, warning = "Blocked app or paused")
        }
        val dm = resources.displayMetrics
        val geom = getDisplayGeometry()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat().coerceAtLeast(16f)
        val plan = GridMath.resolveDirectionalSwipe(
            startNormX = startX,
            startNormY = startY,
            direction = direction,
            distanceFraction = distanceFraction,
            displayWidth = geom.widthPx,
            displayHeight = geom.heightPx,
            edgeToEdge = edgeToEdge,
            safeMarginPx = 24f * dm.density,
            scaledTouchSlopPx = touchSlop,
            speedWord = speedWord,
            explicitDurationMs = durationMs
        ) ?: return GestureOutcome(false, false, false, warning = "Unknown direction: $direction")
        val sx = plan.startX / geom.widthPx.toFloat()
        val sy = plan.startY / geom.heightPx.toFloat()
        val ex = plan.endX / geom.widthPx.toFloat()
        val ey = plan.endY / geom.heightPx.toFloat()
        val out = swipeNormalizedWithOutcome(
            sx, sy, ex, ey, plan.durationMs, edgeToEdge, curve, easing, speedWord, preciseDrag
        )
        return out.copy(warning = plan.warning.ifBlank { out.warning })
    }

    suspend fun fling(direction: String, velocity: String = "fast"): GestureOutcome {
        val dur = when (velocity.trim().lowercase()) {
            "very_fast", "very fast", "bahut tez", "max" -> 85L
            "slow", "gentle" -> 210L
            else -> 130L
        }
        return directionalSwipe(
            direction = direction,
            distanceFraction = 0.76f,
            edgeToEdge = false,
            speedWord = velocity,
            durationMs = dur
        )
    }

    suspend fun edgeSwipe(edge: String, lengthFrac: Float = 0.28f, holdMs: Long = 0L): GestureOutcome {
        val pair = GridMath.edgeSwipePoints(edge, lengthFrac)
            ?: return GestureOutcome(false, false, false, warning = "Invalid edge: $edge")
        val (s, e) = pair
        return if (holdMs > 0L) {
            val ok = holdAndDragNormalized(s.first, s.second, e.first, e.second, holdMs = holdMs.coerceIn(120L, 2000L), dragMs = 320L)
            GestureOutcome(ok, !ok, false)
        } else {
            swipeNormalizedWithOutcome(s.first, s.second, e.first, e.second, durationMs = 240L, edgeToEdge = true)
        }
    }

    suspend fun pathGesture(
        points: List<Pair<Float, Float>>,
        durationMs: Long? = null,
        holdBeforeMs: Long = 0L,
        smooth: Boolean = true,
        easing: String = "linear",
        speedWord: String? = null,
        windowSelector: String? = null
    ): GestureOutcome {
        if (isForegroundPackageBlocked() || isPausedByUser()) {
            return GestureOutcome(false, false, false, warning = "Blocked app or paused")
        }
        val capped = points.take(64)
        if (capped.size < 2) return GestureOutcome(false, false, false, warning = "Need at least 2 points")
        val geom = getDisplayGeometry()
        val pxPts = capped.map { (nx, ny) -> resolveNormToDisplayPx(nx, ny, windowSelector) }
        val totalLen = pxPts.zipWithNext().sumOf { (a, b) -> hypot(b.first - a.first, b.second - a.second).toDouble() }.toFloat()
        val dur = GridMath.computeAutoDurationMs(totalLen, speedWord, durationMs)
        val path = buildSmoothOrLinearPath(pxPts, smooth)
        emitGestureVisual(capped, dur)

        val before = readScreenSnapshot()
        val strokes = if (holdBeforeMs > 0L) {
            val hPath = Path().apply { moveTo(pxPts.first().first, pxPts.first().second) }
            val holdStroke = GestureDescription.StrokeDescription(hPath, 0L, holdBeforeMs.coerceIn(100L, 3000L), true)
            listOf(holdStroke.continueStroke(path, 0L, dur, false))
        } else {
            listOf(GestureDescription.StrokeDescription(path, 0L, dur))
        }
        val out = dispatchStrokes(strokes, safeToRetry = false, screenBefore = before)
        logGesture(if (out.completed) "INFO" else "WARN", "GESTURE", "path_gesture pts=${capped.size} len=${totalLen.toInt()}px dur=${dur}ms ok=${out.completed}")
        return out
    }

    suspend fun drawCircle(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusNorm: Float = 0.16f,
        durationMs: Long? = 720L,
        startAngleDeg: Float = 0f,
        sweepDegrees: Float = 360f,
        steps: Int = 36
    ): GestureOutcome {
        val geom = getDisplayGeometry()
        val aspect = geom.widthPx.toFloat() / geom.heightPx.toFloat().coerceAtLeast(1f)
        val pts = GridMath.circlePoints(centerX, centerY, radiusNorm, steps, startAngleDeg, sweepDegrees, aspect)
        return pathGesture(pts, durationMs = durationMs, smooth = true)
    }

    suspend fun drawShape(
        shape: String,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusNorm: Float = 0.18f,
        widthNorm: Float = 0.4f,
        heightNorm: Float = 0.25f,
        startAngleDeg: Float = 0f,
        sweepDegrees: Float = 180f,
        steps: Int = 36,
        durationMs: Long? = 780L
    ): GestureOutcome {
        val geom = getDisplayGeometry()
        val aspect = geom.widthPx.toFloat() / geom.heightPx.toFloat().coerceAtLeast(1f)
        val pts = when (shape.trim().lowercase()) {
            "circle" -> GridMath.circlePoints(centerX, centerY, radiusNorm, steps, startAngleDeg, 360f, aspect)
            "arc" -> GridMath.arcPoints(centerX, centerY, radiusNorm, startAngleDeg, sweepDegrees, steps)
            "zigzag", "zig_zag" -> GridMath.zigzagPoints(0.2f, centerY, 0.8f, centerY, radiusNorm * 0.5f, 4)
            "spiral" -> GridMath.spiralPoints(centerX, centerY, radiusNorm, 2.5f, 48)
            "rectangle", "rect", "box", "square" -> GridMath.rectanglePoints(centerX, centerY, widthNorm, if (shape.lowercase() == "square") widthNorm * aspect else heightNorm)
            "triangle" -> GridMath.trianglePoints(centerX, centerY, radiusNorm)
            "star" -> GridMath.starPoints(centerX, centerY, radiusNorm, radiusNorm * 0.42f)
            "heart" -> GridMath.heartPoints(centerX, centerY, radiusNorm)
            "line" -> listOf((centerX - widthNorm / 2f).coerceIn(0.02f, 0.98f) to centerY, (centerX + widthNorm / 2f).coerceIn(0.02f, 0.98f) to centerY)
            else -> return GestureOutcome(false, false, false, warning = "Unknown shape: $shape")
        }
        return pathGesture(pts, durationMs = durationMs, smooth = shape.lowercase() in setOf("circle", "arc", "spiral", "heart"))
    }

    suspend fun drawPattern(cells: List<Int>, cols: Int = 3, rows: Int = 3, durationMs: Long? = 900L): GestureOutcome {
        val pts = GridMath.patternPoints(cells, cols, rows)
        if (pts.size < 2) return GestureOutcome(false, false, false, warning = "Pattern needs at least 2 valid cells")
        return pathGesture(pts, durationMs = durationMs, smooth = false)
    }

    suspend fun holdAndDragNormalized(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        holdMs: Long = 450L,
        dragMs: Long = 380L,
        waypoints: List<Pair<Float, Float>> = emptyList(),
        hoverBeforeReleaseMs: Long = 0L,
        targetLabel: String? = null
    ): Boolean {
        if (isForegroundPackageBlocked() || isPausedByUser()) return false
        val geom = getDisplayGeometry()
        val finalEnd = if (!targetLabel.isNullOrBlank()) {
            val found = resolveElementByLabel(targetLabel)
            if (found?.element != null) {
                (found.element.bounds.centerX / geom.widthPx.toFloat()) to (found.element.bounds.centerY / geom.heightPx.toFloat())
            } else (endX to endY)
        } else (endX to endY)

        val normPts = buildList {
            add(startX to startY)
            addAll(waypoints.take(20))
            add(finalEnd)
        }
        val pxPts = normPts.map { (x, y) -> resolveNormToDisplayPx(x, y) }
        val holdPath = Path().apply { moveTo(pxPts.first().first, pxPts.first().second) }
        val dragPath = buildSmoothOrLinearPath(pxPts, smooth = waypoints.isNotEmpty())
        val hDur = holdMs.coerceIn(150L, 4000L)
        val dDur = dragMs.coerceIn(120L, 6000L)
        val hoverDur = hoverBeforeReleaseMs.coerceIn(0L, 3000L)
        emitGestureVisual(normPts, hDur + dDur + hoverDur)

        val ok = runCatching {
            val s1 = GestureDescription.StrokeDescription(holdPath, 0L, hDur, true)
            val s2 = s1.continueStroke(dragPath, 0L, dDur, hoverDur > 0L)
            val finalStroke = if (hoverDur > 0L) {
                val endHold = Path().apply { moveTo(pxPts.last().first, pxPts.last().second) }
                s2.continueStroke(endHold, 0L, hoverDur, false)
            } else s2
            dispatchStrokes(listOf(finalStroke), safeToRetry = false, screenBefore = readScreenSnapshot()).completed
        }.getOrDefault(false)
        logGesture(if (ok) "INFO" else "WARN", "GESTURE", "hold_and_drag wp=${waypoints.size} hover=${hoverDur}ms ok=$ok")
        return ok
    }

    suspend fun dragElement(
        fromLabel: String,
        toLabel: String? = null,
        direction: String? = null,
        distanceFrac: Float = 0.35f,
        holdMs: Long = 350L
    ): TapExecutionResult {
        val from = resolveElementByLabel(fromLabel)
            ?: return TapExecutionResult(false, 0.5f, 0.5f, "Element not found: $fromLabel", false)
        if (from.isMultiple) return from.asResult()
        val geom = getDisplayGeometry()
        val sx = (from.element!!.bounds.centerX / geom.widthPx.toFloat()).coerceIn(0f, 1f)
        val sy = (from.element.bounds.centerY / geom.heightPx.toFloat()).coerceIn(0f, 1f)
        val (ex, ey) = if (!toLabel.isNullOrBlank()) {
            val to = resolveElementByLabel(toLabel)
                ?: return TapExecutionResult(false, sx, sy, "Target not found: $toLabel", false)
            if (to.isMultiple) return to.asResult()
            (to.element!!.bounds.centerX / geom.widthPx.toFloat()).coerceIn(0f, 1f) to
                (to.element.bounds.centerY / geom.heightPx.toFloat()).coerceIn(0f, 1f)
        } else {
            val plan = GridMath.resolveDirectionalSwipe(sx, sy, direction ?: "right", distanceFrac, geom.widthPx, geom.heightPx)
            if (plan != null) (plan.endX / geom.widthPx.toFloat()) to (plan.endY / geom.heightPx.toFloat()) else (sx + 0.25f).coerceAtMost(0.95f) to sy
        }
        val before = readScreenSnapshot()
        val ok = holdAndDragNormalized(sx, sy, ex, ey, holdMs = holdMs)
        val (_, cmp) = settleAndCompare(before)
        return TapExecutionResult(ok && cmp.changed, ex, ey, from.element.label, true, screenChange = cmp.summary, screenChanged = cmp.changed)
    }

    suspend fun pinchNormalized(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        zoomIn: Boolean = true,
        angleDegrees: Float = 0f,
        scale: Float = 1.0f,
        durationMs: Long = 450L,
        repeat: Int = 1
    ): Boolean {
        if (isForegroundPackageBlocked() || isPausedByUser()) return false
        val geom = getDisplayGeometry()
        val dur = durationMs.coerceIn(120L, 4000L)
        val times = repeat.coerceIn(1, 5)
        var allOk = true
        repeat(times) {
            val pair = GridMath.pinchEndpoints(
                centerX, centerY, zoomIn, angleDegrees, scale,
                geom.widthPx, geom.heightPx,
                geom.cutoutLeft, geom.cutoutTop, geom.cutoutRight, geom.cutoutBottom
            )
            val p1 = Path().apply { moveTo(pair.finger1Start.first, pair.finger1Start.second); lineTo(pair.finger1End.first, pair.finger1End.second) }
            val p2 = Path().apply { moveTo(pair.finger2Start.first, pair.finger2Start.second); lineTo(pair.finger2End.first, pair.finger2End.second) }
            emitMultiVisual(
                listOf(
                    FingerTrackVisual(listOf((pair.finger1Start.first / geom.widthPx) to (pair.finger1Start.second / geom.heightPx), (pair.finger1End.first / geom.widthPx) to (pair.finger1End.second / geom.heightPx)), 0xFF00E5FF),
                    FingerTrackVisual(listOf((pair.finger2Start.first / geom.widthPx) to (pair.finger2Start.second / geom.heightPx), (pair.finger2End.first / geom.widthPx) to (pair.finger2End.second / geom.heightPx)), 0xFFA78BFA)
                ),
                dur
            )
            val out = dispatchStrokes(
                listOf(GestureDescription.StrokeDescription(p1, 0L, dur), GestureDescription.StrokeDescription(p2, 0L, dur)),
                safeToRetry = false,
                screenBefore = readScreenSnapshot()
            )
            allOk = allOk && out.completed
            if (times > 1) delay(90L)
        }
        logGesture(if (allOk) "INFO" else "WARN", "GESTURE", "pinch zoomIn=$zoomIn angle=$angleDegrees scale=$scale rep=$times ok=$allOk")
        return allOk
    }

    suspend fun pinchOnElement(label: String, zoomIn: Boolean = true, angleDegrees: Float = 0f, scale: Float = 1.0f): TapExecutionResult {
        val target = resolveElementByLabel(label)
            ?: return TapExecutionResult(false, 0.5f, 0.5f, "Element not found: $label", false)
        if (target.isMultiple) return target.asResult()
        val geom = getDisplayGeometry()
        val cx = (target.element!!.bounds.centerX / geom.widthPx.toFloat()).coerceIn(0.15f, 0.85f)
        val cy = (target.element.bounds.centerY / geom.heightPx.toFloat()).coerceIn(0.15f, 0.85f)
        val ok = pinchNormalized(cx, cy, zoomIn, angleDegrees, scale)
        return TapExecutionResult(ok, cx, cy, target.element.label, true)
    }

    suspend fun multiTouch(tracks: List<List<Pair<Float, Float>>>, durationMs: Long? = 480L): GestureOutcome {
        if (isForegroundPackageBlocked() || isPausedByUser()) {
            return GestureOutcome(false, false, false, warning = "Blocked app or paused")
        }
        val cappedTracks = tracks.take(5).filter { it.isNotEmpty() }.map { it.take(64) }
        if (cappedTracks.isEmpty()) return GestureOutcome(false, false, false, warning = "No finger tracks provided")
        val dur = (durationMs ?: 480L).coerceIn(30L, 8000L)
        val geom = getDisplayGeometry()
        val visualPalette = listOf(0xFF00E5FF, 0xFFA78BFA, 0xFF34D399, 0xFFFBBF24, 0xFFFB7185)
        emitMultiVisual(cappedTracks.mapIndexed { i, pts -> FingerTrackVisual(pts, visualPalette[i % visualPalette.size]) }, dur)

        val strokes = cappedTracks.map { normPts ->
            val pxPts = normPts.map { (nx, ny) -> resolveNormToDisplayPx(nx, ny) }
            val path = if (pxPts.size == 1) {
                Path().apply { moveTo(pxPts.first().first, pxPts.first().second) }
            } else {
                buildSmoothOrLinearPath(pxPts, smooth = true)
            }
            GestureDescription.StrokeDescription(path, 0L, dur)
        }
        val out = dispatchStrokes(strokes, safeToRetry = false, screenBefore = readScreenSnapshot())
        logGesture(if (out.completed) "INFO" else "WARN", "GESTURE", "multi_touch fingers=${cappedTracks.size} dur=${dur}ms ok=${out.completed}")
        return out
    }

    suspend fun twoFingerScroll(direction: String, distanceFrac: Float = 0.45f, durationMs: Long = 380L): GestureOutcome {
        val geom = getDisplayGeometry()
        val plan = GridMath.resolveDirectionalSwipe(0.5f, 0.5f, direction, distanceFrac, geom.widthPx, geom.heightPx)
            ?: return GestureOutcome(false, false, false, warning = "Invalid direction: $direction")
        val sx = plan.startX / geom.widthPx; val sy = plan.startY / geom.heightPx
        val ex = plan.endX / geom.widthPx; val ey = plan.endY / geom.heightPx
        val isVert = direction.lowercase() in setOf("up", "down")
        val off = 0.11f
        val t1 = if (isVert) listOf((sx - off).coerceIn(0.08f, 0.92f) to sy, (ex - off).coerceIn(0.08f, 0.92f) to ey)
        else listOf(sx to (sy - off).coerceIn(0.08f, 0.92f), ex to (ey - off).coerceIn(0.08f, 0.92f))
        val t2 = if (isVert) listOf((sx + off).coerceIn(0.08f, 0.92f) to sy, (ex + off).coerceIn(0.08f, 0.92f) to ey)
        else listOf(sx to (sy + off).coerceIn(0.08f, 0.92f), ex to (ey + off).coerceIn(0.08f, 0.92f))
        return multiTouch(listOf(t1, t2), durationMs)
    }

    suspend fun twoFingerTap(centerX: Float = 0.5f, centerY: Float = 0.5f, separation: Float = 0.12f): GestureOutcome {
        val half = separation.coerceIn(0.04f, 0.35f) / 2f
        return multiTouch(
            listOf(
                listOf((centerX - half).coerceIn(0.05f, 0.95f) to centerY.coerceIn(0.05f, 0.95f)),
                listOf((centerX + half).coerceIn(0.05f, 0.95f) to centerY.coerceIn(0.05f, 0.95f))
            ),
            durationMs = 65L
        )
    }

    suspend fun threeFingerSwipe(direction: String, distanceFrac: Float = 0.45f, durationMs: Long = 340L): GestureOutcome {
        val geom = getDisplayGeometry()
        val plan = GridMath.resolveDirectionalSwipe(0.5f, 0.5f, direction, distanceFrac, geom.widthPx, geom.heightPx)
            ?: return GestureOutcome(false, false, false, warning = "Invalid direction: $direction")
        val sx = plan.startX / geom.widthPx; val sy = plan.startY / geom.heightPx
        val ex = plan.endX / geom.widthPx; val ey = plan.endY / geom.heightPx
        val isVert = direction.lowercase() in setOf("up", "down")
        val tracks = listOf(-0.14f, 0f, 0.14f).map { off ->
            if (isVert) listOf((sx + off).coerceIn(0.06f, 0.94f) to sy, (ex + off).coerceIn(0.06f, 0.94f) to ey)
            else listOf(sx to (sy + off).coerceIn(0.06f, 0.94f), ex to (ey + off).coerceIn(0.06f, 0.94f))
        }
        return multiTouch(tracks, durationMs)
    }

    suspend fun rotateGesture(centerX: Float = 0.5f, centerY: Float = 0.5f, degrees: Float = 90f, clockwise: Boolean = true, radiusNorm: Float = 0.18f, durationMs: Long = 520L): GestureOutcome {
        val geom = getDisplayGeometry()
        val (cx, cy) = resolveNormToDisplayPx(centerX, centerY)
        val radiusPx = radiusNorm.coerceIn(0.08f, 0.35f) * minOf(geom.widthPx, geom.heightPx)
        val (f1, f2) = GridMath.rotateArcs(cx, cy, degrees, clockwise, radiusPx)
        val n1 = f1.map { (x, y) -> (x / geom.widthPx).coerceIn(0.01f, 0.99f) to (y / geom.heightPx).coerceIn(0.01f, 0.99f) }
        val n2 = f2.map { (x, y) -> (x / geom.widthPx).coerceIn(0.01f, 0.99f) to (y / geom.heightPx).coerceIn(0.01f, 0.99f) }
        return multiTouch(listOf(n1, n2), durationMs)
    }

    suspend fun multiFingerTap(fingers: Int, centerX: Float = 0.5f, centerY: Float = 0.5f): GestureOutcome {
        val n = fingers.coerceIn(1, 5)
        val r = 0.09f
        val tracks = if (n == 1) {
            listOf(listOf(centerX to centerY))
        } else {
            (0 until n).map { i ->
                val rad = Math.toRadians(i * (360.0 / n))
                val x = (centerX + kotlin.math.cos(rad).toFloat() * r).coerceIn(0.05f, 0.95f)
                val y = (centerY + kotlin.math.sin(rad).toFloat() * r).coerceIn(0.05f, 0.95f)
                listOf(x to y)
            }
        }
        return multiTouch(tracks, durationMs = 65L)
    }

    suspend fun parallelGestures(tracks: List<List<Pair<Float, Float>>>, durationMs: Long = 450L): GestureOutcome =
        multiTouch(tracks, durationMs)

    // ---- Problem 10: Node actions first (scroll, slider, text selection) ----

    suspend fun scrollDirection(direction: String, distance: String = "medium", numericDistance: Float? = null): Boolean {
        return scrollDirectionWithOutcome(direction, distance, numericDistance).completed
    }

    suspend fun scrollDirectionWithOutcome(direction: String, distance: String = "medium", numericDistance: Float? = null): GestureOutcome {
        val dir = direction.trim().lowercase()
        val normDist = numericDistance ?: GridMath.distanceWordToFraction(distance) ?: 0.52f
        val isFullOrMed = normDist >= 0.45f
        val before = readScreenSnapshot()
        if (before.isBlockedApp || isPausedByUser()) {
            return GestureOutcome(false, cancelled = false, retried = false, warning = "Blocked app or paused")
        }

        // Try native scrollable node action first for medium/full scrolls
        if (isFullOrMed && dir in setOf("up", "down", "left", "right")) {
            val nodeOk = performDirectionalNodeScroll(dir)
            if (nodeOk) {
                val (_, cmp) = settleAndCompare(before)
                if (cmp.changed) {
                    logGesture("INFO", "GESTURE", "scroll dir=$dir via node action changed=true")
                    return GestureOutcome(true, cancelled = false, retried = false, screenChange = "scrolled ($dir): ${cmp.summary}")
                }
            }
        }
        val out = directionalSwipe(direction = dir, distanceFraction = normDist, edgeToEdge = normDist >= 0.85f)
        if (!out.completed) {
            val msg = if (out.cancelled) "gesture cancelled" else "scroll gesture failed"
            return out.copy(screenChange = msg)
        }
        val (_, cmp) = settleAndCompare(before)
        val summary = if (cmp.changed) {
            "scrolled ($dir): ${cmp.summary}"
        } else {
            "did not move, probably at the end"
        }
        logGesture(if (cmp.changed) "INFO" else "WARN", "GESTURE", "scroll dir=$dir changed=${cmp.changed} $summary")
        return out.copy(completed = cmp.changed, screenChange = summary)
    }

    private fun performDirectionalNodeScroll(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetAction = when (direction.lowercase()) {
            "down" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "up" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            "right" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "left" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> return false
        }
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val rect = Rect()
        fun find(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14) return
            if (node.isVisibleToUser && node.isScrollable) {
                node.getBoundsInScreen(rect)
                val area = rect.width().toLong() * rect.height().toLong()
                if (area > bestArea) {
                    best = node
                    bestArea = area
                }
            }
            for (i in 0 until node.childCount) find(node.getChild(i), depth + 1)
        }
        find(root, 0)
        val scrollable = best ?: return false
        val acted = runCatching { scrollable.performAction(targetAction) }.getOrDefault(false)
        if (acted) return true
        val fallback = if (direction == "down" || direction == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return runCatching { scrollable.performAction(fallback) }.getOrDefault(false)
    }

    suspend fun setSlider(label: String?, percent: Float): Pair<Boolean, String> {
        if (isForegroundPackageBlocked() || isPausedByUser()) return false to "Blocked app or paused"
        val pct = percent.coerceIn(0f, 100f)
        val root = rootInActiveWindow ?: return false to "No active window"
        val seekNode = findSeekBarNode(root, label)
        if (seekNode != null) {
            val range = seekNode.rangeInfo
            if (range != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val targetVal = range.min + (range.max - range.min) * (pct / 100f)
                val args = Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, targetVal)
                }
                val ok = runCatching { seekNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args) }.getOrDefault(false)
                if (ok) {
                    logGesture("INFO", "GESTURE", "set_slider '$label' -> ${pct.toInt()}% via ACTION_SET_PROGRESS")
                    return true to "Set slider to ${pct.toInt()}%"
                }
            }
            // Fallback drag along slider bounds
            val rect = Rect()
            seekNode.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                val geom = getDisplayGeometry()
                val curX = rect.centerX() / geom.widthPx.toFloat()
                val endX = (rect.left + rect.width() * (pct / 100f)) / geom.widthPx.toFloat()
                val cy = rect.centerY() / geom.heightPx.toFloat()
                val ok = swipeNormalized(curX, cy, endX, cy, durationMs = 300L, preciseDrag = true)
                return ok to if (ok) "Dragged slider to ${pct.toInt()}%" else "Slider drag failed"
            }
        }
        return false to "Slider not found${if (!label.isNullOrBlank()) " for '$label'" else ""}"
    }

    private fun findSeekBarNode(root: AccessibilityNodeInfo, label: String?): AccessibilityNodeInfo? {
        val lower = label?.trim()?.lowercase().orEmpty()
        var fallback: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 14) return null
            val cls = node.className?.toString().orEmpty()
            val isSlider = cls.contains("SeekBar", ignoreCase = true) || cls.contains("Slider", ignoreCase = true) || node.rangeInfo != null
            if (node.isVisibleToUser && isSlider) {
                if (lower.isBlank()) return node
                val text = "${node.text?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()} ${node.viewIdResourceName.orEmpty()}".lowercase()
                if (text.contains(lower)) return node
                if (fallback == null) fallback = node
            }
            for (i in 0 until node.childCount) {
                val f = walk(node.getChild(i), depth + 1)
                if (f != null) return f
            }
            return null
        }
        return walk(root, 0) ?: fallback
    }

    fun performTextSelectionAction(action: String, start: Int = 0, end: Int = -1): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "No active window"
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
            ?: return false to "No editable field found"
        val textLen = focused.text?.length ?: 0
        return when (action.lowercase()) {
            "select_all" -> {
                val args = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, textLen)
                }
                val ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args) }.getOrDefault(false)
                ok to if (ok) "Selected all text" else "Could not select all"
            }
            "select_text" -> {
                val s = start.coerceIn(0, textLen)
                val e = (if (end < 0) textLen else end).coerceIn(s, textLen)
                val args = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, s)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, e)
                }
                val ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args) }.getOrDefault(false)
                ok to if (ok) "Selected range $s..$e" else "Could not select range"
            }
            "copy_selection" -> {
                val ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_COPY) }.getOrDefault(false)
                ok to if (ok) "Copied selection" else "Could not copy selection"
            }
            "cut_selection" -> {
                val ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_CUT) }.getOrDefault(false)
                ok to if (ok) "Cut selection" else "Could not cut selection"
            }
            else -> false to "Unknown selection action: $action"
        }
    }

    private data class ElementResolveResult(
        val element: IndexedElement? = null,
        val candidates: List<String> = emptyList(),
        val isMultiple: Boolean = false
    ) {
        fun asResult() = TapExecutionResult(false, 0.5f, 0.5f, "Multiple matches: ${candidates.joinToString(", ")}", false, candidates = candidates)
    }

    private fun resolveElementByLabel(label: String): ElementResolveResult? {
        val snap = readScreenSnapshot()
        if (snap.isBlockedApp) return null
        val indexed = snap.elements.map { el ->
            IndexedElement(
                index = el.index, label = el.label, text = el.text, contentDesc = el.contentDesc,
                viewId = el.viewId, bounds = ElementBounds(el.bounds.left, el.bounds.top, el.bounds.right, el.bounds.bottom),
                clickable = el.clickable, editable = el.editable, packageName = snap.packageName
            )
        }
        return when (val m = ElementMatcher.findMatch(label, indexed)) {
            is ElementMatchResult.Exact -> ElementResolveResult(m.element)
            is ElementMatchResult.Single -> ElementResolveResult(m.element)
            is ElementMatchResult.Multiple -> ElementResolveResult(candidates = m.candidates.map { it.label }.distinct().take(6), isMultiple = true)
            ElementMatchResult.NotFound -> null
        }
    }

    private fun buildSmoothOrLinearPath(pxPts: List<Pair<Float, Float>>, smooth: Boolean): Path {
        return Path().apply {
            moveTo(pxPts.first().first, pxPts.first().second)
            if (smooth && pxPts.size >= 3) {
                for (i in 1 until pxPts.size - 1) {
                    val midX = (pxPts[i].first + pxPts[i + 1].first) / 2f
                    val midY = (pxPts[i].second + pxPts[i + 1].second) / 2f
                    quadTo(pxPts[i].first, pxPts[i].second, midX, midY)
                }
                lineTo(pxPts.last().first, pxPts.last().second)
            } else {
                for (i in 1 until pxPts.size) lineTo(pxPts[i].first, pxPts[i].second)
            }
        }
    }

    suspend fun tapGridCell(
        cellNumber: Int,
        cols: Int,
        rows: Int,
        captureWidth: Int = 0,
        captureHeight: Int = 0
    ): TapExecutionResult {
        val center = GridMath.computeGridCellCenter(cellNumber, cols, rows)
            ?: return TapExecutionResult(false, 0.5f, 0.5f, "Invalid grid cell $cellNumber", false)
        val snap = readScreenSnapshot()
        if (snap.isBlockedApp) {
            return TapExecutionResult(false, center.first, center.second, "Blocked app: ${snap.packageName}", false)
        }
        val result = tapNormalized(center.first, center.second, snap, captureWidth, captureHeight)
        return result.copy(hitLabel = "Grid #$cellNumber (${result.hitLabel})")
    }

    suspend fun scrollToTop(): Boolean {
        var anyChanged = false
        repeat(4) {
            val before = readScreenSnapshot()
            if (before.isBlockedApp) return anyChanged
            val ok = scrollDirection("up", "full")
            if (!ok) return anyChanged
            val (_, cmp) = settleAndCompare(before)
            if (cmp.changed) {
                anyChanged = true
            } else {
                return anyChanged
            }
        }
        return anyChanged
    }

    fun typeIntoFocused(
        text: String,
        allowedOtpApps: Collection<String> = emptySet(),
        allowExplicitUserOrScreenOtp: Boolean = false
    ): Pair<Boolean, String> {
        if (SafetyPolicy.looksLikeCardNumber(text)) {
            logGesture("WARN", "GESTURE", "type blocked: card number detected")
            return false to "Blocked: refusing to type a card number"
        }
        val root = rootInActiveWindow ?: return false to "No active window"
        val currentPkg = root.packageName?.toString().orEmpty()
        var focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
        // Part 9 & 14: Auto-find browser URL bar or search icon/bar when no field is focused yet
        if (focused == null) {
            if (isBrowserPackage(currentPkg)) {
                focusBrowserAddressBar(root)
            } else {
                findAndClickSearchTrigger(root)
            }
            val freshRoot = rootInActiveWindow ?: root
            focused = freshRoot.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findFirstEditable(freshRoot)
        }
        if (focused == null) {
            return false to "No editable field found on $currentPkg (tried address/search bar lookup)"
        }

        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) focused.hintText?.toString() else null
        val desc = focused.contentDescription?.toString()
        val viewId = focused.viewIdResourceName
        val className = focused.className?.toString().orEmpty()
        val isCustomOrWeb = className.contains("WebView", ignoreCase = true) ||
            className.contains("Flutter", ignoreCase = true) ||
            className.contains("React", ignoreCase = true) ||
            (!className.contains("EditText", ignoreCase = true) && focused.isEditable)

        val isOtpOnly = SafetyPolicy.isOtpOnlyField(focused.isPassword, hint, desc, viewId)
        val sensitive = SafetyPolicy.isSensitiveInputField(
            isPassword = focused.isPassword,
            hint = hint,
            contentDescription = desc,
            viewId = viewId,
            packageName = currentPkg,
            allowedOtpApps = allowedOtpApps,
            allowExplicitUserOrScreenOtp = allowExplicitUserOrScreenOtp
        )
        if (sensitive) {
            logGesture("WARN", "GESTURE", "type blocked: sensitive field in $currentPkg")
            return false to "Blocked: never types into password, PIN, card, or non-allowlisted OTP fields"
        }
        val safeLogLabel = if (isOtpOnly) "len=${text.length} [otp-redacted]" else "len=${text.length}"
        val attemptsLog = mutableListOf<String>()

        // Part 14 Chain Step 1: Vayu IME commitText (auto-switch via Shizuku if ready, restore after)
        var ok = false
        var verified = false
        var methodUsed = "none"
        var prevImeToRestore = ""
        val imeStatus = com.example.ime.VayuImeBridge.checkSystemStatus(this)
        if (!imeStatus.second && imeStatus.first && com.example.terminal.ShizukuBridge.checkStatus(this).permissionGranted) {
            val prev = com.example.terminal.ShizukuBridge.getCurrentDefaultIme(this)
            val vayuImeComp = "$packageName/.ime.VayuInputMethodService"
            if (prev.isNotBlank() && prev != vayuImeComp) {
                val sw = com.example.terminal.ShizukuBridge.switchIme(this, vayuImeComp)
                if (sw.ok) prevImeToRestore = prev
            }
        }
        try {
            if (com.example.ime.VayuImeBridge.isActive()) {
                methodUsed = "vayu_ime"
                ok = com.example.ime.VayuImeBridge.commitText(text)
                verified = ok && verifyTypedText(focused, text, isOtpOnly)
                attemptsLog.add("vayu_ime=${if (verified) "verified" else if (ok) "unverified" else "fail"}")
            }

            // Step 2: ACTION_FOCUS + ACTION_SET_TEXT
            if (!verified) {
                methodUsed = "set_text"
                runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
                verified = ok && verifyTypedText(focused, text, isOtpOnly)
                attemptsLog.add("set_text=${if (verified) "verified" else if (ok) "unverified" else "fail"}")
            }

            // Step 3: Click + refresh + retry (helps Chrome/Opera address bars, WebView, Flutter & custom editors)
            if (!verified) {
                methodUsed = "click_set_text"
                runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                runCatching { focused.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                runCatching { focused.refresh() }
                if (isCustomOrWeb) {
                    runCatching {
                        val sel = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, (focused.text?.length ?: 0))
                        }
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
                    }
                }
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
                verified = ok && verifyTypedText(focused, text, isOtpOnly)
                attemptsLog.add("click_retry=${if (verified) "verified" else if (ok) "unverified" else "fail"}")
            }

            // Step 4: Safe clipboard-paste fallback
            if (!verified) {
                methodUsed = "clipboard_paste"
                val pasted = runCatching {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    if (cm != null) {
                        val prev = cm.primaryClip
                        val clip = android.content.ClipData.newPlainText("vayu_input", text)
                        if (isOtpOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            val flagKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                android.content.ClipDescription.EXTRA_IS_SENSITIVE
                            } else "android.content.extra.IS_SENSITIVE"
                            clip.description.extras = (clip.description.extras ?: android.os.PersistableBundle()).apply {
                                putBoolean(flagKey, true)
                            }
                        }
                        cm.setPrimaryClip(clip)
                        runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                        val pOk = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                        if (!isOtpOnly && prev != null) {
                            runCatching { cm.setPrimaryClip(prev) }
                        } else if (isOtpOnly) {
                            runCatching { cm.clearPrimaryClip() }
                        }
                        pOk
                    } else false
                }.getOrDefault(false)
                ok = pasted
                verified = pasted && verifyTypedText(focused, text, isOtpOnly)
                attemptsLog.add("paste=${if (verified) "verified" else if (ok) "unverified" else "fail"}")
            }

            // Step 5: Shizuku `input text` fallback (never used for OTP!)
            if (!verified && !isOtpOnly && com.example.terminal.ShizukuBridge.checkStatus(this).permissionGranted) {
                methodUsed = "shizuku_input"
                val shizRes = com.example.terminal.ShizukuBridge.inputText(this, text)
                ok = shizRes.ok
                verified = ok && verifyTypedText(focused, text, isOtpOnly = false)
                attemptsLog.add("shizuku=${if (verified) "verified" else if (ok) "unverified" else "fail"}")
            }
        } finally {
            if (prevImeToRestore.isNotBlank()) {
                runCatching { com.example.terminal.ShizukuBridge.switchIme(this, prevImeToRestore) }
            }
        }

        val trace = attemptsLog.joinToString(", ")
        logGesture(
            if (verified) "INFO" else "WARN",
            "GESTURE",
            "type pkg=$currentPkg method=$methodUsed ok=$ok verified=$verified [$trace] $safeLogLabel"
        )
        return when {
            verified -> true to if (isOtpOnly) "OTP entered and length-verified via $methodUsed" else "Typed and verified via $methodUsed ($trace)"
            isOtpOnly -> false to "OTP verification failed ($trace) — field content/length did not match"
            ok -> false to "Text sent via $methodUsed but full-match verification failed ($trace)"
            else -> false to "Typing failed in $currentPkg ($className) [$trace]"
        }
    }

    private fun verifyTypedText(node: AccessibilityNodeInfo, expected: String, isOtpOnly: Boolean): Boolean {
        return runCatching {
            node.refresh()
            val actual = node.text?.toString()
            val isMasked = node.isPassword || (actual != null && actual.any { it == '•' || it == '*' || it == '●' })
            verifyTypedTextMatch(actual = actual, expected = expected, isMaskedOrPassword = isMasked, isOtpOnly = isOtpOnly)
        }.getOrElse { e ->
            logGesture("WARN", "GESTURE", "verifyTypedText error: ${e.message}")
            false
        }
    }

    /**
     * Part 14: Reliable Enter/Search submission chain:
     * 1) Accessibility ACTION_IME_ENTER (API 30+)
     * 2) Vayu IME sendSearchOrEnter()
     * 3) Shizuku input keyevent KEYCODE_ENTER
     */
    fun pressEnterOrSearch(): Pair<Boolean, String> {
        val root = rootInActiveWindow
        val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
        if (focused != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ok = runCatching {
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }.getOrDefault(false)
            if (ok) return true to "Submitted via ACTION_IME_ENTER"
        }
        if (com.example.ime.VayuImeBridge.isActive() && com.example.ime.VayuImeBridge.sendSearchOrEnter()) {
            return true to "Submitted via Vayu IME Search/Enter"
        }
        if (com.example.terminal.ShizukuBridge.checkStatus(this).permissionGranted) {
            val res = com.example.terminal.ShizukuBridge.inputKeyEvent(this, android.view.KeyEvent.KEYCODE_ENTER)
            if (res.ok) return true to "Submitted via Shizuku KEYCODE_ENTER"
            return false to "Enter failed (Shizuku: ${res.stderr.ifBlank { res.stdout }})"
        }
        return false to "Enter/Search action failed (no IME enter, Vayu IME inactive, Shizuku unavailable)"
    }

    /**
     * Part 9: Targets Chrome/Opera/Edge/Firefox address bars via viewId -> hint -> top-center tap -> retry -> parent ACTION_CLICK.
     */
    fun focusBrowserAddressBar(rootNode: AccessibilityNodeInfo? = rootInActiveWindow): Boolean {
        val root = rootNode ?: return false
        val idCandidates = listOf(
            "url_bar", "addressbar", "location_bar", "search_box_text",
            "omnibox", "url_field", "toolbar_url", "mozac_browser_toolbar_url_view"
        )
        fun findByIdOrHint(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 28) return null
            val vid = node.viewIdResourceName?.lowercase().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.lowercase().orEmpty() else ""
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val idMatch = idCandidates.any { vid.contains(it) }
            val hintMatch = hint.contains("search or type") || hint.contains("address") || hint.contains("url") ||
                desc.contains("address bar") || desc.contains("search or type")
            if ((idMatch || hintMatch) && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val found = findByIdOrHint(node.getChild(i), depth + 1)
                if (found != null) return found
            }
            return null
        }
        val bar = findByIdOrHint(root, 0)
        if (bar != null) {
            if (runCatching { bar.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                bar.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                return true
            }
            if (runCatching { bar.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }.getOrDefault(false)) {
                return true
            }
            val r = Rect()
            bar.getBoundsInScreen(r)
            if (!r.isEmpty) {
                dispatchGestureSimpleTap(r.exactCenterX(), r.exactCenterY())
                return true
            }
        }
        // Top-center coordinate fallback for custom browser chrome
        val (w, h) = getFreshScreenSize()
        if (w > 0 && h > 0) {
            dispatchGestureSimpleTap(w * 0.5f, h * 0.085f)
            return true
        }
        return false
    }

    private fun isBrowserPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("chrome") || p.contains("opera") || p.contains("firefox") ||
            p.contains("brave") || p.contains("emmx") || p.contains("browser") || p.contains("duckduckgo")
    }

    private fun findAndClickSearchTrigger(root: AccessibilityNodeInfo): Boolean {
        fun findSearch(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 24) return null
            val vid = node.viewIdResourceName?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.lowercase().orEmpty()
            val matches = desc == "search" || txt == "search" ||
                vid.contains("search_button") || vid.contains("search_bar") || vid.contains("search_icon") ||
                desc.contains("search") && node.isClickable
            if (matches && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val found = findSearch(node.getChild(i), depth + 1)
                if (found != null) return found
            }
            return null
        }
        val target = findSearch(root, 0) ?: return false
        return runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) ||
            runCatching { target.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }.getOrDefault(false)
    }

    private fun dispatchGestureSimpleTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        return runCatching {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }.getOrDefault(false)
    }

    /**
     * Reads visible non-sensitive text from the current screen so the user can say
     * "ye copy kar lo" or tap "Copy Screen" in the Floating Lead.
     */
    fun readVisibleScreenTextForCopy(maxChars: Int = 2000): Pair<Boolean, String> {
        val snap = readScreenSnapshot()
        if (snap.isBlockedApp) return false to "Blocked app — cannot copy screen text"
        val pieces = snap.elements
            .filter { el ->
                !el.password && !SafetyPolicy.isSensitiveInputField(
                    isPassword = el.password,
                    hint = null,
                    contentDescription = el.contentDesc,
                    viewId = el.viewId
                )
            }
            .map { it.text.ifBlank { it.contentDesc }.trim() }
            .filter { it.length >= 2 && !SafetyPolicy.looksLikeCardNumber(it) && !SafetyPolicy.containsSensitiveOtpOrSecret(it) }
            .distinct()
        if (pieces.isEmpty()) return false to "No safe visible text found to copy"
        val joined = pieces.joinToString("\n").take(maxChars)
        return true to joined
    }

    /**
     * Safely pastes current clipboard text into the focused field, blocking sensitive inputs.
     */
    fun pasteClipboardSafely(
        clipboardText: String,
        allowedOtpApps: Collection<String> = emptySet(),
        allowExplicitUserOrScreenOtp: Boolean = false
    ): Pair<Boolean, String> {
        if (clipboardText.isBlank()) return false to "Clipboard is empty"
        if (SafetyPolicy.looksLikeCardNumber(clipboardText)) {
            return false to "Blocked: refusing to paste a card number"
        }
        return typeIntoFocused(
            text = clipboardText,
            allowedOtpApps = allowedOtpApps,
            allowExplicitUserOrScreenOtp = allowExplicitUserOrScreenOtp
        )
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    /**
     * Searches visible nodes for a toggle (Switch / CheckBox / labelled control) matching
     * any keyword and clicks it if its current checked state differs from desiredOn.
     * Returns (acted, statusMessage).
     */
    fun findAndToggleSwitch(keywords: List<String>, desiredOn: Boolean?): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "No active window"
        val lowered = keywords.map { it.lowercase() }

        fun findMatchingRow(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 14) return null
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (lowered.any { text.contains(it) || desc.contains(it) }) {
                return node
            }
            for (i in 0 until node.childCount) {
                val found = findMatchingRow(node.getChild(i), depth + 1)
                if (found != null) return found
            }
            return null
        }

        fun findCheckableInSubtree(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 5) return null
            if (node.isCheckable) return node
            for (i in 0 until node.childCount) {
                val f = findCheckableInSubtree(node.getChild(i), depth + 1)
                if (f != null) return f
            }
            return null
        }

        val labelNode = findMatchingRow(root, 0)
            ?: return false to "Toggle control not found (${keywords.firstOrNull().orEmpty()})"

        val checkable = findCheckableInSubtree(labelNode, 0)
            ?: findCheckableInSubtree(labelNode.parent, 0)
            ?: findCheckableInSubtree(labelNode.parent?.parent, 0)

        if (checkable != null) {
            val isOn = checkable.isChecked
            if (desiredOn != null && isOn == desiredOn) {
                return true to "Already ${if (isOn) "ON" else "OFF"}"
            }
            val clicked = runCatching {
                checkable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }.getOrDefault(false) || runCatching {
                checkable.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }.getOrDefault(false)
            return clicked to if (clicked) {
                "Toggled to ${if (desiredOn == true || (!isOn && desiredOn == null)) "ON" else "OFF"}"
            } else {
                "Failed to tap toggle"
            }
        }

        // Fallback: click labelNode or its clickable parent
        var cur: AccessibilityNodeInfo? = labelNode
        repeat(3) {
            if (cur?.isClickable == true) {
                val ok = cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (ok) return true to "Tapped ${keywords.firstOrNull().orEmpty()}"
            }
            cur = cur?.parent
        }
        return false to "No clickable toggle found for ${keywords.firstOrNull().orEmpty()}"
    }

    fun performGlobal(actionName: String): Boolean {
        val ok = when (actionName.lowercase().trim()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "power_menu" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "split_screen" -> performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else false
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            } else false
            "dismiss_notifications" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            "all_apps" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                performGlobalAction(GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS)
            } else {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            "accessibility_menu" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                performGlobalAction(GLOBAL_ACTION_ACCESSIBILITY_BUTTON)
            } else false
            else -> false
        }
        logGesture(if (ok) "INFO" else "WARN", "GESTURE", "global '$actionName' ok=$ok")
        return ok
    }

    fun launchAppByName(name: String): Pair<Boolean, String> {
        val target = name.trim().lowercase()
        if (target.isBlank()) return false to "Empty app name"
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val best = apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase() == target
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(target) ||
                it.activityInfo.packageName.lowercase().contains(target)
        } ?: return false to "App '$name' not found"

        val pkg = best.activityInfo.packageName
        if (SafetyPolicy.isPackageBlocked(pkg, packageName)) {
            return false to "Blocked app: $pkg"
        }
        val launchIntent = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return false to "Cannot launch $pkg"
        startActivity(launchIntent)
        return true to "Opened ${best.loadLabel(pm)}"
    }

    fun openWebUrl(url: String): Pair<Boolean, String> {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
            return false to "Blocked non-HTTP URL"
        }
        return runCatching {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            true to "Opened link"
        }.getOrElse { false to "Could not open URL" }
    }

    private suspend fun dispatchTapWithRetry(x: Float, y: Float, durationMs: Long): GestureOutcome {
        val path = Path().apply { moveTo(x, y) }
        return dispatchGestureWithRetry(path, durationMs)
    }

    private suspend fun dispatchGestureWithRetry(path: Path, durationMs: Long): GestureOutcome {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(30L, 8000L))
        return dispatchStrokes(listOf(stroke), safeToRetry = true, screenBefore = null)
    }

    private suspend fun dispatchStrokes(
        strokes: List<GestureDescription.StrokeDescription>,
        safeToRetry: Boolean,
        screenBefore: ScreenSnapshot?
    ): GestureOutcome {
        if (strokes.isEmpty()) return GestureOutcome(false, false, false, warning = "No strokes")
        val first = dispatchStrokesOnce(strokes)
        if (first.completed || !first.cancelled) return first
        if (!safeToRetry && screenBefore != null) {
            val now = readScreenSnapshot()
            if (now.treeSignature != screenBefore.treeSignature) {
                return first.copy(screenChange = "Screen changed before retry")
            }
        }
        delay(60L)
        val second = dispatchStrokesOnce(strokes)
        return second.copy(retried = true)
    }

    private suspend fun dispatchStrokesOnce(strokes: List<GestureDescription.StrokeDescription>): GestureOutcome {
        val builder = GestureDescription.Builder()
        strokes.take(5).forEach { builder.addStroke(it) }
        val gesture = runCatching { builder.build() }.getOrElse {
            return GestureOutcome(false, false, false, warning = "Invalid gesture: ${it.message}")
        }
        return suspendCancellableCoroutine { cont ->
            val dispatched = runCatching {
                dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(GestureOutcome(completed = true, cancelled = false, retried = false))
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(GestureOutcome(completed = false, cancelled = true, retried = false))
                    }
                }, null)
            }.getOrDefault(false)
            if (!dispatched && cont.isActive) {
                cont.resume(GestureOutcome(completed = false, cancelled = false, retried = false))
            }
        }
    }

    private fun logGesture(level: String, tag: String, message: String) {
        val app = application as? VayuApplication ?: return
        serviceScope.launch {
            runCatching {
                app.memoryStore.log(level, tag, message, enabled = true)
            }
        }
    }

    companion object {
        @Volatile
        var instance: VayuAccessibilityService? = null
            private set
    }
}

/**
 * Part 17(क) & Part 14: Strict post-type verification.
 * - For OTP masked fields: verify exact length equality only (never inspect or log OTP digits).
 * - For OTP unmasked fields: verify exact trimmed equality.
 * - For normal text: strict full-match (trimmed lowercase exact match or full expected substring — never truncated).
 */
internal fun verifyTypedTextMatch(
    actual: String?,
    expected: String,
    isMaskedOrPassword: Boolean,
    isOtpOnly: Boolean
): Boolean {
    val exp = expected.trim()
    if (exp.isEmpty()) return false
    if (actual.isNullOrEmpty()) return false
    if (isOtpOnly) {
        return if (isMaskedOrPassword) {
            actual.length == exp.length
        } else {
            actual.trim() == exp
        }
    }
    if (isMaskedOrPassword) {
        return actual.length == exp.length
    }
    val normAct = actual.trim().lowercase()
    val normExp = exp.lowercase()
    return normAct == normExp || normAct.contains(normExp)
}

