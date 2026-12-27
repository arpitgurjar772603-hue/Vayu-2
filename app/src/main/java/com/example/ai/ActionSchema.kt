package com.example.ai

import com.example.browser.BrowserUrlValidator
import com.example.core.PlanStepStatus
import com.example.core.PlanStepUi
import org.json.JSONArray
import org.json.JSONObject

sealed class ActionParseResult {
    data class Valid(val action: AgentAction) : ActionParseResult()
    data class Invalid(val reason: String) : ActionParseResult()
}

data class AgentAction(
    val action: String,
    val x: Float? = null,
    val y: Float? = null,
    val endX: Float? = null,
    val endY: Float? = null,
    val text: String? = null,
    val direction: String? = null,
    val appName: String? = null,
    val url: String? = null,
    val question: String? = null,
    val reason: String = "",
    val done: Boolean = false,
    val confidence: Float = 0.85f,
    // Phase 8: variable-distance swipe/scroll & edge-to-edge gesture options
    val distance: String? = null,
    val edgeToEdge: Boolean = false,
    val durationMs: Long? = null,
    // Phase 9: Grid overlay targeting
    val gridCell: Int? = null,
    // Phase 5: Direct phone control fields
    val number: String? = null,
    val stream: String? = null,
    val percent: Int? = null,
    val enabled: Boolean? = null,
    val minutes: Int? = null,
    val seconds: Int? = null,
    val hour: Int? = null,
    // Complete Touch & Gesture Engine Upgrade (Problems 2-19, 21, 24)
    val points: List<Pair<Float, Float>> = emptyList(),
    val tracks: List<List<Pair<Float, Float>>> = emptyList(),
    val fingers: Int? = null,
    val shape: String? = null,
    val radius: Float? = null,
    val angle: Float? = null,
    val scale: Float? = null,
    val repeat: Int = 1,
    val holdMs: Long? = null,
    val hoverMs: Long? = null,
    val velocity: String? = null,
    val edge: String? = null,
    val label: String? = null,
    val targetLabel: String? = null,
    val smooth: Boolean = true,
    val distanceNumeric: Float? = null,
    val distancePx: Float? = null,
    val distanceDp: Float? = null,
    val distanceMm: Float? = null,
    val speed: String? = null,
    val easing: String = "linear",
    val curve: Float = 0f,
    val window: String? = null,
    val clockwise: Boolean = true,
    val width: Float? = null,
    val height: Float? = null,
    val steps: Int? = null,
    val startAngle: Float? = null,
    val sweepDegrees: Float? = null,
    val preciseDrag: Boolean = false,
    val cells: List<Int> = emptyList(),
    val factor: Float? = null,
    val zoomIn: Boolean? = null,
    val voiceName: String? = null,
    val skillName: String? = null,
    val selStart: Int = 0,
    val selEnd: Int = -1,
    // Verify loop & single-action enforcement metadata
    val observedChange: String = "",
    val planItemDone: Boolean = false,
    val expectedMatch: Boolean? = null,
    val droppedExtraActionsCount: Int = 0,
    // In-app browser & enhanced call/contact fields
    val query: String? = null,
    val selector: String? = null,
    val sim: String? = null,
    val contactType: String? = null,
    val filter: String? = null,
    val count: Int? = null,
    // Phase 1-7 Pro Tools fields
    val path: String? = null,
    val tool: String? = null,
    val name: String? = null
)

data class PlannedStepDto(
    val stepNumber: Int,
    val goal: String,
    val app: String,
    val successCheck: String
)

object ActionParser {

