package eu.taxido.customer.feature.home

import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.feature.rideoptions.formatEuro
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import eu.taxido.customer.app.HomeSheet
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.maps.CustomerMapSheet
import eu.taxido.customer.core.location.LocationFailure
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.booking.BookingListItem
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.label
import eu.taxido.customer.feature.route.displayName
import eu.taxido.customer.feature.route.HomeLocation
import java.util.UUID

@Composable
fun HomeScreen(map: CustomerMapAdapter, sheet: HomeSheet, changeSheet: (HomeSheet) -> Unit, route: () -> Unit,
    recovery: (() -> Unit)? = null, locate: (() -> Unit)? = null,
    active: BookingListItem? = null, openActive: ((UUID) -> Unit)? = null, location: HomeLocation = HomeLocation(),
    checkingRide: Boolean = false, rideFailure: Failure? = null, retryRide: () -> Unit = {}, support: (() -> Unit)? = null) {
    val chrome: @Composable BoxScope.() -> Unit = {
        locate?.let { center ->
            // A failed or refused location must say so; success needs no text.
            location.failure?.let { failure ->
                Surface(Modifier.align(Alignment.TopCenter).padding(TaxidoSpacing.base),
                    shape = MaterialTheme.shapes.medium, shadowElevation = TaxidoDimensions.sheetElevation) {
                    Text(when (failure) {
                        LocationFailure.DENIED -> "Prístup k polohe je odmietnutý. Cieľ môžete vyhľadať ručne."
                        LocationFailure.DISABLED -> "Poloha zariadenia je vypnutá."
                        else -> "Aktuálnu polohu sa nepodarilo načítať."
                    }, Modifier.padding(TaxidoSpacing.md), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Surface(Modifier.align(Alignment.BottomEnd).padding(TaxidoSpacing.base),
                shape = MaterialTheme.shapes.medium, shadowElevation = TaxidoDimensions.sheetElevation) {
                if (location.loading) androidx.compose.material3.CircularProgressIndicator(Modifier.padding(TaxidoSpacing.md).size(24.dp), strokeWidth = 2.dp)
                else TaxidoIconButton(TaxidoIcons.MyLocation, "Vycentrovať na moju polohu", action = center)
            }
        }
    }
    // Center the map on the user: one automatic request when Home opens (the explicit button stays for a retry).
    var autoLocated by rememberSaveable { mutableStateOf(false) }
    val shown = LocalContentShown.current
    LaunchedEffect(locate != null, shown) {
        // A request interrupted while Home was covered is made again when Home returns.
        if (!shown) autoLocated = false
        else if (!autoLocated && map.configured && locate != null && location.fix == null && !location.loading && location.failure == null) { autoLocated = true; locate() }
    }
    val panel: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                TaxidoDestinationSearch("Kam cestujete?", Modifier.fillMaxWidth().testTag("customer-home-search"), route)
                active?.let { trip ->
                    TaxidoSurface(Modifier.fillMaxWidth()) {
                        Text(trip.status.label(), style = TaxidoType.sectionHeading)
                        Text("${trip.category.displayName()} · ${formatEuro(trip.gross)}", color = LocalTaxidoColors.current.mutedForeground)
                        if (rideFailure != null) TaxidoFormFeedback("Posledný potvrdený stav. Spojenie obnovujeme.", TaxidoFeedbackTone.WARNING)
                        TaxidoButton("Otvoriť aktívnu jazdu", { openActive?.invoke(trip.id) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                    }
                }
                // "No card" may only mean a confirmed answer: a pending or failed read says so.
                if (active == null && rideFailure != null) TaxidoSurface(Modifier.fillMaxWidth()) {
                    Text("Stav aktívnej jazdy sa nepodarilo overiť", style = TaxidoType.sectionHeading)
                    Text(rideFailure.message() + " Skúšame to znova automaticky.", color = LocalTaxidoColors.current.mutedForeground)
                    TaxidoButton("Overiť znova", retryRide, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                    support?.let { TaxidoButton("Kontaktovať podporu", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT) }
                } else if (active == null && checkingRide) Text("Overujeme, či máte aktívnu jazdu…",
                    color = LocalTaxidoColors.current.mutedForeground)
                recovery?.let { TaxidoButton("Overiť objednávku", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY) }
            }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportHeight = maxHeight
        val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f || maxHeight < 500.dp
        if (large) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                map.HomeViewport(location, Modifier.fillMaxSize())
                chrome()
            }
            TaxidoSheet { panel() }
        } else if (!map.configured) Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                map.HomeViewport(location, Modifier.fillMaxSize())
                chrome()
            }
            TaxidoSheet {
                Column(Modifier.heightIn(max = viewportHeight * .6f).verticalScroll(rememberScrollState())) { panel() }
            }
        } else {
            // The collapsed sheet is as tall as its content, so the map gets the rest.
            CustomerMapSheet("panel", sheet == HomeSheet.EXPANDED, { changeSheet(if (it) HomeSheet.EXPANDED else HomeSheet.COLLAPSED) },
                collapsedContent = Dp.Infinity, collapsedMap = viewportHeight * .4f, expandedMap = 0.dp,
                background = LocalTaxidoColors.current.surface,
                // Attribution remains inside the unobscured native SDK viewport.
                map = { map.HomeViewport(location, it) }, overlay = chrome) {
                Box(Modifier.padding(TaxidoSpacing.base)) { panel() }
            }
        }
    }
}
