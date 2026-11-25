package eu.taxido.customer.core.maps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import eu.taxido.customer.core.ui.design.*
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.maps.android.compose.*
import eu.taxido.customer.feature.route.*
import eu.taxido.customer.feature.booking.DriverLocationSnapshot
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface CustomerMapAdapter {
    val configured: Boolean
    @Composable fun HomeViewport(modifier: Modifier = Modifier) {
        Column(modifier) { Content(RouteDraft(), "pickup", {}, {}) }
    }
    @Composable fun BookingViewport(draft: RouteDraft, modifier: Modifier) {
        RouteViewport(draft, "", {}, {}, modifier)
    }
    @Composable fun TrackedBookingViewport(draft: RouteDraft, location: DriverLocationSnapshot?, modifier: Modifier) {
        BookingViewport(draft, modifier)
    }
    @Composable fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit)
    @Composable fun RouteViewport(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit, modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState())) { Content(draft, target, select, point) }
    }
}

class GoogleCustomerMapAdapter(override val configured: Boolean) : CustomerMapAdapter {
    @Composable override fun HomeViewport(modifier: Modifier) { CustomerHomeMapViewport(configured, modifier) }
    @Composable override fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit) {
        RouteViewport(draft, target, select, point, Modifier.fillMaxWidth().height(220.dp))
    }
    @Composable override fun RouteViewport(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit, modifier: Modifier) {
        RouteMap(draft, target, select, point, modifier, false)
    }
    @Composable override fun BookingViewport(draft: RouteDraft, modifier: Modifier) { RouteMap(draft, "", {}, {}, modifier, true) }
    @Composable override fun TrackedBookingViewport(draft: RouteDraft, location: DriverLocationSnapshot?, modifier: Modifier) {
        RouteMap(draft, "", {}, {}, modifier, true, location)
    }
    @Composable private fun RouteMap(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit, modifier: Modifier, readOnly: Boolean, location: DriverLocationSnapshot? = null) {
        var enabled by remember { mutableStateOf(false) }
        var loaded by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        // SDK rememberCameraPositionState uses rememberSaveable; keep precise camera coordinates out of Bundle.
        val camera = remember { CameraPositionState(CameraPosition.fromLatLngZoom(LatLng(48.7, 19.5), 6f)) }
        val scope = rememberCoroutineScope()
        val positions = draft.entries().mapNotNull { it.point?.coordinates?.let { p -> LatLng(p.latitude.toDouble(), p.longitude.toDouble()) } }.plus(location?.let { listOf(LatLng(it.latitude, it.longitude)) } ?: emptyList()).distinct()
        fun fit() {
            if (!loaded || positions.isEmpty()) return
            camera.move(if (positions.size == 1) CameraUpdateFactory.newLatLngZoom(positions.first(), 15f)
                else CameraUpdateFactory.newLatLngBounds(LatLngBounds.builder().apply { positions.forEach(::include) }.build(), 64))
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
                LaunchedEffect(enabled) { delay(15_000); if (!loaded) failed = true }
                LaunchedEffect(loaded, draft.revision, location != null) { if (loaded) fit() }
                GoogleMap(Modifier.fillMaxWidth().weight(1f), cameraPositionState = camera,
                    uiSettings = MapUiSettings(mapToolbarEnabled = false, myLocationButtonEnabled = false),
                    onMapLoaded = { loaded = true },
                    onMapClick = { latLng -> if (!readOnly) Coordinates.from(latLng.latitude, latLng.longitude)?.let { point(RoutePoint(it, "Bod na mape")) } }) {
                    location?.let { driver ->
                        Marker(state = rememberUpdatedMarkerState(LatLng(driver.latitude, driver.longitude)), title = "Potvrdená poloha vodiča",
                            icon = BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))
                    }
                    draft.entries().forEach { entry -> entry.point?.let { value ->
                        key(entry.id) {
                            Marker(state = rememberUpdatedMarkerState(LatLng(value.coordinates.latitude.toDouble(), value.coordinates.longitude.toDouble())),
                                title = entry.title, icon = BitmapDescriptorFactory.defaultMarker(if (entry.id == "dropoff") BitmapDescriptorFactory.HUE_RED else BitmapDescriptorFactory.HUE_VIOLET), snippet = if (readOnly) "Potvrdený bod jazdy" else if (entry.id == target) "Aktuálne upravovaný bod" else "Vybrať tento bod",
                                onClick = { select(entry.id); false })
                        }
                    } }
                }
                if (!loaded) Text("Načítavame mapu… Vyhľadávanie adresy zostáva dostupné.")
                Row {
                    TextButton({ scope.launch { fit() } }, enabled = loaded) { Text("Všetky body") }
                    TextButton({ enabled = false; loaded = false }) { Text(if (readOnly) "Skryť mapu" else "Späť do formulára") }
                }
            }
        }
        }
        }
    }
}
