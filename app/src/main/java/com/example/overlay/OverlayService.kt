package com.example.overlay

import android.Manifest
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.MainActivity
import com.example.VayuApplication
import com.example.capture.MediaProjectionRequestActivity
import com.example.core.AgentRuntimeState
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import com.example.core.ThinkingStepsPosition
import com.example.overlay.OverlayEffectsRenderer.drawAnnotations
import com.example.overlay.OverlayEffectsRenderer.drawDebugTapMarker
import com.example.overlay.OverlayEffectsRenderer.drawGestureTrail
import com.example.overlay.OverlayEffectsRenderer.drawMultiFingerGesture
import com.example.overlay.OverlayEffectsRenderer.drawNumberedGrid
import com.example.overlay.OverlayEffectsRenderer.drawPathGestureTrail
import com.example.overlay.OverlayEffectsRenderer.drawTapEffect
import com.example.service.AgentForegroundService
import com.example.ui.components.AgentThinkingStepsStack
import com.example.ui.components.AnnouncementBanner
import com.example.ui.components.AutoFadingCaptionStrip
import com.example.ui.components.BluetoothRouteBadge
import com.example.ui.components.ScreenEdgeGlow
import com.example.ui.components.SessionEndPill
import com.example.ui.components.StatusBubbleSurface
import com.example.ui.components.VayuOrb
import com.example.ui.components.VoiceBars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.sin

