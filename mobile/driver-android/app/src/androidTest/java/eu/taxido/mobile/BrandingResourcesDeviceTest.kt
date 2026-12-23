package eu.taxido.mobile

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
                assertEquals(if (android.os.Build.VERSION.SDK_INT >= 31) R.drawable.splash_wink else R.drawable.splash_logo, attrs.getResourceId(1, 0))
                assertEquals(R.style.Theme_Taxido, attrs.getResourceId(2, 0))
            } finally { attrs.recycle() }
            val logo = context.resources.getDrawable(R.drawable.splash_logo, theme) as BitmapDrawable
            val density = context.resources.displayMetrics.density
            assertEquals(288f, logo.intrinsicWidth / density, 1f)
            assertEquals(288f, logo.intrinsicHeight / density, 1f)
        }
    }

    /** The complete picture comes first, so a fast start may cut the wink anywhere; it is short and plays once. */
    @Test fun winkStartsAndEndsOnTheCompletePicture() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 31)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wink = context.getDrawable(R.drawable.splash_wink) as android.graphics.drawable.AnimationDrawable
        assertTrue(wink.isOneShot)
        assertTrue((0 until wink.numberOfFrames).sumOf(wink::getDuration) <= 1_000)
        fun pixels(index: Int) = (wink.getFrame(index) as BitmapDrawable).bitmap
        assertTrue(pixels(0).sameAs(pixels(wink.numberOfFrames - 1)))
        assertFalse(pixels(0).sameAs(pixels(wink.numberOfFrames / 2)))
        for (index in 0 until wink.numberOfFrames) assertEquals(Color.BLACK, pixels(index).getPixel(0, 0))
    }

    @Test fun manifestUsesAdaptiveLauncherAndRoundIcons() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Android reports the round icon here on devices whose launcher asks for round ones.
        val system = android.content.res.Resources.getSystem()
        val round = system.getIdentifier("config_useRoundIcon", "bool", "android").let { it != 0 && system.getBoolean(it) }
        assertEquals(if (round) R.mipmap.ic_launcher_round else R.mipmap.ic_launcher, context.applicationInfo.icon)
        assertTrue(context.getDrawable(R.mipmap.ic_launcher) is AdaptiveIconDrawable)
        assertEquals(Color.parseColor("#FFD101"), context.getColor(R.color.launcher_background))
        assertTrue(context.getDrawable(R.mipmap.ic_launcher_round) is AdaptiveIconDrawable)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            assertNotNull((context.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable).monochrome)
        }
    }
}
