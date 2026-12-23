package eu.taxido.customer

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BrandingResourcesDeviceTest {
    @Test fun launchThemeIsBlackInBothSystemModes() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration(base.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val context = base.createConfigurationContext(config)
            val theme = context.resources.newTheme().apply { applyStyle(R.style.Theme_Taxido_Starting, true) }
            val attrs = theme.obtainStyledAttributes(intArrayOf(
                androidx.core.splashscreen.R.attr.windowSplashScreenBackground,
                androidx.core.splashscreen.R.attr.windowSplashScreenAnimatedIcon,
                androidx.core.splashscreen.R.attr.postSplashScreenTheme))
            try {
                assertEquals(Color.BLACK, attrs.getColor(0, Color.WHITE))
                val animated = android.os.Build.VERSION.SDK_INT >= 31
                assertEquals(if (animated) R.drawable.splash_wink else R.drawable.splash_logo, attrs.getResourceId(1, 0))
                if (animated) {
                    val wink = context.resources.getDrawable(R.drawable.splash_wink, theme) as android.graphics.drawable.AnimationDrawable
                    assertTrue(wink.isOneShot)
                    assertTrue("Android allows at most one second", (0 until wink.numberOfFrames).sumOf { wink.getDuration(it) } <= 1000)
                }
                assertEquals(R.style.Theme_Taxido, attrs.getResourceId(2, 0))
            } finally { attrs.recycle() }
            val logo = context.resources.getDrawable(R.drawable.splash_logo, theme) as BitmapDrawable
            val density = context.resources.displayMetrics.density
            assertEquals(288f, logo.intrinsicWidth / density, 1f)
            assertEquals(288f, logo.intrinsicHeight / density, 1f)
        }
    }

    @Test fun manifestUsesAdaptiveLauncherAndRoundIcons() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Android itself reports android:roundIcon as the app icon on devices configured for round icons.
        val system = android.content.res.Resources.getSystem()
        val id = system.getIdentifier("config_useRoundIcon", "bool", "android")
        val round = id != 0 && system.getBoolean(id)
        assertEquals(if (round) R.mipmap.ic_launcher_round else R.mipmap.ic_launcher, context.applicationInfo.icon)
        assertTrue(context.getDrawable(R.mipmap.ic_launcher) is AdaptiveIconDrawable)
        assertTrue(context.getDrawable(R.mipmap.ic_launcher_round) is AdaptiveIconDrawable)
        assertEquals(Color.rgb(1, 1, 1), context.getColor(R.color.launcher_background))
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            assertNotNull((context.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable).monochrome)
        }
    }

    /** The drop-off is a square centred on the place, unlike the round pickup. */
    @Test fun destinationMarkerIsASquareCentredOnThePlace() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val square = eu.taxido.customer.core.maps.pinBitmap(context, R.drawable.destination_marker)
        val ring = eu.taxido.customer.core.maps.pinBitmap(context, R.drawable.pickup_marker)
        assertEquals(square.width, square.height)
        assertEquals(context.getColor(R.color.marker_ink), square.getPixel(square.width / 2, square.height / 2))
        val corner = square.width / 6
        assertTrue(Color.alpha(square.getPixel(corner, corner)) > 127)
        assertEquals(0, Color.alpha(ring.getPixel(corner, corner)))
    }
}
