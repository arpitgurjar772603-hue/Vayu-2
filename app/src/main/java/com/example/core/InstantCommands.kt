package com.example.core

import android.app.NotificationManager
import android.app.SearchManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.example.accessibility.VayuAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

enum class InstantCommandGroup(val title: String, val requiredCount: Int) {
    ACCESSIBILITY_GLOBAL("Accessibility & Global Actions", 15),
    TORCH_VOLUME_SOUND("Torch, Volume & Sound", 17),
    SCREEN_DISPLAY("Screen & Display", 13),
    MEDIA_KEYS("Media Keys", 8),
    OPEN_APPS("Open Built-in Apps", 21),
    SETTINGS_PANELS("Settings Screens & Panels", 32),
    TOGGLES_VIA_PANEL("Toggles (Panel + Tap)", 20),
    UTILITY("Utility & Phone", 16),
    AGENT_COMMANDS("Agent Commands", 5)
}

enum class InstantValueType {
    NONE,
    PERCENT,
    NUMBER,
    TEXT
}

data class InstantCommandDef(
    val id: String,
    val title: String,
    val group: InstantCommandGroup,
    val triggers: List<String>,
    val valueType: InstantValueType = InstantValueType.NONE,
    val requiresConfirmation: Boolean = false
)

data class InstantCommandMatch(
    val def: InstantCommandDef,
    val matchedTrigger: String,
    val extractedValue: String? = null,
    val matchType: String = "exact"
)

data class InstantCommandResult(
    val handled: Boolean,
    val ok: Boolean,
    val message: String,
    val commandId: String = "",
    val badge: String = "instant"
)

data class InstantCommandCallbacks(
    val stopAgent: () -> Unit = {},
    val pauseAgent: () -> Unit = {},
    val resumeAgent: () -> Unit = {},
    val muteAssistant: (Boolean) -> Unit = {},
    val readScreenAloud: suspend () -> String = { "Screen reading unavailable" },
    val summariseScreen: suspend () -> String = { "Screen summary unavailable" },
    val repeatLastAnswer: () -> String = { "No previous answer to repeat" },
    val editScreenshotWithImageModel: suspend (Bitmap) -> Pair<Boolean, String> = {
        false to "Image editing unavailable"
    },
    val requestConfirmation: suspend (title: String, summary: String) -> Boolean = { _, _ -> false }
)

/**
 * Registry of EXACTLY 147 zero-AI instant commands across 9 groups with
 * English, Hindi, and Hinglish triggers, filler normalization, and fuzzy fallback.
 */
object InstantCommandRegistry {

    private val fillerWords = setOf(
        "please", "plz", "pls", "zara", "thoda", "karo", "kardo", "kar", "do",
        "de", "dijiye", "na", "bhai", "yaar", "abhi", "just", "kindly", "hey",
        "vayu", "ok", "okay", "suno", "sun", "can", "you", "could", "would",
        "mujhe", "mera", "meri", "mere", "ko", "ek", "mein", "me", "the", "a"
    )

