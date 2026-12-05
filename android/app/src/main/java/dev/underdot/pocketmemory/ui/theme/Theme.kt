package dev.underdot.pocketmemory.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Teal = Color(0xFF0F5E52)
private val TealBright = Color(0xFF8FDBCB)
private val Paper = Color(0xFFF3EEE6)
private val Ink = Color(0xFF1C1915)
private val Card = Color(0xFFFFFCF7)
private val Clay = Color(0xFF8C4A32)

private val LightScheme = lightColorScheme(
    primary = Teal,
    onPrimary = Color(0xFFF4FBF8),
    primaryContainer = Color(0xFFD4EDE6),
    onPrimaryContainer = Color(0xFF06241F),
    secondary = Clay,
    onSecondary = Color(0xFFFFF8F4),
    secondaryContainer = Color(0xFFF3DDD3),
    onSecondaryContainer = Color(0xFF3B160C),
    tertiary = Color(0xFF6B5420),
    onTertiary = Color(0xFFFFF8EA),
    tertiaryContainer = Color(0xFFF3E6C4),
    onTertiaryContainer = Color(0xFF241A04),
    background = Paper,
    onBackground = Ink,
    surface = Card,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE7E0D6),
    onSurfaceVariant = Color(0xFF4E4943),
    outline = Color(0xFF8A8176),
    error = Color(0xFF9B2C2C),
    onError = Color(0xFFFFF7F6),
    errorContainer = Color(0xFFF8D6D4),
    onErrorContainer = Color(0xFF3B0A0A),
)

private val DarkScheme = darkColorScheme(
    primary = TealBright,
    onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF0F5E52),
    onPrimaryContainer = Color(0xFFD4EDE6),
    secondary = Color(0xFFF0BBA4),
    onSecondary = Color(0xFF4A2418),
    secondaryContainer = Color(0xFF5C3426),
    onSecondaryContainer = Color(0xFFF3DDD3),
    tertiary = Color(0xFFE7C98A),
    onTertiary = Color(0xFF3A2E0C),
    tertiaryContainer = Color(0xFF4A3C18),
    onTertiaryContainer = Color(0xFFF3E6C4),
    background = Color(0xFF121614),
    onBackground = Paper,
    surface = Color(0xFF1C2220),
    onSurface = Paper,
    surfaceVariant = Color(0xFF2A312E),
    onSurfaceVariant = Color(0xFFD0C8BC),
    outline = Color(0xFF8A8176),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF6E2220),
    onErrorContainer = Color(0xFFF8D6D4),
)

/**
 * Brand colors only. Dynamic color stays off so every phone, including
 * Xiaomi force-dark, shows the same teal and paper.
 */
@Composable
fun PocketTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkScheme else LightScheme,
        content = content,
    )
}
