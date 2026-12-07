package it.farnararo.confluo.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ConfluoBackground = Color(0xFF0E1015)
val ConfluoSurface = Color(0xFF161922)
val ConfluoSurfaceElevated = Color(0xFF1F2430)
val ConfluoPrimary = Color(0xFF7B61FF)
val ConfluoPrimaryContainer = Color(0xFF2D2554)
val ConfluoOnPrimary = Color(0xFFFFFFFF)
val ConfluoTextPrimary = Color(0xFFF3F4F6)
val ConfluoTextSecondary = Color(0xFF9CA3AF)
val ConfluoDivider = Color(0xFF262B38)
val ConfluoSuccess = Color(0xFF22C55E)
val ConfluoWarning = Color(0xFFF59E0B)
val ConfluoError = Color(0xFFEF4444)

private val ConfluoDarkColorScheme = darkColorScheme(
    primary = ConfluoPrimary,
    onPrimary = ConfluoOnPrimary,
    primaryContainer = ConfluoPrimaryContainer,
    onPrimaryContainer = ConfluoTextPrimary,
    background = ConfluoBackground,
    onBackground = ConfluoTextPrimary,
    surface = ConfluoSurface,
    onSurface = ConfluoTextPrimary,
    surfaceVariant = ConfluoSurfaceElevated,
    onSurfaceVariant = ConfluoTextSecondary,
    outline = ConfluoDivider,
    error = ConfluoError,
)

@Composable
fun ConfluoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ConfluoDarkColorScheme,
        content = content,
    )
}
