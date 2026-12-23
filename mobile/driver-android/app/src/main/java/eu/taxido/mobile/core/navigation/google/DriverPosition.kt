package eu.taxido.mobile.core.navigation.google

import android.animation.ValueAnimator
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.animation.LinearInterpolator
import androidx.activity.ComponentActivity
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import eu.taxido.mobile.R

/** The last direction the car was really driving in, and when that was. */
internal data class Heading(val degrees: Float, val confirmedNanos: Long)

/**
 * GPS bearing is noise while standing, so the marker keeps pointing where the car last drove.
 * It takes a clear movement to get a direction and only a crawl to keep it, so slow traffic does not
 * flip between arrow and dot. Null (a dot) before the first movement and after a long stand:
 * an unknown heading is never drawn as north. The phone's compass is deliberately not used.
 */
internal fun heading(previous: Heading?, hasBearing: Boolean, bearing: Float, speedMetersPerSecond: Float, nowNanos: Long): Heading? {
    val known = previous?.takeIf { nowNanos - it.confirmedNanos < 180_000_000_000L }
    val needed = if (known == null) 2f else 1f
    return if (hasBearing && speedMetersPerSecond >= needed) Heading(bearing, nowNanos) else known
}

/** Turns the shorter way round, also across north. [fraction] 0..1, result 0 until 360. */
internal fun turned(from: Float, to: Float, fraction: Float): Float {
    val shortest = ((to - from) % 360f + 540f) % 360f - 180f
    return ((from + shortest * fraction) % 360f + 360f) % 360f
}

internal enum class PositionAge { CURRENT, STALE, LOST }

/** A driving car is somewhere else after a few seconds; after two minutes the place says nothing about it. */
internal fun positionAge(ageNanos: Long): PositionAge = when {
    ageNanos < 15_000_000_000L -> PositionAge.CURRENT
    ageNanos < 120_000_000_000L -> PositionAge.STALE
    else -> PositionAge.LOST
}

/**
 * The driver's own position on the browsing map, drawn instead of the SDK's blue dot.
 * Display only: it listens while the screen is resumed and never stores, uploads or starts a shift.
 */
