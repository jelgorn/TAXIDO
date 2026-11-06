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
        for(host in listOf(DriverStyle.background,DriverStyle.surface,DriverStyle.raised)) {
            for(text in listOf(DriverStyle.text,DriverStyle.muted,DriverStyle.accent))
                assertTrue("Text/host contrast",contrast(text,host)>=4.5)
        }
        assertTrue("Primary action contrast",contrast(Color.White,DriverStyle.brand)>=4.5)
    }
}
