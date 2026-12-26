package eu.taxido.customer.core.maps

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import com.google.android.gms.maps.model.BitmapDescriptor
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import eu.taxido.customer.core.ui.design.*
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.RoundCap
import androidx.compose.ui.geometry.Offset
import com.google.android.gms.maps.model.LatLngBounds
import com.google.maps.android.compose.*
import eu.taxido.customer.feature.route.*
import eu.taxido.customer.feature.booking.DriverLocationSnapshot
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface CustomerMapAdapter {
    val configured: Boolean
    /** False also while the picker map failed to load, so choosing on the map is never offered as a dead end. */
    val pickerAvailable: Boolean get() = configured
    /** Opening the route editor gives a failed map another chance. */
    fun recheckPicker() {}
    @Composable fun HomeViewport(modifier: Modifier = Modifier) {
        Column(modifier) { Content(RouteDraft(), "pickup", {}, {}) }
    }
    @Composable fun HomeViewport(location: HomeLocation, modifier: Modifier) { HomeViewport(modifier) }
    @Composable fun BookingViewport(draft: RouteDraft, modifier: Modifier) {
        RouteViewport(draft, "", {}, {}, modifier)
    }
    @Composable fun TrackedBookingViewport(draft: RouteDraft, location: DriverLocationSnapshot?, stale: Boolean, modifier: Modifier) {
        BookingViewport(draft, modifier)
    }
    @Composable fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit)
    /** Map under a fixed selection pin. The default (test adapters) reuses [Content] as the source of a moved point. */
    @Composable fun PickerViewport(target: String, position: Coordinates?, cameraRequest: Long, moved: (Coordinates) -> Unit, modifier: Modifier) {
        Column(modifier) { Content(RouteDraft(), target, {}, { moved(it.coordinates) }) }
    }
    @Composable fun RouteViewport(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit, modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState())) { Content(draft, target, select, point) }
    }
    @Composable fun QuoteViewport(draft: RouteDraft, road: List<Coordinates>?, modifier: Modifier) {
        BookingViewport(draft, modifier)
    }
}

