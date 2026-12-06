package eu.taxido.mobile.app

import android.app.Application
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.R
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.security.androidSessionStore
import eu.taxido.mobile.core.security.AndroidAtomicBlob
import eu.taxido.mobile.core.security.AndroidSecretKeyProvider
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.EncryptedCommandStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TaxidoApplication : Application() {
    var push: eu.taxido.mobile.core.push.AndroidPush? = null
        private set
    var auth: AuthRepository? = null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val locationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val locationPipeline = kotlinx.coroutines.sync.Mutex()
    var currentShift: eu.taxido.mobile.core.location.DriverShift? = null
        private set
    fun driverShift(repository: eu.taxido.mobile.feature.driver.DriverRepository): eu.taxido.mobile.core.location.DriverShift {
        currentShift?.takeIf { it.repository.identity == repository.identity && it.repository.epoch == repository.epoch }?.let { return it }
        currentShift?.close()
        return eu.taxido.mobile.core.location.DriverShift(repository, eu.taxido.mobile.core.location.AndroidLocationSource(this),
            eu.taxido.mobile.core.location.AndroidLocationClock(), driverCommands, locationScope,
            { eu.taxido.mobile.core.location.DriverLocationService.problem(this) },
            rideTrackingEnabled = BuildConfig.DEBUG && BuildConfig.RIDE_TRACKING_ENABLED,
            trackingGrantEnabled = BuildConfig.DEBUG && BuildConfig.TRACKING_GRANT_ENABLED, pipeline = locationPipeline,
            adaptiveGpsEnabled = BuildConfig.DEBUG && BuildConfig.ADAPTIVE_GPS_ENABLED,
            mapPreviewEnabled = BuildConfig.DEBUG && resources.getBoolean(R.bool.driver_demo_map),
            trace = if (BuildConfig.DEBUG) ({ message -> android.util.Log.d("TaxidoLocation", message); Unit }) else null).also { currentShift = it }
    }
    val driverCommands by lazy { DriverCommands(EncryptedCommandStore(
        AndroidAtomicBlob(File(noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1")),
        Dispatchers.IO) }
    override fun onCreate() {
        super.onCreate()
        // Empty/invalid local configuration shows a setup screen, never a production fallback.
        if (BuildConfig.API_BASE_URL.isEmpty()) return
        val api = try { MobileHttpApi(BuildConfig.API_BASE_URL, BuildConfig.DEBUG) } catch (_: IllegalArgumentException) { return }
        auth = AuthRepository(api, androidSessionStore(this)).also { repository ->
            push = eu.taxido.mobile.core.push.AndroidPush(this, repository, api)
            scope.launch { repository.bootstrap() }
        }
    }
}
