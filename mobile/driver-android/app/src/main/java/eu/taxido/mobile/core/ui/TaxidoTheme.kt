package eu.taxido.mobile.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

@Composable
fun TaxidoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = DriverStyle.brand, onPrimary = androidx.compose.ui.graphics.Color.White,
        secondary = DriverStyle.accent, onSecondary = DriverStyle.background,
        background = DriverStyle.background, onBackground = DriverStyle.text,
        surface = DriverStyle.surface, onSurface = DriverStyle.text,
        surfaceVariant = DriverStyle.raised, onSurfaceVariant = DriverStyle.muted,
        outline = DriverStyle.border,
    ), typography = Typography(
        bodyLarge = DriverStyle.style(16), bodyMedium = DriverStyle.style(14), bodySmall = DriverStyle.style(13),
        titleLarge = DriverStyle.style(22,true), titleMedium = DriverStyle.style(18,true),
        labelLarge = DriverStyle.style(17,true),
    ), content = content)
}
