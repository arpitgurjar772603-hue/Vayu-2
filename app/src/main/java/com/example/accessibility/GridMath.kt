package com.example.accessibility

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

data class ScrollCoords(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val durationMs: Long,
    val edgeToEdge: Boolean = false
)

data class TapConversionResult(
    val normX: Float,
    val normY: Float,
    val pixelX: Float,
    val pixelY: Float,
    val scaleX: Float,
    val scaleY: Float,
    val aspectRatioDiff: Float,
    val clampedEdge: Boolean
)

data class SwipePixels(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val edgeToEdge: Boolean
)

data class SnapCandidate(
    val index: Int,
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val editable: Boolean
) {
    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class SnapDecision(
    val finalX: Float,
    val finalY: Float,
    val candidate: SnapCandidate?,
    val insideBounds: Boolean,
    val snappedToCenter: Boolean
)

data class StepHistoryEntry(
    val stepNumber: Int,
    val action: String,
    val normPoint: String,
    val labelHit: String,
    val gestureSucceeded: Boolean,
    val screenChanged: Boolean,
    val changeSummary: String
)

/**
 * Pure, unit-testable math & helpers for touch accuracy, coordinate conversion,
 * edge clamping, snap policy, node bounds IoU, one-action-per-turn enforcement,
 * rolling step history, quiet message debouncing, and tolerant grid triggers.
 */
object GridMath {

    fun normalizeGridDimensions(cols: Int, rows: Int): Pair<Int, Int> {
        return cols.coerceIn(2, 8) to rows.coerceIn(2, 12)
    }

    fun computeGridCellCenter(cellNumber: Int, cols: Int, rows: Int): Pair<Float, Float>? {
        val (c, r) = normalizeGridDimensions(cols, rows)
        val total = c * r
        if (cellNumber < 1 || cellNumber > total) return null
        val zeroBased = cellNumber - 1
        val col = zeroBased % c
        val row = zeroBased / c
        val normX = (col + 0.5f) / c.toFloat()
        val normY = (row + 0.5f) / r.toFloat()
        return normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f)
    }

    /**
     * Converts normalized (0..1) coordinates from screenshot space to real physical display pixels.
     * Explicitly uses capture-to-display scale (never assuming equal aspect ratios),
     * respects optional display cutout safe insets, and clamps strictly to [1..w-2, 1..h-2].
     */
    fun convertNormalizedToDisplayPx(
        normX: Float,
        normY: Float,
        captureWidth: Int,
        captureHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        cutoutLeft: Int = 0,
        cutoutTop: Int = 0,
        cutoutRight: Int = 0,
        cutoutBottom: Int = 0
    ): TapConversionResult {
        val dw = displayWidth.coerceAtLeast(4)
        val dh = displayHeight.coerceAtLeast(4)
        val cw = captureWidth.takeIf { it > 0 } ?: dw
        val ch = captureHeight.takeIf { it > 0 } ?: dh

        val capAspect = cw.toFloat() / ch.toFloat()
        val dispAspect = dw.toFloat() / dh.toFloat()
        val aspectDiff = abs(capAspect - dispAspect)

        // Convert normalized point -> capture pixel -> display pixel via explicit scale
        val nx = normX.coerceIn(0f, 1f)
        val ny = normY.coerceIn(0f, 1f)
        val capPxX = nx * cw.toFloat()
        val capPxY = ny * ch.toFloat()
        val scaleX = dw.toFloat() / cw.toFloat()
        val scaleY = dh.toFloat() / ch.toFloat()

        val rawX = capPxX * scaleX
        val rawY = capPxY * scaleY

        val minX = maxOf(1f, cutoutLeft.toFloat())
        val maxX = minOf((dw - 2).toFloat(), (dw - 1 - cutoutRight).toFloat()).coerceAtLeast(minX)
        val minY = maxOf(1f, cutoutTop.toFloat())
        val maxY = minOf((dh - 2).toFloat(), (dh - 1 - cutoutBottom).toFloat()).coerceAtLeast(minY)

        val clampedX = rawX.coerceIn(minX, maxX)
        val clampedY = rawY.coerceIn(minY, maxY)
        val wasClamped = abs(clampedX - rawX) > 0.5f || abs(clampedY - rawY) > 0.5f

        return TapConversionResult(
            normX = nx,
            normY = ny,
            pixelX = clampedX,
            pixelY = clampedY,
            scaleX = scaleX,
            scaleY = scaleY,
            aspectRatioDiff = aspectDiff,
            clampedEdge = wasClamped
        )
    }

    /**
     * Conservative snap rule:
     * 1. If the exact point is INSIDE a clickable/editable element's bounds, keep the exact point
     *    (pick the smallest containing element when nested).
     * 2. If outside all elements, snap to center ONLY if EXACTLY ONE clickable/editable element
     *    is within [singleRadiusPx] (8 dp).
     * 3. Otherwise keep the exact pixel point.
     */
    fun selectSnapTarget(
        px: Float,
        py: Float,
        candidates: List<SnapCandidate>,
        singleRadiusPx: Float
    ): SnapDecision {
        val interactive = candidates.filter { it.clickable || it.editable }
        val containing = interactive
            .filter { it.contains(px, py) }
            .minByOrNull { (it.right - it.left).toLong().coerceAtLeast(1L) * (it.bottom - it.top).toLong().coerceAtLeast(1L) }

        if (containing != null) {
            return SnapDecision(
                finalX = px,
                finalY = py,
                candidate = containing,
                insideBounds = true,
                snappedToCenter = false
            )
        }

        if (singleRadiusPx > 0f) {
            val near = interactive.filter { el ->
                val dx = when {
                    px < el.left -> el.left - px
                    px > el.right -> px - el.right
                    else -> 0f
                }
                val dy = when {
                    py < el.top -> el.top - py
                    py > el.bottom -> py - el.bottom
                    else -> 0f
                }
                hypot(dx, dy) <= singleRadiusPx
            }
            if (near.size == 1) {
                val only = near.first()
                return SnapDecision(
                    finalX = only.centerX,
                    finalY = only.centerY,
                    candidate = only,
                    insideBounds = false,
                    snappedToCenter = true
                )
            }
        }

        return SnapDecision(
            finalX = px,
            finalY = py,
            candidate = null,
            insideBounds = false,
            snappedToCenter = false
        )
    }

    /**
     * Swipe pixel conversion:
     * - edgeToEdge = true: allows true edge start/end (1px inside display).
     * - edgeToEdge = false: enforces safe margin (e.g. 24dp) so normal scrolls never trigger system back/shade.
     */
    fun resolveSwipePixels(
        startNormX: Float,
        startNormY: Float,
        endNormX: Float,
        endNormY: Float,
        displayWidth: Int,
        displayHeight: Int,
        edgeToEdge: Boolean,
        safeMarginPx: Float
    ): SwipePixels {
        val w = displayWidth.coerceAtLeast(4).toFloat()
        val h = displayHeight.coerceAtLeast(4).toFloat()
        val marginX = if (edgeToEdge) 1f else safeMarginPx.coerceIn(1f, w * 0.15f)
        val marginY = if (edgeToEdge) 1f else safeMarginPx.coerceIn(1f, h * 0.15f)
        return SwipePixels(
            startX = (startNormX.coerceIn(0f, 1f) * w).coerceIn(marginX, w - 1f - marginX),
            startY = (startNormY.coerceIn(0f, 1f) * h).coerceIn(marginY, h - 1f - marginY),
            endX = (endNormX.coerceIn(0f, 1f) * w).coerceIn(marginX, w - 1f - marginX),
            endY = (endNormY.coerceIn(0f, 1f) * h).coerceIn(marginY, h - 1f - marginY),
            edgeToEdge = edgeToEdge
        )
    }

    fun computeBoundsIoU(
        l1: Int, t1: Int, r1: Int, b1: Int,
        l2: Int, t2: Int, r2: Int, b2: Int
    ): Float {
        val interL = maxOf(l1, l2)
        val interT = maxOf(t1, t2)
        val interR = minOf(r1, r2)
        val interB = minOf(b1, b2)
        if (interR <= interL || interB <= interT) return 0f
        val interArea = (interR - interL).toFloat() * (interB - interT).toFloat()
        val a1 = (r1 - l1).coerceAtLeast(0).toFloat() * (b1 - t1).coerceAtLeast(0).toFloat()
        val a2 = (r2 - l2).coerceAtLeast(0).toFloat() * (b2 - t2).coerceAtLeast(0).toFloat()
        val union = a1 + a2 - interArea
        return if (union <= 0f) 0f else (interArea / union).coerceIn(0f, 1f)
    }

    fun mapScreenshotCoordToScreen(
        px: Float,
        py: Float,
        bmpWidth: Int,
        bmpHeight: Int,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Float, Float> {
        val bw = bmpWidth.coerceAtLeast(1).toFloat()
        val bh = bmpHeight.coerceAtLeast(1).toFloat()
        val nx = (px / bw).coerceIn(0f, 1f)
        val ny = (py / bh).coerceIn(0f, 1f)
        return (nx * screenWidth.coerceAtLeast(1)) to (ny * screenHeight.coerceAtLeast(1))
    }

    fun resolveScrollCoords(direction: String, distance: String = "medium"): ScrollCoords? {
        val distKey = distance.trim().lowercase()
        val span = when (distKey) {
            "icon", "tiny", "micro" -> 0.14f
            "small", "little", "thoda", "short" -> 0.24f
            "full", "poora", "page", "edge" -> 0.78f
            else -> 0.52f // medium
        }
        val dur = when (distKey) {
            "icon", "tiny", "micro" -> 220L
            "small", "little", "thoda", "short" -> 260L
            "full", "poora", "page", "edge" -> 380L
            else -> 320L
        }
        val edge = distKey == "full" || distKey == "poora" || distKey == "edge"
        val half = span / 2f
        return when (direction.trim().lowercase()) {
            "down" -> ScrollCoords(0.5f, (0.5f + half).coerceIn(0.05f, 0.96f), 0.5f, (0.5f - half).coerceIn(0.04f, 0.95f), dur, edge)
            "up" -> ScrollCoords(0.5f, (0.5f - half).coerceIn(0.04f, 0.95f), 0.5f, (0.5f + half).coerceIn(0.05f, 0.96f), dur, edge)
            "left" -> ScrollCoords((0.5f + half).coerceIn(0.05f, 0.96f), 0.5f, (0.5f - half).coerceIn(0.04f, 0.95f), 0.5f, dur, edge)
            "right" -> ScrollCoords((0.5f - half).coerceIn(0.04f, 0.95f), 0.5f, (0.5f + half).coerceIn(0.05f, 0.96f), 0.5f, dur, edge)
            else -> null
        }
    }

    /**
     * Tolerant Hindi/Hinglish/English voice matching for Grid overlay commands.
     * Matches phrases containing "grid"/"ग्रिड" alongside show/on/dikhao/kholo or hide/off/hatao/band.
     */
    fun matchesGridVoiceTrigger(rawText: String): Boolean? {
        val lower = rawText.trim().lowercase()
        val words = lower.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        val normalizedPhrase = lower.replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]+"), " ").replace(Regex("\\s+"), " ").trim()
        val mentionsGrid = "grid" in words || "ग्रिड" in words
        if (!mentionsGrid) return null
        val hideTokens = setOf("hide", "off", "hatao", "hatta", "band", "close", "disable", "remove", "हटाओ", "हटा", "बंद")
        val showTokens = setOf("show", "on", "dikhao", "dikha", "kholo", "open", "enable", "laga", "दिखाओ", "दिखा", "खोलो", "लगाओ")
        val hasHidePhrase = hideTokens.any { it in words } || normalizedPhrase.contains("band kar")
        val hasShowPhrase = showTokens.any { it in words } || normalizedPhrase.contains("dikha do")
        if (hasHidePhrase) return false
        if (hasShowPhrase) return true
        return null
    }

    fun formatPixelSummary(res: TapConversionResult, displayW: Int, displayH: Int, capW: Int, capH: Int): String =
        "norm=(${"%.3f".format(res.normX)},${"%.3f".format(res.normY)}) px=(${res.pixelX.roundToInt()},${res.pixelY.roundToInt()}) " +
            "disp=${displayW}x${displayH} cap=${capW}x${capH} clamped=${res.clampedEdge}"

    // ---- Problems 3, 4, 5, 17: Unified word->number table, unit conversions, easing & curve math ----

    val DISTANCE_WORDS: Map<String, Float> = mapOf(
        "nano" to 0.05f,
        "micro" to 0.06f,
        "tiny" to 0.09f,
        "icon" to 0.11f,
        "bahut chhota" to 0.09f,
        "bahut_chhota" to 0.09f,
        "zara" to 0.10f,
        "zara sa" to 0.09f,
        "thoda" to 0.18f,
        "thoda sa" to 0.14f,
        "little" to 0.18f,
        "short" to 0.22f,
        "small" to 0.24f,
        "chhota" to 0.24f,
        "medium" to 0.52f,
        "normal" to 0.52f,
        "beech" to 0.52f,
        "large" to 0.68f,
        "bada" to 0.68f,
        "long" to 0.68f,
        "huge" to 0.80f,
        "bahut bada" to 0.80f,
        "bahut_bada" to 0.80f,
        "full" to 0.92f,
        "poora" to 0.92f,
        "pura" to 0.92f,
        "page" to 0.82f,
        "edge" to 0.92f,
        "edge_to_edge" to 0.92f
    )

    val SPEED_PX_PER_MS: Map<String, Float> = mapOf(
        "very_slow" to 0.18f,
        "very slow" to 0.18f,
        "bahut dheere" to 0.18f,
        "slow" to 0.35f,
        "dheere" to 0.35f,
        "normal" to 0.95f,
        "medium" to 0.95f,
        "fast" to 2.1f,
        "tez" to 2.1f,
        "very_fast" to 3.8f,
        "very fast" to 3.8f,
        "bahut tez" to 3.8f,
        "instant" to 5.5f
    )

    fun distanceWordToFraction(word: String?): Float? {
        if (word.isNullOrBlank()) return null
        val key = word.trim().lowercase().replace(Regex("\\s+"), " ")
        key.toFloatOrNull()?.let { return it.coerceIn(0.01f, 1.0f) }
        return DISTANCE_WORDS[key] ?: DISTANCE_WORDS[key.replace(" ", "_")]
    }

    fun speedWordToPxPerMs(word: String?): Float? {
        if (word.isNullOrBlank()) return null
        val key = word.trim().lowercase().replace(Regex("\\s+"), " ")
        key.toFloatOrNull()?.let { return it.coerceIn(0.05f, 10f) }
        return SPEED_PX_PER_MS[key] ?: SPEED_PX_PER_MS[key.replace(" ", "_")]
    }

    fun fractionToPx(fraction: Float, axisSizePx: Int): Float =
        fraction.coerceIn(0f, 1.5f) * axisSizePx.coerceAtLeast(1).toFloat()

    fun dpToPx(dp: Float, density: Float): Float =
        dp.coerceAtLeast(0f) * density.coerceAtLeast(0.5f)

    fun mmToPx(mm: Float, dpi: Float, fallbackDensityDpi: Int = 420): Float {
        val effectiveDpi = if (dpi > 50f) dpi else fallbackDensityDpi.toFloat().coerceAtLeast(120f)
        return (mm.coerceAtLeast(0f) / 25.4f) * effectiveDpi
    }

    fun resolveDistanceNorm(
        distanceNumeric: Float? = null,
        distanceWord: String? = null,
        distancePx: Float? = null,
        distanceDp: Float? = null,
        distanceMm: Float? = null,
        axisSizePx: Int,
        density: Float = 2.625f,
        dpi: Float = 420f,
        defaultFraction: Float = 0.52f
    ): Float {
        val axis = axisSizePx.coerceAtLeast(1).toFloat()
        return when {
            distancePx != null && distancePx > 0f -> (distancePx / axis).coerceIn(0.005f, 1.0f)
            distanceDp != null && distanceDp > 0f -> (dpToPx(distanceDp, density) / axis).coerceIn(0.005f, 1.0f)
            distanceMm != null && distanceMm > 0f -> (mmToPx(distanceMm, dpi) / axis).coerceIn(0.005f, 1.0f)
            distanceNumeric != null && distanceNumeric > 0f -> distanceNumeric.coerceIn(0.005f, 1.0f)
            !distanceWord.isNullOrBlank() -> distanceWordToFraction(distanceWord) ?: defaultFraction
            else -> defaultFraction
        }.coerceIn(0.005f, 1.0f)
    }

    fun computeAutoDurationMs(
        distancePx: Float,
        speedWord: String? = null,
        explicitDurationMs: Long? = null,
        normDistance: Float = 0f,
        isTinySwipe: Boolean = false
    ): Long {
        if (explicitDurationMs != null && explicitDurationMs > 0L) {
            return explicitDurationMs.coerceIn(30L, 8000L)
        }
        val px = distancePx.coerceAtLeast(1f)
        // Problem 17 rule 4: tiny swipes (<8%) MUST be slow & deliberate (>=300ms, <0.25 px/ms)
        if (isTinySwipe || (normDistance > 0f && normDistance < 0.08f)) {
            val slowDur = (px / 0.20f).toLong().coerceAtLeast(300L)
            return slowDur.coerceIn(300L, 1200L)
        }
        val speed = speedWordToPxPerMs(speedWord) ?: 1.1f
        return (px / speed).toLong().coerceIn(80L, 8000L)
    }

    fun applyEasing(t: Float, easing: String?): Float {
        val u = t.coerceIn(0f, 1f)
        return when (easing?.trim()?.lowercase()) {
            "ease_in", "easein", "in" -> u * u
            "ease_out", "easeout", "out" -> 1f - (1f - u) * (1f - u)
            "ease_in_out", "easeinout", "smooth" -> if (u < 0.5f) 2f * u * u else 1f - (-2f * u + 2f) * (-2f * u + 2f) / 2f
            else -> u
        }
    }

    fun sampleCurvedLine(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        curve: Float = 0f,
        steps: Int = 24,
        easing: String? = "linear"
    ): List<Pair<Float, Float>> {
        val n = steps.coerceIn(2, 64)
        val bend = curve.coerceIn(-1f, 1f)
        if (abs(bend) < 0.01f && (easing.isNullOrBlank() || easing == "linear")) {
            return listOf(startX to startY, endX to endY)
        }
        val dx = endX - startX
        val dy = endY - startY
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val nx = -dy / len
        val ny = dx / len
        val ctrlX = (startX + endX) / 2f + nx * (len * 0.35f * bend)
        val ctrlY = (startY + endY) / 2f + ny * (len * 0.35f * bend)
        return (0 until n).map { i ->
            val rawT = i.toFloat() / (n - 1).toFloat()
            val t = applyEasing(rawT, easing)
            val omt = 1f - t
            val x = omt * omt * startX + 2f * omt * t * ctrlX + t * t * endX
            val y = omt * omt * startY + 2f * omt * t * ctrlY + t * t * endY
            x to y
        }
    }

    /**
     * Problem 17: Shift-whole-swipe safe margin rule preserving >= 90% of requested length.
     * Enforces >= 1.5 * scaledTouchSlopPx minimum travel and >= 300ms for tiny swipes (<0.08).
     */
    data class DirectionalSwipePlan(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val requestedLengthPx: Float,
        val actualLengthPx: Float,
        val durationMs: Long,
        val warning: String = "",
        val shiftedForMargin: Boolean = false
    )

    fun resolveDirectionalSwipe(
        startNormX: Float?,
        startNormY: Float?,
        direction: String,
        distanceFraction: Float,
        displayWidth: Int,
        displayHeight: Int,
        edgeToEdge: Boolean = false,
        safeMarginPx: Float = 63f,
        scaledTouchSlopPx: Float = 24f,
        speedWord: String? = null,
        explicitDurationMs: Long? = null
    ): DirectionalSwipePlan? {
        val w = displayWidth.coerceAtLeast(16).toFloat()
        val h = displayHeight.coerceAtLeast(16).toFloat()
        val dir = direction.trim().lowercase()
        val (ux, uy) = when (dir) {
            "up" -> 0f to -1f
            "down" -> 0f to 1f
            "left" -> -1f to 0f
            "right" -> 1f to 0f
            "up_left", "upleft", "diagonal_up_left" -> -0.7071f to -0.7071f
            "up_right", "upright", "diagonal_up_right" -> 0.7071f to -0.7071f
            "down_left", "downleft", "diagonal_down_left" -> -0.7071f to 0.7071f
            "down_right", "downright", "diagonal_down_right" -> 0.7071f to 0.7071f
            else -> return null
        }

        val axisLen = if (abs(ux) >= abs(uy)) w else h
        val minSlopLen = (scaledTouchSlopPx.coerceAtLeast(8f) * 1.5f)
        val reqLen = (distanceFraction.coerceIn(0.005f, 1.0f) * axisLen).coerceAtLeast(minSlopLen)

        val marginX = if (edgeToEdge) 1f else safeMarginPx.coerceIn(1f, w * 0.14f)
        val marginY = if (edgeToEdge) 1f else safeMarginPx.coerceIn(1f, h * 0.14f)
        val minX = marginX
        val maxX = (w - 1f - marginX).coerceAtLeast(minX + 1f)
        val minY = marginY
        val maxY = (h - 1f - marginY).coerceAtLeast(minY + 1f)

        val maxAvailX = (maxX - minX)
        val maxAvailY = (maxY - minY)
        val clampedReqLen = when {
            abs(ux) > 0.01f && abs(uy) > 0.01f -> minOf(reqLen, maxAvailX / abs(ux), maxAvailY / abs(uy))
            abs(ux) > 0.01f -> minOf(reqLen, maxAvailX)
            else -> minOf(reqLen, maxAvailY)
        }.coerceAtLeast(minSlopLen.coerceAtMost(minOf(maxAvailX, maxAvailY)))

        // Default center-balanced start if not supplied
        val baseCx = (startNormX?.coerceIn(0f, 1f) ?: 0.5f) * w
        val baseCy = (startNormY?.coerceIn(0f, 1f) ?: 0.5f) * h
        var sx = if (startNormX != null) baseCx else baseCx - ux * clampedReqLen * 0.5f
        var sy = if (startNormY != null) baseCy else baseCy - uy * clampedReqLen * 0.5f
        var ex = sx + ux * clampedReqLen
        var ey = sy + uy * clampedReqLen

        var shifted = false
        var warning = ""

        // Shift whole swipe horizontally inside safe bounds without shrinking length
        if (sx < minX) {
            val d = minX - sx; sx += d; ex += d; shifted = true
        } else if (sx > maxX) {
            val d = sx - maxX; sx -= d; ex -= d; shifted = true
        }
        if (ex < minX) {
            val d = minX - ex; sx += d; ex += d; shifted = true
        } else if (ex > maxX) {
            val d = ex - maxX; sx -= d; ex -= d; shifted = true
        }

        // Shift whole swipe vertically inside safe bounds without shrinking length
        if (sy < minY) {
            val d = minY - sy; sy += d; ey += d; shifted = true
        } else if (sy > maxY) {
            val d = sy - maxY; sy -= d; ey -= d; shifted = true
        }
        if (ey < minY) {
            val d = minY - ey; sy += d; ey += d; shifted = true
        } else if (ey > maxY) {
            val d = ey - maxY; sy -= d; ey -= d; shifted = true
        }

        // Final safety clamp only if the requested travel exceeded the entire safe interior
        sx = sx.coerceIn(minX, maxX)
        sy = sy.coerceIn(minY, maxY)
        ex = ex.coerceIn(minX, maxX)
        ey = ey.coerceIn(minY, maxY)

        val actualLen = hypot(ex - sx, ey - sy)
        if (shifted) {
            warning = "Shifted swipe into safe bounds to preserve length (${actualLen.roundToInt()}px)"
        }
        if (actualLen < reqLen * 0.90f) {
            warning = "Clamped swipe length from ${reqLen.roundToInt()}px to ${actualLen.roundToInt()}px to stay inside display"
        }

        val normLen = distanceFraction.coerceIn(0.005f, 1.0f)
        val dur = computeAutoDurationMs(
            distancePx = actualLen,
            speedWord = speedWord,
            explicitDurationMs = explicitDurationMs,
            normDistance = normLen,
            isTinySwipe = normLen < 0.08f
        )

        return DirectionalSwipePlan(
            startX = sx,
            startY = sy,
            endX = ex,
            endY = ey,
            requestedLengthPx = reqLen,
            actualLengthPx = actualLen,
            durationMs = dur,
            warning = warning,
            shiftedForMargin = shifted
        )
    }

    // ---- Problems 5, 6, 7: Shape, pattern, pinch, rotate, and edge-swipe generators (normalized 0..1) ----

    fun circlePoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusNorm: Float = 0.16f,
        steps: Int = 36,
        startAngleDeg: Float = 0f,
        sweepDegrees: Float = 360f,
        aspectRatioWOverH: Float = 1.0f
    ): List<Pair<Float, Float>> {
        val n = steps.coerceIn(36, 64)
        val r = radiusNorm.coerceIn(0.02f, 0.48f)
        val aspect = aspectRatioWOverH.coerceIn(0.3f, 3.0f)
        val rx = if (aspect < 1f) r else r / aspect
        val ry = if (aspect < 1f) r * aspect else r
        val isFull = abs(abs(sweepDegrees) - 360f) < 0.5f
        val pts = (0..n).map { i ->
            val deg = startAngleDeg + sweepDegrees * (i.toFloat() / n.toFloat())
            val rad = Math.toRadians(deg.toDouble())
            val x = (centerX + kotlin.math.cos(rad).toFloat() * rx).coerceIn(0.01f, 0.99f)
            val y = (centerY + kotlin.math.sin(rad).toFloat() * ry).coerceIn(0.01f, 0.99f)
            x to y
        }
        return if (isFull && pts.size >= 2) pts.dropLast(1) + pts.first() else pts
    }

    fun arcPoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusNorm: Float = 0.18f,
        startAngleDeg: Float = 0f,
        sweepDegrees: Float = 180f,
        steps: Int = 24
    ): List<Pair<Float, Float>> {
        val n = steps.coerceIn(8, 64)
        val r = radiusNorm.coerceIn(0.02f, 0.48f)
        return (0..n).map { i ->
            val rad = Math.toRadians((startAngleDeg + sweepDegrees * (i.toFloat() / n)).toDouble())
            val x = (centerX + kotlin.math.cos(rad).toFloat() * r).coerceIn(0.01f, 0.99f)
            val y = (centerY + kotlin.math.sin(rad).toFloat() * r).coerceIn(0.01f, 0.99f)
            x to y
        }
    }

    fun zigzagPoints(
        startX: Float = 0.2f,
        startY: Float = 0.5f,
        endX: Float = 0.8f,
        endY: Float = 0.5f,
        amplitude: Float = 0.08f,
        peaks: Int = 4
    ): List<Pair<Float, Float>> {
        val p = peaks.coerceIn(2, 12)
        val dx = endX - startX
        val dy = endY - startY
        val len = hypot(dx, dy).coerceAtLeast(0.01f)
        val nx = -dy / len
        val ny = dx / len
        val amp = amplitude.coerceIn(0.01f, 0.35f)
        val count = p * 2
        return (0..count).map { i ->
            val t = i.toFloat() / count
            val sign = if (i == 0 || i == count) 0f else if (i % 2 == 1) 1f else -1f
            ((startX + dx * t + nx * amp * sign).coerceIn(0.01f, 0.99f)) to
                ((startY + dy * t + ny * amp * sign).coerceIn(0.01f, 0.99f))
        }
    }

    fun spiralPoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        maxRadius: Float = 0.24f,
        turns: Float = 2.5f,
        steps: Int = 48
    ): List<Pair<Float, Float>> {
        val n = steps.coerceIn(16, 64)
        val mr = maxRadius.coerceIn(0.04f, 0.45f)
        val tCount = turns.coerceIn(0.5f, 5f)
        return (0..n).map { i ->
            val f = i.toFloat() / n
            val r = f * mr
            val rad = f * tCount * 2.0 * Math.PI
            val x = (centerX + kotlin.math.cos(rad).toFloat() * r).coerceIn(0.01f, 0.99f)
            val y = (centerY + kotlin.math.sin(rad).toFloat() * r).coerceIn(0.01f, 0.99f)
            x to y
        }
    }

    fun rectanglePoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        widthNorm: Float = 0.4f,
        heightNorm: Float = 0.25f
    ): List<Pair<Float, Float>> {
        val hw = widthNorm.coerceIn(0.04f, 0.9f) / 2f
        val hh = heightNorm.coerceIn(0.04f, 0.9f) / 2f
        val l = (centerX - hw).coerceIn(0.02f, 0.98f)
        val r = (centerX + hw).coerceIn(0.02f, 0.98f)
        val t = (centerY - hh).coerceIn(0.02f, 0.98f)
        val b = (centerY + hh).coerceIn(0.02f, 0.98f)
        return listOf(l to t, r to t, r to b, l to b, l to t)
    }

    fun trianglePoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusNorm: Float = 0.18f
    ): List<Pair<Float, Float>> {
        val r = radiusNorm.coerceIn(0.04f, 0.42f)
        val pts = (0 until 3).map { i ->
            val rad = Math.toRadians((-90.0 + i * 120.0))
            (centerX + kotlin.math.cos(rad).toFloat() * r).coerceIn(0.02f, 0.98f) to
                (centerY + kotlin.math.sin(rad).toFloat() * r).coerceIn(0.02f, 0.98f)
        }
        return pts + pts.first()
    }

    fun starPoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        outerRadius: Float = 0.2f,
        innerRadius: Float = 0.085f
    ): List<Pair<Float, Float>> {
        val ro = outerRadius.coerceIn(0.05f, 0.42f)
        val ri = innerRadius.coerceIn(0.02f, ro * 0.85f)
        val pts = (0 until 10).map { i ->
            val rad = Math.toRadians(-90.0 + i * 36.0)
            val r = if (i % 2 == 0) ro else ri
            (centerX + kotlin.math.cos(rad).toFloat() * r).coerceIn(0.02f, 0.98f) to
                (centerY + kotlin.math.sin(rad).toFloat() * r).coerceIn(0.02f, 0.98f)
        }
        return pts + pts.first()
    }

    fun heartPoints(
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusNorm: Float = 0.16f,
        steps: Int = 40
    ): List<Pair<Float, Float>> {
        val n = steps.coerceIn(20, 64)
        val s = radiusNorm.coerceIn(0.04f, 0.36f) / 16f
        val pts = (0..n).map { i ->
            val t = (i.toFloat() / n) * 2.0 * Math.PI
            val sinT = kotlin.math.sin(t)
            val hx = (16.0 * sinT * sinT * sinT).toFloat() * s
            val hy = -(13.0 * kotlin.math.cos(t) - 5.0 * kotlin.math.cos(2 * t) - 2.0 * kotlin.math.cos(3 * t) - kotlin.math.cos(4 * t)).toFloat() * s
            (centerX + hx).coerceIn(0.02f, 0.98f) to (centerY + hy).coerceIn(0.02f, 0.98f)
        }
        return pts.dropLast(1) + pts.first()
    }

    fun patternPoints(
        cells: List<Int>,
        cols: Int = 3,
        rows: Int = 3,
        gridCenterX: Float = 0.5f,
        gridCenterY: Float = 0.58f,
        gridWidthNorm: Float = 0.62f,
        gridHeightNorm: Float = 0.30f
    ): List<Pair<Float, Float>> {
        val c = cols.coerceIn(2, 6)
        val r = rows.coerceIn(2, 6)
        val total = c * r
        val left = gridCenterX - gridWidthNorm / 2f
        val top = gridCenterY - gridHeightNorm / 2f
        return cells.filter { it in 1..total }.take(25).map { cell ->
            val idx = cell - 1
            val col = idx % c
            val row = idx / c
            val x = left + (col + 0.5f) / c.toFloat() * gridWidthNorm
            val y = top + (row + 0.5f) / r.toFloat() * gridHeightNorm
            x.coerceIn(0.02f, 0.98f) to y.coerceIn(0.02f, 0.98f)
        }
    }

    data class PinchPair(
        val finger1Start: Pair<Float, Float>,
        val finger1End: Pair<Float, Float>,
        val finger2Start: Pair<Float, Float>,
        val finger2End: Pair<Float, Float>
    )

    fun pinchEndpoints(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        angleDegrees: Float,
        scale: Float,
        displayWidth: Int,
        displayHeight: Int,
        cutoutLeft: Int = 0,
        cutoutTop: Int = 0,
        cutoutRight: Int = 0,
        cutoutBottom: Int = 0,
        safeMarginPx: Float = 40f
    ): PinchPair {
        val w = displayWidth.coerceAtLeast(16).toFloat()
        val h = displayHeight.coerceAtLeast(16).toFloat()
        val minDim = minOf(w, h)
        val cl = convertNormalizedToDisplayPx(centerX, centerY, displayWidth, displayHeight, displayWidth, displayHeight, cutoutLeft, cutoutTop, cutoutRight, cutoutBottom)
        val cx = cl.pixelX
        val cy = cl.pixelY
        val inner = minDim * 0.08f
        val outer = (minDim * 0.34f * scale.coerceIn(0.3f, 2.0f)).coerceIn(inner + 24f, minDim * 0.45f)
        val rad = Math.toRadians(angleDegrees.toDouble())
        val dx = kotlin.math.cos(rad).toFloat()
        val dy = kotlin.math.sin(rad).toFloat()
        val startOff = if (zoomIn) inner else outer
        val endOff = if (zoomIn) outer else inner

        val minX = maxOf(safeMarginPx, cutoutLeft.toFloat(), 1f)
        val maxX = minOf(w - safeMarginPx, (w - cutoutRight - 1f), w - 2f).coerceAtLeast(minX)
        val minY = maxOf(safeMarginPx, cutoutTop.toFloat(), 1f)
        val maxY = minOf(h - safeMarginPx, (h - cutoutBottom - 1f), h - 2f).coerceAtLeast(minY)

        fun clamp(px: Float, py: Float) = px.coerceIn(minX, maxX) to py.coerceIn(minY, maxY)
        return PinchPair(
            finger1Start = clamp(cx - dx * startOff, cy - dy * startOff),
            finger1End = clamp(cx - dx * endOff, cy - dy * endOff),
            finger2Start = clamp(cx + dx * startOff, cy + dy * startOff),
            finger2End = clamp(cx + dx * endOff, cy + dy * endOff)
        )
    }

    fun rotateArcs(
        centerX: Float,
        centerY: Float,
        degrees: Float,
        clockwise: Boolean,
        radiusPx: Float,
        steps: Int = 20
    ): Pair<List<Pair<Float, Float>>, List<Pair<Float, Float>>> {
        val n = steps.coerceIn(8, 48)
        val sweep = (if (clockwise) abs(degrees) else -abs(degrees)).coerceIn(-360f, 360f)
        val r = radiusPx.coerceAtLeast(36f)
        val f1 = (0..n).map { i ->
            val rad = Math.toRadians((sweep * (i.toFloat() / n)).toDouble())
            (centerX + kotlin.math.cos(rad).toFloat() * r) to (centerY + kotlin.math.sin(rad).toFloat() * r)
        }
        val f2 = (0..n).map { i ->
            val rad = Math.toRadians((180.0 + sweep * (i.toFloat() / n)))
            (centerX + kotlin.math.cos(rad).toFloat() * r) to (centerY + kotlin.math.sin(rad).toFloat() * r)
        }
        return f1 to f2
    }

    fun edgeSwipePoints(edge: String, lengthFrac: Float = 0.25f): Pair<Pair<Float, Float>, Pair<Float, Float>>? {
        val len = lengthFrac.coerceIn(0.08f, 0.75f)
        return when (edge.trim().lowercase()) {
            "left" -> (0.004f to 0.50f) to ((0.004f + len).coerceAtMost(0.95f) to 0.50f)
            "right" -> (0.996f to 0.50f) to ((0.996f - len).coerceAtLeast(0.05f) to 0.50f)
            "top" -> (0.50f to 0.004f) to (0.50f to (0.004f + len).coerceAtMost(0.95f))
            "bottom" -> (0.50f to 0.996f) to (0.50f to (0.996f - len).coerceAtLeast(0.05f))
            else -> null
        }
    }

    // ---- Problem 19: Rotation & Multi-window coordinate mapping ----

    fun rotateNormPoint(normX: Float, normY: Float, rotationDegrees: Int): Pair<Float, Float> {
        val x = normX.coerceIn(0f, 1f)
        val y = normY.coerceIn(0f, 1f)
        return when (((rotationDegrees % 360) + 360) % 360) {
            90 -> (1f - y) to x
            180 -> (1f - x) to (1f - y)
            270 -> y to (1f - x)
            else -> x to y
        }
    }

    fun mapNormToWindowPx(
        normX: Float,
        normY: Float,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Pair<Float, Float> {
        val w = (right - left).coerceAtLeast(1).toFloat()
        val h = (bottom - top).coerceAtLeast(1).toFloat()
        val px = left + normX.coerceIn(0f, 1f) * w
        val py = top + normY.coerceIn(0f, 1f) * h
        return px to py
    }

    // ---- Problem 4: scale_last & undo_last helpers ----

    fun oppositeDirection(direction: String?): String = when (direction?.trim()?.lowercase()) {
        "up" -> "down"
        "down" -> "up"
        "left" -> "right"
        "right" -> "left"
        "up_left" -> "down_right"
        "up_right" -> "down_left"
        "down_left" -> "up_right"
        "down_right" -> "up_left"
        else -> "down"
    }

    fun scaleLastDistance(lastDistance: Float, factor: Float): Float =
        (lastDistance.coerceAtLeast(0.01f) * factor.coerceIn(0.2f, 5.0f)).coerceIn(0.02f, 0.95f)
}

