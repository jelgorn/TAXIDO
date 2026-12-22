package eu.taxido.customer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.BookingCase.*
import eu.taxido.customer.app.CustomerBottomNavigation
import eu.taxido.customer.app.CustomerDestination
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.VehicleCategory
import java.time.Instant
import java.util.UUID

// Only explicit synthetic outcomes. No inference from ride completion or elapsed time.
internal data class Trip(
    val destination: String, val date: String, val amount: String?,
    val origin: String = "Nivy", val category: String = "Comfort",
    val stop: String? = null, val metrics: String? = null,
    val status: BookingStatus = BookingStatus.COMPLETED, val outcome: BookingCase = Paid
)

private val sample = Trip("Hlavná stanica", "18. 12. 2026 · 14:32", "8,90 €", metrics = "4,2 km  ·  13 min")
private val trips = listOf(
    sample,
    Trip("Eurovea", "16. 12. 2026 · 09:15", "12,40 €", "Račianske mýto", "Business", outcome = PaymentUnclear),
    Trip("Hlavná pošta", "12. 12. 2026 · 11:20", null, status = BookingStatus.CANCELLED, outcome = CustomerCancelled),
    Trip("Letisko Bratislava", "8. 12. 2026 · 06:00", "24,50 €", "Hlavná stanica", "Business", "Nivy"),
    Trip("Michalská brána", "4. 12. 2026 · 20:38", "6,70 €", "Aupark")
)

@Composable
internal fun AfterRide(scene: BookingCase, navigate: (BookingCase) -> Unit, journey: Trip?, logout: (() -> Unit)?) {
    var page by remember { mutableStateOf(scene) }
    var selected by remember { mutableStateOf(journey ?: when (scene) {
        DetailPending -> trips[1]
        DetailStop -> trips[3]
        else -> sample
    }) }
    var returnTo by remember { mutableStateOf(if (scene == Receipt) Paid else scene) }
    val history = page in HistoryBefore..HistoryLong
    val account = page == Account || page == AccountLong
    val detail = page in Detail..DetailPending
    // A history fixture with an unresolved charge must retain recovery across tab switches.
    var recovery by remember { mutableStateOf(scene == DetailPending) }
    val home = { navigate(if (recovery) HomeResume else MapHome) }
    val showHistory = {
        page = if (logout != null && journey == null) HistoryEmpty else History
    }
    val outcome = if (detail) selected.outcome else page
    val resolved = outcome in listOf(Paid, ReceiptPending, ReceiptMissing, ReceiptError, CustomerCancelled)
    val back: () -> Unit = {
        when {
            page == Receipt -> page = returnTo
            detail -> if (scene in HistoryBefore..HistoryLong) page = scene else showHistory()
            history || account -> home()
            resolved -> navigate(MapHome)
            else -> navigate(HomeResume)
        }
    }
    BackHandler(onBack = back)
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxSize()) {
        if (history || account) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(if (account) "Účet" else "Moje jazdy", Modifier.padding(vertical = 18.dp).semantics { heading() },
                    style = TaxidoType.pageHeading)
                if (account) AccountPreview(page == AccountLong, showHistory, logout)
                else HistoryPreview(page, journey, { page = HistoryLoading }) {
                    selected = it
                    if (it.outcome == PaymentUnclear) recovery = true
                    page = Detail
                }
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 20.dp), contentAlignment = Alignment.Center) {
                CustomerBottomNavigation(if (account) CustomerDestination.ACCOUNT else CustomerDestination.BOOKING_HISTORY,
                    home, showHistory, { page = Account })
            }
            return@Column
        }
        if (detail || page == Receipt) TaxidoTopBar(if (detail) "Detail jazdy" else "Účtenka", back)
        key(page) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (page == Receipt) {
                    Column(Modifier.fillMaxWidth().background(c.surfaceAlt, MaterialTheme.shapes.large).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("TAXIDO", style = TaxidoType.pageHeading)
                        Text(selected.date, color = c.mutedForeground)
                        HorizontalDivider(color = c.divider)
                        Text("Jazda  ·  " + selected.amount, style = TaxidoType.button)
                        Text("Spolu  " + selected.amount, style = TaxidoType.price)
                        HorizontalDivider(color = c.divider)
                        CardMethod()
                    }
                    Text("Ukážka účtenky. Náhľad nie je daňovým dokladom. Reálny doklad bude dostupný po spustení.",
                        color = c.mutedForeground, style = TaxidoType.supporting)
                } else {
                    if (detail) {
                        Text(selected.date, style = TaxidoType.button)
                        RideBadge(selected.status)
                        RouteFacts(selected, true)
                        HorizontalDivider(color = c.divider)
                        CardMethod()
                    } else {
                        Box(Modifier.size(56.dp).background(c.primary, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(androidx.compose.ui.res.painterResource(TaxidoIcons.Success), null,
                                Modifier.size(30.dp), tint = c.onPrimary)
                        }
                        Text("Jazda dokončená", Modifier.semantics { heading() }, style = TaxidoType.pageHeading)
                    }
                    selected.amount?.let {
                        Text("Celková cena", color = c.mutedForeground, style = TaxidoType.supporting)
                        Text(it, style = TaxidoType.price.copy(fontSize = 38.sp, lineHeight = 44.sp))
                    }
                    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (outcome) {
                            Completed -> Text("Čakáme na informáciu o platbe.")
                            Settling -> {
                                LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.primary)
                                Text("Platba sa spracúva. Platbu neopakujte.")
                            }
                            PaymentUnclear -> TaxidoFormFeedback("Platbu zatiaľ nevieme potvrdiť. Neopakujte ju.", TaxidoFeedbackTone.WARNING)
                            CaptureFailed -> Text("Platbu sa nepodarilo dokončiť", color = c.danger, style = TaxidoType.button)
                            CustomerCancelled -> Text("Rezervácia sumy bola uvoľnená.")
                            Paid, ReceiptPending, ReceiptMissing, ReceiptError ->
                                Text("Zaplatené kartou", style = TaxidoType.button, color = c.success)
                            else -> Text("Platba nepotvrdená")
                        }
                    }
                    if (!detail) RouteFacts(selected, false)
                    HorizontalDivider(color = c.divider)
                    when (outcome) {
                        Paid -> TaxidoButton("Zobraziť účtenku", {
                            returnTo = page
                            page = Receipt
                        }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                        ReceiptPending -> Text("Účtenku pripravujeme. Neskôr ju nájdete v detaile jazdy.")
                        ReceiptError -> Text("Účtenku sa nepodarilo načítať. Skúste to neskôr v detaile jazdy.", color = c.danger)
                        ReceiptMissing, CustomerCancelled, CaptureFailed -> Text("Účtenka nie je dostupná.")
                        else -> Text("Účtenka čaká na potvrdenie platby.")
                    }
                }
            }
        }
        if (!detail && page != Receipt) TaxidoButton(if (resolved) "Späť na domov" else "Skontrolovať stav",
            if (resolved) back else ({ navigate(ResumeRide) }),
            Modifier.fillMaxWidth().padding(16.dp).testTag("completion-footer"))
    }
}

