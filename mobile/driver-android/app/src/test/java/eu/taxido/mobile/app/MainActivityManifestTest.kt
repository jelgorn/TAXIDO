package eu.taxido.mobile.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityManifestTest {
    /** A recreated activity buys the running navigation destination again. */
    @Test fun rotationAndThemeChangeKeepTheActivity() {
        val handled = Regex("android:configChanges=\"([^\"]+)\"").find(File("src/main/AndroidManifest.xml").readText())
            ?.groupValues?.get(1)?.split('|').orEmpty()
        assertTrue(handled.containsAll(listOf("orientation", "screenSize", "screenLayout", "smallestScreenSize", "uiMode")))
    }
}
