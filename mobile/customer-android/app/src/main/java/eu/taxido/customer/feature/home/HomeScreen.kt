package eu.taxido.customer.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.app.HomeSheet
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.location.LocationFailure
import eu.taxido.customer.feature.booking.BookingListItem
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
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("TAXIDO", end = { TaxidoIconButton(R.drawable.ui_bell, "Upozornenia", notifications) })
        val panel: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.lg), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                Text("Kam to bude?", style = TaxidoType.price)
                Text("Vyberte cieľ. Miesto nástupu potvrdíte potom.", color = LocalTaxidoColors.current.mutedForeground)
                TaxidoMenuRow(R.drawable.ui_search, "Vyhľadať cieľ", "Adresa alebo miesto", route)
                active?.let { trip ->
                    TaxidoSurface(Modifier.fillMaxWidth()) {
                        Text(trip.status.label(), style = TaxidoType.sectionHeading)
                        Text("${trip.category.displayName()} · ${trip.gross.toPlainString()} €", color = LocalTaxidoColors.current.mutedForeground)
                        TaxidoButton("Otvoriť aktívnu jazdu", { openActive?.invoke(trip.id) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                    }
                }
                recovery?.let { TaxidoButton("Overiť objednávku", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY) }
                locate?.let {
                    TaxidoButton("Vycentrovať na moju polohu", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY,
                        enabled = !location.loading, loading = location.loading)
                    val status = when {
                        location.loading -> "Získavame aktuálnu polohu…"
                        location.failure == LocationFailure.DENIED -> "Prístup k polohe je odmietnutý. Cieľ môžete vyhľadať ručne."
                        location.failure == LocationFailure.DISABLED -> "Poloha zariadenia je vypnutá."
                        location.failure == LocationFailure.STALE -> "Posledná poloha už nie je aktuálna."
                        location.failure != null -> "Aktuálnu polohu sa nepodarilo načítať."
                        location.fix?.approximate == true -> "Približná vlastná poloha."
                        location.fix != null -> "Aktuálna vlastná poloha."
                        else -> null
                    }
                    status?.let { message -> eu.taxido.customer.feature.route.RouteStatusPanel(message, warning = location.failure != null) }
                }
            }
        }
        if (!map.configured) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                map.HomeViewport(location, Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 160.dp))
                panel()
            }
        } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewportHeight = maxHeight
            val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f || maxHeight < 500.dp
            if (large) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                map.HomeViewport(location, Modifier.fillMaxWidth().height(180.dp))
                panel()
            } else {
                val bottom = rememberStandardBottomSheetState()
                val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = bottom)
                val peek = (maxHeight * .48f).coerceAtLeast(220.dp)
                LaunchedEffect(sheet) { if (sheet == HomeSheet.EXPANDED) bottom.expand() else bottom.partialExpand() }
                BottomSheetScaffold(scaffoldState = scaffold, sheetPeekHeight = peek, sheetMaxWidth = maxWidth,
                    sheetContainerColor = LocalTaxidoColors.current.surface, sheetSwipeEnabled = false,
                    sheetDragHandle = { TaxidoButton(if (sheet == HomeSheet.EXPANDED) "Zbaliť panel" else "Rozbaliť panel",
                        { changeSheet(if (sheet == HomeSheet.EXPANDED) HomeSheet.COLLAPSED else HomeSheet.EXPANDED) }, variant = TaxidoButtonVariant.TEXT) },
                    sheetContent = { Column(Modifier.heightIn(max = viewportHeight - 48.dp).verticalScroll(rememberScrollState())) { panel() } }) {
                    // Attribution remains inside the unobscured native SDK viewport.
                    map.HomeViewport(location, Modifier.fillMaxWidth().height((maxHeight - peek).coerceAtLeast(0.dp)))
                }
            }
        }
    }
}
