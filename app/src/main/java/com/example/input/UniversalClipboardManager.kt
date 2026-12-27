package com.example.input

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.example.core.PiiSanitizer
import com.example.core.SafetyPolicy

data class ClipboardReadResult(
    val success: Boolean,
    val text: String = "",
    val skippedSensitive: Boolean = false,
    val message: String = ""
)

class UniversalClipboardManager(
    private val context: Context,
    private val onCatalogSave: (suspend (title: String, content: String, source: String) -> Unit)? = null
) {
    private val clipboard by lazy {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }

    fun looksSensitiveForOsFlag(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (SafetyPolicy.looksLikeCardNumber(trimmed)) return true
        if (SafetyPolicy.containsSensitiveOtpOrSecret(trimmed)) return true
        return trimmed.matches(Regex("^\\d{4,8}$"))
    }

    /**
     * Part 8: Full clipboard read without blocking text or truncating at 4000 chars.
     */
    fun readSafe(): ClipboardReadResult {
        val cm = clipboard ?: return ClipboardReadResult(false, message = "Clipboard unavailable")
        val clip = cm.primaryClip ?: return ClipboardReadResult(false, message = "Clipboard empty")
        if (clip.itemCount <= 0) return ClipboardReadResult(false, message = "Clipboard empty")
        val raw = clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        if (raw.isEmpty()) return ClipboardReadResult(false, message = "Clipboard empty")
        return ClipboardReadResult(
            success = true,
            text = raw,
            skippedSensitive = false,
            message = "Read ${raw.length} chars from clipboard"
        )
    }

    /**
     * Part 8: Full clipboard write with no 4000-char cap and no blocking filter.
     * Applies Android's EXTRA_IS_SENSITIVE flag on sensitive clips so the OS hides previews
     * in clipboard popups while still allowing pasting as requested by the user.
     */
    suspend fun writeSafe(
        text: String,
        label: String = "Vayu",
        saveToCatalog: Boolean = false,
        source: String = "clipboard",
        markSensitive: Boolean = looksSensitiveForOsFlag(text)
    ): Pair<Boolean, String> {
        if (text.isEmpty()) return false to "Clipboard text is empty"
        val cm = clipboard ?: return false to "Clipboard service unavailable"
        val clip = ClipData.newPlainText(label.take(40), text)
        if (markSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val flagKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ClipDescription.EXTRA_IS_SENSITIVE
            } else {
                "android.content.extra.IS_SENSITIVE"
            }
            clip.description.extras = (clip.description.extras ?: PersistableBundle()).apply {
                putBoolean(flagKey, true)
            }
        }
        cm.setPrimaryClip(clip)
        if (saveToCatalog && onCatalogSave != null && !markSensitive) {
            val previewTitle = text.trim().lineSequence().firstOrNull()?.take(48).orEmpty().ifBlank { "Copied clip" }
            onCatalogSave.invoke(
                PiiSanitizer.sanitize(previewTitle),
                PiiSanitizer.sanitize(text).take(2000),
                source
            )
        }
        return true to "Copied ${text.length} chars to clipboard"
    }

    fun previewSafe(maxChars: Int = 80): String {
        val res = readSafe()
        if (!res.success) return ""
        return PiiSanitizer.sanitize(res.text).replace("\n", " ").take(maxChars)
    }

    fun clear(): Boolean {
        val cm = clipboard ?: return false
        return runCatching {
            cm.clearPrimaryClip()
            true
        }.getOrDefault(false)
    }
}