class GoogleCustomerMapAdapter(override val configured: Boolean) : CustomerMapAdapter {
    private var pickerFailed by mutableStateOf(false)
    override val pickerAvailable get() = configured && !pickerFailed
    override fun recheckPicker() { pickerFailed = false }
    @Composable override fun HomeViewport(modifier: Modifier) { HomeViewport(HomeLocation(), modifier) }
    @Composable override fun HomeViewport(location: HomeLocation, modifier: Modifier) { CustomerHomeMapViewport(configured, location, modifier) }
    @Composable override fun QuoteViewport(draft: RouteDraft, road: List<Coordinates>?, modifier: Modifier) {
        RouteMap(draft, "", {}, {}, modifier, true, road = road)
    }
    @Composable override fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit) {
        RouteViewport(draft, target, select, point, Modifier.fillMaxWidth().height(220.dp))
    }
    @Composable override fun RouteViewport(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit, modifier: Modifier) {
        RouteMap(draft, target, select, point, modifier, false)
    }
    @Composable override fun PickerViewport(target: String, position: Coordinates?, cameraRequest: Long, moved: (Coordinates) -> Unit, modifier: Modifier) {
        LocationPickerMap(configured, position, cameraRequest, moved, modifier) { pickerFailed = it }
    }
    @Composable override fun BookingViewport(draft: RouteDraft, modifier: Modifier) { RouteMap(draft, "", {}, {}, modifier, true) }
    @Composable override fun TrackedBookingViewport(draft: RouteDraft, location: DriverLocationSnapshot?, stale: Boolean, modifier: Modifier) {
        RouteMap(draft, "", {}, {}, modifier, true, location, stale)
    }
    @Composable private fun RouteMap(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit, modifier: Modifier, readOnly: Boolean,
        location: DriverLocationSnapshot? = null, stale: Boolean = false, road: List<Coordinates>? = null) {
        var enabled by remember { mutableStateOf(configured) }
        var loaded by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        // SDK rememberCameraPositionState uses rememberSaveable; keep precise camera coordinates out of Bundle.
        // It opens at the first known point, so a ride never starts from a view of the whole country.
        val camera = remember { CameraPositionState(draft.entries().firstNotNullOfOrNull { it.point?.coordinates }
            ?.let { CameraPosition.fromLatLngZoom(LatLng(it.latitude.toDouble(), it.longitude.toDouble()), 14f) }
            ?: CameraPosition.fromLatLngZoom(LatLng(48.7, 19.5), 6f)) }
        val scope = rememberCoroutineScope()
        val context = androidx.compose.ui.platform.LocalContext.current
        // A map that failed is tried again each time the screen returns from a cover.
        val visible = eu.taxido.customer.core.ui.LocalContentShown.current
        LaunchedEffect(visible) { if (visible) failed = false }
        // The same identity as in the address lists: a ring with a dot for the pickup, a square for the destination.
        val pickupPin by remember { lazy { BitmapDescriptorFactory.fromBitmap(pinBitmap(context, eu.taxido.customer.R.drawable.pickup_marker)) } }
        val destinationPin by remember { lazy { BitmapDescriptorFactory.fromBitmap(pinBitmap(context, eu.taxido.customer.R.drawable.destination_marker)) } }
        val driverCar by remember { lazy { BitmapDescriptorFactory.fromBitmap(pinBitmap(context, eu.taxido.customer.R.drawable.navigation_vehicle)) } }
        val driverBadge by remember { lazy { BitmapDescriptorFactory.fromBitmap(pinBitmap(context, eu.taxido.customer.R.drawable.driver_badge)) } }
        // Outlives the marker, so a reading hidden for a moment does not forget which way the car drove.
        val driven = remember { arrayOf<DriverTrack?>(null) }
        val driver = remember(location) { location?.let { driverTrack(driven[0], it).also { track -> driven[0] = track } } }
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        val padding = with(LocalDensity.current) { 56.dp.roundToPx() }
        val line = remember(road) { road.orEmpty().map { LatLng(it.latitude.toDouble(), it.longitude.toDouble()) } }
        val lineColor = LocalTaxidoColors.current.primary
        // The route draws itself from A to B (same route = one animation; a new route restarts it).
        val progress = remember(line) { androidx.compose.animation.core.Animatable(if (line.isEmpty()) 1f else 0f) }
        LaunchedEffect(line, loaded) {
            if (loaded && line.isNotEmpty()) progress.animateTo(1f, TaxidoMotionTokens.screenTween())
        }
        val drawn = line.take(((line.size - 1) * progress.value).toInt() + 1).takeIf { line.size > 1 } ?: line
        val positions = (draft.entries().mapNotNull { it.point?.coordinates?.let { p -> LatLng(p.latitude.toDouble(), p.longitude.toDouble()) } } +
            listOfNotNull(location?.let { LatLng(it.latitude, it.longitude) }) + line).distinct()
        val focus = LocalMapFocus.current?.let { LatLng(it.latitude.toDouble(), it.longitude.toDouble()) }
        // The customer asked for the whole route; a new leg of the ride frames the vehicle again.
        var wholeRoute by remember(focus) { mutableStateOf(false) }
        fun fit() {
            if (!loaded || viewport.width <= 0 || viewport.height <= 0) return
            val vehicle = location?.let { LatLng(it.latitude, it.longitude) }
            val shown = if (focus != null && !wholeRoute) listOfNotNull(vehicle, focus) else positions
            if (shown.isEmpty()) return
            val bounds = LatLngBounds.builder().apply { shown.forEach(::include) }.build()
            val span = FloatArray(1)
            android.location.Location.distanceBetween(bounds.southwest.latitude, bounds.southwest.longitude,
                bounds.northeast.latitude, bounds.northeast.longitude, span)
            // Bounds of two nearly identical points would zoom to the pavement.
            camera.move(if (span[0] < 300f) CameraUpdateFactory.newLatLngZoom(bounds.center, if (shown.size == 1) 15f else 16f)
                else CameraUpdateFactory.newLatLngBounds(bounds, viewport.width, viewport.height,
                    minOf(padding, viewport.width / 4, viewport.height / 4)))
        }
        Surface(modifier, color = LocalTaxidoColors.current.surfaceAlt) {
        Column(Modifier.fillMaxSize()) {
        when {
            !configured || !enabled || failed -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base), verticalArrangement = Arrangement.Center) {
                Text(when {
                    !configured -> if (readOnly) "Mapa jazdy nie je dostupná. Potvrdené body nájdete v prehľade jazdy." else "Mapa teraz nie je dostupná. Vyhľadajte adresu alebo skúste mapu neskôr."
                    failed -> "Mapa sa nenačítala. Pokračujte vyhľadaním adresy."
                    else -> if (readOnly) "Zobraziť potvrdené body jazdy na mape." else "Body trasy môžete potvrdiť aj na mape."
                })
                if (configured && !enabled) TaxidoButton("Zobraziť Google mapu", { enabled = true }, variant = TaxidoButtonVariant.SECONDARY)
            }
            else -> {
                LaunchedEffect(enabled, visible) { if (visible) { delay(15_000); if (!loaded) failed = true } }
                var controls by remember { mutableIntStateOf(0) }
                // Google terms: the logo stays visible while any of the map is.
                val covered = with(LocalDensity.current) { (LocalMapCovered.current - controls.toDp()).coerceAtLeast(0.dp) }
                LaunchedEffect(loaded, draft.revision, location != null, line, viewport, covered, focus) { if (loaded) fit() }
                // Follow a vehicle that left the visible area, unless the customer moved the map themselves.
                LaunchedEffect(location?.latitude, location?.longitude) {
                    val target = location?.let { LatLng(it.latitude, it.longitude) } ?: return@LaunchedEffect
                    // With a destination for this leg, each confirmed point tightens the frame as the vehicle approaches.
                    if (loaded && !wholeRoute && camera.cameraMoveStartedReason != CameraMoveStartedReason.GESTURE &&
                        (focus != null || camera.projection?.visibleRegion?.latLngBounds?.contains(target) == false)) fit()
                }
                GoogleMap(Modifier.fillMaxWidth().weight(1f).onSizeChanged { viewport = it }, cameraPositionState = camera,
                    contentPadding = PaddingValues(bottom = covered),
                    uiSettings = MapUiSettings(mapToolbarEnabled = false, myLocationButtonEnabled = false, zoomControlsEnabled = false),
                    onMapLoaded = { loaded = true },
                    onMapClick = { latLng -> if (!readOnly) Coordinates.from(latLng.latitude, latLng.longitude)?.let { point(RoutePoint(it, "Bod na mape", source = "MAP")) } }) {
                    if (drawn.size > 1) Polyline(points = drawn, color = lineColor, width = 12f, startCap = RoundCap(), endCap = RoundCap(),
                        jointType = JointType.ROUND)
                    driver?.let { DriverMarker(it, stale, driverCar, driverBadge) { camera.position.zoom } }
                    draft.entries().forEach { entry -> entry.point?.let { value ->
                        key(entry.id) {
                            Marker(state = rememberUpdatedMarkerState(LatLng(value.coordinates.latitude.toDouble(), value.coordinates.longitude.toDouble())),
                                title = entry.title, icon = if (entry.id == "dropoff") destinationPin else pickupPin,
                                anchor = Offset(0.5f, 0.5f), snippet = if (readOnly) "Potvrdený bod jazdy" else if (entry.id == target) "Aktuálne upravovaný bod" else "Vybrať tento bod",
                                onClick = { select(entry.id); false })
                        }
                    } }
                }
                Column(Modifier.onSizeChanged { controls = it.height }) {
                    if (!loaded) Text("Načítavame mapu… Vyhľadávanie adresy zostáva dostupné.")
                    Row {
                        TextButton({ wholeRoute = true; scope.launch { fit() } }, enabled = loaded) { Text("Všetky body") }
                        TextButton({ enabled = false; loaded = false }) { Text(if (readOnly) "Skryť mapu" else "Späť do formulára") }
                    }
                }
            }
        }
        }
        }
    }
}

