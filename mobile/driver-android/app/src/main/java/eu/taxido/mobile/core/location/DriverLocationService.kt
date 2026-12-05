package eu.taxido.mobile.core.location

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.lifecycle.Lifecycle
import eu.taxido.mobile.R
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication

/** No boot/push entry point, binder, credentials or persisted consent. */
class DriverLocationService : Service() {
    companion object {
        const val CHANNEL = "driver_shift_location_v1"
        const val NOTIFICATION = 2002
        private const val START = "eu.taxido.mobile.SHIFT_START"
        private const val STOP = "eu.taxido.mobile.SHIFT_STOP"
        fun problem(context: Context): LocationStatus? {
            val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!fine) return if (coarse) LocationStatus.INACCURATE else LocationStatus.DENIED
            val manager = context.getSystemService(LocationManager::class.java)
            return try {
                val providers = listOfNotNull(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER.takeIf { fine })
                    .filter { it in manager.allProviders }
                when {
                    Build.VERSION.SDK_INT >= 28 && !manager.isLocationEnabled -> LocationStatus.DISABLED
                    providers.isEmpty() -> LocationStatus.UNAVAILABLE
                    providers.none { manager.isProviderEnabled(it) } -> LocationStatus.DISABLED
                    else -> null
                }
            } catch (_: SecurityException) { LocationStatus.DENIED }
        }
        fun start(activity: MainActivity, shift: DriverShift, shareWithCustomer: Boolean = false) {
            if (!shift.requestStart(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), shareWithCustomer)) return
            promote(activity, shift)
        }
        suspend fun startRide(activity: MainActivity, shift: DriverShift, bookingId: java.util.UUID): Boolean {
            if (problem(activity) != null) {
                shift.stop(ShiftStatus.SERVICE_INTERRUPTED, "Poloha zariadenia nie je dostupná. Skontrolujte GPS a oprávnenie.")
                return false
            }
            if (!shift.requestRideStart(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), true, bookingId)) return false
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                shift.stop(ShiftStatus.SERVICE_INTERRUPTED); return false
            }
            return shift.state.value.status != ShiftStatus.STARTING || promote(activity, shift)
        }
        private fun promote(activity: MainActivity, shift: DriverShift): Boolean {
            try {
                activity.startForegroundService(Intent(activity, DriverLocationService::class.java).setAction(START))
                return true
            } catch (_: SecurityException) {
                shift.stop(ShiftStatus.SERVICE_INTERRUPTED, "Android nepovolil prístup k polohe.")
            } catch (_: IllegalStateException) { // Includes API 31 ForegroundServiceStartNotAllowedException.
                shift.stop(ShiftStatus.SERVICE_INTERRUPTED, "Android odmietol štart služby. Skúste nový vedomý štart z aplikácie.")
            }
            return false
        }
    }
    private var shift: DriverShift? = null
    private var stopAction: String? = null
    private var stopCustomerAction: String? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action != null && intent.component?.className == javaClass.name) {
            when (action) {
                stopAction -> { shift?.stop(); stopSelf(); return START_NOT_STICKY }
                stopCustomerAction -> { shift?.stopCustomerSharing(); return START_NOT_STICKY }
            }
        }
        if (action != START) {
            if (shift == null) stopSelf()
            return START_NOT_STICKY // A previous service/account's stop PendingIntent cannot stop this service.
        }
        val current = (application as TaxidoApplication).currentShift
        if (current === shift && current?.state?.value?.status in setOf(ShiftStatus.RUNNING, ShiftStatus.NETWORK)) return START_NOT_STICKY
        if (current?.state?.value?.status != ShiftStatus.STARTING || problem(this) != null) {
            current?.takeIf { it.state.value.status == ShiftStatus.STARTING }?.stop(ShiftStatus.SERVICE_INTERRUPTED)
            stopSelf(); return START_NOT_STICKY
        }
        shift = current
        current.onStop = { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Služba vodiča — poloha", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Zdieľanie polohy pre vyhľadávanie jázd počas vedome spustenej služby."
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
            requireNotNull(manager.getNotificationChannel(CHANNEL))
            val open = PendingIntent.getActivity(this, NOTIFICATION, Intent(this, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            stopAction = "$STOP:${java.util.UUID.randomUUID()}"
            val stop = PendingIntent.getService(this, NOTIFICATION, Intent(this, DriverLocationService::class.java).setAction(stopAction),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val ride = current.purpose == TrackingPurpose.ACTIVE_RIDE
            val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_offer_notification)
                .setContentTitle(if (ride) getString(R.string.ride_tracking_notification_title) else "TAXIDO — služba vodiča je aktívna")
                .setContentText("Poloha počas vašej služby. Zdieľanie môžete kedykoľvek zastaviť.")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            if (current.automaticTracking) {
                stopCustomerAction = "$STOP:${java.util.UUID.randomUUID()}"
                val stopCustomer = PendingIntent.getService(this, NOTIFICATION,
                    Intent(this, DriverLocationService::class.java).setAction(stopCustomerAction),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                notification.addAction(Notification.Action.Builder(null, "Zastaviť zdieľanie", stopCustomer).build())
            }
            val stopTitle = if (current.automaticTracking) "Zastaviť GPS službu" else "Zastaviť zdieľanie"
            notification.addAction(Notification.Action.Builder(null, stopTitle, stop).build())
            ServiceCompat.startForeground(this, NOTIFICATION, notification.build(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            if (!current.activate()) current.stop(ShiftStatus.SERVICE_INTERRUPTED)
        } catch (_: RuntimeException) {
            current.stop(ShiftStatus.SERVICE_INTERRUPTED, "Systém nepotvrdil spustenie služby a notifikácie.")
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        shift?.let { current ->
            current.onStop = {}
            if (current.state.value.active) current.stop(ShiftStatus.SERVICE_INTERRUPTED, "Android ukončil službu; začnite ju vedome znovu.")
        }
        shift = null
        stopAction = null
        stopCustomerAction = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
