package com.example.tools

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import android.provider.Settings
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class AppShortcutItem(
    val packageName: String,
    val id: String,
    val label: String
)

/**
 * Direct intents, deep-link discovery, and App Shortcuts launcher so Vayu can jump straight
 * to the right screen without wasting taps navigating menus.
 */
object DeepLinkHelper {

    private val KNOWN_DISCOVERY_SCHEMES = listOf(
        "https", "http", "geo", "google.navigation", "tel", "smsto", "mailto", "market",
        "whatsapp", "instagram", "tg", "spotify", "vnd.youtube", "upi", "amazon", "flipkart"
    )

    /**
     * Maps known logical target aliases to safe deep-link URIs.
     * Returns empty string for unknown targets instead of treating arbitrary names as raw URIs.
     */
    fun buildUriForTarget(target: String, query: String): String {
        val raw = query.trim()
        val enc = URLEncoder.encode(raw, StandardCharsets.UTF_8.name())
        return when (target.trim().lowercase()) {
            "maps_nav", "navigation", "navigate" -> "google.navigation:q=$enc"
            "maps_search", "maps" -> "geo:0,0?q=$enc"
            "youtube_search", "youtube" -> "https://www.youtube.com/results?search_query=$enc"
            "youtube_watch" -> if (raw.startsWith("http")) raw else "vnd.youtube:$raw"
            "play_store", "playstore" -> "market://search?q=$enc"
            "play_store_app" -> "market://details?id=$raw"
            "whatsapp_chat", "whatsapp" -> {
                val digits = raw.filter { it.isDigit() }
                if (digits.isNotBlank()) "https://wa.me/$digits" else "https://wa.me/"
            }
            "whatsapp_send" -> {
                val parts = raw.split("|", limit = 2)
                val digits = parts.getOrNull(0).orEmpty().filter { it.isDigit() }
                val textEnc = URLEncoder.encode(parts.getOrNull(1).orEmpty().trim(), StandardCharsets.UTF_8.name())
                if (digits.isNotBlank()) "https://wa.me/$digits?text=$textEnc" else "whatsapp://send?text=$textEnc"
            }
            "instagram", "instagram_profile" -> {
                val handle = raw.removePrefix("@").trim()
                if (handle.isNotBlank()) "https://www.instagram.com/${URLEncoder.encode(handle, StandardCharsets.UTF_8.name())}/"
                else "https://www.instagram.com/"
            }
            "telegram", "tg" -> {
                val handle = raw.removePrefix("@").trim()
                if (handle.isNotBlank()) "https://t.me/${URLEncoder.encode(handle, StandardCharsets.UTF_8.name())}"
                else "tg://"
            }
            "spotify", "spotify_search" -> "spotify:search:$enc"
            "amazon", "amazon_search" -> "https://www.amazon.in/s?k=$enc"
            "flipkart", "flipkart_search" -> "https://www.flipkart.com/search?q=$enc"
            "gmail", "email", "mail" -> "mailto:$raw"
            "upi" -> if (raw.startsWith("upi://", ignoreCase = true)) raw else "upi://pay?pa=$enc"
            "dialer", "call" -> "tel:${raw.filter { it.isDigit() || it == '+' }}"
            "sms" -> "smsto:${raw.filter { it.isDigit() || it == '+' }}"
            "web", "url", "browser" -> {
                when {
                    raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> raw
                    raw.contains(".") && !raw.contains(" ") -> "https://$raw"
                    else -> "https://www.google.com/search?q=$enc"
                }
            }
            else -> ""
        }
    }

