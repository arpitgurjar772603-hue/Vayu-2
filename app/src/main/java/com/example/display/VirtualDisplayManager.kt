package com.example.display

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import com.example.terminal.ShizukuBridge

data class VirtualDisplayStatus(
    val supported: Boolean,
    val active: Boolean,
    val displayId: Int,
    val accessibilityGesturesSupported: Boolean,
    val message: String
)

/**
 * Phase-2 Virtual Display manager for running background agent tasks on a separate hidden display.
 * Honestly checks Shizuku/elevated capability and Android API support before attempting creation,
 * supports launching an app onto the display, capturing frames via ImageReader, and cleanly
 * reporting when accessibility gestures cannot target virtual displays on this device.
 */
class VirtualDisplayManager(private val context: Context) {
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    fun checkStatus(): VirtualDisplayStatus {
        val shizuku = ShizukuBridge.checkStatus(context)
        val vd = virtualDisplay
        val apiSupportsLaunchDisplay = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        return VirtualDisplayStatus(
            supported = apiSupportsLaunchDisplay && shizuku.appInstalled && shizuku.serviceRunning && shizuku.permissionGranted,
            active = vd != null,
            displayId = vd?.display?.displayId ?: -1,
            accessibilityGesturesSupported = false, // Standard AccessibilityService cannot dispatch gestures to non-default private virtual displays on stock Android
            message = when {
                vd != null -> "Hidden display active (id=${vd.display.displayId}). Note: stock Accessibility gestures only target default display."
                !apiSupportsLaunchDisplay -> "Not supported: Android 8.0+ required."
                shizuku.permissionGranted -> "Shizuku active; hidden display can be created (experimental — accessibility gestures unsupported on stock Android)."
                else -> "Experimental (off by default): requires Shizuku (${shizuku.summary})"
            }
        )
    }

    fun create(width: Int = 720, height: Int = 1280, densityDpi: Int = 320): VirtualDisplayStatus {
        if (virtualDisplay != null) return checkStatus()
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: return VirtualDisplayStatus(false, false, -1, false, "DisplayManager unavailable")
        return runCatching {
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            virtualDisplay = dm.createVirtualDisplay(
                "VayuAgentHiddenDisplay",
                width,
                height,
                densityDpi,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            checkStatus()
        }.getOrElse { e ->
            release()
            VirtualDisplayStatus(false, false, -1, false, "Virtual display failed: ${e.message}")
        }
    }

    fun launchAppOnDisplay(packageName: String): Pair<Boolean, String> {
        val vd = virtualDisplay ?: return false to "Hidden virtual display is not active."
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return false to "Not supported on this Android version."
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return false to "Package '$packageName' has no launchable activity."
        return runCatching {
            val opts = ActivityOptions.makeBasic().setLaunchDisplayId(vd.display.displayId).toBundle()
            launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent, opts)
            true to "Launched $packageName on display ${vd.display.displayId}. Accessibility gestures are not supported on private virtual displays on this phone."
        }.getOrElse { e ->
            false to "Failed to launch on hidden display: ${e.message}"
        }
    }

    fun captureFrame(): Bitmap? {
        val reader = imageReader ?: return null
        val img = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            val plane = img.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * img.width
            val bmp = Bitmap.createBitmap(
                img.width + rowPadding / pixelStride,
                img.height,
                Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(buffer)
            if (bmp.width != img.width) {
                Bitmap.createBitmap(bmp, 0, 0, img.width, img.height).also { bmp.recycle() }
            } else bmp
        } catch (_: Exception) {
            null
        } finally {
            img.close()
        }
    }

    fun probeSupport(): VirtualDisplayStatus {
        val st = checkStatus()
        if (st.active) return st
        val created = create(360, 640, 160)
        val result = if (created.active) {
            created.copy(
                message = "Hidden display created (id=${created.displayId}), but stock Android AccessibilityService does NOT dispatch gestures to private virtual displays. Marked experimental/unsupported for full agent control."
            )
        } else created
        release()
        return result
    }

    fun release() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
    }
}
