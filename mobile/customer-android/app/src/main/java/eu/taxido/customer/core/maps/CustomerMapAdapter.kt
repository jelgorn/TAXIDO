package eu.taxido.customer.core.maps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.maps.android.compose.*
import eu.taxido.customer.feature.route.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface CustomerMapAdapter {
    val configured: Boolean
    @Composable fun HomeViewport(modifier: Modifier = Modifier) {
        Column(modifier) { Content(RouteDraft(), "pickup", {}, {}) }
    }
    @Composable fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit)
}

class GoogleCustomerMapAdapter(override val configured: Boolean) : CustomerMapAdapter {
    @Composable override fun HomeViewport(modifier: Modifier) { CustomerHomeMapViewport(configured, modifier) }
    @Composable override fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit) {
        var enabled by remember { mutableStateOf(false) }
        var loaded by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        // SDK rememberCameraPositionState uses rememberSaveable; keep precise camera coordinates out of Bundle.
        val camera = remember { CameraPositionState(CameraPosition.fromLatLngZoom(LatLng(48.7, 19.5), 6f)) }
        val scope = rememberCoroutineScope()
        val positions = draft.entries().mapNotNull { it.point?.coordinates?.let { p -> LatLng(p.latitude.toDouble(), p.longitude.toDouble()) } }.distinct()
        fun fit() {
            if (!loaded || positions.isEmpty()) return
            camera.move(if (positions.size == 1) CameraUpdateFactory.newLatLngZoom(positions.first(), 15f)
                else CameraUpdateFactory.newLatLngBounds(LatLngBounds.builder().apply { positions.forEach(::include) }.build(), 64))
        }
        when {
            !configured -> Text("NOT_CONFIGURED · Google mapa nie je nastavená.")
            !enabled -> TextButton({ enabled = true }) { Text("Zobraziť Google mapu") }
            failed -> Text("Mapa sa nenačítala. Pokračujte vyhľadaním adresy alebo sa vráťte do formulára.")
            else -> {
                LaunchedEffect(enabled) { delay(15_000); if (!loaded) failed = true }
                LaunchedEffect(loaded, draft.revision) { if (loaded) fit() }
                GoogleMap(Modifier.fillMaxWidth().height(220.dp), cameraPositionState = camera,
                    uiSettings = MapUiSettings(mapToolbarEnabled = false, myLocationButtonEnabled = false),
                    onMapLoaded = { loaded = true },
                    onMapClick = { latLng -> Coordinates.from(latLng.latitude, latLng.longitude)?.let { point(RoutePoint(it, "Bod na mape")) } }) {
                    draft.entries().forEach { entry -> entry.point?.let { value ->
                        key(entry.id) {
                            Marker(state = rememberUpdatedMarkerState(LatLng(value.coordinates.latitude.toDouble(), value.coordinates.longitude.toDouble())),
                                title = entry.title, snippet = if (entry.id == target) "Aktuálne upravovaný bod" else "Vybrať tento bod",
                                onClick = { select(entry.id); false })
                        }
                    } }
                }
                if (!loaded) Text("Načítavame mapu… Vyhľadávanie adresy zostáva dostupné.")
                Row {
                    TextButton({ scope.launch { fit() } }, enabled = loaded) { Text("Všetky body") }
                    TextButton({ enabled = false; loaded = false }) { Text("Späť do formulára") }
                }
            }
        }
        Text("Mapa ukazuje body a poradie. Cestnú vzdialenosť a čas overí server pri výpočte ceny; priebeh cesty sa tu nezobrazuje.")
    }
}