internal class DriverPosition(
    private val activity: ComponentActivity,
    /** False during guidance: the navigation camera follows the car by itself. */
    private val ownsCamera: Boolean = true,
) : LocationListener {
    private val manager = activity.getSystemService(LocationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val ageing = Runnable { latest?.let(::draw) }
    private val arrow by lazy { icon(R.drawable.driver_position) }
    private val still by lazy { icon(R.drawable.driver_position_still) }
    private var map: GoogleMap? = null
    private var marker: Marker? = null
    private var directed = false
    private var moving: ValueAnimator? = null
    private var latest: Location? = null
    private var bearing: Heading? = null
    private var follow = true
    private var cameraAt: Location? = null
    private var listening = false

    fun attach(map: GoogleMap) {
        this.map = map
        if (ownsCamera) map.setOnCameraMoveStartedListener { reason ->
            if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) follow = false
        }
        if (latest == null) latest = cached()
        latest?.let(::draw)
    }

    fun listen() {
        if (listening) return
        // After a pause the car may stand elsewhere and point elsewhere.
        latest?.let {
            if (age(it) == PositionAge.LOST) bearing = null
            draw(it)
        }
        try {
            manager?.getProviders(false)?.filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
                ?.forEach { manager.requestLocationUpdates(it, 1_000L, 0f, this, Looper.getMainLooper()) }
            listening = true
        } catch (_: SecurityException) { }
    }

    fun stop() {
        manager?.removeUpdates(this)
        main.removeCallbacks(ageing)
        moving?.cancel()
        listening = false
    }

    fun remove() {
        stop()
        marker?.remove()
        marker = null
        map = null
    }

    /** Centres on what is known and follows the car again until the driver moves the map. */
    fun centre(animate: Boolean) {
        follow = true
        cameraAt = null
        (latest ?: cached())?.let { move(it, animate) }
    }

    override fun onLocationChanged(location: Location) {
        val previous = latest
        // A coarse network fix must not pull the marker away from a recent satellite fix.
        if (location.provider == LocationManager.NETWORK_PROVIDER && previous?.provider == LocationManager.GPS_PROVIDER &&
            location.elapsedRealtimeNanos - previous.elapsedRealtimeNanos < 10_000_000_000L) return
        latest = location
        // After a gap in the positions the car may have turned unseen.
        if (previous != null && age(previous) != PositionAge.CURRENT) bearing = null
        bearing = heading(bearing, location.hasBearing(), location.bearing, location.speed, location.elapsedRealtimeNanos)
        // Some fixes carry no speed; a move clearly longer than the inaccuracy still shows which way the car drives.
        if (location.speed < 1f && previous != null && previous.distanceTo(location) >= maxOf(5f, location.accuracy))
            bearing = Heading(previous.bearingTo(location), location.elapsedRealtimeNanos)
        draw(location)
        if (follow && map != null) move(location, animate = true)
    }

    @Deprecated("Required before API 30")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    private fun cached(): Location? = try {
        manager?.getProviders(true)?.mapNotNull(manager::getLastKnownLocation)?.maxByOrNull { it.elapsedRealtimeNanos }
    } catch (_: SecurityException) { null }

    private fun age(location: Location) = positionAge(SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos)

    /** The first move sets the zoom; later ones keep the zoom and skip movements too small to see. */
    private fun move(location: Location, animate: Boolean) {
        if (!ownsCamera) return
        val previous = cameraAt
        if (previous != null && previous.distanceTo(location) < 10f) return
        cameraAt = location
        val target = LatLng(location.latitude, location.longitude)
        val update = if (previous == null) CameraUpdateFactory.newLatLngZoom(target, 15f) else CameraUpdateFactory.newLatLng(target)
        if (animate && ValueAnimator.areAnimatorsEnabled()) map?.animateCamera(update, 600, null)
        else map?.moveCamera(update)
    }

    /** Fresh with a heading: arrow. Standing since the start, or stale: a dot without direction, faded when stale. Lost: nothing. */
    private fun draw(location: Location) {
        val map = map ?: return
        main.removeCallbacks(ageing)
        val age = age(location)
        if (age == PositionAge.LOST) {
            moving?.cancel()
            marker?.remove()
            marker = null
            return
        }
        main.postDelayed(ageing, 5_000L)
        val position = LatLng(location.latitude, location.longitude)
        val heading = bearing?.degrees?.takeIf { age == PositionAge.CURRENT }
        val shown = marker ?: map.addMarker(MarkerOptions().position(position).icon(if (heading == null) still else arrow)
            .anchor(0.5f, 0.5f).flat(true).rotation(heading ?: 0f).zIndex(2f))?.also { marker = it; directed = heading != null } ?: return
        moving?.cancel()
        shown.alpha = if (age == PositionAge.STALE) .55f else 1f
        shown.title = if (age == PositionAge.STALE) "Posledná známa poloha" else "Vaša poloha"
        val hadDirection = directed
        if (hadDirection != (heading != null)) {
            directed = heading != null
            shown.setIcon(if (heading == null) still else arrow)
        }
        val from = shown.position
        val fromRotation = shown.rotation
        val rotation = heading ?: 0f
        val distance = FloatArray(1).also { Location.distanceBetween(from.latitude, from.longitude, position.latitude, position.longitude, it) }[0]
        // A long jump is a new place, not a movement; a dot has nothing to turn.
        if (distance > 200f || distance == 0f && fromRotation == rotation || !ValueAnimator.areAnimatorsEnabled()) {
            shown.position = position
            shown.rotation = rotation
        } else moving = ValueAnimator.ofFloat(0f, 1f).setDuration(600).apply {
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (marker !== shown) return@addUpdateListener
                val part = it.animatedFraction
                shown.position = LatLng(from.latitude + (position.latitude - from.latitude) * part,
                    from.longitude + (position.longitude - from.longitude) * part)
                shown.rotation = if (heading == null || !hadDirection) rotation else turned(fromRotation, heading, part)
            }
            start()
        }
    }

    private fun icon(resource: Int): BitmapDescriptor {
        val drawable = requireNotNull(activity.getDrawable(resource))
        val bitmap = android.graphics.Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, android.graphics.Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(android.graphics.Canvas(bitmap))
        return BitmapDescriptorFactory.fromBitmap(bitmap)
    }
}
