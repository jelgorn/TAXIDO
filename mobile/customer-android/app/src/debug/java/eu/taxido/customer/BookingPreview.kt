package eu.taxido.customer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.design.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import eu.taxido.customer.BookingCase.*
import eu.taxido.customer.app.CustomerBottomNavigation
import eu.taxido.customer.app.CustomerDestination

enum class BookingCase {
    MapHome, MapEmpty, MapActive,
    GPS, GPSOff, Denied, Blocked, NoMap, Loading, NoResults, Confirmed, Correction, AddressLoading, AddressMissing,
    Prices, Expanded, Pricing, SoldOut, NoPrice, Expired, RouteError,
    Checkout, LongRoute, CheckingPrice, ChangedPrice, QuoteExpired,
    Opening, Verifying, Cancelled, Failed, Unknown, Restore, Searching, Offline,
    Assigned, Arrived, Riding, NoDriver, DriverCancelled, ConfirmCancel, Cancelling, CancelUnknown,
    Reconnecting, Stale, NoPosition, NoEta, RideNoMap, ResumeRide, Settling, Paid, PaymentUnclear,
    LongIdentity, MinimalIdentity, CustomerCancelled, RideExpanded, HomeSearch, HomeArrived, HomeRiding, HomeResume,
    Completed, CaptureFailed, ReceiptPending, ReceiptMissing, ReceiptError, Receipt, HistoryBefore,
    History, HistoryEmpty, HistoryLoading, HistoryError, HistoryLong, Detail, DetailStop, DetailPending, Account, AccountLong
}

class BookingCases : PreviewParameterProvider<BookingCase> {
    override val values = BookingCase.entries.asSequence()
}