private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    fun attach() {
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun detach() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }
}

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var app: VayuApplication
    private val owner = OverlayLifecycleOwner()
    private var visualView: ComposeView? = null
    private var visualParams: WindowManager.LayoutParams? = null
    private var bubbleView: ComposeView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var receiverRegistered = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON || intent?.action == Intent.ACTION_USER_PRESENT) {
                ensureViewsAttached()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        app = application as VayuApplication
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        owner.attach()

        registerScreenReceiver()
        mountVisualLayer()
        serviceScope.launch {
            val savedSettings = runCatching { app.settingsRepository.settingsFlow.first() }.getOrDefault(AgentSettings())
            mountBubbleLayer(savedSettings)
            app.stateHolder.update { it.copy(overlayRunning = true) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureViewsAttached()
        return START_STICKY
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    private fun ensureViewsAttached() {
        if (!::wm.isInitialized || !::app.isInitialized) return
        val vv = visualView
        val vp = visualParams
        if (vv != null && vp != null && !vv.isAttachedToWindow) {
            runCatching { wm.addView(vv, vp) }
        } else if (vv == null) {
            mountVisualLayer()
        }
        val bv = bubbleView
        val bp = bubbleParams
        if (bv != null && bp != null && !bv.isAttachedToWindow) {
            val (nx, ny) = clampBubblePosition(bp.x, bp.y)
            bp.x = nx
            bp.y = ny
            runCatching { wm.addView(bv, bp) }
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun mountVisualLayer() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        visualParams = params

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                val state by app.stateHolder.state.collectAsState()
                val settings by app.settingsRepository.settingsFlow.collectAsState(initial = AgentSettings())
                VisualOverlayLayer(
                    state = state,
                    voiceTelemetryFlow = app.stateHolder.voiceTelemetry,
                    settings = settings,
                    onDismissAnnouncement = { id ->
                        app.stateHolder.dismissAnnouncement(id)
                    },
                    onExpireCaption = { id ->
                        app.stateHolder.dismissCaption(id)
                    }
                )
            }
        }
        visualView = view
        runCatching { wm.addView(view, params) }
    }

    private fun clampBubblePosition(x: Int, y: Int): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val minX = 0
        val maxX = (dm.widthPixels - 140).coerceAtLeast(16)
        val minY = 72
        val bottomReserve = maxOf(240, (dm.heightPixels * 0.08f).toInt())
        val maxY = (dm.heightPixels - bottomReserve).coerceAtLeast(minY + 40)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    private fun mountBubbleLayer(initialSettings: AgentSettings) {
        val dm = resources.displayMetrics
        val rawX = if (initialSettings.overlayBubbleX >= 0) {
            initialSettings.overlayBubbleX
        } else {
            (dm.widthPixels - 200).coerceAtLeast(16)
        }
        val rawY = initialSettings.overlayBubbleY
        val (clampedX, clampedY) = clampBubblePosition(rawX, rawY)

        val baseCollapsedFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            baseCollapsedFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampedX
            y = clampedY
        }
        bubbleParams = params

        var pendingDragDx = 0f
        var pendingDragDy = 0f
        var dragFramePosted = false
        var collapsedSavedX = clampedX
        var collapsedSavedY = clampedY
        var deckOpenRequestedAtMs = 0L
        var deckWindowOpen = false

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            val flushDrag = Runnable {
                dragFramePosted = false
                if (pendingDragDx != 0f || pendingDragDy != 0f) {
                    val (nx, ny) = clampBubblePosition(
                        params.x + pendingDragDx.toInt(),
                        params.y + pendingDragDy.toInt()
                    )
                    pendingDragDx = 0f
                    pendingDragDy = 0f
                    if (nx != params.x || ny != params.y) {
                        params.x = nx
                        params.y = ny
                        collapsedSavedX = nx
                        collapsedSavedY = ny
                        runCatching { wm.updateViewLayout(this, params) }
                    }
                }
            }
            setContent {
                val state by app.stateHolder.state.collectAsState()
                val settings by app.settingsRepository.settingsFlow.collectAsState(initial = initialSettings)
                val scope = rememberCoroutineScope()

                // Floating capsule MUST always stay touchable so taps open the menu or toggle Vayu.
                LaunchedEffect(state.pendingConfirmation, state.lastErrorCard, state.rlActiveFeedbackPrompt) {
                    if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
                        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                        runCatching { wm.updateViewLayout(this@apply, params) }
                    }
                }

                FloatingLeadDeck(
                    state = state,
                    voiceTelemetryFlow = app.stateHolder.voiceTelemetry,
                    settings = settings,
                    onBeforeExpandChanged = { shouldUseDeckWindow ->
                        deckWindowOpen = shouldUseDeckWindow
                        val dmNow = resources.displayMetrics
                        val targetFlags = if (shouldUseDeckWindow) {
                            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        } else {
                            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        }
                        val targetW = if (shouldUseDeckWindow) {
                            (dmNow.widthPixels - 24).coerceAtMost((OverlayDimens.DeckMaxWidth.value * dmNow.density).toInt())
                        } else {
                            WindowManager.LayoutParams.WRAP_CONTENT
                        }
                        val targetH = if (shouldUseDeckWindow) {
                            WindowManager.LayoutParams.WRAP_CONTENT
                        } else {
                            WindowManager.LayoutParams.WRAP_CONTENT
                        }
                        val needsUpdate = params.flags != targetFlags || params.width != targetW || params.height != targetH
                        if (needsUpdate) {
                            if (shouldUseDeckWindow) {
                                deckOpenRequestedAtMs = SystemClock.elapsedRealtime()
                            } else {
                                params.x = collapsedSavedX
                                params.y = collapsedSavedY
                            }
                            params.flags = targetFlags
                            params.width = targetW
                            params.height = targetH
                            runCatching { wm.updateViewLayout(this, params) }
                        }
                    },
                    onDeckFirstFrameRendered = {
                        if (deckOpenRequestedAtMs > 0L) {
                            val elapsedMs = (SystemClock.elapsedRealtime() - deckOpenRequestedAtMs).coerceAtLeast(0L)
                            deckOpenRequestedAtMs = 0L
                            val msg = "FloatingLead deck open: ${elapsedMs}ms (status=${state.status}, reduceMotion=${settings.reduceMotion})"
                            Log.i("VayuOverlay", msg)
                            scope.launch(Dispatchers.IO) {
                                app.memoryStore.log("INFO", "OVERLAY", msg, enabled = settings.debugLoggingEnabled)
                            }
                        }
                    },
                    onDragBy = { dx, dy ->
                        if (state.orbTouchEnabled && !settings.overlayLocked) {
                            pendingDragDx += dx
                            pendingDragDy += dy
                            if (!dragFramePosted) {
                                dragFramePosted = true
                                postOnAnimation(flushDrag)
                            }
                        }
                    },
                    onDragEnd = {
                        if (state.orbTouchEnabled && !settings.overlayLocked) {
                            removeCallbacks(flushDrag)
                            dragFramePosted = false
                            val dmNow = resources.displayMetrics
                            val rawEndX = params.x + pendingDragDx.toInt()
                            val rawEndY = params.y + pendingDragDy.toInt()
                            pendingDragDx = 0f
                            pendingDragDy = 0f
                            val snapLeft = rawEndX < dmNow.widthPixels / 2
                            val targetX = if (snapLeft) 16 else (dmNow.widthPixels - 220).coerceAtLeast(16)
                            val (nx, ny) = clampBubblePosition(targetX, rawEndY)
                            params.x = nx
                            params.y = ny
                            collapsedSavedX = nx
                            collapsedSavedY = ny
                            runCatching { wm.updateViewLayout(this, params) }
                            scope.launch {
                                app.settingsRepository.update {
                                    it.copy(overlayBubbleX = nx, overlayBubbleY = ny)
                                }
                            }
                        }
                    },
                    onUpdateSettings = { transform ->
                        scope.launch { app.settingsRepository.update(transform) }
                    },
                    onCommand = { cmd ->
                        when (cmd) {
                            "__toggle_rec_pause__" -> {
                                val nextPaused = !state.recordingPaused
                                app.stateHolder.update { it.copy(recordingPaused = nextPaused) }
                                app.lifeLogTracker.paused = nextPaused
                                app.stateHolder.pushAnnouncement(if (nextPaused) "Recording paused" else "Recording resumed")
                            }
                            "__browser_show__" -> {
                                scope.launch { app.agentBrowser.show(useOverlay = false) }
                            }
                            "__browser_hide__" -> {
                                scope.launch { app.agentBrowser.hide() }
                            }
                            "__open_dialer__" -> {
                                app.openScreenRequest = "dialer"
                                runCatching {
                                    startActivity(
                                        Intent(this@OverlayService, MainActivity::class.java)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                            .putExtra("open_screen", "dialer")
                                    )
                                }
                            }
                            else -> {
                                AgentForegroundService.sendAction(this@OverlayService, AgentForegroundService.ACTION_COMMAND, cmd)
                            }
                        }
                    },
                    onCopyCustomText = { raw ->
                        scope.launch(Dispatchers.IO) {
                            val (ok, msg) = app.clipboardManager.writeSafe(
                                text = raw,
                                label = "Vayu",
                                saveToCatalog = settings.clipboardCatalogAutoSave,
                                source = "floating_manual_copy"
                            )
                            app.stateHolder.update {
                                it.copy(lastClipboardPreview = if (ok) app.clipboardManager.previewSafe(70) else it.lastClipboardPreview)
                            }
                            app.stateHolder.pushAnnouncement(msg)
                        }
                    },
                    onBubblePrimaryTap = {
                        handleBubbleTap(state)
                    },
                    onToggleScreenShare = { enabled ->
                        scope.launch {
                            app.settingsRepository.update { it.copy(liveScreenCaptureEnabled = enabled) }
                        }
                        if (enabled && Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !state.mediaProjectionReady) {
                            runCatching {
                                startActivity(
                                    Intent(this@OverlayService, MediaProjectionRequestActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    },
                    onPauseToggle = {
                        val action = if (state.status == AgentStatus.PAUSED) {
                            AgentForegroundService.ACTION_RESUME
                        } else {
                            AgentForegroundService.ACTION_PAUSE
                        }
                        AgentForegroundService.sendAction(this@OverlayService, action)
                    },
                    onStop = {
                        AgentForegroundService.sendAction(this@OverlayService, AgentForegroundService.ACTION_STOP)
                    },
                    onConfirm = { yes ->
                        AgentForegroundService.sendAction(
                            this@OverlayService,
                            if (yes) AgentForegroundService.ACTION_CONFIRM_YES
                            else AgentForegroundService.ACTION_CONFIRM_NO
                        )
                    },
                    onToggleMute = {
                        AgentForegroundService.sendAction(this@OverlayService, AgentForegroundService.ACTION_TOGGLE_MUTE)
                    },
                    onOpenApp = {
                        runCatching {
                            startActivity(
                                Intent(this@OverlayService, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            )
                        }
                    },
                    onCloseOverlay = { stopSelf() },
                    onFeedback = { positive ->
                        scope.launch(Dispatchers.IO) {
                            val ok = app.rlEngine.recordUserFeedback(positive)
                            app.stateHolder.pushAnnouncement(
                                if (ok) {
                                    if (positive) "Thanks! RL reward +" else "Noted! RL reward -"
                                } else "No recent action to rate yet"
                            )
                        }
                    }
                )
            }
        }
        bubbleView = view
        runCatching { wm.addView(view, params) }
    }

    private fun handleBubbleTap(state: AgentRuntimeState) {
        if (state.liveConnecting) return
        if (state.liveSpeaking) {
            AgentForegroundService.sendAction(this, AgentForegroundService.ACTION_INTERRUPT_LIVE)
            return
        }
        val isActive = state.liveConnected ||
            state.status == AgentStatus.THINKING ||
            state.status == AgentStatus.ACTING ||
            state.status == AgentStatus.PLANNING ||
            state.status == AgentStatus.WAITING ||
            state.status == AgentStatus.LISTENING ||
            state.status == AgentStatus.PAUSED

        if (isActive) {
            AgentForegroundService.sendAction(this, AgentForegroundService.ACTION_STOP)
            return
        }

        // Check prerequisites before starting so failure shows a clean message & stays Off
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            app.stateHolder.update {
                it.copy(
                    status = AgentStatus.ERROR,
                    statusMessage = "Grant microphone permission inside Vayu"
                )
            }
            return
        }
        if (!app.keyManager.hasConfiguredKeys()) {
            app.stateHolder.update {
                it.copy(
                    status = AgentStatus.ERROR,
                    statusMessage = "Add a Gemini API key in Keys screen"
                )
            }
            return
        }
        val ms = app.micGuard.state.value
        if (ms.inCall) return
        if (ms.mediaPlaying) {
            app.micGuard.startManualSessionOverride()
        }
        AgentForegroundService.sendAction(this, AgentForegroundService.ACTION_TOGGLE_ASSISTANT)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ensureViewsAttached()
        val params = bubbleParams ?: return
        val view = bubbleView ?: return
        val (nx, ny) = clampBubblePosition(params.x, params.y)
        params.x = nx
        params.y = ny
        runCatching { wm.updateViewLayout(view, params) }
        serviceScope.launch {
            app.settingsRepository.update {
                it.copy(overlayBubbleX = nx, overlayBubbleY = ny)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        visualView?.let { runCatching { wm.removeView(it) } }
        bubbleView?.let { runCatching { wm.removeView(it) } }
        visualView = null
        bubbleView = null
        owner.detach()
        serviceScope.cancel()
        if (::app.isInitialized) {
            app.stateHolder.update { it.copy(overlayRunning = false) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            context.startService(Intent(context, OverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }
}

@Composable
private fun VisualOverlayLayer(
    state: AgentRuntimeState,
    voiceTelemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.core.VoiceTelemetry>,
    settings: AgentSettings,
    onDismissAnnouncement: (Long) -> Unit = {},
    onExpireCaption: (Long) -> Unit = {}
) {
    if (settings.hideAllVisuals) return

    val rawCust = settings.customization
    val allAnimOn = rawCust.allAnimations
    val effectiveReduce = rawCust.reduceAnimations || settings.reduceMotion || state.safetyAutoDisabledHeavy
    val heavyAllowed = allAnimOn && !state.safetyAutoDisabledHeavy

    val accent = Color(settings.bubbleAccentHex)
    val speedScale = settings.globalAnimationSpeed.coerceIn(0.4f, 2.5f)
    val tapProgress = remember { Animatable(1f) }
    val gestureProgress = remember { Animatable(1f) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val tapDurationMs = if (allAnimOn && rawCust.tapRippleEnabled) {
        (rawCust.tapRippleDurationMs / speedScale).toInt().coerceIn(180, 1200)
    } else 220

    LaunchedEffect(state.touchVisual.tapEventId) {
        if (state.touchVisual.tapEventId != 0L && (settings.showTapVisuals || rawCust.tapRippleEnabled)) {
            tapProgress.snapTo(0f)
            tapProgress.animateTo(1f, tween(tapDurationMs))
        }
    }

    LaunchedEffect(state.touchVisual.gestureEventId) {
        if (state.touchVisual.gestureEventId != 0L && settings.showGestureVisuals) {
            gestureProgress.snapTo(0f)
            val dur = (state.touchVisual.gestureDurationMs / speedScale).toInt().coerceIn(180, 8000)
            gestureProgress.animateTo(1f, tween(dur))
        }
    }

    LaunchedEffect(state.annotations.size, state.debugTapEventId, settings.debugTapMarkerEnabled) {
        while (state.annotations.isNotEmpty() ||
            (settings.debugTapMarkerEnabled && state.debugTapEventId > 0L && (System.currentTimeMillis() - state.debugTapTimestampMs) <= 2050L)
        ) {
            nowMs = System.currentTimeMillis()
            delay(80L)
        }
        nowMs = System.currentTimeMillis()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Part 3.4: Optional touch-transparent 4-edge screen glow (heavy, OFF by default)
        if (heavyAllowed && rawCust.screenEdgeGlowEnabled && !state.screenSharePausedForSafety) {
            val fgPkg = state.currentForegroundPackage.lowercase()
            val autoDim = rawCust.edgeGlowAutoDimOnVideoGame && (
                fgPkg.contains("youtube") || fgPkg.contains("netflix") || fgPkg.contains("game") ||
                    fgPkg.contains("video") || fgPkg.contains("vlc") || fgPkg.contains("primevideo")
                )
            ScreenEdgeGlow(
                status = state.status,
                liveConnected = state.liveConnected,
                liveSpeaking = state.liveSpeaking,
                muted = state.assistantMuted,
                listeningColor = Color(rawCust.edgeGlowListeningHex),
                speakingColor = Color(rawCust.edgeGlowSpeakingHex),
                thinkingColor = Color(rawCust.edgeGlowThinkingHex),
                thicknessDp = rawCust.edgeGlowThicknessDp.dp,
                brightness = rawCust.edgeGlowBrightness,
                muteFadeMs = if (rawCust.micMuteTransitionEnabled) rawCust.micMuteTransitionMs else 80,
                reduceMotion = effectiveReduce,
                autoDim = autoDim
            )
        }

        // Canvas layer: gesture streaks, tap ripples, and ink annotations
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (settings.showGestureVisuals && gestureProgress.value < 0.99f && !state.screenSharePausedForSafety) {
                when {
                    state.touchVisual.multiFingerTracks.isNotEmpty() -> {
                        drawMultiFingerGesture(
                            tracks = state.touchVisual.multiFingerTracks,
                            progress = gestureProgress.value,
                            accent = accent
                        )
                    }
                    state.touchVisual.gesturePoints.size >= 2 -> {
                        drawPathGestureTrail(
                            points = state.touchVisual.gesturePoints.map { (x, y) -> Offset(x * size.width, y * size.height) },
                            progress = gestureProgress.value,
                            accent = accent
                        )
                    }
                    else -> {
                        drawGestureTrail(
                            start = Offset(state.touchVisual.gestureStartX * size.width, state.touchVisual.gestureStartY * size.height),
                            end = Offset(state.touchVisual.gestureEndX * size.width, state.touchVisual.gestureEndY * size.height),
                            progress = gestureProgress.value,
                            accent = accent,
                            swipeStreakStyle = if (allAnimOn && rawCust.tapRippleEnabled) rawCust.swipeStreakStyle else null
                        )
                    }
                }
            }

            if ((settings.showTapVisuals || (allAnimOn && rawCust.tapRippleEnabled)) &&
                tapProgress.value < 0.99f && !state.screenSharePausedForSafety
            ) {
                drawTapEffect(
                    pos = Offset(state.touchVisual.tapX * size.width, state.touchVisual.tapY * size.height),
                    progress = tapProgress.value,
                    accent = if (allAnimOn && rawCust.tapRippleEnabled) Color(rawCust.tapRippleColorHex) else accent,
                    isLongPress = state.touchVisual.isLongPress,
                    isDoubleTap = state.touchVisual.isDoubleTap,
                    customSizeDp = if (allAnimOn && rawCust.tapRippleEnabled) rawCust.tapRippleSizeDp else 56f,
                    longPressStyle = rawCust.longPressRippleStyle
                )
            }

            if (allAnimOn && rawCust.inkAnnotationsEnabled && state.annotations.isNotEmpty() && !state.screenSharePausedForSafety) {
                drawAnnotations(state.annotations, nowMs, accent, rawCust.inkStrokeWidthDp)
            }

            if (state.gridOverlayVisible && !state.screenSharePausedForSafety) {
                drawNumberedGrid(
                    cols = settings.gridColumns,
                    rows = settings.gridRows,
                    accent = Color(0xFF22D3EE)
                )
            }

            if (state.debugElementOverlayVisible && state.debugElementBoxes.isNotEmpty() && !state.screenSharePausedForSafety) {
                val w = size.width
                val h = size.height
                val textPaint = android.graphics.Paint().apply {
                    isAntiAlias = true
                    color = android.graphics.Color.WHITE
                    textSize = 22f
                    isFakeBoldText = true
                }
                val bgPaint = android.graphics.Paint().apply {
                    isAntiAlias = true
                    style = android.graphics.Paint.Style.FILL
                }
                state.debugElementBoxes.forEach { box ->
                    val boxColor = when (box.kind) {
                        "edit" -> Color(0xFFF59E0B)
                        "scroll" -> Color(0xFF8B5CF6)
                        else -> Color(0xFF10B981)
                    }
                    val left = box.leftNorm * w
                    val top = box.topNorm * h
                    val bw = ((box.rightNorm - box.leftNorm) * w).coerceAtLeast(8f)
                    val bh = ((box.bottomNorm - box.topNorm) * h).coerceAtLeast(8f)
                    drawRect(
                        color = boxColor.copy(alpha = 0.85f),
                        topLeft = Offset(left, top),
                        size = androidx.compose.ui.geometry.Size(bw, bh),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5f)
                    )
                    val tag = "#${box.index}"
                    bgPaint.color = android.graphics.Color.argb(210, 15, 23, 42)
                    val tw = textPaint.measureText(tag)
                    val canvas = drawContext.canvas.nativeCanvas
                    canvas.drawRoundRect(left, (top - 24f).coerceAtLeast(0f), left + tw + 10f, (top - 24f).coerceAtLeast(0f) + 24f, 6f, 6f, bgPaint)
                    canvas.drawText(tag, left + 5f, (top - 24f).coerceAtLeast(0f) + 18f, textPaint)
                }
            }

            if (settings.debugTapMarkerEnabled && state.debugTapEventId > 0L && !state.screenSharePausedForSafety) {
                val age = nowMs - state.debugTapTimestampMs
                if (age in 0L..2000L) {
                    drawDebugTapMarker(
                        pxX = state.debugTapPxX,
                        pxY = state.debugTapPxY,
                        normX = state.debugTapNormX,
                        normY = state.debugTapNormY,
                        label = state.debugTapLabel,
                        ageMs = age
                    )
                }
            }
        }

        // Part 2.3: Transient announcement banner below status bar (auto-dismiss + safety timeout)
        if (allAnimOn && rawCust.statusBubblesEnabled) {
            AnnouncementBanner(
                entry = state.announcements.lastOrNull(),
                accent = accent,
                reduceMotion = effectiveReduce,
                onDismiss = onDismissAnnouncement,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 34.dp, start = 20.dp, end = 20.dp)
            )
        }

        // PDF Section 4 fix: Auto-fading action text / captions (replaces old text on update, fades after duration)
        if (settings.showCaptions && (state.captions.isNotEmpty() || state.captionText.isNotBlank())) {
            val maxCap = rawCust.statusBubblesMaxCaptions.coerceIn(1, 2)
            val captionsToShow = if (state.captions.isNotEmpty()) {
                state.captions.takeLast(maxCap).map { it.text }
            } else {
                listOf(state.captionText)
            }
            val effectiveCaptionId = if (state.captionId > 0L) {
                state.captionId
            } else {
                state.captionText.hashCode().toLong()
            }
            AutoFadingCaptionStrip(
                captionId = effectiveCaptionId,
                captions = captionsToShow,
                durationMs = settings.actionTextDurationMs,
                accent = accent,
                reduceMotion = effectiveReduce,
                onExpired = onExpireCaption,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 74.dp, start = 20.dp, end = 20.dp)
            )
        }

        // Part 3.2: Corner stack of Agent Thinking Steps (max 3)
        if (allAnimOn && rawCust.agentThinkingStepsEnabled && state.thinkingSteps.isNotEmpty()) {
            val stepsAlign = when (rawCust.thinkingStepsPosition) {
                ThinkingStepsPosition.TOP_LEFT -> Alignment.TopStart
                ThinkingStepsPosition.TOP_RIGHT -> Alignment.TopEnd
                ThinkingStepsPosition.BOTTOM_LEFT -> Alignment.BottomStart
                ThinkingStepsPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
            }
            val topPad = if (rawCust.thinkingStepsPosition == ThinkingStepsPosition.TOP_LEFT ||
                rawCust.thinkingStepsPosition == ThinkingStepsPosition.TOP_RIGHT
            ) 118.dp else 0.dp
            val bottomPad = if (topPad == 0.dp) 84.dp else 0.dp
            AgentThinkingStepsStack(
                steps = state.thinkingSteps,
                accent = accent,
                scale = rawCust.thinkingStepsScale.coerceIn(0.75f, 1.35f),
                reduceMotion = effectiveReduce,
                modifier = Modifier
                    .align(stepsAlign)
                    .padding(top = topPad, bottom = bottomPad, start = 14.dp, end = 14.dp)
            )
        }

        // Part 2.1 & 3.1: Overlay VoiceBars + small Vayu Orb while Live is active
        val showOverlayVoiceBars = allAnimOn && rawCust.voiceBarsEnabled && (state.liveConnected || state.liveSpeaking)
        val showOverlayOrb = rawCust.vayuOrbEnabled && rawCust.orbOverlayEnabled &&
            (state.liveConnected || state.liveConnecting || state.liveSpeaking)
        if (showOverlayVoiceBars || showOverlayOrb) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp)
            ) {
                if (showOverlayOrb) {
                    OverlayOrbSlice(
                        status = state.status,
                        liveSpeaking = state.liveSpeaking,
                        voiceTelemetryFlow = voiceTelemetryFlow,
                        muted = state.assistantMuted,
                        style = rawCust.orbStyle,
                        theme = rawCust.orbTheme,
                        muteFadeMs = if (rawCust.micMuteTransitionEnabled) rawCust.micMuteTransitionMs else 80,
                        reduceMotion = false
                    )
                }
                if (showOverlayVoiceBars) {
                    StatusBubbleSurface(accent = Color(rawCust.voiceBarsColorHex), shape = RoundedCornerShape(99.dp)) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OverlayVoiceBarsSlice(
                                voiceTelemetryFlow = voiceTelemetryFlow,
                                liveSpeaking = state.liveSpeaking && rawCust.voiceBarsShowReply,
                                color = Color(rawCust.voiceBarsColorHex),
                                barHeight = rawCust.voiceBarsHeightDp.coerceIn(14f, 34f).dp,
                                muted = state.assistantMuted,
                                muteFadeMs = if (rawCust.micMuteTransitionEnabled) rawCust.micMuteTransitionMs else 80,
                                reduceMotion = effectiveReduce
                            )
                        }
                    }
                }
            }
        }

        // Part 2.4: Brief End-of-Session Pill
        if (allAnimOn && rawCust.sessionEndPillEnabled && state.sessionEndPillId > 0L) {
            SessionEndPill(
                eventId = state.sessionEndPillId,
                text = state.sessionEndPillText,
                durationMs = rawCust.sessionEndPillDurationMs,
                accent = accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 92.dp)
            )
        }
    }
}