    val ALLOWED_ACTIONS = setOf(
        "tap",
        "tap_text",
        "double_tap",
        "double_tap_element",
        "long_press",
        "hold",
        "swipe",
        "scroll",
        "drag",
        "drag_element",
        "hold_and_drag",
        "pinch",
        "pinch_element",
        "path_gesture",
        "draw_circle",
        "draw_shape",
        "draw_pattern",
        "multi_touch",
        "two_finger_scroll",
        "two_finger_tap",
        "three_finger_swipe",
        "rotate",
        "multi_finger_tap",
        "parallel_gestures",
        "fling",
        "edge_swipe",
        "set_slider",
        "select_text",
        "copy_selection",
        "cut_selection",
        "select_all",
        "scale_last",
        "undo_last",
        "run_skill",
        "change_voice",
        "type",
        "back",
        "home",
        "recents",
        "notifications",
        "open_app",
        "open_url",
        "wait",
        "ask_user",
        "done",
        "remember_fact",
        "terminal",
        "clipboard_copy",
        "clipboard_paste",
        "clipboard_read",
        // Phase 5: Direct phone control actions
        "call_phone",
        "sms_send",
        "sms_read",
        "contacts_search",
        "calendar_create",
        "set_alarm",
        "set_timer",
        "torch",
        "volume",
        "brightness",
        "dnd",
        "media_control",
        "open_panel",
        "share_text",
        "open_files",
        "uninstall_app",
        // Phase 9: Grid overlay actions
        "grid_show",
        "grid_hide",
        "tap_grid",
        // In-app Agent Browser actions
        "browse",
        "browser_search",
        "browser_read",
        "browser_click",
        "browser_type",
        "browser_scroll",
        "browser_screenshot",
        "browser_show",
        "browser_hide",
        // Enhanced Calls, Contacts & Dialer actions
        "call_contact",
        "redial",
        "call_log_read",
        "call_back_missed",
        "answer_call",
        "reject_call",
        "end_call",
        "speaker_toggle",
        "mute_toggle",
        "contacts_list_favorites",
        "contact_add",
        "contact_edit",
        "open_dialer"
    ) + com.example.service.ProToolActionExecutor.HANDLED_ACTIONS

    val ACTION_ALIASES: Map<String, String> = mapOf(
        "doubletap" to "double_tap",
        "double_click" to "double_tap",
        "dabal_tap" to "double_tap",
        "longpress" to "long_press",
        "long_click" to "long_press",
        "daba_ke_rakho" to "long_press",
        "swpie" to "swipe",
        "scrol" to "scroll",
        "skroll" to "scroll",
        "zoom_in" to "pinch",
        "zoom_out" to "pinch",
        "pinch_in" to "pinch",
        "pinch_out" to "pinch",
        "drawcircle" to "draw_circle",
        "gola" to "draw_circle",
        "drawshape" to "draw_shape",
        "drawpattern" to "draw_pattern",
        "multitouch" to "multi_touch",
        "2_finger_scroll" to "two_finger_scroll",
        "2_finger_tap" to "two_finger_tap",
        "3_finger_swipe" to "three_finger_swipe",
        "edge" to "edge_swipe",
        "flick" to "fling",
        "slider" to "set_slider",
        "hold_drag" to "hold_and_drag",
        "voice_change" to "change_voice",
        "awaaz_badlo" to "change_voice",
        "undo" to "undo_last",
        "skill" to "run_skill",
        "scroll_up" to "scroll",
        "scroll_down" to "scroll"
    )

    fun extractJsonObject(raw: String): String? {
        val cleaned = raw
            .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return cleaned.substring(start, end + 1)
    }

    fun extractFirstActionJson(raw: String): Pair<String?, Int> {
        val cleaned = raw
            .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        if (cleaned.startsWith("[")) {
            val end = cleaned.lastIndexOf(']')
            if (end > 0) {
                runCatching {
                    val arr = JSONArray(cleaned.substring(0, end + 1))
                    if (arr.length() > 0) {
                        val first = arr.optJSONObject(0)
                        if (first != null) return first.toString() to (arr.length() - 1)
                    }
                }
            }
        }
        val objStr = extractJsonObject(cleaned) ?: return null to 0
        runCatching {
            val obj = JSONObject(objStr)
            val arr = obj.optJSONArray("actions")
            if (arr != null && arr.length() > 0) {
                val first = arr.optJSONObject(0)
                if (first != null) return first.toString() to (arr.length() - 1)
            }
        }
        return objStr to 0
    }

