package com.example.browser

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating TYPE_APPLICATION_OVERLAY window that attaches the exact same WebView
 * instance managed by [AgentBrowser] without reloading.
 */
class BrowserOverlay(
    private val context: Context,
    private val browser: AgentBrowser
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: LinearLayout? = null
    private var webContainer: FrameLayout? = null

    val isShowing: Boolean
        get() = rootView?.isAttachedToWindow == true

    fun show() {
        if (!Settings.canDrawOverlays(context)) {
            browser.show(useOverlay = false)
            return
        }
        if (isShowing) return
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.90f).toInt().coerceAtLeast(320)
        val h = (dm.heightPixels * 0.56f).toInt().coerceAtLeast(420)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            w, h, type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE0F172A"))
                cornerRadius = 36f
                setStroke(2, Color.parseColor("#6600E5FF"))
            }
            clipToOutline = true
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 12, 12, 12)
        }
        val title = TextView(context).apply {
            text = browser.state.value.currentTitle.ifBlank { "Vayu Browser" }
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val fullBtn = Button(context).apply {
            text = "Full"
            setTextColor(Color.parseColor("#00E5FF"))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                hide(keepSession = true)
                browser.show(useOverlay = false)
            }
        }
        val hideBtn = Button(context).apply {
            text = "Hide"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { hide(keepSession = true) }
        }
        header.addView(title)
        header.addView(fullBtn)
        header.addView(hideBtn)

        val container = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(header)
        root.addView(container)

        rootView = root
        webContainer = container
        runCatching {
            wm.addView(root, params)
            browser.attachToContainer(container)
        }
    }

    fun hide(keepSession: Boolean = true) {
        val rv = rootView ?: return
        val wc = webContainer
        if (wc != null) browser.detachFromContainer(wc)
        runCatching { wm.removeView(rv) }
        rootView = null
        webContainer = null
        if (!keepSession) {
            browser.clearPrivacyData()
        }
    }
}