    fun launchDirectIntent(context: Context, target: String, query: String): Pair<Boolean, String> {
        val normTarget = target.trim().lowercase()
        return runCatching {
            val intent = when (normTarget) {
                "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                "settings" -> Intent(Settings.ACTION_SETTINGS)
                "wifi_settings", "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
                "bluetooth_settings", "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                "display_settings", "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                "sound_settings", "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
                "battery_settings", "battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                "app_settings" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${query.trim()}"))
                "accessibility_settings" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                "ime_settings", "keyboard_settings" -> Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                else -> {
                    val uriStr = buildUriForTarget(normTarget, query)
                    if (uriStr.isBlank()) {
                        return false to "Unknown deep-link target '$target'. Supported: maps, youtube, instagram, telegram, spotify, amazon, flipkart, gmail, whatsapp, upi, play_store, dialer, sms, web, settings."
                    }
                    val action = when (normTarget) {
                        "dialer", "call" -> Intent.ACTION_DIAL
                        "sms" -> Intent.ACTION_SENDTO
                        "gmail", "email", "mail" -> Intent.ACTION_SENDTO
                        else -> Intent.ACTION_VIEW
                    }
                    Intent(action, Uri.parse(uriStr))
                }
            }.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Opened $target"
        }.getOrElse { e ->
            false to "Failed to open $target: ${e.message}"
        }
    }

    fun openUri(context: Context, uriString: String): Pair<Boolean, String> {
        val clean = uriString.trim()
        if (clean.isBlank()) return false to "Empty URI"
        val scheme = runCatching { Uri.parse(clean).scheme?.lowercase() }.getOrNull().orEmpty()
        if (scheme.isBlank()) return false to "Missing URI scheme in '$clean'"
        if (scheme in setOf("javascript", "file", "content", "data")) {
            return false to "Blocked unsafe URI scheme: $scheme"
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Opened deep link: $clean"
        }.getOrElse { e ->
            false to "Failed to open deep link: ${e.message}"
        }
    }

    fun discoverDeepLinks(context: Context, targetPackage: String): List<String> {
        val pm = context.packageManager
        val found = linkedSetOf<String>()
        KNOWN_DISCOVERY_SCHEMES.forEach { scheme ->
            val probeUri = when (scheme) {
                "google.navigation" -> "google.navigation:q=test"
                "geo" -> "geo:0,0?q=test"
                "tel" -> "tel:123456"
                "smsto" -> "smsto:123456"
                "mailto" -> "mailto:test@example.com"
                "upi" -> "upi://pay?pa=test@upi"
                "spotify" -> "spotify:search:test"
                else -> "$scheme://example"
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(probeUri)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                `package` = targetPackage
            }
            val matches = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            }.getOrDefault(emptyList())
            if (matches.isNotEmpty()) {
                found.add("$scheme:// (${matches.first().activityInfo.name.substringAfterLast('.')})")
            }
        }
        return found.toList()
    }

    fun discoverAppShortcuts(context: Context, targetPackage: String): List<AppShortcutItem> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return emptyList()
        val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return emptyList()
        if (!la.hasShortcutHostPermission()) return emptyList()
        return runCatching {
            val q = LauncherApps.ShortcutQuery().apply {
                setPackage(targetPackage)
                setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                )
            }
            la.getShortcuts(q, Process.myUserHandle()).orEmpty().map {
                AppShortcutItem(
                    packageName = targetPackage,
                    id = it.id,
                    label = (it.shortLabel ?: it.longLabel ?: it.id).toString()
                )
            }
        }.getOrDefault(emptyList())
    }

    fun launchAppShortcut(context: Context, targetPackage: String, shortcutId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return false
        val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return false
        if (!la.hasShortcutHostPermission()) return false
        return runCatching {
            la.startShortcut(targetPackage, shortcutId, null, null, Process.myUserHandle())
            true
        }.getOrDefault(false)
    }

    /** Formats supported aliases for fast model lookup before wasting UI taps. */
    fun supportedTargetsSummary(): String =
        "maps_nav, maps_search, youtube_search, instagram, telegram, spotify, amazon, flipkart, gmail, whatsapp_chat, whatsapp_send, upi, play_store, dialer, sms, web, camera, wifi_settings, bluetooth_settings, battery_settings, ime_settings"
}
