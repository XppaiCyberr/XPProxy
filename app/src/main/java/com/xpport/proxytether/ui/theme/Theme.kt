package com.xpport.proxytether.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Sky400,
    onPrimary = Obsidian950,
    primaryContainer = Sky950,
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Emerald400,
    onSecondary = Obsidian950,
    secondaryContainer = Emerald950,
    onSecondaryContainer = Color(0xFFD1FAE5),
    tertiary = Amber400,
    onTertiary = Obsidian950,
    tertiaryContainer = Amber950,
    onTertiaryContainer = Color(0xFFFEF3C7),
    error = Rose500,
    onError = Color.White,
    errorContainer = Rose950,
    onErrorContainer = Color(0xFFFFE4E6),
    background = Obsidian950,
    onBackground = TextPrimary,
    surface = Obsidian900,
    onSurface = TextPrimary,
    surfaceVariant = Obsidian850,
    onSurfaceVariant = TextSecondary,
    outline = BorderMuted,
)

@Composable
fun ProxyTetherTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = ProxyTypography,
        content = content,
    )
}