/**
 * One marker for the assigned driver. It glides and turns between confirmed points only and stops at the last one;
 * each step recomposes nothing but this marker. A known direction draws the car flat on the map, so the SDK turns
 * and tilts it with the road; an unknown one draws the upright badge.
 */
@Composable
@GoogleMapComposable
private fun DriverMarker(track: DriverTrack, stale: Boolean, car: BitmapDescriptor, badge: BitmapDescriptor, zoom: () -> Float) {
    val target = LatLng(track.point.latitude, track.point.longitude)
    val marker = remember { MarkerState(target) }
    var rotation by remember { mutableFloatStateOf(track.heading ?: 0f) }
    var directed by remember { mutableStateOf(track.heading != null) }
    LaunchedEffect(track) {
        val start = marker.position
        val heading = track.heading
        // A first direction is shown at once; there is no earlier one to turn from.
        val from = if (directed) rotation else heading ?: 0f
        rotation = from
        directed = heading != null
        if (track.glideMillis == 0) {
            marker.position = target
            rotation = heading ?: 0f
            return@LaunchedEffect
        }
        val meters = FloatArray(1)
        android.location.Location.distanceBetween(start.latitude, start.longitude, target.latitude, target.longitude, meters)
        val turning = heading != null && turned(from, heading, 1f) != turned(from, heading, 0f)
        var shownAt = 0f
        animate(0f, 1f, animationSpec = tween(track.glideMillis, easing = LinearEasing)) { fraction, _ ->
            // Every step redraws the whole map, so a step is taken only when the car would visibly move or turn.
            val step = glideStepMillis(meters[0], target.latitude, zoom(), track.glideMillis,
                turning && shownAt * track.glideMillis < TURN_MILLIS)
            if (fraction < 1f && (fraction - shownAt) * track.glideMillis < step) return@animate
            shownAt = fraction
            marker.position = LatLng(start.latitude + (target.latitude - start.latitude) * fraction,
                start.longitude + (target.longitude - start.longitude) * fraction)
            rotation = turned(from, heading ?: 0f, turnFraction(fraction, track.glideMillis))
        }
    }
    Marker(state = marker, title = if (stale) "Staršia potvrdená poloha vodiča" else "Potvrdená poloha vodiča",
        alpha = if (stale) 0.55f else 1f, icon = if (track.heading == null) badge else car, anchor = Offset(0.5f, 0.5f),
        // The badge turns into the car before the effect runs, so its first frame takes the direction from the track.
        rotation = if (track.heading == null) 0f else if (directed) rotation else track.heading, flat = track.heading != null, zIndex = 1f)
}

internal fun pinBitmap(context: android.content.Context, @androidx.annotation.DrawableRes id: Int): android.graphics.Bitmap {
    val drawable = requireNotNull(context.getDrawable(id))
    val bitmap = android.graphics.Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, android.graphics.Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, bitmap.width, bitmap.height)
    drawable.draw(android.graphics.Canvas(bitmap))
    return bitmap
}
