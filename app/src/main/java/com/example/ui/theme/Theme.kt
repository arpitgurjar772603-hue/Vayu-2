package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.core.AccentOption
import com.example.core.ThemeMode

private val VayuShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun VayuTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accentOption: AccentOption = AccentOption.CYAN,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val accent = Color(accentOption.hex)
    val secondaryAccent = if (accentOption == AccentOption.VIOLET) ElectricCyan else NeonViolet

    val scheme = if (isDark) {
        darkColorScheme(
            primary = accent,
            onPrimary = Color(0xFF03111E),
            secondary = secondaryAccent,
            onSecondary = Color.White,
            tertiary = StatusEmerald,
            background = DeepObsidian,
            onBackground = TextPrimaryDark,
            surface = NavySurface,
            onSurface = TextPrimaryDark,
            surfaceVariant = NavyElevated,
            onSurfaceVariant = TextSecondaryDark,
            outline = GlassBorderDark,
            error = StatusRose,
            onError = Color.White
        )
    } else {
        lightColorScheme(
            primary = if (accentOption == AccentOption.CYAN) Color(0xFF0284C7) else accent,
            onPrimary = Color.White,
            secondary = secondaryAccent,
            onSecondary = Color.White,
            tertiary = StatusEmerald,
            background = LightCanvas,
            onBackground = TextPrimaryLight,
            surface = LightSurface,
            onSurface = TextPrimaryLight,
            surfaceVariant = LightElevated,
            onSurfaceVariant = TextSecondaryLight,
            outline = Color(0x1F0F172A),
            error = StatusRose,
            onError = Color.White
        )
    }

    MaterialTheme(
        colorScheme = scheme,
        typography = VayuTypography,
        shapes = VayuShapes,
        content = content
    )
}
