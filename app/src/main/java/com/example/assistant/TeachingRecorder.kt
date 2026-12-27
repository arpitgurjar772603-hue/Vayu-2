package com.example.assistant

import com.example.core.PiiSanitizer
import com.example.core.SafetyPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

data class TaughtStep(
    val action: String, // "open_app", "tap", "tap_text", "long_press", "type", "scroll", "swipe", "pinch", "multi_touch", "back", "ask_user_for_secret"
    val packageName: String = "",
    val label: String = "",
    val text: String = "",
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val endX: Float? = null,
    val endY: Float? = null,
    val durationMs: Long = 0L,
    val direction: String = "",
    val distance: Float = 0f,
    val points: List<Pair<Float, Float>> = emptyList(),
    val fingers: Int = 1,
    val holdMs: Long = 0L,
    val scale: Float = 1.0f,
    val angle: Float = 0f,
    val gestureType: String = "",
    val viewId: String = "",
    val contentDesc: String = "",
    val bounds: String = "",
    val screenSignature: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class SkillMetadata(
    val name: String,
    val startApp: String,
    val stepCount: Int,
    val lastRunMs: Long = 0L,
    val successCount: Int = 0,
    val failCount: Int = 0,
    val lastFailReason: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

data class ReplayResult(
    val completedSteps: Int,
    val totalSteps: Int,
    val success: Boolean,
    val failedAtStep: Int = -1,
    val message: String
)

/**
 * Records user demonstrations ("सिखाओ" mode) as normalized 0..1 steps with full gesture
 * fidelity (up to 300 steps), scroll merging, password -> ask_user_for_secret placeholders,
 * and messaging content privacy (taps/scrolls preserved, typed message text blocked).
 */
object TeachingRecorder {

    const val MAX_STEPS = 300

    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var rootPackageName: String = ""
        private set

    @Volatile
    var limitWarning: String = ""
        private set

    private val steps = CopyOnWriteArrayList<TaughtStep>()
    private var lastRecordedPackage: String = ""
    private var onStepCountChanged: ((Int) -> Unit)? = null

    fun start(listener: ((Int) -> Unit)? = null) {
        steps.clear()
        lastRecordedPackage = ""
        rootPackageName = ""
        limitWarning = ""
        onStepCountChanged = listener
        isRecording = true
        listener?.invoke(0)
    }

    fun stop(): List<TaughtStep> {
        isRecording = false
        val copy = steps.toList()
        onStepCountChanged = null
        return copy
    }

    fun clear() {
        isRecording = false
        steps.clear()
        limitWarning = ""
        onStepCountChanged?.invoke(0)
        onStepCountChanged = null
    }

    fun currentSteps(): List<TaughtStep> = steps.toList()

    fun stepCount(): Int = steps.size

    fun recordAppSwitch(packageName: String) {
        if (!isRecording || packageName.isBlank()) return
        if (packageName == lastRecordedPackage) return
        if (packageName.contains("systemui") || packageName.contains("inputmethod")) return
        lastRecordedPackage = packageName
        if (rootPackageName.isBlank()) rootPackageName = packageName
        appendStep(TaughtStep(action = "open_app", packageName = packageName, label = packageName.substringAfterLast('.')))
    }

    fun recordTap(
        packageName: String,
        label: String,
        normX: Float,
        normY: Float,
        isSensitiveField: Boolean,
        viewId: String = "",
        contentDesc: String = "",
        bounds: String = "",
        screenSignature: Int = 0
    ) {
        if (!isRecording) return
        val safeLabel = if (isSensitiveField) "" else sanitizeStepText(label).take(60)
        val cx = normX.coerceIn(0f, 1f)
        val cy = normY.coerceIn(0f, 1f)
        val act = if (safeLabel.isNotBlank()) "tap_text" else "tap"
        appendStep(
            TaughtStep(
                action = act,
                packageName = packageName,
                label = safeLabel,
                x = cx,
                y = cy,
                gestureType = act,
                viewId = viewId,
                contentDesc = if (isSensitiveField) "" else contentDesc.take(60),
                bounds = bounds,
                screenSignature = screenSignature
            )
        )
        if (isSensitiveField) {
            appendStep(
                TaughtStep(
                    action = "ask_user_for_secret",
                    packageName = packageName,
                    label = "Enter sensitive value manually",
                    x = cx,
                    y = cy,
                    gestureType = "secret_placeholder"
                )
            )
        }
    }

    fun recordLongPress(
        packageName: String,
        label: String,
        normX: Float,
        normY: Float,
        durationMs: Long = 650L
    ) {
        if (!isRecording) return
        appendStep(
            TaughtStep(
                action = "long_press",
                packageName = packageName,
                label = sanitizeStepText(label).take(60),
                x = normX.coerceIn(0f, 1f),
                y = normY.coerceIn(0f, 1f),
                durationMs = durationMs.coerceIn(200L, 8000L),
                holdMs = durationMs.coerceIn(200L, 8000L),
                gestureType = "long_press"
            )
        )
    }

    fun recordSwipe(
        packageName: String,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 320L,
        direction: String = ""
    ) {
        if (!isRecording) return
        val dx = endX - startX
        val dy = endY - startY
        val dist = kotlin.math.hypot(dx, dy).coerceIn(0f, 1.45f)
        val dir = direction.ifBlank {
            if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
                if (dy < 0) "up" else "down"
            } else {
                if (dx < 0) "left" else "right"
            }
        }
        appendStep(
            TaughtStep(
                action = "swipe",
                packageName = packageName,
                label = dir,
                x = startX.coerceIn(0f, 1f),
                y = startY.coerceIn(0f, 1f),
                endX = endX.coerceIn(0f, 1f),
                endY = endY.coerceIn(0f, 1f),
                durationMs = durationMs.coerceIn(30L, 8000L),
                direction = dir,
                distance = dist,
                gestureType = "swipe"
            )
        )
    }

    fun recordPinch(
        packageName: String,
        centerX: Float,
        centerY: Float,
        scale: Float,
        angle: Float = 0f,
        durationMs: Long = 450L
    ) {
        if (!isRecording) return
        appendStep(
            TaughtStep(
                action = "pinch",
                packageName = packageName,
                label = if (scale >= 1f) "zoom_in" else "zoom_out",
                x = centerX.coerceIn(0f, 1f),
                y = centerY.coerceIn(0f, 1f),
                durationMs = durationMs.coerceIn(120L, 4000L),
                scale = scale.coerceIn(0.2f, 3.0f),
                angle = angle.coerceIn(-360f, 360f),
                fingers = 2,
                gestureType = "pinch"
            )
        )
    }

    fun recordBack(packageName: String) {
        if (!isRecording) return
        appendStep(TaughtStep(action = "back", packageName = packageName, gestureType = "back"))
    }

    fun recordSafeText(
        packageName: String,
        rawText: String,
        isPassword: Boolean,
        hint: String?,
        contentDescription: String?,
        viewId: String?
    ) {
        if (!isRecording) return
        // Password/OTP/PIN/CVV/card fields become an explicit placeholder so replay pauses safely!
        if (SafetyPolicy.isSensitiveInputField(isPassword, hint, contentDescription, viewId)) {
            val last = steps.lastOrNull()
            if (last?.action != "ask_user_for_secret") {
                appendStep(
                    TaughtStep(
                        action = "ask_user_for_secret",
                        packageName = packageName,
                        label = "Ask user to enter secret",
                        gestureType = "secret_placeholder"
                    )
                )
            }
            return
        }
        // Only block typed message text inside messaging apps (taps & scrolls are still recorded!)
        if (isMessagingPackage(packageName)) return
        val clean = sanitizeStepText(rawText)
        if (clean.isBlank() || SafetyPolicy.looksLikeCardNumber(clean) || SafetyPolicy.containsSensitiveOtpOrSecret(clean)) return
        val existingIdx = steps.indexOfLast { it.action == "type" && it.packageName == packageName }
        val step = TaughtStep(action = "type", packageName = packageName, text = clean.take(120), gestureType = "type")
        if (existingIdx >= 0 && steps.size - 1 == existingIdx) {
            steps[existingIdx] = step
        } else {
            appendStep(step)
        }
    }

    fun recordScroll(packageName: String, scrollDeltaX: Int = 0, scrollDeltaY: Int = 0) {
        if (!isRecording) return
        val now = System.currentTimeMillis()
        val dir = when {
            kotlin.math.abs(scrollDeltaY) >= kotlin.math.abs(scrollDeltaX) -> if (scrollDeltaY < 0) "up" else "down"
            scrollDeltaX < 0 -> "left"
            scrollDeltaX > 0 -> "right"
            else -> "down"
        }
        val deltaMag = (kotlin.math.hypot(scrollDeltaX.toDouble(), scrollDeltaY.toDouble()) / 1800.0).toFloat().coerceIn(0.05f, 0.9f)
        val last = steps.lastOrNull()
        if (last != null && last.action == "scroll" && last.packageName == packageName &&
            last.direction == dir && (now - last.timestampMs) < 900L
        ) {
            // Merge consecutive scrolls in the same direction
            val merged = last.copy(
                distance = (last.distance + deltaMag).coerceAtMost(0.95f),
                durationMs = (last.durationMs + 260L).coerceAtMost(2500L),
                timestampMs = now
            )
            steps[steps.size - 1] = merged
            return
        }
        appendStep(
            TaughtStep(
                action = "scroll",
                packageName = packageName,
                label = dir,
                direction = dir,
                distance = deltaMag.coerceAtLeast(0.28f),
                durationMs = 300L,
                gestureType = "scroll",
                timestampMs = now
            )
        )
    }

    suspend fun replaySteps(
        stepList: List<TaughtStep>,
        speedMultiplier: Float = 1.0f,
        onAskSecret: suspend (String) -> Unit = {},
        onStepExecuted: suspend (Int, TaughtStep, Boolean, String) -> Unit = { _, _, _, _ -> },
        executor: suspend (TaughtStep, Float) -> Pair<Boolean, String>
    ): ReplayResult {
        if (stepList.isEmpty()) return ReplayResult(0, 0, false, -1, "No steps in skill")
        val speed = speedMultiplier.coerceIn(0.5f, 2.5f)
        var done = 0
        for ((idx, step) in stepList.withIndex()) {
            if (step.action == "ask_user_for_secret") {
                onAskSecret(step.label.ifBlank { "Please enter your secret value manually, then resume." })
                onStepExecuted(idx, step, true, "Paused for manual secret")
                done++
                continue
            }
            val (ok, msg) = executor(step, speed)
            onStepExecuted(idx, step, ok, msg)
            if (!ok) {
                return ReplayResult(done, stepList.size, false, idx, "Stopped at step ${idx + 1} (${step.action}): $msg")
            }
            done++
        }
        return ReplayResult(done, stepList.size, true, -1, "Completed all $done steps")
    }

    fun toStepsJson(stepList: List<TaughtStep>): String {
        val arr = JSONArray()
        stepList.take(MAX_STEPS).forEach { s ->
            val obj = JSONObject()
            obj.put("action", s.action)
            obj.put("pkg", s.packageName)
            obj.put("label", s.label)
            obj.put("text", s.text)
            obj.put("x", String.format("%.4f", s.x.coerceIn(0f, 1f)).toDouble())
            obj.put("y", String.format("%.4f", s.y.coerceIn(0f, 1f)).toDouble())
            if (s.endX != null) obj.put("endX", String.format("%.4f", s.endX.coerceIn(0f, 1f)).toDouble())
            if (s.endY != null) obj.put("endY", String.format("%.4f", s.endY.coerceIn(0f, 1f)).toDouble())
            if (s.durationMs > 0L) obj.put("durationMs", s.durationMs)
            if (s.direction.isNotBlank()) obj.put("direction", s.direction)
            if (s.distance > 0f) obj.put("distance", String.format("%.4f", s.distance).toDouble())
            if (s.points.isNotEmpty()) {
                val pArr = JSONArray()
                s.points.take(64).forEach { (px, py) ->
                    pArr.put(JSONArray().put(px.toDouble()).put(py.toDouble()))
                }
                obj.put("points", pArr)
            }
            if (s.fingers != 1) obj.put("fingers", s.fingers)
            if (s.holdMs > 0L) obj.put("holdMs", s.holdMs)
            if (s.scale != 1.0f) obj.put("scale", s.scale.toDouble())
            if (s.angle != 0f) obj.put("angle", s.angle.toDouble())
            if (s.gestureType.isNotBlank()) obj.put("gestureType", s.gestureType)
            if (s.viewId.isNotBlank()) obj.put("viewId", s.viewId)
            if (s.contentDesc.isNotBlank()) obj.put("contentDesc", s.contentDesc)
            if (s.bounds.isNotBlank()) obj.put("bounds", s.bounds)
            if (s.screenSignature != 0) obj.put("sig", s.screenSignature)
            obj.put("ts", s.timestampMs)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun fromStepsJson(json: String): List<TaughtStep> {
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val ptsArr = o.optJSONArray("points")
                    val pts = if (ptsArr != null) {
                        buildList {
                            for (j in 0 until ptsArr.length()) {
                                val p = ptsArr.optJSONArray(j) ?: continue
                                if (p.length() >= 2) add(p.optDouble(0, 0.5).toFloat() to p.optDouble(1, 0.5).toFloat())
                            }
                        }
                    } else emptyList()
                    add(
                        TaughtStep(
                            action = o.optString("action", "tap"),
                            packageName = o.optString("pkg", ""),
                            label = o.optString("label", ""),
                            text = o.optString("text", ""),
                            x = o.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                            y = o.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                            endX = if (o.has("endX")) o.optDouble("endX").toFloat().coerceIn(0f, 1f) else null,
                            endY = if (o.has("endY")) o.optDouble("endY").toFloat().coerceIn(0f, 1f) else null,
                            durationMs = o.optLong("durationMs", 0L),
                            direction = o.optString("direction", ""),
                            distance = o.optDouble("distance", 0.0).toFloat(),
                            points = pts,
                            fingers = o.optInt("fingers", 1).coerceIn(1, 5),
                            holdMs = o.optLong("holdMs", 0L),
                            scale = o.optDouble("scale", 1.0).toFloat(),
                            angle = o.optDouble("angle", 0.0).toFloat(),
                            gestureType = o.optString("gestureType", ""),
                            viewId = o.optString("viewId", ""),
                            contentDesc = o.optString("contentDesc", ""),
                            bounds = o.optString("bounds", ""),
                            screenSignature = o.optInt("sig", 0),
                            timestampMs = o.optLong("ts", System.currentTimeMillis())
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun isMessagingPackage(pkg: String): Boolean {
        val l = pkg.lowercase()
        return l.contains("whatsapp") || l.contains("telegram") || l.contains("messaging") ||
            l.contains("mms") || l.contains("sms") || l.contains("signal") || l.contains("instagram")
    }

    private fun sanitizeStepText(raw: String): String {
        return PiiSanitizer.sanitize(raw.trim()).replace(Regex("\\s+"), " ").trim()
    }

    private fun appendStep(step: TaughtStep) {
        if (steps.size >= MAX_STEPS) {
            limitWarning = "Recording reached $MAX_STEPS step limit — stop and save skill."
            return
        }
        steps.add(step)
        onStepCountChanged?.invoke(steps.size)
    }
}