@Composable
private fun RouteFacts(trip: Trip, full: Boolean) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxWidth().background(c.surfaceAlt, MaterialTheme.shapes.large).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(trip.category, style = TaxidoType.button)
        if (full) {
            TaxidoRouteStops(listOf(RouteStopLine(RouteStop.PICKUP, trip.origin, "Nástup")))
            trip.stop?.let { TaxidoRouteStops(listOf(RouteStopLine(RouteStop.VIA, it, "Zastávka"))) }
        }
        TaxidoRouteStops(listOf(RouteStopLine(RouteStop.DESTINATION, trip.destination, "Cieľ")))
        trip.metrics?.let { Text(it, style = TaxidoType.supporting) }
    }
}

@Composable
private fun HistoryPreview(page: BookingCase, journey: Trip?, retry: () -> Unit, open: (Trip) -> Unit) {
    val c = LocalTaxidoColors.current
    when (page) {
        HistoryLoading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.primary)
            Text("Načítavame jazdy…", Modifier.padding(vertical = 16.dp))
        }
        HistoryError, HistoryEmpty -> Column(Modifier.verticalScroll(rememberScrollState())) {
            if (page == HistoryError) TaxidoEmptyState("História nie je dostupná",
                "Skontrolujte pripojenie a skúste to znova.") { TaxidoButton("Skúsiť znova", retry) }
            else TaxidoEmptyState("Zatiaľ žiadne jazdy", "Po prvej jazde tu nájdete jej detail aj stav platby.", illustration = R.drawable.illustration_ride_history)
        }
        else -> {
            val rows = remember(page) {
                if (journey != null) listOf(journey) else if (page != HistoryLong) trips else List(30) {
                    sample.copy(destination = "Hlavná železničná stanica, Námestie Franza Liszta, Bratislava – Staré Mesto",
                        date = "${30 - it}. 11. 2026 · 14:32", amount = if (it % 2 == 0) "1 234,56 €" else "0,90 €")
                }
            }
            LazyColumn(Modifier.testTag("ride-list"), contentPadding = PaddingValues(bottom = 16.dp)) {
                itemsIndexed(rows) { index, trip ->
                    if (page == HistoryBefore) {
                        val id = UUID(0, index.toLong())
                        BookingHistoryRow(BookingListItem(id, id, trip.status,
                            Instant.parse("2026-12-" + trip.date.takeWhile { it.isDigit() }.padStart(2, '0') + "T" + trip.date.takeLast(5) + ":00Z"),
                            if (trip.category == "Business") VehicleCategory.BUSINESS else VehicleCategory.ECONOMY,
                            (trip.amount ?: "0").substringBefore(" ").replace(',', '.').toBigDecimal(),
                            stops = listOf(BookingRouteLabel(0, "PICKUP", trip.origin, null),
                                BookingRouteLabel(1, "DROPOFF", trip.destination, null)))) { open(trip) }
                        Spacer(Modifier.height(12.dp))
                    } else {
                        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Detail jazdy") { open(trip) }.padding(vertical = 15.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(trip.destination, Modifier.padding(end = 8.dp), style = TaxidoType.button)
                                    trip.amount?.let { Text(it, style = TaxidoType.button, modifier = Modifier.semantics {
                                        contentDescription = "Cena jazdy $it"
                                    }) }
                                }
                                Text(trip.date + "  ·  " + trip.category, color = c.mutedForeground, style = TaxidoType.supporting)
                                RideBadge(trip.status)
                                if (trip.outcome == PaymentUnclear) Text("Platba nepotvrdená", color = c.warning, style = TaxidoType.supporting)
                            }
                            TaxidoGlyph(TaxidoIcons.Forward)
                        }
                        HorizontalDivider(color = c.divider)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountPreview(long: Boolean, rides: () -> Unit, logout: (() -> Unit)?) {
    val c = LocalTaxidoColors.current
    var info by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(54.dp).background(c.surfaceAlt, CircleShape), contentAlignment = Alignment.Center) {
                TaxidoGlyph(TaxidoIcons.Account)
            }
            Text(if (long) "Alexandra Katarína Novotná-Kováčová" else "Alexandra Novotná", style = TaxidoType.sectionHeading)
        }
        Spacer(Modifier.height(8.dp))
        TaxidoMenuRow(TaxidoIcons.PersonalData, "Osobné údaje", "Profil a preferovaný jazyk") { info = "Osobné údaje" }
        TaxidoMenuRow(TaxidoIcons.Rides, "Platby za jazdy", "Metóda a stav v detaile jazdy", rides)
        TaxidoMenuRow(TaxidoIcons.Notifications, "Upozornenia") { info = "Upozornenia" }
        TaxidoMenuRow(TaxidoIcons.Settings, "Nastavenia a súkromie", "Jazyk, poloha a povolenia") { info = "Nastavenia a súkromie" }
        TaxidoMenuRow(TaxidoIcons.Help, "Pomoc a podpora") { info = "Pomoc a podpora" }
        LogoutAction { info = "Odhlásiť sa" }
    }
    info?.let {
        AlertDialog(onDismissRequest = { info = null }, title = { Text(it) },
            text = { Text(if (it == "Odhlásiť sa" && logout != null) "Chcete sa odhlásiť z ukážkového účtu?"
                else "Izolovaná UI ukážka bez backendu. Účet aj prihlásenie zostávajú bez zmeny.") },
            dismissButton = { TextButton({ info = null }) { Text("Zavrieť") } },
            confirmButton = {
                if (it == "Odhlásiť sa" && logout != null)
                    TextButton({ info = null; logout() }) { Text("Potvrdiť odhlásenie") }
            })
    }
}

@Composable
internal fun LogoutAction(action: () -> Unit) {
    TextButton(action, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(androidx.compose.ui.res.painterResource(TaxidoIcons.SignOut), null, Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text("Odhlásiť sa", style = TaxidoType.button)
    }
}
