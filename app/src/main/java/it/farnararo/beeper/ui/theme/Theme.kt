package it.farnararo.beeper.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BeeperBackground = Color(0xFF0E1015)
val BeeperSurface = Color(0xFF161922)
val BeeperSurfaceElevated = Color(0xFF1F2430)
val BeeperPrimary = Color(0xFF7B61FF)
val BeeperPrimaryContainer = Color(0xFF2D2554)
val BeeperOnPrimary = Color(0xFFFFFFFF)
val BeeperTextPrimary = Color(0xFFF3F4F6)
val BeeperTextSecondary = Color(0xFF9CA3AF)
val BeeperDivider = Color(0xFF262B38)
val BeeperSuccess = Color(0xFF22C55E)
val BeeperWarning = Color(0xFFF59E0B)
val BeeperError = Color(0xFFEF4444)

private val BeeperDarkColorScheme = darkColorScheme(
    primary = BeeperPrimary,
    onPrimary = BeeperOnPrimary,
    primaryContainer = BeeperPrimaryContainer,
    onPrimaryContainer = BeeperTextPrimary,
    background = BeeperBackground,
    onBackground = BeeperTextPrimary,
    surface = BeeperSurface,
    onSurface = BeeperTextPrimary,
    surfaceVariant = BeeperSurfaceElevated,
    onSurfaceVariant = BeeperTextSecondary,
    outline = BeeperDivider,
    error = BeeperError,
)

@Composable
fun BeeperTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BeeperDarkColorScheme,
        content = content,
    )
}
