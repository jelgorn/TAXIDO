package eu.taxido.customer.feature.route

import android.Manifest
import android.text.Html
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.core.ui.Notice
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.rideoptions.text

/** Activity-owned model; this host owns only presentation and input lifecycle. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun RouteScreen(model: RouteViewModel, map: CustomerMapAdapter, book: (() -> Unit)? = null, back: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val search by model.search.state.collectAsStateWithLifecycle()
    val offers by model.offers.collectAsStateWithLifecycle()
    // Estimate and quote validity are server instants; a one-second tick lets the panel notice expiry without any request.
    var clock by remember { mutableStateOf(java.time.Instant.now()) }
    if (state.step >= 2) LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); clock = java.time.Instant.now() } }
    val priceChangePending = offers.priceChange != null && state.quote != null
    val lifecycle = LocalLifecycleOwner.current
    val shown = LocalContentShown.current
    LaunchedEffect(map, shown) { if (shown) map.recheckPicker() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val queryFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) model.cancelEdit() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); model.cancelEdit() }
    }
    var permissionRequest by remember { mutableStateOf<LocationPermissionRequest?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        permissionRequest?.let { request ->
            model.locationPermissionResult(request, permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true || permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true)
        }
        permissionRequest = null
    }
    // A re-check of the same owner keeps this screen and its map composed; the shell covers it meanwhile.
    if (state.epoch != session.epoch || (session.status != SessionStatus.AUTHENTICATED && !session.status.keepsOwner)) {
        RouteStatusPanel("Overujeme vaše prihlásenie…")
        return
    }
    fun closeInput() { keyboard?.hide(); focus.clearFocus(); model.cancelEdit() }
    fun goBack() {
        when {
            state.picking && !state.searching -> model.cancelPicker()
            state.searching || state.locating -> closeInput()
            state.previousStep() != null -> model.step(requireNotNull(state.previousStep()))
            else -> back()
        }
    }
    LaunchedEffect(state.draft.dropoff?.coordinates, state.searching) {
        if (!state.searching && state.target == "dropoff" && state.draft.dropoff != null && state.draft.pickup == null) model.target("pickup")
    }
    val imeVisible = WindowInsets.isImeVisible
    BackHandler(!imeVisible) { goBack() }
    fun requestLocation() {
        permissionRequest = model.locationPermissionRequest()
        permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
    }
    if (state.picking && map.configured) {
        LocationPicker(state, search, model, map, ::requestLocation, ::goBack)
        return
    }
    // Step 1 is the compact address form; choosing on the map opens the picker.
    val formOnly = state.step == 1
    val vehicleAction: (eu.taxido.customer.feature.rideoptions.VehicleAction) -> Unit = { action -> when (action) {
        eu.taxido.customer.feature.rideoptions.VehicleAction.REQUEST_OFFER -> model.requestOffer()
        eu.taxido.customer.feature.rideoptions.VehicleAction.REFRESH_PRICE,
        eu.taxido.customer.feature.rideoptions.VehicleAction.RETRY -> model.refreshEstimates()
        eu.taxido.customer.feature.rideoptions.VehicleAction.CONFIRM_PRICE_CHANGE -> model.confirmPriceChange()
        eu.taxido.customer.feature.rideoptions.VehicleAction.CONTINUE -> book?.invoke() ?: Unit
        eu.taxido.customer.feature.rideoptions.VehicleAction.EDIT_ROUTE -> model.step(1)
        else -> Unit
    } }
    CustomerRouteLayout(state, imeVisible, mapAvailable = map.configured && !formOnly, formOnly = formOnly,
        mapContent = { modifier ->
            val quote = state.quote?.takeIf { state.step == 3 && !state.expired && state.draft.quoteReference == it.quoteId }
            if (state.searching) Spacer(modifier)
            else if (quote != null) {
                var displayed = state.draft
                quote.operationalPoints?.let { points ->
                    state.draft.entries().zip(points).forEach { (entry, point) ->
                        entry.point?.let { displayed = displayed.point(entry.id, it.copy(coordinates = point)) }
                    }
                }
                map.QuoteViewport(displayed, quote.road, modifier)
            }
            else map.QuoteViewport(state.draft, offers.snapshot?.estimate?.route?.road, modifier)
        },
        back = ::goBack,
        primary = {
            when {
                state.searching -> Unit // Back closes the search.
                state.step == 1 -> TaxidoButton("Pokračovať ku kategórii", { model.step(2) }, Modifier.fillMaxWidth(),
                    enabled = !state.locating)
                // With estimates the footer carries the vehicle panel's only action.
                state.step == 2 -> when (offers.estimatePhase) {
                    eu.taxido.customer.feature.rideoptions.EstimatePhase.LOADING,
                    eu.taxido.customer.feature.rideoptions.EstimatePhase.READY -> eu.taxido.customer.feature.rideoptions.VehicleSelectionAction(
                        offers.presentation(clock), vehicleAction, checking = state.busy)
                    else -> TaxidoButton("Skontrolovať trasu a cenu", { model.step(3) }, Modifier.fillMaxWidth())
                }
                priceChangePending -> Unit // The price-change card below owns the single confirm action.
                else -> TaxidoButton(if (state.quote != null || state.message != null) "Vyžiadať novú cenu" else "Potvrdiť výpočet ceny",
                    { model.price() }, Modifier.fillMaxWidth(), loading = state.busy, loadingLabel = "Overujeme cenu…")
            }
        }) {
        RouteStatusPanel(state.message, warning = true)
        when {
            state.step == 1 -> {
                RouteFields(state, search, open = { id -> model.target(id); model.openSearch() },
                    clear = model::clear, query = model::queryAddress, swap = model::swap, queryFocus = queryFocus)
                // Suggestions sit directly under the fields so the on-screen keyboard never hides them behind the action rows.
                if (state.searching) PlaceResults(search, { model.suggestion(it) }, model.search.googleAttribution) { queryFocus.requestFocus(); keyboard?.show() }
                if (map.pickerAvailable) RouteActionRow(TaxidoIcons.ChooseOnMap, "Vybrať na mape") { model.openPicker(state.target) }
                RouteActionRow(TaxidoIcons.MyLocation, "Použiť moju polohu", enabled = !state.locating, onClick = ::requestLocation)
                if (state.locating) {
                    RouteStatusPanel("Získavame jednu aktuálnu polohu…")
                    TaxidoButton("Zrušiť získanie polohy", ::closeInput, variant = TaxidoButtonVariant.TEXT)
                }
                if (!map.pickerAvailable) Text("Mapa teraz nie je dostupná. Adresu potvrdíte výberom z návrhov vyhľadávania.", style = MaterialTheme.typography.bodyMedium)
                if (!state.searching) RouteAttributions(state.draft)
            }
            state.step == 2 -> {
                val estimating = offers.estimatePhase == eu.taxido.customer.feature.rideoptions.EstimatePhase.LOADING ||
                    offers.estimatePhase == eu.taxido.customer.feature.rideoptions.EstimatePhase.READY
                if (estimating) {
                    // One public request priced the four categories; the binding quote is requested only for the chosen one.
                    val panel = offers.presentation(clock)
                    // Only a binding offer (a changed price already confirmed) may open checkout.
                    LaunchedEffect(state.checkoutRequested, panel.binding, state.quote?.quoteId, shown) {
                        if (shown && state.checkoutRequested && panel.binding && state.quote != null && book != null) { model.checkoutOpened(); book() }
                    }
                    eu.taxido.customer.feature.rideoptions.VehicleSelectionPanel(panel, model::selectVehicle,
                        vehicleAction, { if (priceChangePending) model.declinePriceChange() else model.changeCategory() }, showAction = false, scrollRows = false)
                } else {
                    // Estimates are unavailable (disabled, offline, rejected): the existing server-quote path stays fully usable.
                    RouteStatusPanel(offers.failure?.takeIf { it != eu.taxido.customer.feature.rideoptions.RideOptionsFailure.ESTIMATES_DISABLED }?.text(),
                        warning = true)
                    // Only a failure that the same request can still overcome; the coordinator drops a repeated tap.
                    if (offers.failure?.let { !it.needsRouteEdit && it != eu.taxido.customer.feature.rideoptions.RideOptionsFailure.ESTIMATES_DISABLED } == true)
                        TaxidoButton("Skúsiť znova", model::refreshEstimates, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                    VehicleCategorySelector(state.draft.vehicleCategory, model::selectVehicle)
                }
            }
            else -> {
                if (priceChangePending) eu.taxido.customer.feature.rideoptions.VehicleSelectionPanel(offers.presentation(clock), {},
                    { action -> if (action == eu.taxido.customer.feature.rideoptions.VehicleAction.CONFIRM_PRICE_CHANGE) model.confirmPriceChange() },
                    model::declinePriceChange)
                QuoteReview(state, { model.price(it) }, model::changeCategory, { model.step(1) }, book != null)
                book?.let { TaxidoButton("Pokračovať k objednávke", it, Modifier.fillMaxWidth(),
                    enabled = state.quote != null && !state.expired && !state.busy && !priceChangePending) }
                RouteAttributions(state.draft)
            }
        }
    }
}
@Composable
internal fun GoogleAttribution() {
    Text("Google Maps", maxLines = 1, fontSize = 14.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp,
        color = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color.White else Color(0xFF1F1F1F), modifier = Modifier.padding(vertical = 8.dp))
}

@Composable
private fun RouteAttributions(draft: RouteDraft) {
    val points = draft.entries().mapNotNull { it.point }.filter { it.googlePlace }
    if (points.isEmpty()) return
    GoogleAttribution()
    val color = MaterialTheme.colorScheme.onSurface
    points.flatMap { it.attributions }.distinct().forEach { html ->
        AndroidView(factory = { context -> TextView(context).apply { movementMethod = LinkMovementMethod.getInstance() } },
            update = { view -> view.text = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY); view.setTextColor(android.graphics.Color.argb(
                (color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())) })
    }
}
