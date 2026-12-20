package eu.taxido.mobile

import eu.taxido.mobile.core.ui.*
import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverContrastTest {
    private fun luminance(color: Color): Double {
        fun linear(value: Float) = value.toDouble().let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return linear(color.red) * 0.2126 + linear(color.green) * 0.7152 + linear(color.blue) * 0.0722
    }
    private fun contrast(a: Color, b: Color): Double {
        val x = luminance(a); val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }
    @Test fun enabledDriverTextAndPrimaryActionsHaveReadableContrast() {
        for (dark in listOf(false, true)) {
            val palette = driverPalette(dark)
            val scheme = palette.scheme
            fun check(role: String, foreground: Color, background: Color, minimum: Double = 4.5) {
                val ratio = contrast(foreground, background)
                assertTrue("$role dark=$dark: $ratio must reach $minimum", ratio >= minimum)
            }
            for (host in listOf(scheme.background, scheme.surface, scheme.surfaceVariant)) {
                check("Text", scheme.onSurface, host)
                check("Muted text", scheme.onSurfaceVariant, host)
                check("Accent text", scheme.primary, host)
                check("Focus", palette.focus, host, 3.0)
                check("Input outline", scheme.outline, host, 3.0)
                check("Selected outline", scheme.primary, host, 3.0)
            }
            check("Primary and loading", scheme.onPrimary, scheme.primary)
            check("Primary pressed", scheme.onPrimary, palette.primaryPressed)
            check("Secondary", scheme.onSecondary, scheme.secondary)
            check("Secondary pressed", scheme.onSecondary, palette.secondaryPressed)
            check("Secondary pressed outline", scheme.outline, palette.secondaryPressed, 3.0)
            check("Disabled", palette.onDisabled, palette.disabled)
            check("Success", palette.success, palette.successSurface)
            check("Warning", palette.warning, palette.warningSurface)
            check("Error", scheme.onErrorContainer, scheme.errorContainer)
            check("Destructive", Color.White, palette.destructive)
            check("Destructive pressed", Color.White, palette.destructivePressed)
            check("Selection mark", TaxidoBlack, TaxidoYellow)
        }
    }
}