@Composable
private fun OverlayOrbSlice(
    status: AgentStatus,
    liveSpeaking: Boolean,
    voiceTelemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.core.VoiceTelemetry>,
    muted: Boolean,
    style: com.example.core.OrbStyle,
    theme: com.example.core.OrbTheme,
    muteFadeMs: Int,
    reduceMotion: Boolean
) {
    val telemetry by voiceTelemetryFlow.collectAsState()
    val audioLevel = if (liveSpeaking) {
        telemetry.replySpectrum.maxOrNull() ?: telemetry.micAmplitude
    } else telemetry.micAmplitude
    com.example.ui.threed.VayuOrb3DView(
        status = status,
        liveSpeaking = liveSpeaking,
        audioLevel = audioLevel,
        muted = muted,
        style = style,
        theme = theme,
        sizeDp = 42.dp,
        interactiveOrbit = false
    )
}

@Composable
private fun OverlayVoiceBarsSlice(
    voiceTelemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.core.VoiceTelemetry>,
    liveSpeaking: Boolean,
    color: Color,
    barHeight: androidx.compose.ui.unit.Dp,
    muted: Boolean,
    muteFadeMs: Int,
    reduceMotion: Boolean
) {
    val telemetry by voiceTelemetryFlow.collectAsState()
    VoiceBars(
        bands = if (liveSpeaking) telemetry.replySpectrum else telemetry.userSpectrum,
        color = color,
        barHeight = barHeight,
        muted = muted,
        muteFadeMs = muteFadeMs,
        reduceMotion = reduceMotion,
        isReply = liveSpeaking
    )
}