    val allCommands: List<InstantCommandDef> = buildList {
        // ============================================================
        // Group 1: Accessibility global actions (EXACTLY 15)
        // ============================================================
        add(InstantCommandDef("global_back", "Go back", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("go back", "back", "peeche", "piche", "wapas jao", "peeche jao")))
        add(InstantCommandDef("global_home", "Go home", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("go home", "home screen", "home", "ghar jao", "home par jao")))
        add(InstantCommandDef("global_recents", "Open recents", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("recent apps", "recents", "overview", "haaliya apps", "pichle apps")))
        add(InstantCommandDef("global_notifications", "Open notifications", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("open notifications", "show notifications", "notifications", "notification panel", "soochana")))
        add(InstantCommandDef("global_quick_settings", "Quick settings panel", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("quick settings", "quick panel", "control center", "neeche kheencho", "toggle panel")))
        add(InstantCommandDef("global_power_menu", "Power menu", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("power menu", "power options", "shutdown menu", "restart menu", "power dialog")))
        add(InstantCommandDef("global_lock_screen", "Lock screen", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("lock screen", "lock phone", "phone lock", "screen band", "screen lock")))
        add(InstantCommandDef("global_screenshot", "Take screenshot", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("take screenshot", "screenshot", "capture screen", "screen capture", "screenshot lo")))
        add(InstantCommandDef("global_split_screen", "Split screen", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("split screen", "multi window", "do screen", "aadhi screen")))
        add(InstantCommandDef("global_dismiss_notifications", "Dismiss notifications", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("dismiss notifications", "close notifications", "hide notifications", "notification band", "shade band")))
        add(InstantCommandDef("global_all_apps", "All apps drawer", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("all apps", "app drawer", "sabhi apps", "saare apps")))
        add(InstantCommandDef("global_scroll_top", "Scroll to top", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("scroll to top", "go to top", "top par jao", "upar tak", "sabse upar")))
        add(InstantCommandDef("global_scroll_down", "Scroll down", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("scroll down", "page down", "neeche scroll", "neeche jao")))
        add(InstantCommandDef("global_scroll_up", "Scroll up", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("scroll up", "page up", "upar scroll", "upar jao")))
        add(InstantCommandDef("global_accessibility_menu", "Accessibility menu", InstantCommandGroup.ACCESSIBILITY_GLOBAL, listOf("accessibility menu", "accessibility button", "sahayata menu")))

        // ============================================================
        // Group 2: Torch, volume and sound (EXACTLY 17)
        // ============================================================
        add(InstantCommandDef("torch_on", "Torch on", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("torch on", "flashlight on", "turn on torch", "turn on flashlight", "light jalao", "torch jalao", "flash jalao")))
        add(InstantCommandDef("torch_off", "Torch off", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("torch off", "flashlight off", "turn off torch", "turn off flashlight", "light band", "torch band", "flash band")))
        add(InstantCommandDef("torch_toggle", "Torch toggle", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("torch toggle", "toggle torch", "toggle flashlight", "torch", "flashlight", "batti")))
        add(InstantCommandDef("vol_up", "Volume up", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("volume up", "increase volume", "louder", "awaz badhao", "sound badhao", "volume badhao")))
        add(InstantCommandDef("vol_down", "Volume down", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("volume down", "decrease volume", "quieter", "awaz kam", "sound kam", "volume kam")))
        add(InstantCommandDef("vol_set_percent", "Set volume to percent", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("set volume to", "volume to", "volume set", "awaz set", "volume"), InstantValueType.PERCENT))
        add(InstantCommandDef("vol_max", "Volume max", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("volume max", "max volume", "full volume", "awaz full", "volume full")))
        add(InstantCommandDef("vol_min", "Volume min", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("volume min", "min volume", "minimum volume", "lowest volume", "sabse kam awaz")))
        add(InstantCommandDef("media_mute", "Mute media", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("mute media", "mute volume", "mute sound", "mute", "awaz band", "chup")))
        add(InstantCommandDef("media_unmute", "Unmute media", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("unmute media", "unmute volume", "unmute sound", "unmute", "awaz chalu")))
        add(InstantCommandDef("ring_vol_up", "Ring volume up", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("ring volume up", "ringer volume up", "ringtone louder", "ring badhao")))
        add(InstantCommandDef("ring_vol_down", "Ring volume down", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("ring volume down", "ringer volume down", "ringtone quieter", "ring kam")))
        add(InstantCommandDef("alarm_vol_up", "Alarm volume up", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("alarm volume up", "increase alarm volume", "alarm awaz badhao")))
        add(InstantCommandDef("alarm_vol_down", "Alarm volume down", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("alarm volume down", "decrease alarm volume", "alarm awaz kam")))
        add(InstantCommandDef("ringer_normal", "Ringer normal", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("ringer normal", "normal mode", "sound mode", "ring mode", "awaz mode")))
        add(InstantCommandDef("ringer_vibrate", "Ringer vibrate", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("ringer vibrate", "vibrate mode", "vibrate", "vibration mode", "kampan mode")))
        add(InstantCommandDef("ringer_silent", "Ringer silent", InstantCommandGroup.TORCH_VOLUME_SOUND, listOf("ringer silent", "silent mode", "phone silent", "silent", "shant mode")))

        // ============================================================
        // Group 3: Screen and display (EXACTLY 13)
        // ============================================================
        add(InstantCommandDef("brightness_up", "Brightness up", InstantCommandGroup.SCREEN_DISPLAY, listOf("brightness up", "increase brightness", "brighter", "roshni badhao", "brightness badhao")))
        add(InstantCommandDef("brightness_down", "Brightness down", InstantCommandGroup.SCREEN_DISPLAY, listOf("brightness down", "decrease brightness", "dimmer", "roshni kam", "brightness kam")))
        add(InstantCommandDef("brightness_set_percent", "Set brightness to percent", InstantCommandGroup.SCREEN_DISPLAY, listOf("set brightness to", "brightness to", "brightness set", "roshni set", "brightness"), InstantValueType.PERCENT))
        add(InstantCommandDef("brightness_max", "Brightness max", InstantCommandGroup.SCREEN_DISPLAY, listOf("brightness max", "max brightness", "full brightness", "roshni full", "brightness full")))
        add(InstantCommandDef("brightness_min", "Brightness min", InstantCommandGroup.SCREEN_DISPLAY, listOf("brightness min", "min brightness", "lowest brightness", "sabse kam roshni")))
        add(InstantCommandDef("auto_brightness_on", "Auto brightness on", InstantCommandGroup.SCREEN_DISPLAY, listOf("auto brightness on", "adaptive brightness on", "auto roshni on")))
        add(InstantCommandDef("auto_brightness_off", "Auto brightness off", InstantCommandGroup.SCREEN_DISPLAY, listOf("auto brightness off", "adaptive brightness off", "auto roshni off")))
        add(InstantCommandDef("auto_rotate_on", "Auto rotate on", InstantCommandGroup.SCREEN_DISPLAY, listOf("auto rotate on", "rotation on", "screen rotate on", "ghumao on")))
        add(InstantCommandDef("auto_rotate_off", "Auto rotate off", InstantCommandGroup.SCREEN_DISPLAY, listOf("auto rotate off", "rotation off", "screen rotate off", "lock rotation", "portrait lock")))
        add(InstantCommandDef("keep_screen_awake", "Keep screen awake", InstantCommandGroup.SCREEN_DISPLAY, listOf("keep screen awake", "stay awake", "screen awake", "screen jaagi rakho")))
        add(InstantCommandDef("screen_timeout_short", "Screen timeout short", InstantCommandGroup.SCREEN_DISPLAY, listOf("screen timeout short", "short screen timeout", "timeout 30 seconds", "timeout kam")))
        add(InstantCommandDef("screen_timeout_long", "Screen timeout long", InstantCommandGroup.SCREEN_DISPLAY, listOf("screen timeout long", "long screen timeout", "timeout 5 minutes", "timeout zyada")))
        add(InstantCommandDef("open_dark_mode_display", "Open display settings for dark mode", InstantCommandGroup.SCREEN_DISPLAY, listOf("display settings dark mode", "dark mode settings", "theme settings", "night mode settings")))

        // ============================================================
        // Group 4: Media keys (EXACTLY 8)
        // ============================================================
        add(InstantCommandDef("media_play", "Play media", InstantCommandGroup.MEDIA_KEYS, listOf("play music", "play song", "resume music", "gaana chalao", "play")))
        add(InstantCommandDef("media_pause", "Pause media", InstantCommandGroup.MEDIA_KEYS, listOf("pause music", "pause song", "gaana roko", "pause")))
        add(InstantCommandDef("media_play_pause", "Play or pause", InstantCommandGroup.MEDIA_KEYS, listOf("play pause", "play or pause", "toggle music", "music toggle")))
        add(InstantCommandDef("media_next", "Next track", InstantCommandGroup.MEDIA_KEYS, listOf("next track", "next song", "skip song", "agla gaana", "next")))
        add(InstantCommandDef("media_prev", "Previous track", InstantCommandGroup.MEDIA_KEYS, listOf("previous track", "previous song", "last song", "pichla gaana", "previous")))
        add(InstantCommandDef("media_stop", "Stop media", InstantCommandGroup.MEDIA_KEYS, listOf("stop music", "stop song", "stop media", "gaana band")))
        add(InstantCommandDef("media_ff", "Fast forward", InstantCommandGroup.MEDIA_KEYS, listOf("fast forward", "forward media", "aage badhao", "skip forward")))
        add(InstantCommandDef("media_rw", "Rewind", InstantCommandGroup.MEDIA_KEYS, listOf("rewind", "rewind media", "peeche badhao", "skip back")))

        // ============================================================
        // Group 5: Open built-in apps (EXACTLY 21)
        // ============================================================
        add(InstantCommandDef("app_camera", "Open camera", InstantCommandGroup.OPEN_APPS, listOf("open camera", "camera", "cam kholo", "camera kholo")))
        add(InstantCommandDef("app_camera_selfie", "Open camera selfie mode", InstantCommandGroup.OPEN_APPS, listOf("selfie camera", "front camera", "open selfie", "selfie mode", "selfie kholo", "selfie")))
        add(InstantCommandDef("app_camera_video", "Open camera video mode", InstantCommandGroup.OPEN_APPS, listOf("video camera", "video mode", "record video", "video record", "video kholo")))
        add(InstantCommandDef("app_clock", "Open clock", InstantCommandGroup.OPEN_APPS, listOf("open clock", "clock", "ghadi kholo", "ghadi")))
        add(InstantCommandDef("app_calculator", "Open calculator", InstantCommandGroup.OPEN_APPS, listOf("open calculator", "calculator", "calc", "hisab kholo")))
        add(InstantCommandDef("app_calendar", "Open calendar", InstantCommandGroup.OPEN_APPS, listOf("open calendar", "calendar", "tarikh kholo")))
        add(InstantCommandDef("app_contacts", "Open contacts", InstantCommandGroup.OPEN_APPS, listOf("open contacts", "contacts", "number book", "contacts kholo")))
        add(InstantCommandDef("app_dialer", "Open dialer", InstantCommandGroup.OPEN_APPS, listOf("open dialer", "dialer", "open phone", "phone app", "call app", "dialpad")))
        add(InstantCommandDef("app_messages", "Open messages", InstantCommandGroup.OPEN_APPS, listOf("open messages", "messages", "sms app", "sandesh app", "messages kholo")))
        add(InstantCommandDef("app_gallery", "Open gallery", InstantCommandGroup.OPEN_APPS, listOf("open gallery", "gallery", "photos", "tasveeren", "gallery kholo")))
        add(InstantCommandDef("app_files", "Open files", InstantCommandGroup.OPEN_APPS, listOf("open files", "files", "file manager", "my files", "files kholo")))
        add(InstantCommandDef("app_settings", "Open settings", InstantCommandGroup.OPEN_APPS, listOf("open settings", "settings", "phone settings", "settings kholo")))
        add(InstantCommandDef("app_play_store", "Open Play Store", InstantCommandGroup.OPEN_APPS, listOf("open play store", "play store", "app store", "playstore")))
        add(InstantCommandDef("app_browser", "Open browser", InstantCommandGroup.OPEN_APPS, listOf("open browser", "browser", "open chrome", "internet browser", "browser kholo")))
        add(InstantCommandDef("app_maps", "Open maps", InstantCommandGroup.OPEN_APPS, listOf("open maps", "maps", "google maps", "naksha kholo")))
        add(InstantCommandDef("app_email", "Open email", InstantCommandGroup.OPEN_APPS, listOf("open email", "email", "open gmail", "mail app", "email kholo")))
        add(InstantCommandDef("app_music", "Open music", InstantCommandGroup.OPEN_APPS, listOf("open music", "music app", "music player", "gaana app")))
        add(InstantCommandDef("app_voice_recorder", "Open voice recorder", InstantCommandGroup.OPEN_APPS, listOf("voice recorder", "open recorder", "sound recorder", "audio recorder")))
        add(InstantCommandDef("app_notes", "Open notes", InstantCommandGroup.OPEN_APPS, listOf("open notes", "notes", "notes app", "keep notes")))
        add(InstantCommandDef("app_weather", "Open weather", InstantCommandGroup.OPEN_APPS, listOf("open weather", "weather", "mausam", "weather app")))
        add(InstantCommandDef("app_open_by_name", "Open any app by name", InstantCommandGroup.OPEN_APPS, listOf("open app", "launch app", "open", "launch", "kholo"), InstantValueType.TEXT))

        // ============================================================
        // Group 6: Settings screens and panels (EXACTLY 32)
        // ============================================================
        add(InstantCommandDef("panel_wifi", "Wi-Fi panel", InstantCommandGroup.SETTINGS_PANELS, listOf("wifi panel", "wifi settings", "open wifi", "wi-fi panel", "wi-fi settings")))
        add(InstantCommandDef("set_bluetooth", "Bluetooth settings", InstantCommandGroup.SETTINGS_PANELS, listOf("bluetooth settings", "open bluetooth settings", "bt settings")))
        add(InstantCommandDef("panel_mobile_data", "Mobile data panel", InstantCommandGroup.SETTINGS_PANELS, listOf("mobile data panel", "data settings", "mobile network settings", "cellular settings")))
        add(InstantCommandDef("set_airplane", "Airplane mode settings", InstantCommandGroup.SETTINGS_PANELS, listOf("airplane mode settings", "flight mode settings", "aeroplane settings")))
        add(InstantCommandDef("set_hotspot", "Hotspot settings", InstantCommandGroup.SETTINGS_PANELS, listOf("hotspot settings", "tethering settings", "open hotspot settings")))
        add(InstantCommandDef("set_location", "Location settings", InstantCommandGroup.SETTINGS_PANELS, listOf("location settings", "gps settings", "open location settings")))
        add(InstantCommandDef("set_nfc", "NFC settings", InstantCommandGroup.SETTINGS_PANELS, listOf("nfc settings", "open nfc settings")))
        add(InstantCommandDef("set_battery_saver", "Battery saver settings", InstantCommandGroup.SETTINGS_PANELS, listOf("battery saver settings", "power saver settings")))
        add(InstantCommandDef("set_dnd", "Do not disturb settings", InstantCommandGroup.SETTINGS_PANELS, listOf("do not disturb settings", "dnd settings", "zen mode settings")))
        add(InstantCommandDef("set_display", "Display settings", InstantCommandGroup.SETTINGS_PANELS, listOf("display settings", "screen settings", "open display settings")))
        add(InstantCommandDef("set_sound", "Sound settings", InstantCommandGroup.SETTINGS_PANELS, listOf("sound settings", "audio settings", "volume settings", "awaz settings")))
        add(InstantCommandDef("set_apps", "Apps settings", InstantCommandGroup.SETTINGS_PANELS, listOf("apps settings", "app settings", "manage apps", "installed apps")))
        add(InstantCommandDef("set_storage", "Storage settings", InstantCommandGroup.SETTINGS_PANELS, listOf("storage settings", "internal storage", "memory storage")))
        add(InstantCommandDef("set_battery", "Battery settings", InstantCommandGroup.SETTINGS_PANELS, listOf("battery settings", "battery info", "power settings")))
        add(InstantCommandDef("set_accessibility", "Accessibility settings", InstantCommandGroup.SETTINGS_PANELS, listOf("accessibility settings", "open accessibility settings")))
        add(InstantCommandDef("set_date_time", "Date and time settings", InstantCommandGroup.SETTINGS_PANELS, listOf("date and time settings", "date settings", "time settings", "samay settings")))
        add(InstantCommandDef("set_language", "Language settings", InstantCommandGroup.SETTINGS_PANELS, listOf("language settings", "bhasha settings", "locale settings")))
        add(InstantCommandDef("set_vpn", "VPN settings", InstantCommandGroup.SETTINGS_PANELS, listOf("vpn settings", "open vpn settings")))
        add(InstantCommandDef("set_cast", "Cast settings", InstantCommandGroup.SETTINGS_PANELS, listOf("cast settings", "screen cast", "chromecast settings")))
        add(InstantCommandDef("set_developer", "Developer options", InstantCommandGroup.SETTINGS_PANELS, listOf("developer options", "developer settings", "dev options")))
        add(InstantCommandDef("set_notifications", "Notification settings", InstantCommandGroup.SETTINGS_PANELS, listOf("notification settings", "notifications settings", "alert settings")))
        add(InstantCommandDef("set_security", "Security settings", InstantCommandGroup.SETTINGS_PANELS, listOf("security settings", "lock screen settings", "suraksha settings")))
        add(InstantCommandDef("set_privacy", "Privacy settings", InstantCommandGroup.SETTINGS_PANELS, listOf("privacy settings", "gopniyata settings")))
        add(InstantCommandDef("set_default_apps", "Default apps settings", InstantCommandGroup.SETTINGS_PANELS, listOf("default apps settings", "default apps", "manage default apps")))
        add(InstantCommandDef("set_wallpaper", "Wallpaper settings", InstantCommandGroup.SETTINGS_PANELS, listOf("wallpaper settings", "change wallpaper", "open wallpaper")))
        add(InstantCommandDef("set_about_phone", "About phone", InstantCommandGroup.SETTINGS_PANELS, listOf("about phone", "device info", "phone info", "phone ke baare")))
        add(InstantCommandDef("set_software_update", "Software update", InstantCommandGroup.SETTINGS_PANELS, listOf("software update", "system update", "check update", "android update")))
        add(InstantCommandDef("set_print", "Print settings", InstantCommandGroup.SETTINGS_PANELS, listOf("print settings", "printer settings", "open print settings")))
        add(InstantCommandDef("set_sync", "Sync settings", InstantCommandGroup.SETTINGS_PANELS, listOf("sync settings", "account sync", "accounts settings")))
        add(InstantCommandDef("panel_internet", "Internet panel", InstantCommandGroup.SETTINGS_PANELS, listOf("internet panel", "network panel", "open internet panel")))
        add(InstantCommandDef("panel_volume", "Volume panel", InstantCommandGroup.SETTINGS_PANELS, listOf("volume panel", "sound panel", "open volume panel")))
        add(InstantCommandDef("panel_nfc", "NFC panel", InstantCommandGroup.SETTINGS_PANELS, listOf("nfc panel", "open nfc panel")))

        // ============================================================
        // Group 7: Toggles via opening panel + accessibility tap (EXACTLY 20)
        // ============================================================
        add(InstantCommandDef("toggle_wifi_on", "Wi-Fi on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("wifi on", "turn on wifi", "enable wifi", "wifi chalu", "wi-fi on")))
        add(InstantCommandDef("toggle_wifi_off", "Wi-Fi off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("wifi off", "turn off wifi", "disable wifi", "wifi band", "wi-fi off")))
        add(InstantCommandDef("toggle_bt_on", "Bluetooth on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("bluetooth on", "turn on bluetooth", "enable bluetooth", "bluetooth chalu")))
        add(InstantCommandDef("toggle_bt_off", "Bluetooth off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("bluetooth off", "turn off bluetooth", "disable bluetooth", "bluetooth band")))
        add(InstantCommandDef("toggle_data_on", "Mobile data on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("mobile data on", "data on", "turn on data", "net chalu", "internet on")))
        add(InstantCommandDef("toggle_data_off", "Mobile data off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("mobile data off", "data off", "turn off data", "net band", "internet off")))
        add(InstantCommandDef("toggle_airplane_on", "Airplane mode on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("airplane mode on", "flight mode on", "turn on airplane mode", "flight mode chalu")))
        add(InstantCommandDef("toggle_airplane_off", "Airplane mode off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("airplane mode off", "flight mode off", "turn off airplane mode", "flight mode band")))
        add(InstantCommandDef("toggle_hotspot_on", "Hotspot on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("hotspot on", "turn on hotspot", "enable hotspot", "hotspot chalu")))
        add(InstantCommandDef("toggle_hotspot_off", "Hotspot off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("hotspot off", "turn off hotspot", "disable hotspot", "hotspot band")))
        add(InstantCommandDef("toggle_location_on", "Location on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("location on", "gps on", "turn on location", "location chalu")))
        add(InstantCommandDef("toggle_location_off", "Location off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("location off", "gps off", "turn off location", "location band")))
        add(InstantCommandDef("toggle_nfc_on", "NFC on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("nfc on", "turn on nfc", "enable nfc", "nfc chalu")))
        add(InstantCommandDef("toggle_nfc_off", "NFC off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("nfc off", "turn off nfc", "disable nfc", "nfc band")))
        add(InstantCommandDef("toggle_dnd_on", "Do not disturb on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("do not disturb on", "dnd on", "turn on dnd", "dnd chalu")))
        add(InstantCommandDef("toggle_dnd_off", "Do not disturb off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("do not disturb off", "dnd off", "turn off dnd", "dnd band")))
        add(InstantCommandDef("toggle_battery_saver_on", "Battery saver on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("battery saver on", "power saver on", "turn on battery saver")))
        add(InstantCommandDef("toggle_battery_saver_off", "Battery saver off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("battery saver off", "power saver off", "turn off battery saver")))
        add(InstantCommandDef("toggle_dark_mode_on", "Dark mode on", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("dark mode on", "night mode on", "turn on dark mode", "dark theme on")))
        add(InstantCommandDef("toggle_dark_mode_off", "Dark mode off", InstantCommandGroup.TOGGLES_VIA_PANEL, listOf("dark mode off", "light mode on", "turn off dark mode", "dark theme off")))

        // ============================================================
        // Group 8: Utility (EXACTLY 17)
        // ============================================================
        add(InstantCommandDef("util_time", "What time is it", InstantCommandGroup.UTILITY, listOf("what time is it", "current time", "tell time", "kitna baja", "time kya hua", "samay kya hai")))
        add(InstantCommandDef("util_date", "What is the date", InstantCommandGroup.UTILITY, listOf("what is the date", "today date", "aaj ki tarikh", "date kya hai", "current date")))
        add(InstantCommandDef("util_battery", "Battery percentage", InstantCommandGroup.UTILITY, listOf("battery percentage", "battery level", "how much battery", "battery kitni hai", "battery status")))
        add(InstantCommandDef("util_timer", "Set a timer", InstantCommandGroup.UTILITY, listOf("set a timer for", "set timer for", "set timer", "start timer", "timer lagao"), InstantValueType.NUMBER))
        add(InstantCommandDef("util_alarm", "Set an alarm", InstantCommandGroup.UTILITY, listOf("set an alarm for", "set alarm for", "set alarm", "alarm lagao"), InstantValueType.TEXT))
        add(InstantCommandDef("util_stopwatch", "Start a stopwatch", InstantCommandGroup.UTILITY, listOf("start stopwatch", "start a stopwatch", "open stopwatch", "stopwatch chalu")))
        add(InstantCommandDef("util_web_search", "Web search", InstantCommandGroup.UTILITY, listOf("search web for", "google search", "search for", "google karo", "web search"), InstantValueType.TEXT))
        add(InstantCommandDef("util_map_search", "Map search", InstantCommandGroup.UTILITY, listOf("search map for", "find on map", "navigate to", "directions to", "map search"), InstantValueType.TEXT))
        add(InstantCommandDef("util_call_contact", "Call a contact", InstantCommandGroup.UTILITY, listOf("call contact", "call", "dial", "phone lagao", "call karo"), InstantValueType.TEXT, requiresConfirmation = true))
        add(InstantCommandDef("util_message_contact", "Message a contact", InstantCommandGroup.UTILITY, listOf("message contact", "send message to", "text message", "sms", "sandesh bhejo"), InstantValueType.TEXT, requiresConfirmation = true))
        add(InstantCommandDef("util_stop_agent", "Stop the agent", InstantCommandGroup.UTILITY, listOf("stop agent", "stop the agent", "agent stop", "stop all", "ruko", "band karo")))
        add(InstantCommandDef("util_pause_agent", "Pause the agent", InstantCommandGroup.UTILITY, listOf("pause agent", "pause the agent", "agent pause", "pause")))
        add(InstantCommandDef("util_resume_agent", "Resume the agent", InstantCommandGroup.UTILITY, listOf("resume agent", "resume the agent", "agent resume", "continue", "aage chalo")))
        add(InstantCommandDef("util_mute_assistant", "Mute the assistant", InstantCommandGroup.UTILITY, listOf("mute assistant", "mute the assistant", "be quiet", "chup raho")))
        add(InstantCommandDef("util_unmute_assistant", "Unmute the assistant", InstantCommandGroup.UTILITY, listOf("unmute assistant", "unmute the assistant", "speak again", "bolna shuru")))
        add(InstantCommandDef("browser_hide", "Hide in-app browser", InstantCommandGroup.UTILITY, listOf("hide browser", "browser hide", "browser chhupao", "browser band karo", "browser hatao", "close browser")))

        // ============================================================
        // Group 9: Agent commands (EXACTLY 5)
        // ============================================================
        add(InstantCommandDef("agent_save_screenshot", "Take full-size screenshot and save to Downloads", InstantCommandGroup.AGENT_COMMANDS, listOf("save screenshot to downloads", "full size screenshot", "full screenshot", "save screenshot")))
        add(InstantCommandDef("agent_read_screen", "Read the screen aloud", InstantCommandGroup.AGENT_COMMANDS, listOf("read the screen aloud", "read screen aloud", "read screen", "screen padho")))
        add(InstantCommandDef("agent_summarise_screen", "Summarise the screen", InstantCommandGroup.AGENT_COMMANDS, listOf("summarise the screen", "summarize the screen", "summarise screen", "summarize screen", "screen summary")))
        add(InstantCommandDef("agent_repeat_last", "Repeat the last answer", InstantCommandGroup.AGENT_COMMANDS, listOf("repeat the last answer", "repeat last answer", "repeat that", "phir se bolo")))
        add(InstantCommandDef("agent_edit_screenshot", "Edit screenshot with Nano Banana and save to Downloads", InstantCommandGroup.AGENT_COMMANDS, listOf("edit screenshot", "nano banana", "edit screen with image model", "screenshot edit")))
    }

    val totalCount: Int get() = allCommands.size

    fun countByGroup(): Map<InstantCommandGroup, Int> =
        InstantCommandGroup.entries.associateWith { g -> allCommands.count { it.group == g } }

    fun normalize(raw: String): String {
        val cleaned = raw.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}%\\s\\-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val tokens = cleaned.split(" ").filter { it.isNotBlank() && it !in fillerWords }
        return if (tokens.isNotEmpty()) tokens.joinToString(" ") else cleaned
    }

    fun match(
        rawCommand: String,
        disabledIds: Set<String> = emptySet(),
        customPhrases: Map<String, String> = emptyMap()
    ): InstantCommandMatch? {
        val rawLower = rawCommand.lowercase().trim()
        if (rawLower.isBlank()) return null
        val normInput = normalize(rawLower)
        if (normInput.isBlank()) return null

        val active = allCommands.filter { it.id !in disabledIds }

        fun allTriggersFor(def: InstantCommandDef): List<String> {
            val extra = customPhrases[def.id]
                ?.split(",")
                ?.map { it.trim().lowercase() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            return (extra + def.triggers).distinct()
        }

        // 1. Exact match (raw normalized or filler-stripped)
        val exactMatches = mutableListOf<InstantCommandMatch>()
        for (def in active) {
            for (trigger in allTriggersFor(def)) {
                val trigNorm = normalize(trigger)
                if (trigNorm.isBlank()) continue
                if (rawLower == trigger.lowercase() || normInput == trigNorm) {
                    exactMatches.add(InstantCommandMatch(def, trigger, extractValue(rawLower, trigger, def.valueType), "exact"))
                }
            }
        }
        if (exactMatches.isNotEmpty()) {
            return exactMatches.maxByOrNull { it.matchedTrigger.length }
        }

        // 2. Contains / prefix match (prefer longer trigger; avoid matching generic "open" over specific apps)
        val containsMatches = mutableListOf<Pair<InstantCommandMatch, Int>>()
        for (def in active) {
            for (trigger in allTriggersFor(def)) {
                val tLow = trigger.lowercase()
                val tNorm = normalize(tLow)
                if (tNorm.length < 3 && def.valueType == InstantValueType.NONE) continue
                val matchesPrefix = rawLower.startsWith("$tLow ") || normInput.startsWith("$tNorm ")
                val matchesContains = rawLower.contains(Regex("\\b${Regex.escape(tLow)}\\b")) ||
                    (tNorm.length >= 4 && normInput.contains(Regex("\\b${Regex.escape(tNorm)}\\b")))
                if (matchesPrefix || matchesContains) {
                    // Reject vague multi-word AI requests for parameterless commands
                    val wordDelta = normInput.split(" ").size - tNorm.split(" ").size
                    if (def.valueType == InstantValueType.NONE && wordDelta > 3) continue
                    val value = extractValue(rawLower, tLow, def.valueType)
                    if (def.valueType != InstantValueType.NONE && def.id == "app_open_by_name" && value.isNullOrBlank()) {
                        continue
                    }
                    // For volume/brightness percent commands, require an actual digit so "volume up" stays vol_up
                    if ((def.id == "vol_set_percent" || def.id == "brightness_set_percent") && value.isNullOrBlank()) {
                        continue
                    }
                    val score = tNorm.length * 10 + if (matchesPrefix) 5 else 0
                    containsMatches.add(InstantCommandMatch(def, trigger, value, "contains") to score)
                }
            }
        }
        if (containsMatches.isNotEmpty()) {
            return containsMatches.maxByOrNull { it.second }?.first
        }

        // 3. Conservative fuzzy match (only for short commands, similarity >= 0.80)
        if (normInput.split(" ").size <= 4) {
            var best: Pair<InstantCommandMatch, Double>? = null
            for (def in active) {
                if (def.valueType != InstantValueType.NONE) continue
                for (trigger in allTriggersFor(def)) {
                    val tNorm = normalize(trigger)
                    if (tNorm.length < 4) continue
                    val sim = similarity(normInput, tNorm)
                    if (sim >= 0.80 && (best == null || sim > best.second || (sim == best.second && tNorm.length > best.first.matchedTrigger.length))) {
                        best = InstantCommandMatch(def, trigger, null, "fuzzy") to sim
                    }
                }
            }
            if (best != null) return best.first
        }

        return null
    }

    private fun extractValue(rawLower: String, triggerLower: String, valueType: InstantValueType): String? {
        return when (valueType) {
            InstantValueType.NONE -> null
            InstantValueType.PERCENT -> {
                Regex("(\\d{1,3})\\s*%?").find(rawLower)?.groupValues?.getOrNull(1)
                    ?.toIntOrNull()?.coerceIn(0, 100)?.toString()
            }
            InstantValueType.NUMBER -> {
                Regex("(\\d{1,4})").find(rawLower)?.groupValues?.getOrNull(1)
            }
            InstantValueType.TEXT -> {
                val after = rawLower.substringAfter(triggerLower, "").trim()
                val cleaned = after
                    .replace(Regex("\\b(please|karo|kardo|kar do|na|zara|app)\\b"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                cleaned.takeIf { it.isNotBlank() }
            }
        }
    }

    private fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, b.length + 1)
        }
        return (1.0 - prev[b.length].toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    @Volatile
    private var torchEnabled: Boolean = false

    suspend fun execute(
        context: Context,
        match: InstantCommandMatch,
        callbacks: InstantCommandCallbacks = InstantCommandCallbacks()
    ): InstantCommandResult {
        val acc = VayuAccessibilityService.instance
        val id = match.def.id
        val value = match.extractedValue

        // SafetyPolicy check: block on protected screens except safe escape/stop commands
        val safeOnBlocked = setOf(
            "global_back", "global_home", "global_recents",
            "util_stop_agent", "util_pause_agent", "util_mute_assistant"
        )
        if (acc?.isForegroundPackageBlocked() == true && id !in safeOnBlocked) {
            return InstantCommandResult(
                handled = true,
                ok = false,
                message = "Blocked for safety on protected app screen",
                commandId = id
            )
        }

        // Confirmation for calls & messages
        if (match.def.requiresConfirmation) {
            val targetLabel = value?.let { PiiSanitizer.sanitize(it) } ?: match.def.title
            val approved = callbacks.requestConfirmation(
                "Confirm ${match.def.title}",
                "${match.def.title}: $targetLabel?"
            )
            if (!approved) {
                return InstantCommandResult(true, false, "Cancelled by user", id)
            }
        }

        return runCatching {
            when (id) {
                // Group 1: Accessibility global actions (15)
                "global_back" -> globalRes(acc, "back", "Went back", id)
                "global_home" -> globalRes(acc, "home", "Went home", id)
                "global_recents" -> globalRes(acc, "recents", "Opened recents", id)
                "global_notifications" -> globalRes(acc, "notifications", "Opened notifications", id)
                "global_quick_settings" -> globalRes(acc, "quick_settings", "Opened quick settings", id)
                "global_power_menu" -> globalRes(acc, "power_menu", "Opened power menu", id)
                "global_lock_screen" -> globalRes(acc, "lock_screen", "Locked screen", id)
                "global_screenshot" -> globalRes(acc, "screenshot", "Took screenshot", id)
                "global_split_screen" -> globalRes(acc, "split_screen", "Toggled split screen", id)
                "global_dismiss_notifications" -> globalRes(acc, "dismiss_notifications", "Dismissed notifications", id)
                "global_all_apps" -> globalRes(acc, "all_apps", "Opened all apps", id)
                "global_scroll_top" -> boolRes(acc?.scrollToTop() == true, "Scrolled to top", "Accessibility needed to scroll", id)
                "global_scroll_down" -> boolRes(acc?.scrollDirection("down") == true, "Scrolled down", "Accessibility needed to scroll", id)
                "global_scroll_up" -> boolRes(acc?.scrollDirection("up") == true, "Scrolled up", "Accessibility needed to scroll", id)
                "global_accessibility_menu" -> globalRes(acc, "accessibility_menu", "Opened accessibility menu", id)

                // Group 2: Torch, volume and sound (17)
                "torch_on" -> setTorch(context, true, id)
                "torch_off" -> setTorch(context, false, id)
                "torch_toggle" -> setTorch(context, !torchEnabled, id)
                "vol_up" -> adjustStream(context, AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, "Volume up", id)
                "vol_down" -> adjustStream(context, AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, "Volume down", id)
                "vol_set_percent" -> setStreamPercent(context, AudioManager.STREAM_MUSIC, value?.toIntOrNull() ?: 50, "Media volume", id)
                "vol_max" -> setStreamPercent(context, AudioManager.STREAM_MUSIC, 100, "Media volume", id)
                "vol_min" -> setStreamPercent(context, AudioManager.STREAM_MUSIC, 0, "Media volume", id)
                "media_mute" -> setStreamMute(context, AudioManager.STREAM_MUSIC, true, id)
                "media_unmute" -> setStreamMute(context, AudioManager.STREAM_MUSIC, false, id)
                "ring_vol_up" -> adjustStream(context, AudioManager.STREAM_RING, AudioManager.ADJUST_RAISE, "Ring volume up", id)
                "ring_vol_down" -> adjustStream(context, AudioManager.STREAM_RING, AudioManager.ADJUST_LOWER, "Ring volume down", id)
                "alarm_vol_up" -> adjustStream(context, AudioManager.STREAM_ALARM, AudioManager.ADJUST_RAISE, "Alarm volume up", id)
                "alarm_vol_down" -> adjustStream(context, AudioManager.STREAM_ALARM, AudioManager.ADJUST_LOWER, "Alarm volume down", id)
                "ringer_normal" -> setRingerMode(context, AudioManager.RINGER_MODE_NORMAL, "Ringer normal", id)
                "ringer_vibrate" -> setRingerMode(context, AudioManager.RINGER_MODE_VIBRATE, "Ringer vibrate", id)
                "ringer_silent" -> setRingerMode(context, AudioManager.RINGER_MODE_SILENT, "Ringer silent", id)

                // Group 3: Screen and display (13)
                "brightness_up" -> adjustBrightness(context, +35, id)
                "brightness_down" -> adjustBrightness(context, -35, id)
                "brightness_set_percent" -> setBrightnessPercent(context, value?.toIntOrNull() ?: 50, id)
                "brightness_max" -> setBrightnessPercent(context, 100, id)
                "brightness_min" -> setBrightnessPercent(context, 5, id)
                "auto_brightness_on" -> putSystemInt(context, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC, "Auto brightness ON", id)
                "auto_brightness_off" -> putSystemInt(context, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, "Auto brightness OFF", id)
                "auto_rotate_on" -> putSystemInt(context, Settings.System.ACCELEROMETER_ROTATION, 1, "Auto rotate ON", id)
                "auto_rotate_off" -> putSystemInt(context, Settings.System.ACCELEROMETER_ROTATION, 0, "Auto rotate OFF", id)
                "keep_screen_awake" -> putSystemInt(context, Settings.System.SCREEN_OFF_TIMEOUT, 30 * 60 * 1000, "Screen timeout set to 30 min", id)
                "screen_timeout_short" -> putSystemInt(context, Settings.System.SCREEN_OFF_TIMEOUT, 30 * 1000, "Screen timeout set to 30s", id)
                "screen_timeout_long" -> putSystemInt(context, Settings.System.SCREEN_OFF_TIMEOUT, 5 * 60 * 1000, "Screen timeout set to 5 min", id)
                "open_dark_mode_display" -> launchIntent(context, Intent(Settings.ACTION_DISPLAY_SETTINGS), "Opened display settings for dark mode", id)

                // Group 4: Media keys (8)
                "media_play" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY, "Media play", id)
                "media_pause" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_PAUSE, "Media pause", id)
                "media_play_pause" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Toggled play/pause", id)
                "media_next" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT, "Next track", id)
                "media_prev" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous track", id)
                "media_stop" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_STOP, "Media stopped", id)
                "media_ff" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, "Fast forwarded", id)
                "media_rw" -> sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_REWIND, "Rewound", id)

                // Group 5: Open built-in apps (21)
                "app_camera" -> launchIntent(context, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Opened camera", id)
                "app_camera_selfie" -> launchIntent(
                    context,
                    Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).putExtra("android.intent.extras.CAMERA_FACING", 1),
                    "Opened camera (selfie mode)", id
                )
                "app_camera_video" -> launchIntent(context, Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA), "Opened camera (video mode)", id)
                "app_clock" -> launchIntent(context, Intent(AlarmClock.ACTION_SHOW_ALARMS), "Opened clock", id)
                "app_calculator" -> launchCategoryOrName(context, Intent.CATEGORY_APP_CALCULATOR, "Calculator", id)
                "app_calendar" -> launchCategoryOrName(context, Intent.CATEGORY_APP_CALENDAR, "Calendar", id)
                "app_contacts" -> launchCategoryOrName(context, Intent.CATEGORY_APP_CONTACTS, "Contacts", id)
                "app_dialer" -> launchIntent(context, Intent(Intent.ACTION_DIAL), "Opened dialer", id)
                "app_messages" -> launchCategoryOrName(context, Intent.CATEGORY_APP_MESSAGING, "Messages", id)
                "app_gallery" -> launchCategoryOrName(context, Intent.CATEGORY_APP_GALLERY, "Gallery", id)
                "app_files" -> launchCategoryOrName(context, Intent.CATEGORY_APP_FILES, "Files", id)
                "app_settings" -> launchIntent(context, Intent(Settings.ACTION_SETTINGS), "Opened settings", id)
                "app_play_store" -> launchIntent(context, Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=")), "Opened Play Store", id, fallbackApp = "Play Store")
                "app_browser" -> launchCategoryOrName(context, Intent.CATEGORY_APP_BROWSER, "Chrome", id)
                "app_maps" -> launchCategoryOrName(context, Intent.CATEGORY_APP_MAPS, "Maps", id)
                "app_email" -> launchCategoryOrName(context, Intent.CATEGORY_APP_EMAIL, "Gmail", id)
                "app_music" -> launchCategoryOrName(context, Intent.CATEGORY_APP_MUSIC, "Music", id)
                "app_voice_recorder" -> launchByName(context, "Recorder", id)
                "app_notes" -> launchByName(context, "Notes", id)
                "app_weather" -> launchByName(context, "Weather", id)
                "app_open_by_name" -> launchByName(context, value.orEmpty(), id)

                // Group 6: Settings screens and panels (32)
                "panel_wifi" -> launchPanel(context, Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS, "Opened Wi-Fi panel", id)
                "set_bluetooth" -> launchIntent(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Opened Bluetooth settings", id)
                "panel_mobile_data" -> launchPanel(context, Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_DATA_ROAMING_SETTINGS, "Opened mobile data panel", id)
                "set_airplane" -> launchIntent(context, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), "Opened airplane mode settings", id)
                "set_hotspot" -> launchIntent(context, Intent(Settings.ACTION_WIRELESS_SETTINGS), "Opened hotspot/tethering settings", id)
                "set_location" -> launchIntent(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), "Opened location settings", id)
                "set_nfc" -> launchIntent(context, Intent(Settings.ACTION_NFC_SETTINGS), "Opened NFC settings", id)
                "set_battery_saver" -> launchIntent(context, Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS), "Opened battery saver settings", id)
                "set_dnd" -> launchIntent(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Opened Do Not Disturb settings", id)
                "set_display" -> launchIntent(context, Intent(Settings.ACTION_DISPLAY_SETTINGS), "Opened display settings", id)
                "set_sound" -> launchIntent(context, Intent(Settings.ACTION_SOUND_SETTINGS), "Opened sound settings", id)
                "set_apps" -> launchIntent(context, Intent(Settings.ACTION_APPLICATION_SETTINGS), "Opened apps settings", id)
                "set_storage" -> launchIntent(context, Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS), "Opened storage settings", id)
                "set_battery" -> launchIntent(context, Intent(Intent.ACTION_POWER_USAGE_SUMMARY), "Opened battery settings", id)
                "set_accessibility" -> launchIntent(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "Opened accessibility settings", id)
                "set_date_time" -> launchIntent(context, Intent(Settings.ACTION_DATE_SETTINGS), "Opened date & time settings", id)
                "set_language" -> launchIntent(context, Intent(Settings.ACTION_LOCALE_SETTINGS), "Opened language settings", id)
                "set_vpn" -> launchIntent(context, Intent(Settings.ACTION_VPN_SETTINGS), "Opened VPN settings", id)
                "set_cast" -> launchIntent(context, Intent(Settings.ACTION_CAST_SETTINGS), "Opened cast settings", id)
                "set_developer" -> launchIntent(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), "Opened developer options", id)
                "set_notifications" -> launchIntent(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName), "Opened notification settings", id)
                "set_security" -> launchIntent(context, Intent(Settings.ACTION_SECURITY_SETTINGS), "Opened security settings", id)
                "set_privacy" -> launchIntent(context, Intent(Settings.ACTION_PRIVACY_SETTINGS), "Opened privacy settings", id)
                "set_default_apps" -> launchIntent(context, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), "Opened default apps settings", id)
                "set_wallpaper" -> launchIntent(context, Intent(Intent.ACTION_SET_WALLPAPER), "Opened wallpaper settings", id)
                "set_about_phone" -> launchIntent(context, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), "Opened about phone", id)
                "set_software_update" -> launchIntent(context, Intent("android.settings.SYSTEM_UPDATE_SETTINGS"), "Opened software update", id)
                "set_print" -> launchIntent(context, Intent(Settings.ACTION_PRINT_SETTINGS), "Opened print settings", id)
                "set_sync" -> launchIntent(context, Intent(Settings.ACTION_SYNC_SETTINGS), "Opened sync settings", id)
                "panel_internet" -> launchPanel(context, Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIRELESS_SETTINGS, "Opened internet panel", id)
                "panel_volume" -> launchPanel(context, Settings.Panel.ACTION_VOLUME, Settings.ACTION_SOUND_SETTINGS, "Opened volume panel", id)
                "panel_nfc" -> launchPanel(context, Settings.Panel.ACTION_NFC, Settings.ACTION_NFC_SETTINGS, "Opened NFC panel", id)

                // Group 7: Toggles via panel + accessibility tap (20)
                "toggle_wifi_on" -> toggleViaPanel(context, acc, Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS, listOf("wi-fi", "wifi"), true, "Wi-Fi", id)
                "toggle_wifi_off" -> toggleViaPanel(context, acc, Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS, listOf("wi-fi", "wifi"), false, "Wi-Fi", id)
                "toggle_bt_on" -> toggleViaPanel(context, acc, Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS, listOf("bluetooth", "use bluetooth"), true, "Bluetooth", id)
                "toggle_bt_off" -> toggleViaPanel(context, acc, Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS, listOf("bluetooth", "use bluetooth"), false, "Bluetooth", id)
                "toggle_data_on" -> toggleViaPanel(context, acc, Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_DATA_ROAMING_SETTINGS, listOf("mobile data", "cellular data"), true, "Mobile data", id)
                "toggle_data_off" -> toggleViaPanel(context, acc, Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_DATA_ROAMING_SETTINGS, listOf("mobile data", "cellular data"), false, "Mobile data", id)
                "toggle_airplane_on" -> toggleViaPanel(context, acc, Settings.ACTION_AIRPLANE_MODE_SETTINGS, Settings.ACTION_AIRPLANE_MODE_SETTINGS, listOf("airplane mode", "flight mode"), true, "Airplane mode", id)
                "toggle_airplane_off" -> toggleViaPanel(context, acc, Settings.ACTION_AIRPLANE_MODE_SETTINGS, Settings.ACTION_AIRPLANE_MODE_SETTINGS, listOf("airplane mode", "flight mode"), false, "Airplane mode", id)
                "toggle_hotspot_on" -> toggleViaPanel(context, acc, Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, listOf("hotspot", "wi-fi hotspot"), true, "Hotspot", id)
                "toggle_hotspot_off" -> toggleViaPanel(context, acc, Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, listOf("hotspot", "wi-fi hotspot"), false, "Hotspot", id)
                "toggle_location_on" -> toggleViaPanel(context, acc, Settings.ACTION_LOCATION_SOURCE_SETTINGS, Settings.ACTION_LOCATION_SOURCE_SETTINGS, listOf("use location", "location"), true, "Location", id)
                "toggle_location_off" -> toggleViaPanel(context, acc, Settings.ACTION_LOCATION_SOURCE_SETTINGS, Settings.ACTION_LOCATION_SOURCE_SETTINGS, listOf("use location", "location"), false, "Location", id)
                "toggle_nfc_on" -> toggleViaPanel(context, acc, Settings.Panel.ACTION_NFC, Settings.ACTION_NFC_SETTINGS, listOf("use nfc", "nfc"), true, "NFC", id)
                "toggle_nfc_off" -> toggleViaPanel(context, acc, Settings.Panel.ACTION_NFC, Settings.ACTION_NFC_SETTINGS, listOf("use nfc", "nfc"), false, "NFC", id)
                "toggle_dnd_on" -> toggleDndDirect(context, true, id)
                "toggle_dnd_off" -> toggleDndDirect(context, false, id)
                "toggle_battery_saver_on" -> toggleViaPanel(context, acc, Settings.ACTION_BATTERY_SAVER_SETTINGS, Settings.ACTION_BATTERY_SAVER_SETTINGS, listOf("use battery saver", "battery saver"), true, "Battery saver", id)
                "toggle_battery_saver_off" -> toggleViaPanel(context, acc, Settings.ACTION_BATTERY_SAVER_SETTINGS, Settings.ACTION_BATTERY_SAVER_SETTINGS, listOf("use battery saver", "battery saver"), false, "Battery saver", id)
                "toggle_dark_mode_on" -> toggleViaPanel(context, acc, Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS, listOf("dark theme", "dark mode"), true, "Dark mode", id)
                "toggle_dark_mode_off" -> toggleViaPanel(context, acc, Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS, listOf("dark theme", "dark mode"), false, "Dark mode", id)

                // Group 8: Utility (17)
                "util_time" -> {
                    val t = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                    InstantCommandResult(true, true, "It is $t", id)
                }
                "util_date" -> {
                    val d = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                    InstantCommandResult(true, true, "Today is $d", id)
                }
                "util_battery" -> {
                    val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                    val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    InstantCommandResult(true, true, "Battery is at $pct%", id)
                }
                "util_timer" -> {
                    val mins = value?.toIntOrNull()?.coerceIn(1, 720) ?: 5
                    val i = Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, mins * 60)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    launchIntent(context, i, "Timer set for $mins minute(s)", id)
                }
                "util_alarm" -> {
                    val hm = Regex("(\\d{1,2})(?::(\\d{2}))?").find(value.orEmpty())
                    val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        hm?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { putExtra(AlarmClock.EXTRA_HOUR, it.coerceIn(0, 23)) }
                        hm?.groupValues?.getOrNull(2)?.toIntOrNull()?.let { putExtra(AlarmClock.EXTRA_MINUTES, it.coerceIn(0, 59)) }
                    }
                    launchIntent(context, i, "Opened alarm setup${if (!value.isNullOrBlank()) " for $value" else ""}", id)
                }
                "util_stopwatch" -> {
                    val i = Intent(AlarmClock.ACTION_SHOW_ALARMS)
                    launchIntent(context, i, "Opened clock for stopwatch", id)
                }
                "util_web_search" -> {
                    val q = value.orEmpty().trim()
                    val app = context.applicationContext as? com.example.VayuApplication
                    if (app != null && q.isNotBlank()) {
                        val enc = java.net.URLEncoder.encode(q, "UTF-8")
                        val url = "https://html.duckduckgo.com/html/?q=$enc"
                        app.agentBrowser.show(useOverlay = false)
                        kotlinx.coroutines.MainScope().launch { app.agentBrowser.navigate(url) }
                        InstantCommandResult(true, true, "Opened in-app browser search for '$q'", id)
                    } else {
                        val i = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q)
                        launchIntent(context, i, "Searching web for '$q'", id)
                    }
                }
                "util_map_search" -> {
                    val q = Uri.encode(value.orEmpty())
                    launchIntent(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")), "Searching maps for '${value.orEmpty()}'", id)
                }
                "util_call_contact" -> {
                    val target = value.orEmpty().trim()
                    val res = DirectPhoneController.callPhone(context, target, confirmMode = "UNKNOWN_ONLY")
                    InstantCommandResult(true, res.ok, res.message, id)
                }
                "util_message_contact" -> {
                    val target = value.orEmpty()
                    val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).apply {
                        putExtra("sms_body", target)
                    }
                    launchIntent(context, i, "Opened messages draft", id)
                }
                "util_stop_agent" -> {
                    callbacks.stopAgent()
                    InstantCommandResult(true, true, "Stopped agent", id)
                }
                "util_pause_agent" -> {
                    callbacks.pauseAgent()
                    InstantCommandResult(true, true, "Paused agent", id)
                }
                "util_resume_agent" -> {
                    callbacks.resumeAgent()
                    InstantCommandResult(true, true, "Resumed agent", id)
                }
                "util_mute_assistant" -> {
                    callbacks.muteAssistant(true)
                    InstantCommandResult(true, true, "Assistant muted", id)
                }
                "util_unmute_assistant" -> {
                    callbacks.muteAssistant(false)
                    InstantCommandResult(true, true, "Assistant unmuted", id)
                }
                "browser_hide" -> {
                    val app = context.applicationContext as? com.example.VayuApplication
                    if (app != null) {
                        kotlinx.coroutines.MainScope().launch { app.agentBrowser.hide() }
                        InstantCommandResult(true, true, "Browser hidden (session kept alive)", id)
                    } else {
                        InstantCommandResult(true, false, "Browser controller unavailable", id)
                    }
                }

                // Group 9: Agent commands (5)
                "agent_save_screenshot" -> saveFullScreenshotToDownloads(context, acc, id)
                "agent_read_screen" -> {
                    val res = callbacks.readScreenAloud()
                    InstantCommandResult(true, true, res, id)
                }
                "agent_summarise_screen" -> {
                    val res = callbacks.summariseScreen()
                    InstantCommandResult(true, true, res, id)
                }
                "agent_repeat_last" -> {
                    val res = callbacks.repeatLastAnswer()
                    InstantCommandResult(true, true, res, id)
                }
                "agent_edit_screenshot" -> {
                    val bmp = acc?.captureBitmap()
                    if (bmp == null) {
                        InstantCommandResult(true, false, "Could not capture screen (Android 11+ & accessibility needed)", id)
                    } else {
                        val (ok, msg) = callbacks.editScreenshotWithImageModel(bmp)
                        bmp.recycle()
                        InstantCommandResult(true, ok, msg, id)
                    }
                }
                else -> InstantCommandResult(false, false, "Unknown instant command: $id", id)
            }
        }.getOrElse { e ->
            InstantCommandResult(true, false, "Failed: ${PiiSanitizer.sanitize(e.message ?: "error")}", id)
        }
    }

    private fun globalRes(acc: VayuAccessibilityService?, name: String, okMsg: String, id: String): InstantCommandResult {
        if (acc == null) return InstantCommandResult(true, false, "Accessibility service not connected", id)
        val ok = acc.performGlobal(name)
        return InstantCommandResult(true, ok, if (ok) okMsg else "Could not run $name", id)
    }

    private fun boolRes(ok: Boolean, okMsg: String, failMsg: String, id: String): InstantCommandResult {
        return InstantCommandResult(true, ok, if (ok) okMsg else failMsg, id)
    }

    private fun setTorch(context: Context, on: Boolean, id: String): InstantCommandResult {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = cm.cameraIdList.firstOrNull() ?: return InstantCommandResult(true, false, "No camera flash found", id)
        cm.setTorchMode(camId, on)
        torchEnabled = on
        return InstantCommandResult(true, true, if (on) "Torch turned ON" else "Torch turned OFF", id)
    }

    private fun adjustStream(context: Context, stream: Int, direction: Int, label: String, id: String): InstantCommandResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
        return InstantCommandResult(true, true, label, id)
    }

    private fun setStreamPercent(context: Context, stream: Int, percent: Int, label: String, id: String): InstantCommandResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val target = ((percent.coerceIn(0, 100) / 100f) * max).toInt()
        am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
        return InstantCommandResult(true, true, "$label set to $percent%", id)
    }

    private fun setStreamMute(context: Context, stream: Int, mute: Boolean, id: String): InstantCommandResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val flag = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        am.adjustStreamVolume(stream, flag, AudioManager.FLAG_SHOW_UI)
        return InstantCommandResult(true, true, if (mute) "Media muted" else "Media unmuted", id)
    }

    private fun setRingerMode(context: Context, mode: Int, label: String, id: String): InstantCommandResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (mode == AudioManager.RINGER_MODE_SILENT && !nm.isNotificationPolicyAccessGranted) {
            launchIntent(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Grant DND permission", id)
            return InstantCommandResult(true, false, "Grant Do Not Disturb access first (opened settings)", id)
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.ringerMode = mode
        return InstantCommandResult(true, true, label, id)
    }

    private fun ensureWriteSettings(context: Context, id: String): InstantCommandResult? {
        if (Settings.System.canWrite(context)) return null
        val i = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
        return InstantCommandResult(true, false, "Grant 'Modify system settings' permission (opened settings)", id)
    }

    private fun adjustBrightness(context: Context, delta: Int, id: String): InstantCommandResult {
        ensureWriteSettings(context, id)?.let { return it }
        val cur = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        val next = (cur + delta).coerceIn(5, 255)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, next)
        val pct = (next * 100) / 255
        return InstantCommandResult(true, true, "Brightness set to $pct%", id)
    }

    private fun setBrightnessPercent(context: Context, percent: Int, id: String): InstantCommandResult {
        ensureWriteSettings(context, id)?.let { return it }
        val target = ((percent.coerceIn(2, 100) / 100f) * 255).toInt().coerceIn(5, 255)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, target)
        return InstantCommandResult(true, true, "Brightness set to $percent%", id)
    }

    private fun putSystemInt(context: Context, key: String, value: Int, okMsg: String, id: String): InstantCommandResult {
        ensureWriteSettings(context, id)?.let { return it }
        Settings.System.putInt(context.contentResolver, key, value)
        return InstantCommandResult(true, true, okMsg, id)
    }

    private fun sendMediaKey(context: Context, keyCode: Int, okMsg: String, id: String): InstantCommandResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, keyCode, 0))
        return InstantCommandResult(true, true, okMsg, id)
    }

    private fun launchIntent(
        context: Context,
        intent: Intent,
        okMsg: String,
        id: String,
        fallbackApp: String? = null
    ): InstantCommandResult {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = runCatching { context.startActivity(intent) }.isSuccess
        if (started) return InstantCommandResult(true, true, okMsg, id)
        if (!fallbackApp.isNullOrBlank()) return launchByName(context, fallbackApp, id)
        return InstantCommandResult(true, false, "Could not open target screen", id)
    }

    private fun launchCategoryOrName(context: Context, category: String, fallbackName: String, id: String): InstantCommandResult {
        val i = Intent(Intent.ACTION_MAIN).addCategory(category).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = runCatching { context.startActivity(i) }.isSuccess
        return if (started) InstantCommandResult(true, true, "Opened $fallbackName", id)
        else launchByName(context, fallbackName, id)
    }

    private fun launchByName(context: Context, name: String, id: String): InstantCommandResult {
        val acc = VayuAccessibilityService.instance
        if (acc != null) {
            val (ok, msg) = acc.launchAppByName(name)
            return InstantCommandResult(true, ok, msg, id)
        }
        val pm = context.packageManager
        val target = name.trim().lowercase()
        if (target.isBlank()) return InstantCommandResult(true, false, "No app name specified", id)
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val found = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == target }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(target) }
            ?: return InstantCommandResult(true, false, "App '$name' not found", id)
        val pkg = found.activityInfo.packageName
        if (SafetyPolicy.isPackageBlocked(pkg, context.packageName)) {
            return InstantCommandResult(true, false, "Blocked app: $pkg", id)
        }
        val launch = pm.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return InstantCommandResult(true, false, "Cannot launch $pkg", id)
        context.startActivity(launch)
        return InstantCommandResult(true, true, "Opened ${found.loadLabel(pm)}", id)
    }

    private fun launchPanel(
        context: Context,
        panelAction: String,
        fallbackAction: String,
        okMsg: String,
        id: String
    ): InstantCommandResult {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) panelAction else fallbackAction
        val started = runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess || runCatching {
            context.startActivity(Intent(fallbackAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        return InstantCommandResult(true, started, if (started) okMsg else "Could not open panel", id)
    }

    private suspend fun toggleViaPanel(
        context: Context,
        acc: VayuAccessibilityService?,
        panelAction: String,
        fallbackAction: String,
        keywords: List<String>,
        desiredOn: Boolean,
        label: String,
        id: String
    ): InstantCommandResult {
        val openRes = launchPanel(context, panelAction, fallbackAction, "Opened $label panel", id)
        if (!openRes.ok) return openRes
        if (acc == null) {
            return InstantCommandResult(true, false, "Opened $label panel (enable Accessibility to tap toggle automatically)", id)
        }
        delay(550L)
        val (toggled, status) = acc.findAndToggleSwitch(keywords, desiredOn)
        val note = "Second step used panel+accessibility tap: $label -> $status"
        return InstantCommandResult(true, toggled, note, id)
    }

    private fun toggleDndDirect(context: Context, on: Boolean, id: String): InstantCommandResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            launchIntent(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Opened DND permission settings", id)
            return InstantCommandResult(true, false, "Grant Do Not Disturb access first (opened settings)", id)
        }
        val filter = if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        nm.setInterruptionFilter(filter)
        return InstantCommandResult(true, true, if (on) "Do Not Disturb ON" else "Do Not Disturb OFF", id)
    }

    private suspend fun saveFullScreenshotToDownloads(
        context: Context,
        acc: VayuAccessibilityService?,
        id: String
    ): InstantCommandResult {
        val bmp = acc?.captureBitmap()
            ?: return InstantCommandResult(true, false, "Could not capture screenshot (Android 11+ & accessibility needed)", id)
        return try {
            val savedName = saveBitmapToDownloads(context, bmp, "vayu_screen_${System.currentTimeMillis()}.png")
            InstantCommandResult(true, savedName != null, if (savedName != null) "Saved $savedName to Downloads" else "Failed to save screenshot", id)
        } finally {
            bmp.recycle()
        }
    }

    fun saveBitmapToDownloads(context: Context, bitmap: Bitmap, fileName: String, mimeType: String = "image/png"): String? {
        return runCatching {
            val bos = ByteArrayOutputStream()
            val format = if (mimeType == "image/jpeg") Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            bitmap.compress(format, 95, bos)
            val bytes = bos.toByteArray()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                fileName
            } else {
                // On Android 8-9 without legacy storage permission, save to app-specific external Downloads
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                val file = java.io.File(dir, fileName)
                file.writeBytes(bytes)
                file.name
            }
        }.getOrNull()
    }
}
