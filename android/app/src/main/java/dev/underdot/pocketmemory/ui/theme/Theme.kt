package dev.underdot.pocketmemory.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Paper = Color(0xFFF3EEE6)
private val Ink = Color(0xFF1C1915)
private val Card = Color(0xFFFFFCF7)
private val Teal = Color(0xFF1F4E4A)
private val TealContainer = Color(0xFFD5E4E1)
private val Clay = Color(0xFF8C4A32)

private val Colors = lightColorScheme(
    primary = Teal,
    onPrimary = Color(0xFFF7F3EA),
    primaryContainer = TealContainer,
    onPrimaryContainer = Color(0xFF0E2422),
    secondary = Clay,
    onSecondary = Color(0xFFFFF8F4),
    background = Paper,
    onBackground = Ink,
    surface = Card,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE7E0D6),
    onSurfaceVariant = Color(0xFF4A453E),
    outline = Color(0xFF8A8176),
    error = Color(0xFF8E2F2A),
    onError = Color(0xFFFFF7F6),
)

@Composable
fun PocketTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
