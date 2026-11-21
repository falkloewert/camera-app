package de.falkloewert.cameraapp.spike.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SagePrimary = Color(0xFFA8DAB5)
val SageOnPrimary = Color(0xFF0E2917)
val SageContainer = Color(0xFF20382A)
val SageOnContainer = Color(0xFFCBE9D3)
val DarkBackground = Color(0xFF111412)
val DarkSurface = Color(0xFF181C19)
val DarkSurfaceVariant = Color(0xFF242A26)
val DarkOnSurface = Color(0xFFE2E5E2)
val DarkMuted = Color(0xFF9AA39C)

private val SpikeDarkColors = darkColorScheme(
    primary = SagePrimary,
    onPrimary = SageOnPrimary,
    primaryContainer = SageContainer,
    onPrimaryContainer = SageOnContainer,
    secondary = Color(0xFFB7CCB9),
    onSecondary = Color(0xFF223526),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkMuted,
    outline = Color(0xFF3E4942),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

@Composable
fun SpikeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SpikeDarkColors,
        content = content,
    )
}
