package com.example.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.AgentForegroundService
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets

/**
 * Bridge allowing Vayu's agent loop to type reliably into ANY focused field via
 * [VayuInputMethodService]: base64 text input, field clear, key events, and clipboard.
 */
object VayuImeBridge {
    @Volatile
    private var serviceRef: WeakReference<VayuInputMethodService>? = null

    @Volatile
    private var currentStateLabel: String = "Idle — Agent Ready"

    fun attach(service: VayuInputMethodService) {
        serviceRef = WeakReference(service)
        service.updateStateLabel(currentStateLabel)
    }

    fun detach(service: VayuInputMethodService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
        }
    }

    fun isActive(): Boolean = serviceRef?.get() != null

    fun setStateLabel(label: String) {
        currentStateLabel = label
        serviceRef?.get()?.updateStateLabel(label)
    }

    fun getStateLabel(): String = currentStateLabel

    /** Returns (enabledInSettings, selectedAsDefault). */
    fun checkSystemStatus(context: Context): Pair<Boolean, Boolean> {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return false to false
        val pkg = context.packageName
        val enabled = runCatching {
            imm.enabledInputMethodList.any { it.packageName == pkg }
        }.getOrDefault(false)
        val defaultIme = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        }.getOrDefault("")
        val selected = defaultIme.startsWith("$pkg/")
        return enabled to selected
    }

    fun commitText(text: String): Boolean {
        val svc = serviceRef?.get() ?: return false
        setStateLabel("Typing for Vayu...")
        val ok = svc.commitPlainText(text)
        setStateLabel(if (ok) "Idle — Agent Ready" else "Input unavailable")
        return ok
    }

    fun commitBase64(base64Text: String): Boolean {
        val decoded = decodeBase64Utf8(base64Text) ?: return false
        return commitText(decoded)
    }

    fun clearField(): Boolean {
        val svc = serviceRef?.get() ?: return false
        setStateLabel("Clearing field...")
        val ok = svc.clearCurrentField()
        setStateLabel("Idle — Agent Ready")
        return ok
    }

    fun sendKey(keyName: String): Boolean {
        val svc = serviceRef?.get() ?: return false
        val keyCode = mapKeyNameToCode(keyName) ?: return false
        setStateLabel("Key: $keyName")
        val ok = svc.sendKeyCode(keyCode)
        setStateLabel("Idle — Agent Ready")
        return ok
    }

    fun pasteFromClipboard(): Boolean {
        val svc = serviceRef?.get() ?: return false
        setStateLabel("Pasting...")
        val ok = svc.pasteClipboard()
        setStateLabel("Idle — Agent Ready")
        return ok
    }

    fun sendSearchOrEnter(): Boolean {
        val svc = serviceRef?.get() ?: return false
        setStateLabel("Submitting...")
        val ok = svc.sendSearchOrEnter()
        setStateLabel("Idle — Agent Ready")
        return ok
    }

    fun copyToClipboard(context: Context, text: String): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText("vayu_text", text))
            true
        }.getOrDefault(false)
    }

    fun decodeBase64Utf8(b64: String): String? {
        return runCatching {
            val bytes = Base64.decode(b64.trim(), Base64.DEFAULT)
            String(bytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    fun encodeBase64Utf8(text: String): String {
        return Base64.encodeToString(text.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
    }

    fun mapKeyNameToCode(name: String): Int? = when (name.trim().lowercase()) {
        "enter", "return", "done" -> KeyEvent.KEYCODE_ENTER
        "backspace", "bksp" -> KeyEvent.KEYCODE_DEL
        "delete", "del", "forward_delete" -> KeyEvent.KEYCODE_FORWARD_DEL
        "tab" -> KeyEvent.KEYCODE_TAB
        "space" -> KeyEvent.KEYCODE_SPACE
        "escape", "esc" -> KeyEvent.KEYCODE_ESCAPE
        "home" -> KeyEvent.KEYCODE_MOVE_HOME
        "end" -> KeyEvent.KEYCODE_MOVE_END
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "search" -> KeyEvent.KEYCODE_SEARCH
        else -> null
    }
}

/**
 * Lightweight agent InputMethodService showing live agent state, a quick Switch Keyboard
 * button back to the user's normal keyboard, and an immediate Stop button.
 */
class VayuInputMethodService : InputMethodService() {
    private var statusView: TextView? = null

    override fun onCreate() {
        super.onCreate()
        VayuImeBridge.attach(this)
    }

    override fun onDestroy() {
        VayuImeBridge.detach(this)
        statusView = null
        super.onDestroy()
    }

    fun updateStateLabel(label: String) {
        val tv = statusView ?: return
        tv.post { tv.text = "Vayu IME • $label" }
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(24, 14, 24, 14)
        }
        val tv = TextView(this).apply {
            text = "Vayu IME • ${VayuImeBridge.getStateLabel()}"
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusView = tv

        val switchBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1E293B"))
            cornerRadius = 18f
        }
        val switchBtn = Button(this).apply {
            text = "Keyboard"
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.parseColor("#38BDF8"))
            background = switchBg
            setPadding(22, 8, 22, 8)
            minHeight = 96
            minimumHeight = 96
            setOnClickListener {
                runCatching {
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showInputMethodPicker()
                }
            }
        }

        val stopBg = GradientDrawable().apply {
            setColor(Color.parseColor("#991B1B"))
            cornerRadius = 18f
        }
        val stopBtn = Button(this).apply {
            text = "Stop"
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = stopBg
            setPadding(22, 8, 22, 8)
            minHeight = 96
            minimumHeight = 96
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 14 }
            setOnClickListener {
                AgentForegroundService.sendAction(this@VayuInputMethodService, AgentForegroundService.ACTION_STOP)
                VayuImeBridge.setStateLabel("Stopped")
            }
        }

        root.addView(tv)
        root.addView(switchBtn)
        root.addView(stopBtn)
        return root
    }

    fun commitPlainText(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        return runCatching { ic.commitText(text, 1) }.getOrDefault(false)
    }

    fun clearCurrentField(): Boolean {
        val ic = currentInputConnection ?: return false
        return runCatching {
            ic.beginBatchEdit()
            try {
                // Pass 1: selectAll + delete (works for WebView, EditText, Compose, Termux)
                ic.performContextMenuAction(android.R.id.selectAll)
                ic.commitText("", 1)
                // Pass 2: explicit surrounding text wipe in case selectAll was ignored
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted?.text != null && extracted.text.isNotEmpty()) {
                    val len = extracted.text.length
                    ic.setSelection(0, len)
                    ic.commitText("", 1)
                    ic.deleteSurroundingText(len, len)
                } else {
                    val before = ic.getTextBeforeCursor(500, 0)?.length ?: 0
                    val after = ic.getTextAfterCursor(500, 0)?.length ?: 0
                    if (before > 0 || after > 0) {
                        ic.deleteSurroundingText(before, after)
                    }
                }
            } finally {
                ic.endBatchEdit()
            }
            true
        }.getOrDefault(false)
    }

    fun sendSearchOrEnter(): Boolean {
        val ic = currentInputConnection ?: return false
        return runCatching {
            val handledSearch = ic.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
            if (handledSearch) return@runCatching true
            val handledGo = ic.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO)
            if (handledGo) return@runCatching true
            val handledSend = ic.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND)
            if (handledSend) return@runCatching true
            sendKeyCode(KeyEvent.KEYCODE_ENTER)
        }.getOrDefault(false)
    }

    fun sendKeyCode(keyCode: Int): Boolean {
        val ic = currentInputConnection ?: return false
        return runCatching {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true
        }.getOrDefault(false)
    }

    fun pasteClipboard(): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        return if (!text.isNullOrEmpty()) commitPlainText(text) else false
    }
}
