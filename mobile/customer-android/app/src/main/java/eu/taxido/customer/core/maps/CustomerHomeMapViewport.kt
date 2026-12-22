package eu.taxido.customer.core.maps

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.route.HomeLocation
import kotlinx.coroutines.delay

internal class CustomerHomeMapState {
    var enabled by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var centeredRequest = 0L
    val camera = CameraPositionState(CameraPosition.fromLatLngZoom(LatLng(48.7,19.5),6f))
}
internal val LocalCustomerHomeMapState = compositionLocalOf<CustomerHomeMapState?> { null }

/** Space the Home wordmark and notification chips occupy above the fallback text. */
internal val HomeMapChromeHeight = 72.dp

/** One memory-only camera per authenticated shell. */
@Composable
internal fun CustomerHomeMapViewport(configured: Boolean, location: HomeLocation, modifier: Modifier) {
    val retained = LocalCustomerHomeMapState.current ?: remember { CustomerHomeMapState() }
    var enabled by retained::enabled
    var loaded by remember { mutableStateOf(false) }
    var failed by retained::failed
    val camera = retained.camera
    // The map is the Home surface: load it right away; the fallback/button remain for a failed or unconfigured map.
    LaunchedEffect(configured) { if (configured && !retained.failed) enabled = true }
    val context = androidx.compose.ui.platform.LocalContext.current
    Surface(modifier, color = LocalTaxidoColors.current.surfaceAlt, contentColor = LocalTaxidoColors.current.foreground) {
        if (configured && enabled && !failed) {
            LaunchedEffect(Unit) { delay(15_000); if (!loaded) failed = true }
            val marker = location.fix?.coordinates?.let { LatLng(it.latitude.toDouble(), it.longitude.toDouble()) }
            LaunchedEffect(loaded, location.request) {
                if (loaded && marker != null && retained.centeredRequest != location.request) {
                    camera.move(CameraUpdateFactory.newLatLngZoom(marker, if (location.fix?.approximate == true) 12f else 16f))
                    retained.centeredRequest = location.request
                }
            }
            Box(Modifier.fillMaxSize()) {
                GoogleMap(Modifier.fillMaxSize(), cameraPositionState = camera,
                    // Keeps the Google logo clear of the sheet corners that overlap the map's lower edge.
                    contentPadding = PaddingValues(bottom = 24.dp),
                    uiSettings = MapUiSettings(mapToolbarEnabled = false, myLocationButtonEnabled = false, zoomControlsEnabled = false),
                    onMapLoaded = { loaded = true }) {
                    if (marker != null) Marker(state = rememberUpdatedMarkerState(marker), anchor = androidx.compose.ui.geometry.Offset(0.5f, 0.5f),
                        icon = remember { com.google.android.gms.maps.model.BitmapDescriptorFactory.fromBitmap(pinBitmap(context, eu.taxido.customer.R.drawable.pickup_marker)) },
                        title = if (location.fix?.approximate == true) "Približná vlastná poloha" else "Vlastná poloha")
                }
                if (!loaded) Text("Načítavame mapu…", Modifier.padding(TaxidoSpacing.base))
            }
        } else BoxWithConstraints(Modifier.padding(top = HomeMapChromeHeight)) {
            val lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
            // The full fallback includes a heading, wrapped explanation and padding, not just one line.
            val compactThreshold = TaxidoDimensions.touchMin * 4 + with(LocalDensity.current) { lineHeight.toDp() }
            if (maxHeight < compactThreshold) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.xs), verticalArrangement = Arrangement.Center) {
                    Text(when { !configured -> "Mapa teraz nie je dostupná"; failed -> "Mapa nedostupná"; else -> "Google mapa" },
                        style = MaterialTheme.typography.bodySmall)
                    if (configured && !enabled) TaxidoButton("Zobraziť Google mapu", { enabled = true }, variant = TaxidoButtonVariant.SECONDARY)
                }
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg),
                verticalArrangement = Arrangement.Center) {
                Text(if (failed) "Mapa sa nenačítala" else "Vaša cesta začína tu", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(TaxidoSpacing.sm))
                Text(when {
                    !configured -> "Mapa teraz nie je dostupná. Pokračujte vyhľadaním cieľovej adresy."
                    failed -> "Pokračujte zadaním adresy. Mapa teraz nie je dostupná."
                    else -> "Google mapu môžete načítať na požiadanie. Trasu pripravíte aj bez nej."
                }, style = MaterialTheme.typography.bodyMedium)
                if (configured && !enabled) {
                    Spacer(Modifier.height(TaxidoSpacing.base))
                    TaxidoButton("Zobraziť Google mapu", { enabled = true }, variant = TaxidoButtonVariant.SECONDARY)
                }
            }
        }
    }
}