@Preview(name = "Izolovaný UI návrh bez backendu", widthDp = 393, heightDp = 850)
@Preview(name = "Izolovaný UI návrh bez backendu", widthDp = 320, heightDp = 740, fontScale = 1.5f, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
fun BookingPreview(@PreviewParameter(BookingCases::class) initial: BookingCase) {
    TaxidoDesignTheme { Box(Modifier.safeDrawingPadding()) { BookingDemo(initial) } }
}

@Composable
fun BookingDemo(initial: BookingCase, focusDestination: Boolean = !LocalInspectionMode.current,
    events: MutableState<BookingCase>? = null, logout: (() -> Unit)? = null) {
    val current: MutableState<BookingCase> = events ?: remember(initial) { mutableStateOf(initial) }
    val page = current.value
    var completed by remember { mutableStateOf<Trip?>(null) }
    var fare by remember(initial) { mutableStateOf(if (initial == Expired) fares[1] else fares.first()) }
    var stops by remember(initial) { mutableStateOf(if (initial == LongRoute || initial == LongIdentity)
        "Autobusová stanica Nivy, hlavný vstup z Mlynských nív, Bratislava – Ružinov" to
            "Hlavná železničná stanica, Námestie Franza Liszta, Bratislava – Staré Mesto"
        else "Nivy" to "Hlavná stanica") }
    val navigate: (BookingCase) -> Unit = {
        current.value = if (events != null && it == History && completed == null) HistoryEmpty else it
    }
    val parent = when (page) {
        GPS, GPSOff, Denied, Blocked, NoMap, Loading, NoResults, Confirmed -> MapHome
        Correction, AddressLoading, AddressMissing -> GPS
        in Prices..RouteError -> Confirmed
        in Checkout..QuoteExpired -> Prices
        Cancelled, Failed -> QuoteExpired
        else -> null
    }
    if (parent != null) androidx.activity.compose.BackHandler { navigate(parent) }
    if (page in Opening..Restore && parent == null || page == Offline)
        androidx.activity.compose.BackHandler { /* Waiting for the existing attempt. */ }
    val trip = if (events == null) null else Trip(stops.second, "18. 12. 2026 · 14:32", fare.price,
        stops.first, fare.name, metrics = "4,2 km  ·  13 min", outcome = page)
    LaunchedEffect(page) {
        if (page == Paid || page == ReceiptMissing || page == ReceiptPending || page == ReceiptError) completed = trip
    }
    Surface(Modifier.fillMaxSize()) {
        key(page) {
            when (page) {
                MapHome, MapEmpty, MapActive, HomeSearch, HomeArrived, HomeRiding, HomeResume -> HomePanel(page, navigate)
                Settling, Paid, PaymentUnclear, in Completed..AccountLong -> AfterRide(page, navigate,
                    if (page in History..AccountLong) completed else trip, logout)
                Searching, in Assigned..RideExpanded -> ActiveRidePanel(page, fare, stops, navigate)
                Correction, AddressLoading, AddressMissing -> PickupCorrection(page, navigate) {
                    stops = it to stops.second
                    navigate(if (stops.second.isBlank()) GPS else Confirmed)
                }
                Prices, Expanded, Pricing, SoldOut, NoPrice, Expired, RouteError ->
                    FarePanel(page, fare, { fare = it }, navigate)
                GPS, GPSOff, Denied, Blocked, NoMap, Loading, NoResults, Confirmed ->
                    RoutePanel(page, focusDestination, stops, navigate) { stops = it }
                else -> CheckoutPanel(page, fare, stops, navigate) { fare = it }
            }
        }
    }
}

@Composable
private fun HomePanel(page: BookingCase, navigate: (BookingCase) -> Unit) {
    val ride = when (page) {
        HomeSearch -> Searching
        MapActive -> Assigned
        HomeArrived -> Arrived
        HomeRiding -> Riding
        HomeResume -> ResumeRide
        else -> null
    }
    var tab by remember { mutableStateOf(CustomerDestination.HOME) }

    androidx.activity.compose.BackHandler(tab != CustomerDestination.HOME) { tab = CustomerDestination.HOME }
    val search = @Composable { TaxidoDestinationSearch("Kam cestujete?") { navigate(GPS) } }
    Column {
        if (tab == CustomerDestination.HOME) {
            Box(Modifier.weight(1f)) {
                BookingMap(Modifier.fillMaxSize(), ride = ride)
                val dark = LocalTaxidoColors.current.surface.luminance() < .5f
                Surface(Modifier.padding(16.dp), shape = MaterialTheme.shapes.medium) {
                    Image(painterResource(if (dark) R.drawable.taxido_wordmark_dark else R.drawable.taxido_wordmark_light),
                        "TAXIDO", Modifier.padding(12.dp).width(78.dp))
                }
            }
            TaxidoSheet {
                if (ride != null) {
                    RideCard(ride) { navigate(ride) }
                } else {
                    search()
                    Column(Modifier.fillMaxWidth().height(192.dp).verticalScroll(rememberScrollState())) {
                        if (page == MapEmpty) {
                            Text("Po prvej jazde tu nájdete posledné ciele.", Modifier.padding(16.dp),
                                style = TaxidoType.body, color = LocalTaxidoColors.current.mutedForeground)
                        } else {
                            Text("Posledné ciele", style = TaxidoType.button)
                            TaxidoMenuRow(TaxidoIcons.Place, "Hlavná stanica", "Námestie Franza Liszta") { navigate(Confirmed) }
                            TaxidoMenuRow(TaxidoIcons.Place, "Hlavná pošta", "Námestie SNP") { navigate(GPS) }
                        }
                    }
                }
            }
        } else Column(Modifier.weight(1f).fillMaxWidth().padding(20.dp)) {
            if (tab == CustomerDestination.ACTIVE_BOOKINGS) {
                Text("Moje jazdy", style = TaxidoType.pageHeading)
                if (ride != null) RideCard(ride) { navigate(ride) }
                else TaxidoEmptyState("Žiadne aktívne jazdy", illustration = R.drawable.illustration_ride_history)
            } else {
                Text("Účet", style = TaxidoType.pageHeading)
                TaxidoGlyph(TaxidoIcons.Account, Modifier.padding(vertical = 24.dp))
                Text("Osobné údaje", style = TaxidoType.button)
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center) {
            CustomerBottomNavigation(tab,
                home = { tab = CustomerDestination.HOME },
                rides = { if (ride == null) navigate(History) else tab = CustomerDestination.ACTIVE_BOOKINGS },
                account = { if (ride == null) navigate(Account) else tab = CustomerDestination.ACCOUNT })
        }
    }
}

@Composable
private fun RoutePanel(page: BookingCase, autofocus: Boolean, stops: Pair<String, String>,
    navigate: (BookingCase) -> Unit, save: (Pair<String, String>) -> Unit) {
    val focus = LocalFocusManager.current
    val destination = remember { FocusRequester() }
    val manual = page in listOf(GPSOff, Denied, Blocked)
    var from by remember { mutableStateOf(if (manual) "" else stops.first) }
    var to by remember { mutableStateOf(when (page) {
        Confirmed -> stops.second
        NoResults -> "Hlavnná"
        else -> "Hlavná"
    }) }
    var ready by remember { mutableStateOf(page == Confirmed) }
    var edited by remember { mutableStateOf(false) }
    var pickup by remember { mutableStateOf(false) }
    val query = if (pickup) from else to
    val places = listOf("Hlavná stanica" to "Námestie Franza Liszta, Bratislava",
        "Hlavná pošta" to "Námestie SNP, Bratislava", "Nivy" to "Mlynské nivy, Bratislava",
        "Letisko Bratislava" to "Ivanská cesta, Bratislava")
    val matches = places.filter { it.first.contains(query, ignoreCase = true) }
    fun change(first: Boolean, value: String) {
        if (first) from = value else to = value
        edited = true
        ready = false
        pickup = first
    }
    LaunchedEffect(Unit) { if (autofocus && page == GPS) destination.requestFocus() }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            TaxidoTopBar("Kam cestujete?", { navigate(MapHome) })
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically) {
                val ink = LocalTaxidoColors.current.foreground
                Canvas(Modifier.width(20.dp).fillMaxHeight()) {
                    val r = 5.dp.toPx()
                    val a = center.copy(y = size.height * .25f)
                    val b = center.copy(y = size.height * .75f)
                    drawLine(ink, a.copy(y = a.y + 2*r), b.copy(y = b.y - 2*r), 1.5.dp.toPx())
                    drawCircle(ink, r, a, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    drawRect(ink, b - androidx.compose.ui.geometry.Offset(r, r), androidx.compose.ui.geometry.Size(2*r, 2*r))
                }
                Column(Modifier.weight(1f)) {
                    listOf(true, false).forEach { first ->
                        val value = if (first) from else to
                        val label = if (first) "Nástup" else "Cieľ"
                        var focused by remember { mutableStateOf(false) }
                        TaxidoTextField(value, { change(first, it) }, label,
                            modifier = Modifier.onFocusChanged {
                                focused = it.hasFocus
                                if (focused) pickup = first
                            }.then(if (focused) Modifier.background(LocalTaxidoColors.current.selected,
                                MaterialTheme.shapes.medium) else Modifier),
                            focusRequester = if (first) null else destination,
                            keyboardOptions = KeyboardOptions(imeAction = if (first) ImeAction.Next else ImeAction.Search),
                            keyboardActions = KeyboardActions(onNext = { destination.requestFocus() }, onSearch = { focus.clearFocus() }),
                            trailingIcon = {
                                if (value.isNotEmpty()) IconButton({ change(first, "") },
                                    Modifier.size(48.dp).semantics { contentDescription = "Vymazať · $label" }) {
                                    Text("×", style = TaxidoType.stepHeading)
                                }
                            })
                    }
                }
                IconButton({
                    val previous = from
                    from = to
                    to = previous
                    pickup = !pickup
                    focus.clearFocus()
                }, Modifier.size(48.dp).semantics { contentDescription = "Vymeniť miesta" }) {
                    Text("⇅", style = TaxidoType.stepHeading)
                }
            }
            Column(Modifier.padding(horizontal = 12.dp)) {
                when {
                    ready -> Unit
                    !edited && page == Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TaxidoLoadingSkeleton { TaxidoSkeletonBlock(Modifier.fillMaxWidth().height(16.dp)) }
                    }
                    matches.isEmpty() -> TaxidoFormFeedback("Bez výsledkov. Skúste inú adresu.")
                    else -> matches.take(2).forEach { (name, address) ->
                        TaxidoMenuRow(TaxidoIcons.Place, name, address) {
                            change(pickup, name)
                            ready = from.isNotBlank() && to.isNotBlank()
                            focus.clearFocus()
                        }
                    }
                }
                HorizontalDivider()
                when (page) {
                    GPSOff, Denied, Blocked -> {
                        val (message, action) = when (page) {
                            GPSOff -> "Poloha je vypnutá." to "Zapnúť polohu"
                            Denied -> "Prístup k polohe ste zamietli." to "Povoliť polohu"
                            else -> "Prístup k polohe povoľte v nastaveniach aplikácie." to "Otvoriť nastavenia"
                        }
                        TaxidoFormFeedback("$message Nástup môžete zadať ručne.", TaxidoFeedbackTone.WARNING)
                        TaxidoButton(action, { navigate(GPS) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                    }
                    else -> TaxidoMenuRow(TaxidoIcons.MyLocation, "Použiť moju polohu") {
                        change(true, "Nivy")
                        focus.clearFocus()
                    }
                }
                if (page == NoMap) TaxidoFormFeedback("Mapa je nedostupná. Vyberte adresu zo zoznamu.", TaxidoFeedbackTone.ERROR)
                else TaxidoMenuRow(TaxidoIcons.ChooseOnMap, "Vybrať na mape") {
                    save(Pair(from, to))
                    navigate(Correction)
                }
            }
        }
        if (ready) TaxidoButton("Vybrať vozidlo", {
            save(Pair(from, to))
            navigate(Prices)
        }, Modifier.fillMaxWidth().padding(12.dp))
    }
}

@Composable
private fun PickupCorrection(page: BookingCase, navigate: (BookingCase) -> Unit, confirm: (String) -> Unit) {
    var moved by remember { mutableStateOf(false) }
    val address = if (moved) "Mlynské nivy 5, Bratislava" else "Mlynské nivy 3, Bratislava"
    Column {
        BookingMap(Modifier.weight(1f), back = { navigate(GPS) }, correct = true) { moved = true }
        TaxidoSheet {
            Text("Miesto nástupu", style = TaxidoType.sectionHeading)
            when (page) {
                AddressLoading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Hľadáme adresu pod špendlíkom…")
                }
                AddressMissing -> {
                    TaxidoFormFeedback("Adresu sa nepodarilo určiť.", TaxidoFeedbackTone.WARNING)
                    TaxidoButton("Zadať adresu ručne", { navigate(GPS) }, Modifier.fillMaxWidth())
                }
                else -> Text(address)
            }
            if (page != AddressMissing) TaxidoButton("Potvrdiť nástup", { confirm(address) },
                Modifier.fillMaxWidth(), enabled = page == Correction)
        }
    }
}
