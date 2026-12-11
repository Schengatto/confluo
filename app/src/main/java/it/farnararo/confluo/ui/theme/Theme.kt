package it.farnararo.confluo.ui.theme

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
import it.farnararo.confluo.data.ThemeMode

@Immutable
data class ConfluoColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val primary: Color,
    val primaryContainer: Color,
    val onPrimary: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val divider: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val incomingLink: Color,
)

private val DarkConfluoColors = ConfluoColors(
    background = Color(0xFF0E1015),
    surface = Color(0xFF161922),
    surfaceElevated = Color(0xFF1F2430),
    primary = Color(0xFF7B61FF),
    primaryContainer = Color(0xFF2D2554),
    onPrimary = Color(0xFFFFFFFF),
    textPrimary = Color(0xFFF3F4F6),
    textSecondary = Color(0xFF9CA3AF),
    divider = Color(0xFF262B38),
    success = Color(0xFF22C55E),
    warning = Color(0xFFF59E0B),
    error = Color(0xFFEF4444),
    incomingLink = Color(0xFFA996FF),
)

private val LightConfluoColors = ConfluoColors(
    background = Color(0xFFF6F7FB),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFECEFF6),
    primary = Color(0xFF684CE8),
    primaryContainer = Color(0xFFE7E2FF),
    onPrimary = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF111827),
    textSecondary = Color(0xFF525A6A),
    divider = Color(0xFFDDE2EC),
    success = Color(0xFF16A34A),
    warning = Color(0xFFD97706),
    error = Color(0xFFDC2626),
    incomingLink = Color(0xFF5638D6),
)

private val LocalConfluoColors = staticCompositionLocalOf { DarkConfluoColors }

val ConfluoBackground: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.background

val ConfluoSurface: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.surface

val ConfluoSurfaceElevated: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.surfaceElevated

val ConfluoPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.primary

val ConfluoPrimaryContainer: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.primaryContainer

val ConfluoOnPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.onPrimary

val ConfluoTextPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.textPrimary

val ConfluoTextSecondary: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.textSecondary

val ConfluoDivider: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.divider

val ConfluoSuccess: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.success

val ConfluoWarning: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.warning

val ConfluoError: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.error

val ConfluoIncomingLinkThemeColor: Color
    @Composable @ReadOnlyComposable get() = LocalConfluoColors.current.incomingLink

private val ConfluoDarkColorScheme = darkColorScheme(
    primary = DarkConfluoColors.primary,
    onPrimary = DarkConfluoColors.onPrimary,
    primaryContainer = DarkConfluoColors.primaryContainer,
    onPrimaryContainer = DarkConfluoColors.textPrimary,
    background = DarkConfluoColors.background,
    onBackground = DarkConfluoColors.textPrimary,
    surface = DarkConfluoColors.surface,
    onSurface = DarkConfluoColors.textPrimary,
    surfaceVariant = DarkConfluoColors.surfaceElevated,
    onSurfaceVariant = DarkConfluoColors.textSecondary,
    outline = DarkConfluoColors.divider,
    error = DarkConfluoColors.error,
)

private val ConfluoLightColorScheme = lightColorScheme(
    primary = LightConfluoColors.primary,
    onPrimary = LightConfluoColors.onPrimary,
    primaryContainer = LightConfluoColors.primaryContainer,
    onPrimaryContainer = LightConfluoColors.textPrimary,
    background = LightConfluoColors.background,
    onBackground = LightConfluoColors.textPrimary,
    surface = LightConfluoColors.surface,
    onSurface = LightConfluoColors.textPrimary,
    surfaceVariant = LightConfluoColors.surfaceElevated,
    onSurfaceVariant = LightConfluoColors.textSecondary,
    outline = LightConfluoColors.divider,
    error = LightConfluoColors.error,
)

internal fun resolveDarkTheme(themeMode: ThemeMode, systemIsDark: Boolean): Boolean =
    when (themeMode) {
        ThemeMode.SYSTEM -> systemIsDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

@Composable
fun ConfluoTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val darkTheme = resolveDarkTheme(themeMode, isSystemInDarkTheme())
    val palette = if (darkTheme) DarkConfluoColors else LightConfluoColors
    val colorScheme = if (darkTheme) ConfluoDarkColorScheme else ConfluoLightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(LocalConfluoColors provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
