package com.example.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.ScreenSnapshotHelpers
import com.example.accessibility.UiElement
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

data class OcrBlockResult(
    val text: String,
    val boundsInBitmap: Rect
)

/**
 * Local OCR & Set-of-Mark visual annotator facade.
 * Uses real on-device Google ML Kit Text Recognition when given a Bitmap,
 * and draws crisp numbered bounding boxes matching UI tree indices onto screenshots.
 */
object LocalVisionTools {

    private val recognizer by lazy {
        runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrNull()
    }

    fun isMlKitOcrAvailable(): Boolean = runCatching {
        Class.forName("com.google.mlkit.vision.text.TextRecognition")
        true
    }.getOrDefault(false)

    fun isMlKitBarcodeAvailable(): Boolean = runCatching {
        Class.forName("com.google.mlkit.vision.barcode.BarcodeScanning")
        true
    }.getOrDefault(false)

    /**
     * Runs real on-device ML Kit OCR on [bitmap] and returns detected text blocks with bounds.
     * Returns empty list gracefully if ML Kit is unavailable (e.g. JVM tests) or fails.
     */
    suspend fun recognizeTextBlocks(bitmap: Bitmap): List<OcrBlockResult> {
        val client = recognizer ?: return emptyList()
        return suspendCancellableCoroutine { cont ->
            runCatching {
                val image = InputImage.fromBitmap(bitmap, 0)
                client.process(image)
                    .addOnSuccessListener { visionText ->
                        if (!cont.isActive) return@addOnSuccessListener
                        val results = mutableListOf<OcrBlockResult>()
                        for (block in visionText.textBlocks) {
                            for (line in block.lines) {
                                val box = line.boundingBox ?: continue
                                val txt = line.text.trim()
                                if (txt.isNotEmpty() && box.width() > 4 && box.height() > 4) {
                                    results.add(OcrBlockResult(text = txt, boundsInBitmap = Rect(box)))
                                }
                            }
                        }
                        cont.resume(results)
                    }
                    .addOnFailureListener { err ->
                        Log.w("VayuOCR", "ML Kit OCR failed: ${err.message}")
                        if (cont.isActive) cont.resume(emptyList())
                    }
            }.onFailure { err ->
                Log.w("VayuOCR", "ML Kit OCR launch failed: ${err.message}")
                if (cont.isActive) cont.resume(emptyList())
            }
        }
    }

