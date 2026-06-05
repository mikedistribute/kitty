package com.kitty.agent.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF008B88),
    secondary = Color(0xFF9B2BA5),
    tertiary = Color(0xFFB26D00),
    background = Color(0xFFF4F7F6),
    surface = Color(0xFFFBFEFD),
    onPrimary = Color(0xFFF4FFFF),
)

private val DarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF26E8E0),
    secondary = Color(0xFFE726E8),
    tertiary = Color(0xFFFFB020),
    background = Color(0xFF050707),
    surface = Color(0xFF0B1010),
    surfaceVariant = Color(0xFF111919),
    onPrimary = Color(0xFF031616),
    onSecondary = Color(0xFF210021),
    onTertiary = Color(0xFF221303),
    onBackground = Color(0xFFEAF1F0),
    onSurface = Color(0xFFEAF1F0),
    onSurfaceVariant = Color(0xFFAAB7B5),
    outline = Color(0xFF203130),
)

@Composable
fun KittyTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
