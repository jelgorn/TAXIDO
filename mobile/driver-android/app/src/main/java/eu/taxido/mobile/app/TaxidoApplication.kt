package eu.taxido.mobile.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.R
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.security.androidSessionStore
import eu.taxido.mobile.core.security.AndroidAtomicBlob
import eu.taxido.mobile.core.security.AndroidSecretKeyProvider
import eu.taxido.mobile.feature.offers.AccountCommandStore
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.EncryptedCommandStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TaxidoApplication : Application() {
    var auth: AuthRepository? = null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val locationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val offerSound by lazy { eu.taxido.mobile.feature.offers.OfferSound(this) }
    private val locationPipeline = kotlinx.coroutines.sync.Mutex()
    var currentShift: eu.taxido.mobile.core.location.DriverShift? = null
        private set
    fun driverShift(repository: eu.taxido.mobile.feature.driver.DriverRepository): eu.taxido.mobile.core.location.DriverShift {
        currentShift?.takeIf { it.repository.identity == repository.identity && it.repository.epoch == repository.epoch }?.let { return it }
        currentShift?.close()
        return eu.taxido.mobile.core.location.DriverShift(repository, eu.taxido.mobile.core.location.AndroidLocationSource(this),
            eu.taxido.mobile.core.location.AndroidLocationClock(), driverCommands, locationScope,
            { eu.taxido.mobile.core.location.DriverLocationService.problem(this) },
            rideTrackingEnabled = BuildConfig.RIDE_TRACKING_ENABLED,
            trackingGrantEnabled = BuildConfig.TRACKING_GRANT_ENABLED, pipeline = locationPipeline,
            adaptiveGpsEnabled = BuildConfig.LOCAL_MEASUREMENT && BuildConfig.ADAPTIVE_GPS_ENABLED,
            announceOffer = { offerSound.play() },
            mapPreviewEnabled = BuildConfig.DEBUG && resources.getBoolean(R.bool.driver_demo_map),
            trace = if (BuildConfig.DEBUG) ({ message -> android.util.Log.d("TaxidoLocation", message); Unit }) else null).also { currentShift = it }
    }
    val driverCommands by lazy {
        val keys = AndroidSecretKeyProvider("taxido.driver-command.v1")
        fun journal(name: String) = EncryptedCommandStore(AndroidAtomicBlob(File(noBackupFilesDir, name)), keys)
        val shared = journal("driver-command.v1")
        DriverCommands({ account -> AccountCommandStore(account, shared, journal("driver-command-$account.v1")) }, Dispatchers.IO)
    }
    /** A hint only: the session coordinator decides whether a failing read is worth retrying now. */
    private fun observeConnectivity() {
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var usable: Network? = null
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    if (usable == network) usable = null
                } else if (usable != network) {
                    usable = network
                    locationScope.launch { auth?.retryInterrupted(); currentShift?.coordinator?.connectivityRestored() }
                }
            }
            override fun onLost(network: Network) { if (usable == network) usable = null }
        })
    }
    override fun onCreate() {
        super.onCreate()
        // Empty/invalid local configuration shows a setup screen, never a production fallback.
        if (BuildConfig.API_BASE_URL.isEmpty()) return
        val api = try { MobileHttpApi(BuildConfig.API_BASE_URL, BuildConfig.LOCAL_MEASUREMENT,
            device = eu.taxido.mobile.core.security.androidDeviceTokenStore(this)) } catch (_: IllegalArgumentException) { return }
        auth = AuthRepository(api, androidSessionStore(this)).also { repository ->
            scope.launch { repository.bootstrap() }
            scope.launch { repository.recoverWhenUnavailable() }
        }
        observeConnectivity()
    }
}
