package com.example.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.core.DirectPhoneController

/**
 * Compact floating call control overlay shown during an active call when overlay permission is granted.
 * Displays caller label, elapsed call timer, Mute, Speaker, and End Call controls.
 */
class CallOverlay(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootView: LinearLayout? = null
    private var timerView: TextView? = null
    private var startTimeMs = 0L
    private var muted = false
    private var speaker = false

    private val ticker = object : Runnable {
        override fun run() {
            val tv = timerView ?: return
            val elapsed = ((System.currentTimeMillis() - startTimeMs) / 1000L).coerceAtLeast(0L)
            tv.text = String.format("%02d:%02d", elapsed / 60, elapsed % 60)
            mainHandler.postDelayed(this, 1000L)
        }
    }

    val isShowing: Boolean
        get() = rootView?.isAttachedToWindow == true

    fun show(callerLabel: String) {
        if (!Settings.canDrawOverlays(context)) return
        if (isShowing) return
        startTimeMs = System.currentTimeMillis()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 140
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(28, 16, 16, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = 60f
                setStroke(2, Color.parseColor("#8810B981"))
            }
        }
        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 18, 0)
        }
        val nameTv = TextView(context).apply {
            text = callerLabel.ifBlank { "Active Call" }
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
        }
        val tTv = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.parseColor("#10B981"))
            textSize = 11f
        }
        infoCol.addView(nameTv)
        infoCol.addView(tTv)
        timerView = tTv

        val muteBtn = Button(context).apply {
            text = "Mute"
            textSize = 10f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                muted = !muted
                DirectPhoneController.setMute(context, muted)
                text = if (muted) "Unmute" else "Mute"
            }
        }
        val spkBtn = Button(context).apply {
            text = "Spk"
            textSize = 10f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                speaker = !speaker
                DirectPhoneController.setSpeakerphone(context, speaker)
                setTextColor(if (speaker) Color.parseColor("#00E5FF") else Color.WHITE)
            }
        }
        val endBtn = Button(context).apply {
            text = "End"
            textSize = 10f
            setTextColor(Color.parseColor("#FF5252"))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                DirectPhoneController.endActiveCall(context)
                hide()
            }
        }

        root.addView(infoCol)
        root.addView(muteBtn)
        root.addView(spkBtn)
        root.addView(endBtn)
        rootView = root
        runCatching { wm.addView(root, params) }
        mainHandler.post(ticker)
    }

    fun hide() {
        mainHandler.removeCallbacks(ticker)
        rootView?.let { runCatching { wm.removeView(it) } }
        rootView = null
        timerView = null
    }
}
