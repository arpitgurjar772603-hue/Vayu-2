package com.example.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.VayuAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

data class CapturedFrame(
    val jpegBytes: ByteArray?,
    val isBlackFrame: Boolean,
    val unchangedFromPrevious: Boolean,
    val width: Int,
    val height: Int,
    val source: String = "none",
    val timestampMs: Long = System.currentTimeMillis(),
    val rawBitmapWidth: Int = width,
    val rawBitmapHeight: Int = height,
    val reused: Boolean = false,
    val isSecureScreen: Boolean = false,
    val statusNote: String = ""
)

/**
 * Atomically paired accessibility tree + full-display screenshot taken back-to-back.
 */
data class ConsistentFrame(
    val snapshot: ScreenSnapshot,
    val jpegBytes: ByteArray?,
    val isBlackFrame: Boolean,
    val captureWidth: Int,
    val captureHeight: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val source: String,
    val timestampMs: Long,
    val captureDurationMs: Long,
    val aspectRatioMatched: Boolean,
    val maybeStale: Boolean = false,
    val isSecureScreen: Boolean = false,
    val statusNote: String = ""
)

/**
 * Thread-safe screenshot capture manager.
 * - Uses ONE shared captureMutex so Live streaming and Vision never race takeScreenshot().
 * - ALWAYS prefers full-display AccessibilityService takeScreenshot(Display.DEFAULT_DISPLAY) (API 30+).
 * - Caches the latest good frame for 300 ms for non-forced callers.
 * - Retries takeScreenshot() once (~120 ms) before falling back to MediaProjection.
 * - Tracks separate Live & Vision fingerprints combining a 20x20 pixel hash with treeSignature.
 * - Uses a 16x16 grid and requires 2 consecutive black frames before flagging black/protected.
 */
class ScreenCaptureManager(private val context: Context) {