    /**
     * Runs real ML Kit OCR on raw JPEG bytes, scaling bounds back to display coordinates,
     * and appends non-duplicate text items as tappable OCR UiElements.
     */
    suspend fun augmentSnapshotWithOcr(
        snapshot: ScreenSnapshot,
        jpegBytes: ByteArray
    ): ScreenSnapshot {
        if (snapshot.isBlockedApp || jpegBytes.isEmpty()) return snapshot
        val bitmap = runCatching { BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) }.getOrNull()
            ?: return snapshot
        try {
            val ocrLines = recognizeTextBlocks(bitmap)
            if (ocrLines.isEmpty()) return snapshot

            val scaleX = snapshot.widthPx.toFloat() / bitmap.width.coerceAtLeast(1).toFloat()
            val scaleY = snapshot.heightPx.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()
            val existingLabels = snapshot.elements.map { it.label.trim().lowercase() }.toSet()
            val nextElements = snapshot.elements.toMutableList()

            for (ocr in ocrLines) {
                val low = ocr.text.lowercase()
                if (existingLabels.any { it == low || (it.length > 3 && low.length > 3 && it.contains(low)) }) continue
                val mapped = Rect(
                    (ocr.boundsInBitmap.left * scaleX).toInt().coerceIn(0, snapshot.widthPx),
                    (ocr.boundsInBitmap.top * scaleY).toInt().coerceIn(0, snapshot.heightPx),
                    (ocr.boundsInBitmap.right * scaleX).toInt().coerceIn(0, snapshot.widthPx),
                    (ocr.boundsInBitmap.bottom * scaleY).toInt().coerceIn(0, snapshot.heightPx)
                )
                if (mapped.width() <= 6 || mapped.height() <= 6) continue
                val key = ScreenSnapshotHelpers.computeStableElementKey(
                    viewId = "ocr",
                    className = "OcrText",
                    label = ocr.text,
                    left = mapped.left,
                    top = mapped.top,
                    windowLabel = "ocr"
                )
                nextElements.add(
                    UiElement(
                        index = 0,
                        text = ocr.text,
                        contentDesc = "",
                        viewId = "ocr",
                        className = "OcrText",
                        bounds = mapped,
                        clickable = true,
                        editable = false,
                        password = false,
                        focused = false,
                        checked = false,
                        checkable = false,
                        selected = false,
                        enabled = true,
                        windowId = -1,
                        windowLabel = "ocr",
                        stableKey = key
                    )
                )
                if (nextElements.size >= 450) break
            }
            if (nextElements.size == snapshot.elements.size) return snapshot
            val sorted = ScreenSnapshotHelpers.sortElementsReadingOrder(nextElements)
            val newSig = sorted.joinToString("|") {
                "${it.stableKey}:${it.label}:${it.bounds.left},${it.bounds.top}"
            }.hashCode()
            Log.i("VayuOCR", "Augmented ${snapshot.packageName} with ${nextElements.size - snapshot.elements.size} OCR elements")
            return snapshot.copy(elements = sorted, treeSignature = newSig)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Draws numbered Set-of-Mark bounding boxes matching [snapshot] element indices onto [jpegBytes].
     * Includes unlabeled clickable items and OCR elements so the model can tap strictly by index.
     */
    fun annotateWithNumberedBoxes(
        jpegBytes: ByteArray,
        snapshot: ScreenSnapshot,
        maxBoxes: Int = 90,
        jpegQuality: Int = 78
    ): ByteArray {
        if (jpegBytes.isEmpty() || snapshot.isBlockedApp || snapshot.elements.isEmpty()) return jpegBytes
        val src = runCatching { BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) }.getOrNull()
            ?: return jpegBytes
        val mutable = src.copy(Bitmap.Config.ARGB_8888, true) ?: run {
            src.recycle()
            return jpegBytes
        }
        src.recycle()
        return try {
            val canvas = Canvas(mutable)
            val w = mutable.width.toFloat()
            val h = mutable.height.toFloat()
            val dispW = snapshot.widthPx.coerceAtLeast(1).toFloat()
            val dispH = snapshot.heightPx.coerceAtLeast(1).toFloat()
            val sx = w / dispW
            val sy = h / dispH

            val strokeW = (w / 320f).coerceIn(1.5f, 4.0f)
            val textSize = (w / 44f).coerceIn(14f, 26f)

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokeW
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                this.textSize = textSize
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            var drawn = 0
            for (el in snapshot.elements) {
                val isScrollable = DebugElementOverlayBuilder.isScrollable(el)
                val isOcr = el.className == "OcrText"
                if (!el.clickable && !el.editable && !isScrollable && !isOcr) continue
                if (el.bounds.width() <= 6 || el.bounds.height() <= 6) continue

                val left = (el.bounds.left * sx).coerceIn(0f, w - 2f)
                val top = (el.bounds.top * sy).coerceIn(0f, h - 2f)
                val right = (el.bounds.right * sx).coerceIn(left + 4f, w)
                val bottom = (el.bounds.bottom * sy).coerceIn(top + 4f, h)

                val baseColor = when {
                    el.editable -> Color.rgb(16, 185, 129)   // emerald
                    isOcr -> Color.rgb(245, 158, 11)         // amber
                    isScrollable -> Color.rgb(139, 92, 246)  // violet
                    else -> Color.rgb(56, 189, 248)          // cyan
                }
                boxPaint.color = baseColor
                canvas.drawRoundRect(RectF(left, top, right, bottom), 6f, 6f, boxPaint)

                val badgeText = "${el.index}"
                val tw = textPaint.measureText(badgeText)
                val padX = (textSize * 0.35f).coerceAtLeast(4f)
                val badgeW = tw + padX * 2f
                val badgeH = textSize * 1.25f
                val bx = left.coerceIn(0f, (w - badgeW).coerceAtLeast(0f))
                val by = top.coerceIn(0f, (h - badgeH).coerceAtLeast(0f))
                badgeBgPaint.color = Color.argb(232, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
                canvas.drawRoundRect(RectF(bx, by, bx + badgeW, by + badgeH), 5f, 5f, badgeBgPaint)
                canvas.drawText(badgeText, bx + padX, by + textSize * 0.96f, textPaint)

                drawn++
                if (drawn >= maxBoxes) break
            }

            ByteArrayOutputStream().use { out ->
                mutable.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 92), out)
                out.toByteArray()
            }
        } catch (t: Throwable) {
            Log.w("VayuSoM", "Failed to annotate screenshot: ${t.message}")
            jpegBytes
        } finally {
            mutable.recycle()
        }
    }

    /**
     * Extracts readable screen text locally without calling a cloud LLM.
     */
    fun extractLocalText(snapshot: ScreenSnapshot): String {
        return snapshot.elements
            .map { it.label.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n")
    }

    /**
     * Quick check for URL/code-like strings visible in the local tree when scanning QR/links.
     */
    fun findVisibleUrlsOrCodes(snapshot: ScreenSnapshot): List<String> {
        val urlRegex = Regex("""https?://[^\s]+""")
        return snapshot.elements
            .flatMap { urlRegex.findAll(it.label).map { m -> m.value }.toList() }
            .distinct()
    }
}
