package eu.taxido.customer

import eu.taxido.customer.core.ui.design.*
import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

class TaxidoContrastTest {
    private fun luminance(color: Color): Double {
        fun linear(value: Float) = value.toDouble().let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return linear(color.red) * 0.2126 + linear(color.green) * 0.7152 + linear(color.blue) * 0.0722
    }
    private fun contrast(a: Color, b: Color): Double {
        val x = luminance(a); val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }
    @Test fun allSupportedHostsAndButtonStatesMeetContrastWithoutOpacity() {
        for (c in listOf(LightTaxidoColors, DarkTaxidoColors)) {
            for (host in listOf(c.background, c.surface, c.surfaceAlt, c.selected)) {
                for (text in listOf(c.foreground, c.mutedForeground, c.primary))
                    assertTrue("Text/host contrast", contrast(text, host) >= 4.5)
                assertTrue("Focus/host contrast", contrast(c.focus, host) >= 3)
                assertTrue("Interactive border/host contrast", contrast(c.border, host) >= 3)
            }
            for ((text, background) in listOf(c.onPrimary to c.primary, c.onPrimary to c.primaryPressed,
                c.onSelected to c.selected, c.onSelected to c.surfaceRaised, c.onDisabled to c.disabled,
                c.onPrimary to c.danger, c.danger to c.dangerBackground,
                c.success to c.successBackground, c.warning to c.warningBackground))
                assertTrue("Component text contrast", contrast(text, background) >= 4.5)
        }
    }
}