    fun parse(rawModelResponse: String): ActionParseResult {
        val (jsonStr, droppedExtra) = extractFirstActionJson(rawModelResponse)
        if (jsonStr == null) {
            return ActionParseResult.Invalid("No JSON object found in model output")
        }
        return try {
            val obj = JSONObject(jsonStr)
            val rawName = obj.optString("action", "").trim().lowercase().replace(" ", "_")
            val name = ACTION_ALIASES[rawName] ?: rawName
            if (name !in ALLOWED_ACTIONS) {
                return ActionParseResult.Invalid("Rejected unknown action: '$rawName'")
            }
            val args = obj.optJSONObject("args") ?: obj
            val x = args.optDoubleOrNull("x")?.toFloat()
            val y = args.optDoubleOrNull("y")?.toFloat()
            val endX = args.optDoubleOrNull("end_x")?.toFloat() ?: args.optDoubleOrNull("endX")?.toFloat()
            val endY = args.optDoubleOrNull("end_y")?.toFloat() ?: args.optDoubleOrNull("endY")?.toFloat()

            val normX = x?.let { normalizeCoord(it) }
            val normY = y?.let { normalizeCoord(it) }
            val normEndX = endX?.let { normalizeCoord(it) }
            val normEndY = endY?.let { normalizeCoord(it) }

            val text = args.optStringOrNull("text") ?: obj.optStringOrNull("text")
            val direction = (args.optStringOrNull("direction") ?: obj.optStringOrNull("direction"))?.lowercase()
                ?: when (rawName) {
                    "scroll_up" -> "up"
                    "scroll_down" -> "down"
                    else -> null
                }
            val appName = args.optStringOrNull("app") ?: args.optStringOrNull("app_name") ?: obj.optStringOrNull("app")
            val url = args.optStringOrNull("url") ?: obj.optStringOrNull("url")
            val question = args.optStringOrNull("question") ?: obj.optStringOrNull("question")
            val reason = obj.optString("reason", "").trim()
            val done = obj.optBoolean("done", name == "done")
            val confidence = obj.optDouble("confidence", 0.85).toFloat().coerceIn(0f, 1f)

            // Support BOTH numeric and word distance!
            val distNumericFromField = args.optDoubleOrNull("distance")?.toFloat() ?: obj.optDoubleOrNull("distance")?.toFloat()
            val distWord = (args.optStringOrNull("distance") ?: obj.optStringOrNull("distance"))?.lowercase()
            val distancePx = args.optDoubleOrNull("distance_px")?.toFloat() ?: obj.optDoubleOrNull("distance_px")?.toFloat()
            val distanceDp = args.optDoubleOrNull("distance_dp")?.toFloat() ?: obj.optDoubleOrNull("distance_dp")?.toFloat()
            val distanceMm = args.optDoubleOrNull("distance_mm")?.toFloat() ?: obj.optDoubleOrNull("distance_mm")?.toFloat()

            val edgeToEdge = if (args.has("edge_to_edge")) args.optBoolean("edge_to_edge", false)
                else if (args.has("edgeToEdge")) args.optBoolean("edgeToEdge", false)
                else obj.optBoolean("edge_to_edge", obj.optBoolean("edgeToEdge", false))
            val durationMs = args.optDoubleOrNull("duration_ms")?.toLong()
                ?: args.optDoubleOrNull("durationMs")?.toLong()
                ?: obj.optDoubleOrNull("duration_ms")?.toLong()
            val gridCell = (args.optDoubleOrNull("cell") ?: args.optDoubleOrNull("grid_cell")
                ?: args.optDoubleOrNull("gridCell") ?: obj.optDoubleOrNull("cell"))?.toInt()
            val number = args.optStringOrNull("number") ?: args.optStringOrNull("phone") ?: obj.optStringOrNull("number")
            val stream = (args.optStringOrNull("stream") ?: obj.optStringOrNull("channel"))?.lowercase()
            val percent = (args.optDoubleOrNull("percent") ?: args.optDoubleOrNull("level") ?: obj.optDoubleOrNull("percent"))?.toInt()?.coerceIn(0, 100)
            val enabled = when {
                args.has("enabled") && !args.isNull("enabled") -> args.optBoolean("enabled")
                args.has("on") && !args.isNull("on") -> args.optBoolean("on")
                obj.has("enabled") && !obj.isNull("enabled") -> obj.optBoolean("enabled")
                obj.has("on") && !obj.isNull("on") -> obj.optBoolean("on")
                else -> null
            }
            val minutes = (args.optDoubleOrNull("minutes") ?: args.optDoubleOrNull("minute") ?: obj.optDoubleOrNull("minutes"))?.toInt()
            val seconds = (args.optDoubleOrNull("seconds") ?: args.optDoubleOrNull("second") ?: obj.optDoubleOrNull("seconds"))?.toInt()
            val hour = (args.optDoubleOrNull("hour") ?: obj.optDoubleOrNull("hour"))?.toInt()

            // New gesture fields with safe clamping
            val rawPointsArr = args.optJSONArray("points") ?: obj.optJSONArray("points")
            if (name == "path_gesture" && rawPointsArr != null && rawPointsArr.length() > 24) {
                return ActionParseResult.Invalid("path_gesture rejects raw lists > 24 points (${rawPointsArr.length()}). Use draw_shape or draw_circle with shape, x, y, radius, and angle instead.")
            }
            val points = parsePointsArray(rawPointsArr).take(24)
            val tracks = parseTracksArray(args.optJSONArray("tracks") ?: obj.optJSONArray("tracks")).take(5)
            val fingers = (args.optDoubleOrNull("fingers") ?: obj.optDoubleOrNull("fingers"))?.toInt()?.coerceIn(1, 5)
            val shape = (args.optStringOrNull("shape") ?: obj.optStringOrNull("shape"))?.lowercase()
            val radius = (args.optDoubleOrNull("radius") ?: obj.optDoubleOrNull("radius"))?.toFloat()?.coerceIn(0.02f, 0.48f)
            val angle = (args.optDoubleOrNull("angle") ?: args.optDoubleOrNull("degrees") ?: obj.optDoubleOrNull("angle"))?.toFloat()?.coerceIn(-360f, 360f)
            val scale = (args.optDoubleOrNull("scale") ?: obj.optDoubleOrNull("scale"))?.toFloat()?.coerceIn(0.2f, 3.0f)
            val repeat = (args.optDoubleOrNull("repeat") ?: obj.optDoubleOrNull("repeat"))?.toInt()?.coerceIn(1, 5) ?: 1
            val holdMs = (args.optDoubleOrNull("hold_ms") ?: args.optDoubleOrNull("holdMs") ?: obj.optDoubleOrNull("hold_ms"))?.toLong()?.coerceIn(0L, 8000L)
            val hoverMs = (args.optDoubleOrNull("hover_ms") ?: args.optDoubleOrNull("hoverMs") ?: obj.optDoubleOrNull("hover_ms"))?.toLong()?.coerceIn(0L, 4000L)
            val velocity = (args.optStringOrNull("velocity") ?: obj.optStringOrNull("velocity"))?.lowercase()
            val edge = (args.optStringOrNull("edge") ?: obj.optStringOrNull("edge"))?.lowercase()
            val label = args.optStringOrNull("label") ?: args.optStringOrNull("from_label") ?: obj.optStringOrNull("label")
            val targetLabel = args.optStringOrNull("target_label") ?: args.optStringOrNull("to_label") ?: obj.optStringOrNull("target_label")
            val smooth = if (args.has("smooth")) args.optBoolean("smooth", true) else obj.optBoolean("smooth", true)
            val speed = (args.optStringOrNull("speed") ?: obj.optStringOrNull("speed"))?.lowercase()
            val easing = (args.optStringOrNull("easing") ?: obj.optStringOrNull("easing") ?: "linear").lowercase()
            val curve = (args.optDoubleOrNull("curve") ?: obj.optDoubleOrNull("curve") ?: 0.0).toFloat().coerceIn(-1f, 1f)
            val window = args.optStringOrNull("window") ?: obj.optStringOrNull("window")
            val clockwise = if (args.has("clockwise")) args.optBoolean("clockwise", true) else obj.optBoolean("clockwise", true)
            val width = (args.optDoubleOrNull("width") ?: obj.optDoubleOrNull("width"))?.toFloat()?.coerceIn(0.02f, 0.96f)
            val height = (args.optDoubleOrNull("height") ?: obj.optDoubleOrNull("height"))?.toFloat()?.coerceIn(0.02f, 0.96f)
            val steps = (args.optDoubleOrNull("steps") ?: obj.optDoubleOrNull("steps"))?.toInt()?.coerceIn(4, 64)
            val startAngle = (args.optDoubleOrNull("start_angle") ?: obj.optDoubleOrNull("start_angle"))?.toFloat()
            val sweepDegrees = (args.optDoubleOrNull("sweep_degrees") ?: obj.optDoubleOrNull("sweep_degrees"))?.toFloat()
            val preciseDrag = if (args.has("precise_drag")) args.optBoolean("precise_drag", false) else obj.optBoolean("precise_drag", false)
            val cells = parseIntList(args.optJSONArray("cells") ?: obj.optJSONArray("cells") ?: args.optJSONArray("pattern"))
            val factor = (args.optDoubleOrNull("factor") ?: obj.optDoubleOrNull("factor"))?.toFloat()?.coerceIn(0.2f, 5.0f)
            val zoomIn = when {
                rawName in setOf("zoom_in", "pinch_out") -> true
                rawName in setOf("zoom_out", "pinch_in") -> false
                args.has("zoom_in") -> args.optBoolean("zoom_in", true)
                args.has("zoomIn") -> args.optBoolean("zoomIn", true)
                obj.has("zoom_in") -> obj.optBoolean("zoom_in", true)
                direction in setOf("in", "zoom_in", "out_spread") -> true
                direction in setOf("out", "zoom_out", "in_pinch") -> false
                else -> null
            }
            val voiceName = args.optStringOrNull("voice") ?: args.optStringOrNull("voice_name") ?: obj.optStringOrNull("voice") ?: text.takeIf { name == "change_voice" }
            val skillName = args.optStringOrNull("skill") ?: args.optStringOrNull("skill_name") ?: obj.optStringOrNull("skill") ?: text.takeIf { name == "run_skill" }
            val selStart = (args.optDoubleOrNull("start") ?: obj.optDoubleOrNull("start"))?.toInt()?.coerceAtLeast(0) ?: 0
            val selEnd = (args.optDoubleOrNull("end") ?: obj.optDoubleOrNull("end"))?.toInt() ?: -1

            when (name) {
                "tap", "double_tap", "long_press", "hold" -> if (normX == null || normY == null) {
                    return ActionParseResult.Invalid("$name requires numeric x and y")
                }
                "double_tap_element", "drag_element", "pinch_element" -> if (label.isNullOrBlank() && text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("$name requires label")
                }
                "tap_grid" -> if (gridCell == null || gridCell < 1) {
                    return ActionParseResult.Invalid("tap_grid requires positive cell number")
                }
                "tap_text" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("tap_text requires text")
                }
                "type" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("type requires text")
                }
                "open_app" -> if (appName.isNullOrBlank() && text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("open_app requires app")
                }
                "open_url" -> if (url.isNullOrBlank() || !BrowserUrlValidator.isAllowedHttpUrl(url)) {
                    return ActionParseResult.Invalid("open_url requires http(s) url")
                }
                "browse" -> if (url.isNullOrBlank() || !BrowserUrlValidator.isAllowedHttpUrl(url)) {
                    return ActionParseResult.Invalid("browse requires safe http(s) url (blocked scheme rejected)")
                }
                "scroll", "fling", "two_finger_scroll", "three_finger_swipe" -> if (direction !in setOf("up", "down", "left", "right")) {
                    return ActionParseResult.Invalid("$name requires direction up/down/left/right")
                }
                "edge_swipe" -> if (edge !in setOf("left", "right", "top", "bottom")) {
                    return ActionParseResult.Invalid("edge_swipe requires edge left/right/top/bottom")
                }
                "drag", "swipe", "hold_and_drag" -> {
                    val hasCoords = normX != null && normY != null && normEndX != null && normEndY != null
                    val hasDirectional = direction != null
                    if (!hasCoords && !hasDirectional) {
                        return ActionParseResult.Invalid("$name requires x, y, end_x, end_y or direction")
                    }
                }
                "path_gesture" -> if (points.size < 2) {
                    return ActionParseResult.Invalid("path_gesture requires at least 2 points")
                }
                "draw_pattern" -> if (cells.size < 2) {
                    return ActionParseResult.Invalid("draw_pattern requires at least 2 cells")
                }
                "multi_touch", "parallel_gestures" -> if (tracks.isEmpty()) {
                    return ActionParseResult.Invalid("$name requires non-empty tracks array")
                }
                "terminal" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("terminal requires command in text")
                }
                "clipboard_copy" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("clipboard_copy requires text")
                }
                "call_phone" -> if (number.isNullOrBlank() && text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("call_phone requires number")
                }
                "sms_send" -> if ((number.isNullOrBlank()) || text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("sms_send requires number and text")
                }
                "contacts_search" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("contacts_search requires text query")
                }
                "calendar_create" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("calendar_create requires title in text")
                }
                "set_alarm" -> if (hour == null || hour !in 0..23) {
                    return ActionParseResult.Invalid("set_alarm requires hour 0..23")
                }
                "set_timer" -> if ((seconds ?: 0) <= 0 && (minutes ?: 0) <= 0) {
                    return ActionParseResult.Invalid("set_timer requires minutes or seconds")
                }
                "volume", "brightness", "set_slider" -> if (percent == null) {
                    return ActionParseResult.Invalid("$name requires percent 0..100")
                }
                "media_control" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("media_control requires command in text (play/pause/next/prev/toggle)")
                }
                "open_panel" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("open_panel requires panel name in text (wifi/bluetooth/internet/volume/nfc/location)")
                }
                "share_text" -> if (text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("share_text requires text")
                }
                "uninstall_app" -> if (appName.isNullOrBlank() && text.isNullOrBlank()) {
                    return ActionParseResult.Invalid("uninstall_app requires app package or name")
                }
                "run_skill" -> if (skillName.isNullOrBlank()) {
                    return ActionParseResult.Invalid("run_skill requires skill name")
                }
                "change_voice" -> if (voiceName.isNullOrBlank()) {
                    return ActionParseResult.Invalid("change_voice requires voice name or gender")
                }
                "browser_search" -> {
                    val q = args.optStringOrNull("query") ?: obj.optStringOrNull("query") ?: text
                    if (q.isNullOrBlank()) return ActionParseResult.Invalid("browser_search requires query")
                }
                "browser_click" -> {
                    val sel = args.optStringOrNull("selector") ?: obj.optStringOrNull("selector") ?: label ?: text
                    if (sel.isNullOrBlank()) return ActionParseResult.Invalid("browser_click requires selector or text")
                }
                "browser_type" -> {
                    if (text.isNullOrBlank()) return ActionParseResult.Invalid("browser_type requires text")
                }
                "call_contact" -> {
                    if (label.isNullOrBlank() && text.isNullOrBlank() && number.isNullOrBlank()) {
                        return ActionParseResult.Invalid("call_contact requires contact name or number")
                    }
                }
                "contact_add", "contact_edit" -> {
                    if ((label.isNullOrBlank() && text.isNullOrBlank()) || number.isNullOrBlank()) {
                        return ActionParseResult.Invalid("$name requires name and number")
                    }
                }
                "run_shell", "shizuku_cmd" -> {
                    if (text.isNullOrBlank()) return ActionParseResult.Invalid("$name requires command in text")
                }
                "read_file", "delete_file", "share_file", "extract_frames" -> {
                    val p = args.optStringOrNull("path") ?: obj.optStringOrNull("path") ?: text
                    if (p.isNullOrBlank()) return ActionParseResult.Invalid("$name requires path")
                }
                "write_file" -> {
                    val p = args.optStringOrNull("path") ?: obj.optStringOrNull("path") ?: label
                    if (p.isNullOrBlank()) return ActionParseResult.Invalid("write_file requires path")
                }
                "termux_api" -> {
                    val t = args.optStringOrNull("tool") ?: obj.optStringOrNull("tool") ?: text
                    if (t.isNullOrBlank()) return ActionParseResult.Invalid("termux_api requires tool name")
                }
                "type_ime" -> {
                    val mode = (args.optStringOrNull("filter") ?: args.optStringOrNull("mode") ?: "commit").lowercase()
                    if (mode !in setOf("clear", "paste") && text.isNullOrBlank() && label.isNullOrBlank()) {
                        return ActionParseResult.Invalid("type_ime requires text (or mode clear/paste)")
                    }
                }
                "reply_notification" -> {
                    if ((label.isNullOrBlank() && appName.isNullOrBlank()) || text.isNullOrBlank()) {
                        return ActionParseResult.Invalid("reply_notification requires label (sender/key) and text")
                    }
                }
                "call_custom_tool" -> {
                    val n = args.optStringOrNull("name") ?: obj.optStringOrNull("name") ?: label ?: text
                    if (n.isNullOrBlank()) return ActionParseResult.Invalid("call_custom_tool requires tool name")
                }
                "build_loop" -> {
                    val repo = label ?: text
                    if (repo.isNullOrBlank() || !repo.contains('/')) {
                        return ActionParseResult.Invalid("build_loop requires repo 'owner/repo' in label")
                    }
                }
            }

            val query = args.optStringOrNull("query") ?: obj.optStringOrNull("query")
            val selector = args.optStringOrNull("selector") ?: obj.optStringOrNull("selector")
            val sim = args.optStringOrNull("sim") ?: obj.optStringOrNull("sim")
            val contactType = args.optStringOrNull("contact_type") ?: args.optStringOrNull("type") ?: obj.optStringOrNull("contact_type")
            val filter = args.optStringOrNull("filter") ?: obj.optStringOrNull("filter")
            val count = (args.optDoubleOrNull("count") ?: obj.optDoubleOrNull("count"))?.toInt()?.coerceIn(1, 20)

            val observedChange = obj.optString("observed_change", obj.optString("screen_change_note", "")).trim()
            val planItemDone = obj.optBoolean("plan_item_done", obj.optBoolean("step_done", false))
            val expectedMatch = when {
                obj.has("expected_match") && !obj.isNull("expected_match") -> obj.optBoolean("expected_match")
                obj.has("screen_changed_as_expected") && !obj.isNull("screen_changed_as_expected") -> obj.optBoolean("screen_changed_as_expected")
                else -> null
            }

            ActionParseResult.Valid(
                AgentAction(
                    action = name,
                    x = normX,
                    y = normY,
                    endX = normEndX,
                    endY = normEndY,
                    text = text,
                    direction = direction,
                    appName = appName ?: text.takeIf { name == "open_app" || name == "uninstall_app" },
                    url = url,
                    question = question,
                    reason = reason,
                    done = done,
                    confidence = confidence,
                    distance = distWord,
                    edgeToEdge = edgeToEdge,
                    durationMs = durationMs?.coerceIn(30L, 8000L),
                    gridCell = gridCell,
                    number = number ?: text.takeIf { name == "call_phone" },
                    stream = stream,
                    percent = percent,
                    enabled = enabled,
                    minutes = minutes,
                    seconds = seconds,
                    hour = hour,
                    points = points,
                    tracks = tracks,
                    fingers = fingers,
                    shape = shape,
                    radius = radius,
                    angle = angle,
                    scale = scale,
                    repeat = repeat,
                    holdMs = holdMs,
                    hoverMs = hoverMs,
                    velocity = velocity,
                    edge = edge,
                    label = label ?: text.takeIf { name in setOf("double_tap_element", "drag_element", "pinch_element", "set_slider") },
                    targetLabel = targetLabel,
                    smooth = smooth,
                    distanceNumeric = distNumericFromField?.coerceIn(0.005f, 1.0f),
                    distancePx = distancePx,
                    distanceDp = distanceDp,
                    distanceMm = distanceMm,
                    speed = speed,
                    easing = easing,
                    curve = curve,
                    window = window,
                    clockwise = clockwise,
                    width = width,
                    height = height,
                    steps = steps,
                    startAngle = startAngle,
                    sweepDegrees = sweepDegrees,
                    preciseDrag = preciseDrag,
                    cells = cells,
                    factor = factor,
                    zoomIn = zoomIn,
                    voiceName = voiceName,
                    skillName = skillName,
                    selStart = selStart,
                    selEnd = selEnd,
                    observedChange = observedChange,
                    planItemDone = planItemDone,
                    expectedMatch = expectedMatch,
                    droppedExtraActionsCount = droppedExtra,
                    query = query,
                    selector = selector,
                    sim = sim,
                    contactType = contactType,
                    filter = filter ?: args.optStringOrNull("mode") ?: obj.optStringOrNull("mode"),
                    count = count,
                    path = args.optStringOrNull("path") ?: obj.optStringOrNull("path"),
                    tool = args.optStringOrNull("tool") ?: obj.optStringOrNull("tool"),
                    name = args.optStringOrNull("name") ?: obj.optStringOrNull("name")
                )
            )
        } catch (e: Exception) {
            ActionParseResult.Invalid("Malformed JSON action: ${e.message}")
        }
    }

    private fun parsePointsArray(arr: JSONArray?): List<Pair<Float, Float>> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is JSONArray -> if (item.length() >= 2) {
                        val px = normalizeCoord(item.optDouble(0, 0.5).toFloat())
                        val py = normalizeCoord(item.optDouble(1, 0.5).toFloat())
                        add(px to py)
                    }
                    is JSONObject -> {
                        val px = item.optDoubleOrNull("x")?.toFloat() ?: continue
                        val py = item.optDoubleOrNull("y")?.toFloat() ?: continue
                        add(normalizeCoord(px) to normalizeCoord(py))
                    }
                }
            }
        }
    }

    private fun parseTracksArray(arr: JSONArray?): List<List<Pair<Float, Float>>> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                val pts = when (item) {
                    is JSONArray -> parsePointsArray(item)
                    is JSONObject -> parsePointsArray(item.optJSONArray("points"))
                    else -> emptyList()
                }
                if (pts.isNotEmpty()) add(pts.take(64))
            }
        }
    }

    private fun parseIntList(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val v = arr.optInt(i, -1)
                if (v > 0) add(v)
            }
        }
    }

    private fun normalizeCoord(value: Float): Float {
        return when {
            value in 0f..1f -> value
            value > 1f && value <= 1000f -> (value / 1000f).coerceIn(0f, 1f)
            else -> value.coerceIn(0f, 1f)
        }
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val v = optDouble(key, Double.NaN)
        return if (v.isNaN()) null else v
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() }
    }
}