    private val captureMutex = Mutex()
    private val captureDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VayuCapture").apply {
            isDaemon = true
            priority = (Thread.MAX_PRIORITY - 1).coerceIn(Thread.MIN_PRIORITY, Thread.MAX_PRIORITY)
        }
    }.asCoroutineDispatcher()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var mediaProjection: MediaProjection? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var projectionCallback: MediaProjection.Callback? = null
    @Volatile private var displayListener: DisplayManager.DisplayListener? = null
    @Volatile private var lastDisplayW: Int = 0
    @Volatile private var lastDisplayH: Int = 0
    @Volatile private var lastDisplayDpi: Int = 0

    // Separate fingerprints for Live vs Vision so one never masks changes from the other
    @Volatile private var lastLivePixelFp: Long = 0L
    @Volatile private var lastLiveTreeSig: Int = 0
    @Volatile private var lastVisionPixelFp: Long = 0L
    @Volatile private var lastVisionTreeSig: Int = 0

    // Short 300 ms cache to absorb back-to-back non-forced captures without hitting rate limits
    @Volatile private var cachedGoodFrame: CapturedFrame? = null
    @Volatile private var cachedGoodAtMs: Long = 0L
    @Volatile private var consecutiveBlackFrames: Int = 0

    // Cached MediaProjection bitmap reused when no new surface frame was drawn & tree unchanged
    private val projLock = Any()
    private var lastProjectionBitmap: Bitmap? = null
    private var lastProjectionTreeSig: Int = 0

    /** True while a control task is actively capturing screenshots so Live can yield. */
    @Volatile var controlTaskCapturing: Boolean = false
    @Volatile var lastGoodFrameAtMs: Long = 0L
        private set
    @Volatile var lastGoodFrameSource: String = "none"
        private set

    fun hasMediaProjection(): Boolean = mediaProjection != null

    /**
     * Reads current physical display size and density (handles rotation, split-screen, foldables).
     */
    private fun readFreshDisplayMetrics(): Triple<Int, Int, Int> {
        val dm = context.resources.displayMetrics
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            val bounds = wm?.currentWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return Triple(bounds.width(), bounds.height(), dm.densityDpi)
            }
        }
        val dispMgr = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dispMgr?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display != null) {
            val real = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(real)
            if (real.widthPixels > 0 && real.heightPixels > 0) {
                return Triple(real.widthPixels, real.heightPixels, real.densityDpi)
            }
        }
        return Triple(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1), dm.densityDpi)
    }

    /**
     * MUST only be called from AgentForegroundService AFTER calling startForeground()
     * with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION.
     * Consumes the one-time consent Intent and never caches/reuses it.
     */
    fun startProjection(
        resultCode: Int,
        data: Intent?,
        onStopped: () -> Unit
    ): Pair<Boolean, String> {
        if (resultCode != Activity.RESULT_OK || data == null) {
            return false to "Screen capture permission was cancelled."
        }
        return try {
            releaseProjection()
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mgr.getMediaProjection(resultCode, data)
                ?: return false to "Could not create MediaProjection token."

            // Android 14+ requires registering a callback BEFORE createVirtualDisplay()
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    releaseProjectionResourcesOnly()
                    mediaProjection = null
                    projectionCallback = null
                    onStopped()
                }
            }
            mp.registerCallback(cb, mainHandler)
            mediaProjection = mp
            projectionCallback = cb

            setupVirtualDisplay(mp)
            registerDisplayResizeListener()
            true to "MediaProjection active."
        } catch (e: SecurityException) {
            releaseProjection()
            false to "MediaProjection denied (SecurityException): ${e.message ?: "foreground service type missing"}"
        } catch (e: IllegalStateException) {
            releaseProjection()
            false to "MediaProjection cannot reuse token: ${e.message ?: "please grant permission again"}"
        } catch (e: Exception) {
            releaseProjection()
            false to "MediaProjection failed: ${e.message ?: "unknown error"}"
        }
    }

    private fun setupVirtualDisplay(mp: MediaProjection) {
        val (w, h, dpi) = readFreshDisplayMetrics()
        lastDisplayW = w
        lastDisplayH = h
        lastDisplayDpi = dpi
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = mp.createVirtualDisplay(
            "VayuCapture",
            w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, mainHandler
        )
    }

    private fun resizeVirtualDisplayIfNeeded() {
        val mp = mediaProjection ?: return
        val (w, h, dpi) = readFreshDisplayMetrics()
        if (w == lastDisplayW && h == lastDisplayH && dpi == lastDisplayDpi) return
        lastDisplayW = w
        lastDisplayH = h
        lastDisplayDpi = dpi
        runCatching {
            val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            val oldReader = imageReader
            val vd = virtualDisplay
            if (vd != null) {
                vd.resize(w, h, dpi)
                vd.setSurface(newReader.surface)
                imageReader = newReader
                runCatching { oldReader?.close() }
            } else {
                releaseProjectionResourcesOnly()
                setupVirtualDisplay(mp)
            }
            resetChangeDetector()
            clearProjectionCache()
        }
    }

    private fun registerDisplayResizeListener() {
        unregisterDisplayResizeListener()
        val dispMgr = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                    resizeVirtualDisplayIfNeeded()
                }
            }
        }
        dispMgr.registerDisplayListener(listener, mainHandler)
        displayListener = listener
    }

    private fun unregisterDisplayResizeListener() {
        val listener = displayListener ?: return
        displayListener = null
        val dispMgr = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        runCatching { dispMgr?.unregisterDisplayListener(listener) }
    }

    /**
     * Captures a consistent (tree + full-display screenshot) frame back-to-back.
     * Waits briefly for settle (1.5s cap), reads tree before & after screenshot, and retries
     * at most 2 times. If the tree still changed after attempt 2, returns maybeStale = true.
     */
    suspend fun captureConsistentFrame(
        acc: VayuAccessibilityService,
        maxLongSidePx: Int,
        jpegQuality: Int,
        waitForSettleFirst: Boolean = true
    ): ConsistentFrame = captureMutex.withLock {
        withContext(captureDispatcher) {
            val startedMs = System.currentTimeMillis()
            if (waitForSettleFirst) {
                acc.waitForShortSettle(initialDelayMs = 120L, quietWindowMs = 260L, maxWaitMs = 1500L)
            }
            val geom = acc.getDisplayGeometry()
            var lastSnap = acc.readScreenSnapshot()
            var lastFrame = CapturedFrame(null, isBlackFrame = false, unchangedFromPrevious = false, 0, 0, source = "none")
            var maybeStale = false

            for (attempt in 1..2) {
                val beforeSnap = if (attempt == 1) lastSnap else acc.readScreenSnapshot()
                lastSnap = beforeSnap
                if (beforeSnap.isBlockedApp) {
                    consecutiveBlackFrames = 0
                    val dur = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                    return@withContext ConsistentFrame(
                        snapshot = beforeSnap,
                        jpegBytes = null,
                        isBlackFrame = true,
                        captureWidth = geom.widthPx,
                        captureHeight = geom.heightPx,
                        displayWidth = geom.widthPx,
                        displayHeight = geom.heightPx,
                        source = "blocked_app",
                        timestampMs = System.currentTimeMillis(),
                        captureDurationMs = dur,
                        aspectRatioMatched = true,
                        maybeStale = false,
                        isSecureScreen = true,
                        statusNote = "Blocked sensitive app (${beforeSnap.packageName}); screenshot suppressed by SafetyPolicy"
                    )
                }
                val frame = captureInternal(
                    maxLongSidePx = maxLongSidePx,
                    jpegQuality = jpegQuality,
                    skipIfUnchanged = false,
                    forceFresh = true,
                    isLive = false,
                    treeSignature = beforeSnap.treeSignature
                )
                lastFrame = frame
                val afterSnap = acc.readScreenSnapshot()
                if (afterSnap.treeSignature == beforeSnap.treeSignature) {
                    lastSnap = afterSnap
                    maybeStale = false
                    break
                }
                if (attempt == 2) {
                    lastSnap = afterSnap
                    maybeStale = true
                    Log.w("VayuCapture", "Tree still changing after 2 attempts — marking frame maybeStale=true")
                } else {
                    Log.i("VayuCapture", "Tree changed mid-capture (attempt $attempt/2), retrying once")
                }
            }

            val capW = lastFrame.rawBitmapWidth.takeIf { it > 0 } ?: geom.widthPx
            val capH = lastFrame.rawBitmapHeight.takeIf { it > 0 } ?: geom.heightPx
            val capAspect = capW.toFloat() / capH.coerceAtLeast(1).toFloat()
            val dispAspect = geom.widthPx.toFloat() / geom.heightPx.coerceAtLeast(1).toFloat()
            val aspectOk = abs(capAspect - dispAspect) < 0.03f
            if (!aspectOk) {
                Log.w("VayuCapture", "Aspect ratio mismatch! capture=${capW}x${capH} display=${geom.widthPx}x${geom.heightPx} source=${lastFrame.source}")
            }
            val dur = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            Log.i("VayuCapture", "ConsistentFrame src=${lastFrame.source} cap=${capW}x${capH} disp=${geom.widthPx}x${geom.heightPx} dur=${dur}ms black=${lastFrame.isBlackFrame} stale=$maybeStale")
            ConsistentFrame(
                snapshot = lastSnap,
                jpegBytes = lastFrame.jpegBytes,
                isBlackFrame = lastFrame.isBlackFrame,
                captureWidth = capW,
                captureHeight = capH,
                displayWidth = geom.widthPx,
                displayHeight = geom.heightPx,
                source = lastFrame.source,
                timestampMs = lastFrame.timestampMs,
                captureDurationMs = dur,
                aspectRatioMatched = aspectOk,
                maybeStale = maybeStale,
                isSecureScreen = lastFrame.isSecureScreen,
                statusNote = lastFrame.statusNote
            )
        }
    }

    /**
     * Returns the most recently cached non-black JPEG bytes for Glass Ball optical refraction.
     */
    fun getLatestCachedFrameBytes(): ByteArray? {
        val frame = cachedGoodFrame ?: return null
        if (frame.isBlackFrame || frame.isSecureScreen) return null
        return frame.jpegBytes
    }

    /**
     * Screenshot path for AgentLoop / Vision. Uses its own fingerprint separate from Live.
     */
    suspend fun captureJpeg(
        maxLongSidePx: Int,
        jpegQuality: Int,
        skipIfUnchanged: Boolean = false,
        treeSignature: Int = 0
    ): CapturedFrame = captureMutex.withLock {
        withContext(captureDispatcher) {
            val sig = if (treeSignature != 0) treeSignature else (VayuAccessibilityService.instance?.lastKnownTreeSignature ?: 0)
            captureInternal(
                maxLongSidePx = maxLongSidePx,
                jpegQuality = jpegQuality,
                skipIfUnchanged = skipIfUnchanged,
                forceFresh = !skipIfUnchanged,
                isLive = false,
                treeSignature = sig
            )
        }
    }

    /**
     * Screenshot path for Live video streaming. Shares the single captureMutex with Vision,
     * maintains its own fingerprint, and reuses the 300ms cache when !forceFresh.
     */
    suspend fun captureLiveJpeg(
        maxLongSidePx: Int,
        jpegQuality: Int,
        forceFresh: Boolean = false,
        treeSignature: Int = 0
    ): CapturedFrame = captureMutex.withLock {
        withContext(captureDispatcher) {
            val sig = if (treeSignature != 0) treeSignature else (VayuAccessibilityService.instance?.lastKnownTreeSignature ?: 0)
            captureInternal(
                maxLongSidePx = maxLongSidePx,
                jpegQuality = jpegQuality,
                skipIfUnchanged = !forceFresh,
                forceFresh = forceFresh,
                isLive = true,
                treeSignature = sig
            )
        }
    }

    private suspend fun captureInternal(
        maxLongSidePx: Int,
        jpegQuality: Int,
        skipIfUnchanged: Boolean,
        forceFresh: Boolean,
        isLive: Boolean,
        treeSignature: Int
    ): CapturedFrame {
        val nowCheck = System.currentTimeMillis()
        if (!forceFresh) {
            val cached = cachedGoodFrame
            if (cached != null && !cached.isBlackFrame && cached.jpegBytes != null && (nowCheck - cachedGoodAtMs) <= 300L) {
                return cached.copy(
                    unchangedFromPrevious = skipIfUnchanged && isSameFingerprint(isLive, lastLiveOrVisionPixel(isLive), treeSignature),
                    timestampMs = cachedGoodAtMs,
                    reused = true
                )
            }
        }

        var source = "none"
        var reusedBitmap = false
        val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val accService = VayuAccessibilityService.instance
            var accBmp = accService?.captureBitmap()
            // Retry once after ~120 ms on transient rate-limit failure before falling back
            if (accBmp == null && accService != null) {
                kotlinx.coroutines.delay(120L)
                accBmp = accService.captureBitmap()
            }
            if (accBmp != null) {
                source = "accessibility_full_display"
                accBmp
            } else {
                val (mpBmp, wasReused) = acquireFromMediaProjection(treeSignature)
                if (mpBmp != null) {
                    source = "media_projection"
                    reusedBitmap = wasReused
                }
                mpBmp
            }
        } else {
            val (mpBmp, wasReused) = acquireFromMediaProjection(treeSignature)
            if (mpBmp != null) {
                source = "media_projection"
                reusedBitmap = wasReused
            }
            mpBmp
        }

        val now = System.currentTimeMillis()
        if (bitmap == null) {
            Log.w("VayuCapture", "Screenshot failed from all sources (source=$source)")
            return CapturedFrame(null, isBlackFrame = false, unchangedFromPrevious = false, 0, 0, source = "none", timestampMs = now)
        }

        val rawW = bitmap.width
        val rawH = bitmap.height
        val looksBlack = detectBlackFrame(bitmap)
        if (looksBlack) {
            consecutiveBlackFrames += 1
            bitmap.recycle()
            val confirmedBlack = consecutiveBlackFrames >= 2
            val note = if (confirmedBlack) {
                "Screen is protected (FLAG_SECURE / black frame); cannot capture pixels — rely on UI tree or ask user to read it."
            } else {
                "Transient black frame sample ($consecutiveBlackFrames/2); retrying"
            }
            Log.w("VayuCapture", "Black frame sample count=$consecutiveBlackFrames confirmed=$confirmedBlack (source=$source)")
            return CapturedFrame(
                jpegBytes = null,
                isBlackFrame = confirmedBlack,
                unchangedFromPrevious = false,
                width = rawW,
                height = rawH,
                source = source,
                timestampMs = now,
                rawBitmapWidth = rawW,
                rawBitmapHeight = rawH,
                reused = reusedBitmap,
                isSecureScreen = confirmedBlack,
                statusNote = note
            )
        } else {
            consecutiveBlackFrames = 0
        }

        val scaled = scaleDown(bitmap, maxLongSidePx.coerceIn(480, 2048))
        if (scaled !== bitmap) bitmap.recycle()

        val fp = computeFingerprint(scaled)
        if (skipIfUnchanged && isSameFingerprint(isLive, fp, treeSignature)) {
            val w = scaled.width
            val h = scaled.height
            scaled.recycle()
            return CapturedFrame(
                jpegBytes = null,
                isBlackFrame = false,
                unchangedFromPrevious = true,
                width = w,
                height = h,
                source = source,
                timestampMs = now,
                rawBitmapWidth = rawW,
                rawBitmapHeight = rawH,
                reused = reusedBitmap
            )
        }
        updateFingerprint(isLive, fp, treeSignature)

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 95), out)
        val w = scaled.width
        val h = scaled.height
        scaled.recycle()
        lastGoodFrameAtMs = now
        lastGoodFrameSource = source
        val result = CapturedFrame(
            jpegBytes = out.toByteArray(),
            isBlackFrame = false,
            unchangedFromPrevious = false,
            width = w,
            height = h,
            source = source,
            timestampMs = now,
            rawBitmapWidth = rawW,
            rawBitmapHeight = rawH,
            reused = reusedBitmap
        )
        cachedGoodFrame = result
        cachedGoodAtMs = now
        return result
    }

    private fun lastLiveOrVisionPixel(isLive: Boolean): Long =
        if (isLive) lastLivePixelFp else lastVisionPixelFp

    private fun isSameFingerprint(isLive: Boolean, pixelFp: Long, treeSignature: Int): Boolean {
        val prevFp = if (isLive) lastLivePixelFp else lastVisionPixelFp
        val prevSig = if (isLive) lastLiveTreeSig else lastVisionTreeSig
        return prevFp != 0L && pixelFp == prevFp && treeSignature == prevSig
    }

    private fun updateFingerprint(isLive: Boolean, pixelFp: Long, treeSignature: Int) {
        if (isLive) {
            lastLivePixelFp = pixelFp
            lastLiveTreeSig = treeSignature
        } else {
            lastVisionPixelFp = pixelFp
            lastVisionTreeSig = treeSignature
        }
    }

    fun resetChangeDetector() {
        lastLivePixelFp = 0L
        lastLiveTreeSig = 0
        lastVisionPixelFp = 0L
        lastVisionTreeSig = 0
        cachedGoodFrame = null
        cachedGoodAtMs = 0L
        consecutiveBlackFrames = 0
    }

    private fun clearProjectionCache() {
        synchronized(projLock) {
            lastProjectionBitmap?.let { if (!it.isRecycled) it.recycle() }
            lastProjectionBitmap = null
            lastProjectionTreeSig = 0
        }
    }

    private fun acquireFromMediaProjection(treeSignature: Int): Pair<Bitmap?, Boolean> {
        val reader = imageReader ?: return null to false
        val image = runCatching { reader.acquireLatestImage() }.getOrNull()
        if (image == null) {
            // Reuse last projection frame when screen didn't redraw and accessibility tree is unchanged
            synchronized(projLock) {
                val prev = lastProjectionBitmap
                if (prev != null && !prev.isRecycled && lastProjectionTreeSig == treeSignature) {
                    val copy = runCatching { prev.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                    if (copy != null) return copy to true
                }
            }
            return null to false
        }
        val fresh = try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bmp = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(buf)
            Bitmap.createBitmap(bmp, 0, 0, image.width, image.height).also {
                if (it !== bmp) bmp.recycle()
            }
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
        if (fresh != null) {
            synchronized(projLock) {
                lastProjectionBitmap?.let { if (!it.isRecycled) it.recycle() }
                lastProjectionBitmap = runCatching { fresh.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                lastProjectionTreeSig = treeSignature
            }
        }
        return fresh to false
    }

    private fun scaleDown(src: Bitmap, maxSide: Int): Bitmap {
        val longSide = max(src.width, src.height)
        if (longSide <= maxSide) return src
        val ratio = maxSide.toFloat() / longSide.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun detectBlackFrame(bmp: Bitmap): Boolean {
        val stepX = (bmp.width / 16).coerceAtLeast(1)
        val stepY = (bmp.height / 16).coerceAtLeast(1)
        var nonBlack = 0
        var total = 0
        var y = stepY / 2
        while (y < bmp.height) {
            var x = stepX / 2
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val lum = Color.red(c) + Color.green(c) + Color.blue(c)
                if (lum > 18) nonBlack++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && nonBlack == 0
    }

    private fun computeFingerprint(bmp: Bitmap): Long {
        val stepX = (bmp.width / 20).coerceAtLeast(1)
        val stepY = (bmp.height / 20).coerceAtLeast(1)
        var hash = 1125899906842597L
        var y = stepY / 2
        while (y < bmp.height) {
            var x = stepX / 2
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val bucket = ((Color.red(c) shr 4) shl 8) or ((Color.green(c) shr 4) shl 4) or (Color.blue(c) shr 4)
                hash = 31L * hash + bucket
                x += stepX
            }
            y += stepY
        }
        return hash
    }

    private fun releaseProjectionResourcesOnly() {
        unregisterDisplayResizeListener()
        clearProjectionCache()
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        lastDisplayW = 0
        lastDisplayH = 0
        lastDisplayDpi = 0
    }

    fun releaseProjection() {
        releaseProjectionResourcesOnly()
        val cb = projectionCallback
        val mp = mediaProjection
        projectionCallback = null
        mediaProjection = null
        if (mp != null) {
            if (cb != null) runCatching { mp.unregisterCallback(cb) }
            runCatching { mp.stop() }
        }
    }
}
