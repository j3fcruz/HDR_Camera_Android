package com.patronhubdevs.intelligenthdr.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// One fixed brand palette (amber accent on neutral surfaces) instead of the stock purple baseline, so the app looks the same on every phone.
private val Dark = darkColorScheme(
    primary = Color(0xFFFFB74D), onPrimary = Color(0xFF3B2600), primaryContainer = Color(0xFF5A3C00), onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFF80CBC4), onSecondary = Color(0xFF00201C),
    background = Color(0xFF0F1114), onBackground = Color(0xFFE4E6EA), surface = Color(0xFF15181C), onSurface = Color(0xFFE4E6EA),
    surfaceVariant = Color(0xFF262B31), onSurfaceVariant = Color(0xFFC3C8CF), outline = Color(0xFF8A9099), error = Color(0xFFFF8A80),
    surfaceContainer = Color(0xFF1B1F24), surfaceContainerHigh = Color(0xFF22272D), surfaceContainerLow = Color(0xFF171A1E),
)
private val Light = lightColorScheme(
    primary = Color(0xFF8A5100), onPrimary = Color.White, primaryContainer = Color(0xFFFFDDB8), onPrimaryContainer = Color(0xFF2C1600),
    secondary = Color(0xFF00695C), onSecondary = Color.White,
    background = Color(0xFFFAF8F5), onBackground = Color(0xFF1C1B1A), surface = Color(0xFFFFFBF7), onSurface = Color(0xFF1C1B1A),
    surfaceVariant = Color(0xFFEFE7DF), onSurfaceVariant = Color(0xFF4F4639), outline = Color(0xFF81756A), error = Color(0xFFB3261E),
    surfaceContainer = Color(0xFFF4EEE8), surfaceContainerHigh = Color(0xFFEEE7E0), surfaceContainerLow = Color(0xFFF8F3EE),
)

@Composable
fun HdrTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
