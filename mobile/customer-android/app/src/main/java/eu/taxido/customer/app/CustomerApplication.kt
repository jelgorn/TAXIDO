package eu.taxido.customer.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import eu.taxido.customer.BuildConfig
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.MobileHttpApi
import eu.taxido.customer.core.security.androidSessionStore
import eu.taxido.customer.core.security.androidBookingStore
import eu.taxido.customer.feature.booking.BookingCommands
import eu.taxido.customer.feature.authentication.AccountRepository
import eu.taxido.customer.feature.profile.ProfileRepository
import eu.taxido.customer.feature.quote.QuoteRepository
import eu.taxido.customer.feature.places.GooglePlacesProvider
import eu.taxido.customer.core.location.AndroidCustomerLocationProvider
import eu.taxido.customer.core.maps.GoogleCustomerMapAdapter
import eu.taxido.customer.core.push.AndroidPush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class CustomerApplication : Application() {
    var auth: AuthRepository? = null
        private set
    var accounts: AccountRepository? = null
        private set
    var profiles: ProfileRepository? = null
        private set
    var quotes: QuoteRepository? = null
    var rideOptions: eu.taxido.customer.feature.rideoptions.RideOptionsClient? = null
        private set
    var bookings: BookingCommands? = null
        private set
    internal var realtime: eu.taxido.customer.feature.booking.CustomerRealtime? = null
        private set
    internal var push: AndroidPush? = null
        private set
    internal val routeDrafts by lazy { eu.taxido.customer.core.security.androidRouteDraftStore(this) }
    val places by lazy { GooglePlacesProvider(this, BuildConfig.GOOGLE_KEY) }
    val location by lazy { AndroidCustomerLocationProvider(this) }
    val map by lazy { GoogleCustomerMapAdapter(BuildConfig.GOOGLE_KEY.isNotEmpty()) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun startSession(repository: AuthRepository) {
        // A synthetic benchmark's tools also start this process for a broadcast and kill it at once, which would
        // interrupt the one-use token rotation and sign the measured account out. There the first screen starts it.
        if (BuildConfig.BUILD_TYPE != "benchmark" || !BuildConfig.LOCAL_MEASUREMENT) {
            scope.launch { repository.bootstrap() }
            return
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                unregisterActivityLifecycleCallbacks(this)
                scope.launch { repository.bootstrap() }
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.API_BASE_URL.isEmpty()) return
        val api = try { MobileHttpApi(BuildConfig.API_BASE_URL, BuildConfig.LOCAL_MEASUREMENT) } catch (_: IllegalArgumentException) { return }
        auth = AuthRepository(api, androidSessionStore(this)).also {
            accounts = AccountRepository(api)
            profiles = ProfileRepository(it)
            if (BuildConfig.CUSTOMER_SSE_ENABLED) realtime = eu.taxido.customer.feature.booking.CustomerRealtime(it, requireNotNull(profiles),
                CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate), trackingEnabled = BuildConfig.CUSTOMER_TRACKING_SSE_ENABLED)
            quotes = QuoteRepository(it)
            rideOptions = eu.taxido.customer.feature.rideoptions.RideOptionsClient(api)
            bookings = BookingCommands(it, androidBookingStore(this))
            push = AndroidPush(this, it, api)
            startSession(it)
        }
    }
}
