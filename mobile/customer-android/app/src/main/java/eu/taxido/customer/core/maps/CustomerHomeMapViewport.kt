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
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.*
import eu.taxido.customer.core.ui.design.*
import kotlinx.coroutines.delay

/** One memory-only camera per mounted Home. No location, points, persistence or quote effects. */
@Composable
internal fun CustomerHomeMapViewport(configured: Boolean, modifier: Modifier) {
    var enabled by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val camera = remember { CameraPositionState(CameraPosition.fromLatLngZoom(LatLng(48.7, 19.5), 6f)) }
    Surface(modifier, color = LocalTaxidoColors.current.surfaceAlt, contentColor = LocalTaxidoColors.current.foreground) {
        if (configured && enabled && !failed) {
            LaunchedEffect(Unit) { delay(15_000); if (!loaded) failed = true }
            Box(Modifier.fillMaxSize()) {
                GoogleMap(Modifier.fillMaxSize(), cameraPositionState = camera,
                    uiSettings = MapUiSettings(mapToolbarEnabled = false, myLocationButtonEnabled = false),
                    onMapLoaded = { loaded = true })
                if (!loaded) Text("Načítavame mapu…", Modifier.padding(TaxidoSpacing.base))
            }
        } else BoxWithConstraints {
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
                    !configured -> "Pokračujte vyhľadaním cieľovej adresy."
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