object PlannerHelper {

    private val actionVerbRegex = Regex(
        "\\b(open|launch|tap|click|press|scroll|swipe|type|write|search|send|message|call|set|turn|enable|disable|play|pause|copy|paste|share|download|save|delete|find|go to|check|reply|forward|create|add|remove|kholo|bhejo|bhej|likho|dhoondho|khojo|chalao|roko|band|lagao|batao)\\b"
    )

    private val sequenceSplitRegex = Regex(
        "(?:\\b(?:and then|then|after that|uske baad|phir|aur)\\b|,|;|->)",
        RegexOption.IGNORE_CASE
    )

    /**
     * Triggers planning only when the command clearly asks for 3+ distinct actions
     * (replacing the old comma / "aur" / "phir" rule that over-triggered on simple commands).
     */
    fun isComplexCommand(command: String): Boolean {
        val lower = command.lowercase().trim()
        if (lower.isBlank()) return false
        val clauses = lower.split(sequenceSplitRegex)
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (clauses.size >= 3) {
            val actionableClauses = clauses.count { actionVerbRegex.containsMatchIn(it) }
            if (actionableClauses >= 3) return true
        }
        val verbCount = actionVerbRegex.findAll(lower).count()
        return clauses.size >= 3 && verbCount >= 3
    }

