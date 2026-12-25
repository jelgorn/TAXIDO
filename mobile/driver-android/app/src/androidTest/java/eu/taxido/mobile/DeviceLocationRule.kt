package eu.taxido.mobile

import android.Manifest
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.concurrent.thread
import org.junit.rules.ExternalResource

/** A granted precise location with fresh synthetic GPS fixes: what a driver's phone provides when ready. */
class DeviceLocationRule : ExternalResource() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val manager get() = instrumentation.targetContext.getSystemService(LocationManager::class.java)
    @Volatile private var running = false
    private var feed: Thread? = null

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }

    override fun before() {
        val app = instrumentation.targetContext.packageName
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS).filter {
            // Android 10 has no notification permission to grant.
            android.os.Build.VERSION.SDK_INT >= 33 || it != Manifest.permission.POST_NOTIFICATIONS }) instrumentation.uiAutomation.grantRuntimePermission(app, permission)
        shell("appops set $app android:mock_location allow")
        // A killed run leaves its provider behind and Android 10 refuses to add it twice.
        runCatching { manager.removeTestProvider(LocationManager.GPS_PROVIDER) }
        manager.addTestProvider(LocationManager.GPS_PROVIDER, false, false, false, false, false, true, true,
            ProviderProperties.POWER_USAGE_LOW, ProviderProperties.ACCURACY_FINE)
        manager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        running = true
        feed = thread {
            while (running) {
                manager.setTestProviderLocation(LocationManager.GPS_PROVIDER, Location(LocationManager.GPS_PROVIDER).apply {
                    latitude = 48.1235; longitude = 17.1235; accuracy = 10f
                    time = System.currentTimeMillis(); // Android 10 refuses a mock fix that looks newer than the system clock.
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - 10_000_000
                })
                try { Thread.sleep(2_000) } catch (_: InterruptedException) { }
            }
        }
    }

    override fun after() {
        running = false
        feed?.interrupt(); feed?.join()
        manager.removeTestProvider(LocationManager.GPS_PROVIDER)
        shell("appops set ${instrumentation.targetContext.packageName} android:mock_location default")
    }
}
