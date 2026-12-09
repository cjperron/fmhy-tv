package com.fmhytv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

object FmhyColors {
    val Cyan = Color(0xFF00E5FF)
    val Gold = Color(0xFFFFC940)
    val Background = Color(0xFF0A0E13)
    val Surface = Color(0xFF141A22)
    val SurfaceVariant = Color(0xFF1E2833)
    val SurfaceStarred = Color(0xFF1B1E1A)
    val OnSurface = Color(0xFFE6EDF3)
    val OnSurfaceMuted = Color(0xFF9AA7B4)
    val Danger = Color(0xFFFF5370)
}

private val FmhyDarkScheme = darkColorScheme(
    primary = FmhyColors.Cyan,
    onPrimary = Color(0xFF00363D),
    secondary = FmhyColors.Gold,
    onSecondary = Color(0xFF3A2A00),
    background = FmhyColors.Background,
    onBackground = FmhyColors.OnSurface,
    surface = FmhyColors.Surface,
    onSurface = FmhyColors.OnSurface,
    surfaceVariant = FmhyColors.SurfaceVariant,
    onSurfaceVariant = FmhyColors.OnSurfaceMuted,
    error = FmhyColors.Danger,
    border = FmhyColors.Cyan,
)

@Composable
fun FmhyTvTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = FmhyDarkScheme, content = content)
}
