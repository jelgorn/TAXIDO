package eu.taxido.mobile

import android.Manifest
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.core.location.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule

/** The host prepares denied grants before this instrumentation process and restores them after it exits. */
class AndroidLocationPermissionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun deniedApproximateDisabledAndPrecisePlatformSample() = runBlocking {
        val i = InstrumentationRegistry.getInstrumentation(); val context = i.targetContext
        val manager = context.getSystemService(LocationManager::class.java)
        val previouslyEnabled = if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
            else manager.allProviders.any(manager::isProviderEnabled)
        fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        assertFalse(granted(Manifest.permission.ACCESS_FINE_LOCATION)); assertFalse(granted(Manifest.permission.ACCESS_COARSE_LOCATION))
        val denied = withTimeout(5000) { AndroidLocationSource(context).events().first() }
        assertEquals(LocationStatus.DENIED, (denied as LocationEvent.Status).value)
        i.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        assertTrue(granted(Manifest.permission.ACCESS_COARSE_LOCATION)); assertFalse(granted(Manifest.permission.ACCESS_FINE_LOCATION))
        val intervals = MutableStateFlow(8_000L)
        val adaptiveDenied = withTimeout(5000) { AndroidLocationSource(context).events(intervals).first() }
        assertEquals(LocationStatus.DENIED, (adaptiveDenied as LocationEvent.Status).value)
        suspend fun services(enabled: Boolean) {
            ParcelFileDescriptor.AutoCloseInputStream(i.uiAutomation.executeShellCommand("cmd location set-location-enabled $enabled")).use { it.readBytes() }
            if (Build.VERSION.SDK_INT >= 28) withTimeout(3000) {
                while (context.getSystemService(LocationManager::class.java).isLocationEnabled != enabled) delay(20)
            }
        }
        try {
            services(false)
            val disabled = withTimeout(5000) { AndroidLocationSource(context).events().first() }
            assertEquals(LocationStatus.DISABLED, (disabled as LocationEvent.Status).value)
            services(true)
            i.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
            assertTrue(granted(Manifest.permission.ACCESS_FINE_LOCATION))
            val sample = withTimeout(15000) { AndroidLocationSource(context).events().filterIsInstance<LocationEvent.Sample>().first().value }
            assertTrue(sample.accuracyMeters > 0); assertTrue(sample.elapsedRealtimeNanos > 0)
            val adaptive = withTimeout(15000) {
                AndroidLocationSource(context).events(intervals).filterIsInstance<LocationEvent.Sample>().first().value
            }
            assertTrue(adaptive.accuracyMeters > 0); assertTrue(adaptive.elapsedRealtimeNanos > 0)
        } finally { services(previouslyEnabled) }
        // The synthetic emulator measurement is never emitted into assertion messages or screenshots.
    }
}