    /**
     * Outputs JSON lines (NDJSON): one small JSON object per step so the executor
     * can begin running step 1 while remaining steps are still streaming.
     */
    fun buildPlanPrompt(command: String, memoryContext: String): String = buildString {
        appendLine("You are a fast Android task planner. Understand English, Hindi, and Hinglish.")
        appendLine("Output JSON LINES ONLY: one compact JSON object per line, NO markdown, NO wrapper object.")
        appendLine("""{"step":1,"goal":"short goal","app":"app name","execution_path":"short path","success_check":"short check"}""")
        appendLine("Include EVERY required step with NO limit — do not drop or merge user instructions. Emit step 1 immediately and concisely.")
        if (memoryContext.isNotBlank()) {
            appendLine()
            appendLine("Context:")
            appendLine(memoryContext.take(1800))
        }
        appendLine()
        appendLine("User command: $command")
    }.trim()

    /**
     * Parses a single JSON line emitted by the streaming planner.
     */
    fun parsePlanLine(rawLine: String, fallbackStepNumber: Int = 1): PlanStepUi? {
        val cleaned = rawLine
            .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
            .trimEnd(',')
        if (!cleaned.startsWith("{") || !cleaned.endsWith("}")) return null
        return runCatching {
            val item = JSONObject(cleaned)
            val goal = item.optString("goal", "").trim()
            if (goal.isBlank()) return null
            PlanStepUi(
                number = item.optInt("step", fallbackStepNumber),
                goal = goal,
                app = item.optString("app", "").trim(),
                executionPath = item.optString("execution_path", "").trim(),
                successCheck = item.optString("success_check", "").trim(),
                status = PlanStepStatus.PENDING
            )
        }.getOrNull()
    }

