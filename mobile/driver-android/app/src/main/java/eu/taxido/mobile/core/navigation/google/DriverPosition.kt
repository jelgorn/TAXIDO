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

/**
 * GPS bearing is noise while standing, so the vehicle keeps pointing where it last drove, however long it stands.
 * It takes a clear movement to get a direction and only a crawl to turn it. Null (a dot) before the first movement:
 * an unknown heading is never drawn as north. The phone's compass is deliberately not used.
 */
internal fun heading(previous: Float?, hasBearing: Boolean, bearing: Float, speedMetersPerSecond: Float): Float? {
    val needed = if (previous == null) 2f else 1f
    return if (hasBearing && bearing.isFinite() && speedMetersPerSecond >= needed) bearing else previous
}

/** Further than this between two fixes is a new place, not a movement: nothing glides there and nothing points there. */
internal const val JUMP_METERS = 200f

/**
 * A fix without a speed still shows which way the car drives, once it moved clearly further than both fixes may be off.
 * A fix that does say the car stands is believed, so jitter never turns it. Satellite and network fixes are off by
 * different amounts, so the way from one to the other says nothing, and neither does a jump.
 */
internal fun showsDirection(hasSpeed: Boolean, sameSource: Boolean, movedMeters: Float, accuracyMeters: Float): Boolean =
    !hasSpeed && sameSource && movedMeters >= maxOf(5f, accuracyMeters) && movedMeters <= JUMP_METERS

/** Without positions for a while, or after a jump, the car may have turned unseen, unless it still stands in the same place. */
internal fun sameDirectionAfterGap(movedMeters: Float, accuracyMeters: Float): Boolean =
    movedMeters < maxOf(10f, accuracyMeters)

/** The vehicle arrives about when the next fix does, so it does not stop between fixes a second apart. */
internal fun glideMillis(betweenFixesNanos: Long): Long = (betweenFixesNanos / 1_000_000L).coerceIn(300L, 1_500L)

/** What shows the driver's own position; never two things at once. */
internal enum class OwnPosition { NONE, VEHICLE, NAVIGATION_SDK }

/**
 * The Navigation SDK draws and road-snaps its own indicator during guidance and has no way to change its look
 * (checked for 8.0.0), so guidance keeps it and the TAXIDO vehicle belongs to the browsing map only.
 */
internal fun ownPosition(browsing: Boolean, locationAllowed: Boolean): OwnPosition = when {
    !locationAllowed -> OwnPosition.NONE
    browsing -> OwnPosition.VEHICLE
    else -> OwnPosition.NAVIGATION_SDK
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
internal class DriverPosition(private val activity: ComponentActivity) : LocationListener {
    private val manager = activity.getSystemService(LocationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val ageing = Runnable { latest?.let(::draw) }
    private val vehicle by lazy { icon(R.drawable.navigation_vehicle) }
    private val still by lazy { icon(R.drawable.driver_position_still) }
    private var map: GoogleMap? = null
    private var marker: Marker? = null
    private var directed = false
    private var moving: ValueAnimator? = null
    private var latest: Location? = null
    private var bearing: Float? = null
    private var glide = 0L
    private var follow = true
    private var cameraAt: Location? = null
    private var listening = false

    fun attach(map: GoogleMap) {
        this.map = map
        map.setOnCameraMoveStartedListener { reason ->
            if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) follow = false
        }
        if (latest == null) latest = cached()
        latest?.let(::draw)
    }

    fun listen() {
        if (listening) return
        latest?.let(::draw)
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
        // A late fix would drive the car backwards.
        if (previous != null && location.elapsedRealtimeNanos < previous.elapsedRealtimeNanos) return
        // A coarse network fix must not pull the marker away from a recent satellite fix.
        if (location.provider == LocationManager.NETWORK_PROVIDER && previous?.provider == LocationManager.GPS_PROVIDER &&
            location.elapsedRealtimeNanos - previous.elapsedRealtimeNanos < 10_000_000_000L) return
        latest = location
        if (previous != null) {
            val moved = previous.distanceTo(location)
            val between = location.elapsedRealtimeNanos - previous.elapsedRealtimeNanos
            val accuracy = maxOf(previous.accuracy, location.accuracy)
            glide = glideMillis(between)
            if (positionAge(between) != PositionAge.CURRENT || moved > JUMP_METERS) {
                if (!sameDirectionAfterGap(moved, accuracy)) bearing = null
            } else if (showsDirection(location.hasSpeed(), location.provider == previous.provider, moved, accuracy))
                bearing = (previous.bearingTo(location) + 360f) % 360f
        }
        bearing = heading(bearing, location.hasBearing(), location.bearing, location.speed)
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
        val previous = cameraAt
        if (previous != null && previous.distanceTo(location) < 10f) return
        cameraAt = location
        val target = LatLng(location.latitude, location.longitude)
        val update = if (previous == null) CameraUpdateFactory.newLatLngZoom(target, 15f) else CameraUpdateFactory.newLatLng(target)
        if (animate && ValueAnimator.areAnimatorsEnabled()) map?.animateCamera(update, 600, null)
        else map?.moveCamera(update)
    }

    /** Known direction: the vehicle, flat on the map, so the SDK turns and tilts it with the road. Unknown: a dot. Faded when stale. Lost: nothing. */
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
        val heading = bearing
        val shown = marker ?: map.addMarker(MarkerOptions().position(position).icon(if (heading == null) still else vehicle)
            .anchor(0.5f, 0.5f).flat(true).rotation(heading ?: 0f).zIndex(2f))?.also { marker = it; directed = heading != null } ?: return
        moving?.cancel()
        shown.alpha = if (age == PositionAge.STALE) .55f else 1f
        shown.title = if (age == PositionAge.STALE) "Posledná známa poloha" else "Vaša poloha"
        val hadDirection = directed
        if (hadDirection != (heading != null)) {
            directed = heading != null
            shown.setIcon(if (heading == null) still else vehicle)
        }
        val from = shown.position
        val fromRotation = shown.rotation
        val rotation = heading ?: 0f
        val distance = FloatArray(1).also { Location.distanceBetween(from.latitude, from.longitude, position.latitude, position.longitude, it) }[0]
        // A long jump is a new place, not a movement; a dot has nothing to turn.
        if (distance > JUMP_METERS || distance == 0f && fromRotation == rotation || !ValueAnimator.areAnimatorsEnabled()) {
            shown.position = position
            shown.rotation = rotation
        } else moving = ValueAnimator.ofFloat(0f, 1f).setDuration(glide.coerceAtLeast(300L)).apply {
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