/**
 * Rolling buffer of the last [maxEntries] executed steps (default 5) for prompt injection
 * so the AI never forgets recent steps or repeats an already-succeeded action.
 */
class RollingStepHistory(private val maxEntries: Int = 5) {
    private val entries = ArrayDeque<StepHistoryEntry>()

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun record(entry: StepHistoryEntry) {
        entries.addLast(entry)
        while (entries.size > maxEntries) entries.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<StepHistoryEntry> = entries.toList()

    @Synchronized
    fun samePointUnchangedCount(actionName: String, normX: Float?, normY: Float?, tolerance: Float = 0.03f): Int {
        if (normX == null || normY == null) return 0
        val target = "(${"%.2f".format(normX)},${"%.2f".format(normY)})"
        return entries.count { e ->
            e.action == actionName && !e.screenChanged && (e.normPoint == target || pointsClose(e.normPoint, normX, normY, tolerance))
        }
    }

    private fun pointsClose(pointStr: String, nx: Float, ny: Float, tol: Float): Boolean {
        val clean = pointStr.removePrefix("(").removeSuffix(")")
        val parts = clean.split(",")
        if (parts.size != 2) return false
        val ex = parts[0].toFloatOrNull() ?: return false
        val ey = parts[1].toFloatOrNull() ?: return false
        return abs(ex - nx) <= tol && abs(ey - ny) <= tol
    }

    @Synchronized
    fun formatForPrompt(): String {
        if (entries.isEmpty()) return ""
        return buildString {
            appendLine("Previous steps (DO NOT repeat a step that already succeeded):")
            entries.forEach { e ->
                val okLabel = if (e.gestureSucceeded) "gesture=ok" else "gesture=FAIL"
                val chgLabel = if (e.screenChanged) "changed=YES" else "changed=NO"
                appendLine("- #${e.stepNumber} ${e.action} ${e.normPoint} '${e.labelHit.take(36)}' [$okLabel, $chgLabel] -> ${e.changeSummary.take(90)}")
            }
        }.trim()
    }
}

/**
 * Prevents Vayu from repeating identical spoken announcements or failure messages within the same task.
 */
class SpokenMessageDebouncer {
    private val spokenKeys = mutableSetOf<String>()

    @Synchronized
    fun reset() = spokenKeys.clear()

    @Synchronized
    fun shouldSpeak(message: String): Boolean {
        val norm = message.trim().lowercase().replace(Regex("\\s+"), " ").take(120)
        if (norm.isBlank()) return false
        return spokenKeys.add(norm)
    }
}
