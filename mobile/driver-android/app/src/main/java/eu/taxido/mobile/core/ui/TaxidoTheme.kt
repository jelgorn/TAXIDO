package eu.taxido.mobile.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

internal val TaxidoYellow = Color(0xFFFFD200)
internal val TaxidoBlack = Color(0xFF111111)

internal class DriverPalette(
    val scheme: ColorScheme,
    val primaryPressed: Color,
    val secondaryPressed: Color,
    val disabled: Color,
    val focus: Color,
    val success: Color,
    val successSurface: Color,
    val warning: Color,
    val warningSurface: Color,
    val destructive: Color,
    val destructivePressed: Color,
) {
    val onDisabled get() = scheme.onSurfaceVariant
}

private val driverLight = DriverPalette(
    lightColorScheme(
        primary = TaxidoBlack, onPrimary = Color.White,
        secondary = Color(0xFFF5F5F5), onSecondary = TaxidoBlack,
        primaryContainer = Color(0xFFFFF8C2), onPrimaryContainer = Color(0xFF443900),
        background = Color(0xFFFAFAFA), onBackground = TaxidoBlack,
        surface = Color.White, onSurface = TaxidoBlack,
        surfaceVariant = Color(0xFFF5F5F5), onSurfaceVariant = Color(0xFF525252),
        surfaceContainer = Color(0xFFF5F5F5), surfaceContainerHigh = Color(0xFFF5F5F5),
        surfaceTint = Color.Transparent, outline = Color(0xFF737373), outlineVariant = Color(0xFFD4D4D4),
        error = Color(0xFFB91C1C), onError = Color.White,
        errorContainer = Color(0xFFFEE2E2), onErrorContainer = Color(0xFFB91C1C),
    ),
    primaryPressed = Color(0xFF404040), secondaryPressed = Color(0xFFE5E5E5),
    disabled = Color(0xFFE5E5E5), focus = Color(0xFF756100),
    success = Color(0xFF166534), successSurface = Color(0xFFDCFCE7),
    warning = Color(0xFF92400E), warningSurface = Color(0xFFFFF7ED),
    destructive = Color(0xFFB91C1C), destructivePressed = Color(0xFF991B1B),
)

private val driverDark = DriverPalette(
    darkColorScheme(
        primary = TaxidoYellow, onPrimary = TaxidoBlack,
        secondary = Color(0xFF262626), onSecondary = Color(0xFFFAFAFA),
        primaryContainer = Color(0xFF443900), onPrimaryContainer = Color(0xFFFFE64D),
        background = TaxidoBlack, onBackground = Color(0xFFFAFAFA),
        surface = Color(0xFF1C1C1C), onSurface = Color(0xFFFAFAFA),
        surfaceVariant = Color(0xFF262626), onSurfaceVariant = Color(0xFFA3A3A3),
        surfaceContainer = Color(0xFF262626), surfaceContainerHigh = Color(0xFF262626),
        surfaceTint = Color.Transparent, outline = Color(0xFF808080), outlineVariant = Color(0xFF404040),
        error = Color(0xFFFCA5A5), onError = Color(0xFF450A0A),
        errorContainer = Color(0xFF450A0A), onErrorContainer = Color(0xFFFCA5A5),
    ),
    primaryPressed = Color(0xFFD9B200), secondaryPressed = Color(0xFF303030),
    disabled = Color(0xFF262626), focus = TaxidoYellow,
    success = Color(0xFF86EFAC), successSurface = Color(0xFF052E16),
    warning = Color(0xFFFDBA74), warningSurface = Color(0xFF431407),
    destructive = Color(0xFF991B1B), destructivePressed = Color(0xFFB91C1C),
)

internal fun driverPalette(dark: Boolean) = if (dark) driverDark else driverLight

@Composable
fun TaxidoTheme(content: @Composable () -> Unit) {
    val palette = DriverStyle.palette
    MaterialTheme(colorScheme = palette.scheme, typography = Typography(
        bodyLarge = DriverStyle.style(16), bodyMedium = DriverStyle.style(14), bodySmall = DriverStyle.style(13),
        titleLarge = DriverStyle.style(22, true), titleMedium = DriverStyle.style(18, true),
        labelLarge = DriverStyle.style(17, true),
    )) {
        CompositionLocalProvider(
            LocalTextSelectionColors provides TextSelectionColors(palette.focus, TaxidoYellow.copy(alpha = .30f)),
            content = content,
        )
    }
}
