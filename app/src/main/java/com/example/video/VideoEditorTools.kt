package com.example.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.ByteArrayOutputStream

data class ExtractedVideoFrame(
    val timestampMs: Long,
    val jpegBytes: ByteArray
)

data class VideoSummary(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val frames: List<ExtractedVideoFrame>
)

/**
 * Real Android MediaMetadataRetriever frame extractor + timeline zoom/trim math helpers
 * so Vayu can inspect video scenes/cuts and perform precise zoomed timeline edits.
 */
object VideoEditorTools {

    fun extractKeyFrames(
        context: Context,
        uriOrPath: String,
        frameCount: Int = 6,
        maxLongSidePx: Int = 640,
        jpegQuality: Int = 72
    ): Result<VideoSummary> = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            if (uriOrPath.startsWith("content://") || uriOrPath.startsWith("file://")) {
                retriever.setDataSource(context, Uri.parse(uriOrPath))
            } else {
                retriever.setDataSource(uriOrPath)
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val count = frameCount.coerceIn(1, 12)
            val timestamps = if (durationMs <= 0L) {
                listOf(0L)
            } else {
                (0 until count).map { i ->
                    ((durationMs * (i + 0.5)) / count).toLong().coerceIn(0L, durationMs)
                }
            }
            val frames = timestamps.mapNotNull { tsMs ->
                val bmp = retriever.getFrameAtTime(tsMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@mapNotNull null
                val scaled = scaleBitmap(bmp, maxLongSidePx)
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(40, 92), out)
                if (scaled !== bmp) scaled.recycle()
                bmp.recycle()
                ExtractedVideoFrame(tsMs, out.toByteArray())
            }
            VideoSummary(durationMs, width, height, frames)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleBitmap(src: Bitmap, maxSide: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (longest <= maxSide || longest <= 0) return src
        val ratio = maxSide.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(src, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
    }

    /**
     * Computes a normalized drag delta for precise timeline trimming at a given zoom factor.
     */
    fun computeTimelineTrimDelta(
        targetDeltaMs: Long,
        visibleWindowMs: Long,
        timelineWidthFraction: Float = 0.8f
    ): Float {
        val win = visibleWindowMs.coerceAtLeast(500L).toFloat()
        return ((targetDeltaMs / win) * timelineWidthFraction).coerceIn(-0.45f, 0.45f)
    }
}
