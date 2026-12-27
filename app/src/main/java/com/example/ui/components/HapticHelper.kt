package com.example.ui.components

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.core.CustomizationSettings
import com.example.core.HapticIntensity

enum class VayuHapticKind {
    BUTTON,
    MENU,
    SUCCESS,
    WARNING
}

/**
 * Distinct haptic pattern player honoring user-configured intensity and per-event toggles.
 */
object HapticHelper {
    fun perform(context: Context, kind: VayuHapticKind, customization: CustomizationSettings) {
        if (customization.hapticIntensity == HapticIntensity.OFF) return
        val enabled = when (kind) {
            VayuHapticKind.BUTTON -> customization.hapticButtonEnabled
            VayuHapticKind.MENU -> customization.hapticMenuEnabled
            VayuHapticKind.SUCCESS -> customization.hapticSuccessEnabled
            VayuHapticKind.WARNING -> customization.hapticWarningEnabled
        }
        if (!enabled) return

        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return

        if (!vibrator.hasVibrator()) return
        val scale = customization.hapticIntensity.scale.coerceIn(0.1f, 1.0f)

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amp = (220f * scale).toInt().coerceIn(20, 255)
                val softAmp = (120f * scale).toInt().coerceIn(15, 255)
                val effect = when (kind) {
                    VayuHapticKind.BUTTON -> VibrationEffect.createOneShot(18L, softAmp)
                    VayuHapticKind.MENU -> VibrationEffect.createWaveform(longArrayOf(0L, 14L, 28L, 22L), intArrayOf(0, softAmp, 0, amp), -1)
                    VayuHapticKind.SUCCESS -> VibrationEffect.createWaveform(longArrayOf(0L, 20L, 45L, 28L), intArrayOf(0, amp, 0, amp), -1)
                    VayuHapticKind.WARNING -> VibrationEffect.createWaveform(longArrayOf(0L, 40L, 50L, 40L, 50L, 30L), intArrayOf(0, amp, 0, amp, 0, softAmp), -1)
                }
                vibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                val ms = when (kind) {
                    VayuHapticKind.BUTTON -> 16L
                    VayuHapticKind.MENU -> 26L
                    VayuHapticKind.SUCCESS -> 36L
                    VayuHapticKind.WARNING -> 60L
                }
                vibrator.vibrate(ms)
            }
        }
    }
}
