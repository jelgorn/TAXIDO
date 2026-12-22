package eu.taxido.customer.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import eu.taxido.customer.R
import eu.taxido.customer.app.HomeSheet
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.location.LocationFailure
import eu.taxido.customer.feature.booking.BookingListItem
import androidx.compose.ui.layout.onSizeChanged
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.label
import eu.taxido.customer.feature.route.displayName
import eu.taxido.customer.feature.route.HomeLocation
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(map: CustomerMapAdapter, sheet: HomeSheet, changeSheet: (HomeSheet) -> Unit, route: () -> Unit, profile: () -> Unit,
    recovery: (() -> Unit)? = null, rides: (() -> Unit)? = null,
    notifications: () -> Unit = profile, locate: (() -> Unit)? = null,
    active: BookingListItem? = null, openActive: ((UUID) -> Unit)? = null, location: HomeLocation = HomeLocation()) {
    val chrome: @Composable BoxScope.() -> Unit = {
        Surface(Modifier.align(Alignment.TopStart).padding(TaxidoSpacing.base), shape = MaterialTheme.shapes.medium,
            shadowElevation = TaxidoDimensions.sheetElevation) {
            TaxidoWordmark(Modifier.padding(TaxidoSpacing.md).width(78.dp))
        }
        Surface(Modifier.align(Alignment.TopEnd).padding(TaxidoSpacing.base), shape = MaterialTheme.shapes.medium,
            shadowElevation = TaxidoDimensions.sheetElevation) {
            TaxidoIconButton(R.drawable.ui_bell, "Upozornenia", notifications)
        }
        locate?.let { center ->
            // A failed or refused location must say so; success needs no text.
            location.failure?.let { failure ->
                Surface(Modifier.align(Alignment.TopCenter).padding(top = 80.dp, start = TaxidoSpacing.base, end = TaxidoSpacing.base),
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
                else TaxidoIconButton(R.drawable.ui_target, "Vycentrovať na moju polohu", center)
            }
        }
    }
    // Center the map on the user: one automatic request when Home opens (the explicit button stays for a retry).
    var autoLocated by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(locate != null) {
        if (!autoLocated && map.configured && locate != null && location.fix == null && !location.loading && location.failure == null) { autoLocated = true; locate() }
    }
    val panel: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                TaxidoDestinationSearch("Kam cestujete?", Modifier.fillMaxWidth().testTag("customer-home-search"), route)
                active?.let { trip ->
                    TaxidoSurface(Modifier.fillMaxWidth()) {
                        Text(trip.status.label(), style = TaxidoType.sectionHeading)
                        Text("${trip.category.displayName()} · ${trip.gross.toPlainString()} €", color = LocalTaxidoColors.current.mutedForeground)
                        TaxidoButton("Otvoriť aktívnu jazdu", { openActive?.invoke(trip.id) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                    }
                }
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
            val bottom = rememberStandardBottomSheetState()
            val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = bottom)
            // The collapsed sheet is as tall as its content, so the map gets the rest.
            var content by remember { mutableStateOf(96.dp) }
            val density = androidx.compose.ui.platform.LocalDensity.current
            val peek = (content + TaxidoDimensions.touchMin).coerceAtMost(maxHeight * .6f)
            // The sheet keeps its old anchor when the content height changes, so settle it again.
            LaunchedEffect(sheet, peek) { if (sheet == HomeSheet.EXPANDED) bottom.expand() else bottom.partialExpand() }
            BottomSheetScaffold(scaffoldState = scaffold, sheetPeekHeight = peek, sheetMaxWidth = maxWidth,
                sheetContainerColor = LocalTaxidoColors.current.surface, sheetSwipeEnabled = false,
                sheetDragHandle = { TaxidoSheetHandle(if (sheet == HomeSheet.EXPANDED) "Zbaliť panel" else "Rozbaliť panel")
                    { changeSheet(if (sheet == HomeSheet.EXPANDED) HomeSheet.COLLAPSED else HomeSheet.EXPANDED) } },
                sheetContent = { Column(Modifier.heightIn(max = viewportHeight - 48.dp).verticalScroll(rememberScrollState())
                    .onSizeChanged { content = with(density) { it.height.toDp() } }
                    .padding(TaxidoSpacing.base)) { panel() } }) {
                // Attribution remains inside the unobscured native SDK viewport.
                Box(Modifier.fillMaxWidth().height((viewportHeight - peek).coerceAtLeast(0.dp))) {
                    map.HomeViewport(location, Modifier.fillMaxSize())
                    chrome()
                }
            }
        }
    }
}
