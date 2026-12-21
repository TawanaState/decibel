package dev.decibelle.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LINEN("Linen"),
    STUDIO_DARK("Studio Dark"),
}

@Immutable
data class DecibellePalette(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val hairline: Color,
    val gridLine: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val accentTrack: Color,
    val ghostBase: Color,
    val rtaFill: Color,
    val rtaStroke: Color,
    val peakAlert: Color,
    val peakAlertSoft: Color,
    val safe: Color,
    val safeSoft: Color,
)

private val LinenPalette = DecibellePalette(
    isDark = false,
    canvas = LinenCanvas,
    surface = LinenSurface,
    surfaceElevated = LinenSurfaceElevated,
    hairline = LinenHairline,
    gridLine = LinenGridLine,
    inkPrimary = LinenInkPrimary,
    inkSecondary = LinenInkSecondary,
    inkMuted = LinenInkMuted,
    accent = LinenAccent,
    accentSoft = LinenAccentSoft,
    accentTrack = LinenAccentTrack,
    ghostBase = LinenGhostBase,
    rtaFill = LinenRtaFill,
    rtaStroke = LinenRtaStroke,
    peakAlert = LinenPeakAlert,
    peakAlertSoft = LinenPeakAlertSoft,
    safe = LinenSafe,
    safeSoft = LinenSafeSoft,
)

private val StudioDarkPalette = DecibellePalette(
    isDark = true,
    canvas = StudioCanvas,
    surface = StudioSurface,
    surfaceElevated = StudioSurfaceElevated,
    hairline = StudioHairline,
    gridLine = StudioGridLine,
    inkPrimary = StudioInkPrimary,
    inkSecondary = StudioInkSecondary,
    inkMuted = StudioInkMuted,
    accent = StudioAccent,
    accentSoft = StudioAccentSoft,
    accentTrack = StudioAccentTrack,
    ghostBase = StudioGhostBase,
    rtaFill = StudioRtaFill,
    rtaStroke = StudioRtaStroke,
    peakAlert = StudioPeakAlert,
    peakAlertSoft = StudioPeakAlertSoft,
    safe = StudioSafe,
    safeSoft = StudioSafeSoft,
)

private val LinenMaterialScheme = lightColorScheme(
    primary = LinenAccent,
    onPrimary = Color.White,
    primaryContainer = LinenAccentSoft,
    onPrimaryContainer = LinenAccent,
    background = LinenCanvas,
    onBackground = LinenInkPrimary,
    surface = LinenSurface,
    onSurface = LinenInkPrimary,
    surfaceVariant = LinenSurface,
    onSurfaceVariant = LinenInkSecondary,
    outline = LinenHairline,
    outlineVariant = LinenGridLine,
    error = LinenPeakAlert,
    onError = Color.White,
)

private val StudioMaterialScheme = darkColorScheme(
    primary = StudioAccent,
    onPrimary = Color(0xFF0E0F12),
    primaryContainer = StudioAccentSoft,
    onPrimaryContainer = StudioAccent,
    background = StudioCanvas,
    onBackground = StudioInkPrimary,
    surface = StudioSurface,
    onSurface = StudioInkPrimary,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = StudioInkSecondary,
    outline = StudioHairline,
    outlineVariant = StudioGridLine,
    error = StudioPeakAlert,
    onError = Color(0xFF0E0F12),
)

val LocalDecibellePalette = staticCompositionLocalOf { LinenPalette }

object DecibelleTheme {
    val palette: DecibellePalette
        @Composable
        @ReadOnlyComposable
        get() = LocalDecibellePalette.current
}

@Composable
fun DecibelleTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LINEN -> false
        ThemeMode.STUDIO_DARK -> true
    }

    val palette = if (useDark) StudioDarkPalette else LinenPalette
    val colorScheme = if (useDark) StudioMaterialScheme else LinenMaterialScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !useDark
            controller.isAppearanceLightNavigationBars = !useDark
        }
    }

    CompositionLocalProvider(LocalDecibellePalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = DecibelleTypography,
            content = content,
        )
    }
}
