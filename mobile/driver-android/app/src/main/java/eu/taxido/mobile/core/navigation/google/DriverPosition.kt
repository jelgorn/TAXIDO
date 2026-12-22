package eu.taxido.mobile.core.navigation.google

import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import eu.taxido.mobile.R

/** GPS bearing is noise while standing, so the marker keeps pointing where the car last drove. */
internal fun heading(previous: Float, hasBearing: Boolean, bearing: Float, speedMetersPerSecond: Float) =
    if (hasBearing && speedMetersPerSecond >= 1.5f) bearing else previous

/**
 * The driver's own position on the browsing map, drawn instead of the SDK's blue dot.
 * Display only: it listens while the screen is resumed and never stores, uploads or starts a shift.
 */
internal class DriverPosition(private val activity: ComponentActivity) : LocationListener {
    private val manager = activity.getSystemService(LocationManager::class.java)
    private var map: GoogleMap? = null
    private var marker: Marker? = null
    private var latest: Location? = null
    private var bearing = 0f
    private var follow = true
    private var listening = false

    fun attach(map: GoogleMap) {
        this.map = map
        map.setOnCameraMoveStartedListener { reason ->
            if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) follow = false
        }
        latest?.let(::draw) ?: cached()?.let {
            latest = it
            // An old cached position may aim the camera, but must not be shown as where the car is.
            if (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120_000_000_000L) draw(it)
        }
    }

    fun listen() {
        if (listening) return
        try {
            manager?.getProviders(true)?.filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
                ?.forEach { manager.requestLocationUpdates(it, 1_000L, 0f, this, Looper.getMainLooper()) }
            listening = true
        } catch (_: SecurityException) { }
    }

    fun stop() {
        manager?.removeUpdates(this)
        listening = false
    }

    fun remove() {
        stop()
        marker?.remove()
        marker = null
        map = null
    }

    /** Centres now on what is known, and once more on the first fix if nothing is, unless the driver drags the map. */
    fun centre(animate: Boolean) {
        follow = true
        val known = latest ?: cached() ?: return
        move(known, animate)
        if (latest != null && marker != null) follow = false
    }

    override fun onLocationChanged(location: Location) {
        val previous = latest
        // A coarse network fix must not pull the marker away from a recent satellite fix.
        if (location.provider == LocationManager.NETWORK_PROVIDER && previous?.provider == LocationManager.GPS_PROVIDER &&
            location.elapsedRealtimeNanos - previous.elapsedRealtimeNanos < 10_000_000_000L) return
        latest = location
        bearing = heading(bearing, location.hasBearing(), location.bearing, location.speed)
        draw(location)
        if (follow && map != null) { follow = false; move(location, animate = true) }
    }

    @Deprecated("Required before API 30")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    private fun cached(): Location? = try {
        manager?.getProviders(true)?.mapNotNull(manager::getLastKnownLocation)?.maxByOrNull { it.elapsedRealtimeNanos }
    } catch (_: SecurityException) { null }

    private fun move(location: Location, animate: Boolean) {
        val target = CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), 15f)
        if (animate && android.animation.ValueAnimator.areAnimatorsEnabled()) map?.animateCamera(target, 600, null)
        else map?.moveCamera(target)
    }

    private fun draw(location: Location) {
        val map = map ?: return
        val position = LatLng(location.latitude, location.longitude)
        marker?.let { it.position = position; it.rotation = bearing } ?: run {
            val drawable = requireNotNull(activity.getDrawable(R.drawable.driver_position))
            val bitmap = android.graphics.Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, android.graphics.Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(android.graphics.Canvas(bitmap))
            marker = map.addMarker(MarkerOptions().position(position).icon(BitmapDescriptorFactory.fromBitmap(bitmap))
                .anchor(0.5f, 0.5f).flat(true).rotation(bearing).zIndex(2f).title("Vaša poloha"))
        }
    }
}