    fun parsePlan(raw: String): List<PlanStepUi> {
        // First try NDJSON lines
        val ndjson = raw.lineSequence()
            .mapIndexedNotNull { idx, line -> parsePlanLine(line, idx + 1) }
            .toList()
        if (ndjson.isNotEmpty()) return ndjson

        // Legacy fallback: {"steps":[...]} — unlimited steps
        val jsonStr = ActionParser.extractJsonObject(raw) ?: return emptyList()
        return runCatching {
            val obj = JSONObject(jsonStr)
            val arr: JSONArray = obj.optJSONArray("steps") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val goal = item.optString("goal", "").trim()
                    if (goal.isBlank()) continue
                    add(
                        PlanStepUi(
                            number = item.optInt("step", i + 1),
                            goal = goal,
                            app = item.optString("app", "").trim(),
                            executionPath = item.optString("execution_path", "").trim(),
                            successCheck = item.optString("success_check", "").trim(),
                            status = PlanStepStatus.PENDING
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun buildStepCheckPrompt(step: PlanStepUi, uiTreeText: String): String = buildString {
        appendLine("Decide if the following phone task step is COMPLETE on the current screen.")
        appendLine("Step goal: ${step.goal}")
        appendLine("Expected check: ${step.successCheck}")
        appendLine("""Return ONLY JSON: {"complete":true|false,"reason":"short reason"}""")
        appendLine()
        appendLine(uiTreeText)
    }.trim()

    fun parseStepComplete(raw: String): Pair<Boolean, String> {
        val jsonStr = ActionParser.extractJsonObject(raw) ?: return false to "Could not parse check"
        return runCatching {
            val obj = JSONObject(jsonStr)
            obj.optBoolean("complete", false) to obj.optString("reason", "")
        }.getOrDefault(false to "Invalid check JSON")
    }
}
