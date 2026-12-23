package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

val LocalTaxidoColors = staticCompositionLocalOf<TaxidoColors> {
    error("Taxido components require TaxidoDesignTheme")
}

/** Fixed TAXIDO/Lato host for every implemented Customer screen. */
@Composable
fun TaxidoDesignTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) DarkTaxidoColors else LightTaxidoColors
    val scheme = lightColorScheme(
        primary = c.primary, onPrimary = c.onPrimary,
        primaryContainer = c.selected, onPrimaryContainer = c.onSelected,
        secondary = c.primary, onSecondary = c.onPrimary,
        secondaryContainer = c.selected, onSecondaryContainer = c.onSelected,
        tertiary = c.primary, onTertiary = c.onPrimary,
        tertiaryContainer = c.selected, onTertiaryContainer = c.onSelected,
        background = c.background, onBackground = c.foreground,
        surface = c.surface, onSurface = c.foreground,
        surfaceVariant = c.surfaceAlt, onSurfaceVariant = c.mutedForeground,
        surfaceTint = androidx.compose.ui.graphics.Color.Transparent, outline = c.border, outlineVariant = c.divider,
        error = c.danger, onError = c.onPrimary,
        errorContainer = c.dangerBackground, onErrorContainer = c.danger,
        inverseSurface = c.foreground, inverseOnSurface = c.surface, inversePrimary = c.onPrimary,
        scrim = androidx.compose.ui.graphics.Color.Black,
        surfaceDim = c.surfaceRaised, surfaceBright = c.surface,
        surfaceContainerLowest = c.background, surfaceContainerLow = c.surface,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceAlt,
        surfaceContainerHighest = c.surfaceRaised,
        primaryFixed = c.selected, primaryFixedDim = c.selected,
        onPrimaryFixed = c.onSelected, onPrimaryFixedVariant = c.onSelected,
        secondaryFixed = c.selected, secondaryFixedDim = c.selected,
        onSecondaryFixed = c.onSelected, onSecondaryFixedVariant = c.onSelected,
        tertiaryFixed = c.selected, tertiaryFixedDim = c.selected,
        onTertiaryFixed = c.onSelected, onTertiaryFixedVariant = c.onSelected,
    )
    CompositionLocalProvider(LocalTaxidoColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = TaxidoTypography,
            shapes = Shapes(
                extraSmall = RoundedCornerShape(TaxidoSpacing.xs),
                small = RoundedCornerShape(TaxidoDimensions.inputRadius),
                medium = RoundedCornerShape(TaxidoDimensions.optionRadius),
                large = RoundedCornerShape(TaxidoDimensions.cardRadius),
                extraLarge = RoundedCornerShape(TaxidoDimensions.sheetRadius),
            ), content = content)
    }
}
