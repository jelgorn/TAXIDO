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
import eu.taxido.customer.core.ui.Notice
import eu.taxido.customer.core.ui.design.*

/** Activity-owned model; this host owns only presentation and input lifecycle. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun RouteScreen(model: RouteViewModel, map: CustomerMapAdapter, book: (() -> Unit)? = null, back: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val search by model.search.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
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
    if (state.epoch != session.epoch || session.status != SessionStatus.AUTHENTICATED) {
        RouteStatusPanel("Overujeme zákaznícku reláciu…")
        return
    }
    fun closeInput() { keyboard?.hide(); focus.clearFocus(); model.cancelEdit() }
    fun goBack() {
        when {
            state.pendingMapPoint != null -> model.cancelMapPoint()
            state.searching || state.locating || state.pendingVia != null -> closeInput()
            state.previousStep() != null -> model.step(requireNotNull(state.previousStep()))
            else -> back()
        }
    }
    LaunchedEffect(state.draft.dropoff?.coordinates, state.searching) {
        if (!state.searching && state.target == "dropoff" && state.draft.dropoff != null && state.draft.pickup == null) model.target("pickup")
    }
    val imeVisible = WindowInsets.isImeVisible
    BackHandler(!imeVisible) { goBack() }
    var remove by remember { mutableStateOf<String?>(null) }
    remove?.let { id ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Odstrániť zastávku?") },
            text = { Text("Ostatné body zostanú zachované. Pôvodná cenová ponuka sa zruší.") },
            confirmButton = { TaxidoButton("Odstrániť", { model.remove(id); remove = null }, variant = TaxidoButtonVariant.DESTRUCTIVE) },
            dismissButton = { TaxidoButton("Ponechať", { remove = null }, variant = TaxidoButtonVariant.TEXT) })
    }
    CustomerRouteLayout(state, imeVisible, mapAvailable = map.configured && !state.searching,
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
            else if (state.step == 1) {
                val preview = state.pendingMapPoint?.let { state.editingDraft.point(state.target, it) } ?: state.draft
                map.RouteViewport(preview, state.target, model::target, model::previewMapPoint, modifier)
            } else map.BookingViewport(state.draft, modifier)
        },
        back = ::goBack, home = { closeInput(); back() },
        primary = {
            when {
                state.searching -> TaxidoButton("Zrušiť vyhľadávanie", ::closeInput, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.SECONDARY)
                state.pendingMapPoint != null -> {
                    val confirm = when (state.target) {
                        "pickup" -> "Potvrdiť miesto nástupu"
                        "dropoff" -> "Potvrdiť cieľ"
                        else -> "Potvrdiť zastávku"
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                        TaxidoButton("Zrušiť", model::cancelMapPoint, Modifier.weight(1f), variant = TaxidoButtonVariant.SECONDARY)
                        TaxidoButton(confirm, model::confirmMapPoint, Modifier.weight(2f))
                    }
                }
                state.step == 1 -> TaxidoButton("Pokračovať ku kategórii", { model.step(2) }, Modifier.fillMaxWidth(),
                    enabled = !state.locating && state.pendingVia == null)
                state.step == 2 -> TaxidoButton("Skontrolovať trasu a cenu", { model.step(3) }, Modifier.fillMaxWidth())
                else -> TaxidoButton(if (state.quote != null || state.message != null) "Vyžiadať novú cenu" else "Potvrdiť výpočet ceny",
                    { model.price() }, Modifier.fillMaxWidth(), loading = state.busy)
            }
        }) {
        state.message?.let { RouteStatusPanel(it, warning = true) }
        when {
            state.searching -> AddressPicker(search, model::queryAddress, { model.suggestion(it) }, model.search.googleAttribution)
            state.step == 1 -> {
                RoutePointsEditor(state, model::target, model::add, { remove = it }, model::move)
                RouteAttributions(state.draft)
                val entry = state.editingDraft.entries().first { it.id == state.target }
                Text("Upravujete: ${entry.title}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                TaxidoButton("Vyhľadať / zmeniť adresu", model::openSearch, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.SECONDARY)
                TaxidoButton("Použiť moju polohu", {
                    permissionRequest = model.locationPermissionRequest()
                    permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.TEXT, enabled = !state.locating)
                if (state.locating) {
                    RouteStatusPanel("Získavame jednu aktuálnu polohu…")
                    TaxidoButton("Zrušiť získanie polohy", ::closeInput, variant = TaxidoButtonVariant.TEXT)
                }
                Text(if (map.configured) "Ak chcete bod upraviť, ťuknite na nové miesto na mape a potvrďte ho." else "Adresu potvrdíte výberom z overených výsledkov vyhľadávania.", style = MaterialTheme.typography.bodyMedium)
            }
            state.step == 2 -> {
                Text("Cenu a dostupnosť pre zvolenú kategóriu overí server. Kapacita závisí od konkrétneho vozidla.",
                    style = MaterialTheme.typography.bodyMedium)
                VehicleCategorySelector(state.draft.vehicleCategory, model::category)
                TaxidoButton("Upraviť body trasy", { model.step(1) }, variant = TaxidoButtonVariant.TEXT)
            }
            else -> {
                QuoteReview(state, { model.price(it) }, { model.step(2) }, { model.step(1) }, book != null)
                book?.let { TaxidoButton("Pokračovať k objednávke", it, Modifier.fillMaxWidth(), enabled = state.quote != null && !state.expired && !state.busy) }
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
