package eu.taxido.customer.feature.route

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.TextView
import android.text.Html
import android.text.method.LinkMovementMethod
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.BuildConfig
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.ui.Notice
import eu.taxido.customer.core.ui.Title
import java.math.RoundingMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun RouteScreen(model: RouteViewModel, map: CustomerMapAdapter, back: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val search by model.search.state.collectAsStateWithLifecycle()
    if (state.epoch != session.epoch || session.status != SessionStatus.AUTHENTICATED) {
        Notice("Overujeme zákaznícku reláciu…")
        return
    }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) model.cancelInput() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); model.cancelInput() }
    }
    var permissionEpoch by remember { mutableLongStateOf(-1L) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        if (model.state.value.epoch == permissionEpoch) {
            if (permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true || permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true) model.locate()
            else model.permissionDenied()
        }
    }
    TextButton(back) { Text("Späť na úvod") }
    Title(when (state.step) { 1 -> "Kam cestujete?"; 2 -> "Kategória vozidla"; else -> "Cena a rekapitulácia" })
    Text("Krok ${state.step} z 3 · Návrh jazdy", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    state.message?.let { Notice(it) }
    var remove by remember { mutableStateOf<String?>(null) }
    remove?.let { id -> AlertDialog(onDismissRequest = { remove = null }, title = { Text("Odstrániť zastávku?") },
        text = { Text("Ostatné body zostanú zachované. Pôvodná cenová ponuka sa zruší.") },
        confirmButton = { TextButton({ model.remove(id); remove = null }) { Text("Odstrániť") } },
        dismissButton = { TextButton({ remove = null }) { Text("Ponechať") } }) }
    if (state.step == 1) {
        state.draft.entries().forEach { entry ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ model.target(entry.id) }, Modifier.fillMaxWidth().semantics { selected = entry.id == state.target }) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(entry.title, style = MaterialTheme.typography.labelLarge)
                        Text(entry.point?.label ?: "Vyberte miesto", style = MaterialTheme.typography.bodyLarge)
                        entry.point?.coordinates?.let { Text("${it.latitude.toPlainString()}, ${it.longitude.toPlainString()}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
                val index = state.draft.stops.indexOfFirst { it.id == entry.id }
                if (index >= 0) {
                    // Vertical controls remain reachable at 200% font and in a narrow viewport.
                    TextButton({ model.move(entry.id, -1) }, enabled = index > 0) { Text("Vyššie: VIA ${index + 1}") }
                    TextButton({ model.move(entry.id, 1) }, enabled = index < state.draft.stops.lastIndex) { Text("Nižšie: VIA ${index + 1}") }
                    TextButton({ remove = entry.id }) { Text("Odstrániť: VIA ${index + 1}") }
                }
                HorizontalDivider()
            }
        }
        RouteAttributions(state.draft)
        TextButton(model::add, enabled = state.draft.stops.size < 8) { Text("Pridať zastávku (${state.draft.stops.size}/8)") }
        val entry = state.draft.entries().first { it.id == state.target }
        Text("Upravujete: ${entry.title}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (state.searching) {
            OutlinedTextField(search.query, model.search::query, Modifier.fillMaxWidth(), label = { Text("Adresa alebo miesto") }, singleLine = true)
            if (search.busy) { CircularProgressIndicator(); Notice("Overujeme miesto…") }
            search.message?.let { Notice(it) }
            search.suggestions.forEach { suggestion -> TextButton({ model.suggestion(suggestion) }, Modifier.fillMaxWidth(), enabled = !search.busy) { Text(suggestion.label) } }
            // Required attribution when predictions are displayed without a visible Google map.
            if (search.suggestions.isNotEmpty() && model.search.googleAttribution) GoogleAttribution()
            TextButton(model::cancelInput) { Text("Zrušiť vyhľadávanie") }
        } else {
            OutlinedButton(model::openSearch, Modifier.fillMaxWidth()) { Text("Vyhľadať / zmeniť adresu") }
            TextButton({ permissionEpoch = state.epoch; permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }, enabled = !state.locating) { Text("Použiť moju polohu") }
            if (state.locating) {
                Notice("Získavame jednu aktuálnu polohu…")
                TextButton(model::cancelInput) { Text("Zrušiť získanie polohy") }
            }
            map.Content(state.draft, state.target, model::target, model::point)
            if (BuildConfig.DEBUG) DiagnosticCoordinates(state.target, model)
        }
        Button({ model.step(2) }, Modifier.fillMaxWidth(), enabled = !state.searching && !state.locating) { Text("Pokračovať ku kategórii") }
    } else if (state.step == 2) {
        Text("Voľba slúži na výpočet ceny. Nepotvrdzuje dostupnosť auta ani vodiča.")
        VehicleCategory.entries.forEach { value ->
            OutlinedButton({ model.category(value) }, Modifier.fillMaxWidth().semantics { selected = value == state.draft.vehicleCategory }) {
                Text((if (value == state.draft.vehicleCategory) "Vybrané · " else "") + value.name)
            }
        }
        Button({ model.step(3) }, Modifier.fillMaxWidth()) { Text("Skontrolovať trasu a cenu") }
        TextButton({ model.step(1) }) { Text("Upraviť body trasy") }
    } else {
        state.draft.entries().forEach { entry -> Text("${entry.title}: ${entry.point?.label}") }
        RouteAttributions(state.draft)
        Text("Kategória: ${state.draft.vehicleCategory.name}")
        Text("Cenu, cestnú vzdialenosť a čas vypočíta server podľa platnej tarify. Výpočet spustíte potvrdením.")
        if (state.busy) { CircularProgressIndicator(); Notice("Server overuje trasu a cenu…") }
        Button({ model.price() }, Modifier.fillMaxWidth(), enabled = !state.busy) {
            Text(if (state.quote != null || state.message != null) "Vyžiadať novú cenu" else "Potvrdiť výpočet ceny")
        }
        if (state.quote == null && state.knownQuoteId != null) {
            TextButton({ model.price(state.knownQuoteId) }, enabled = !state.busy) { Text("Obnoviť známu ponuku") }
        }
        state.quote?.let { quote ->
            if (state.expired) Notice("Cenová ponuka už neplatí. Vyžiadajte novú cenu.")
            else {
                Text("${quote.grossTotal.setScale(2).toPlainString()} € s DPH", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Text("Cestná vzdialenosť: ${quote.distanceMeters.movePointLeft(3).stripTrailingZeros().toPlainString()} km")
                Text("Čas jazdy: ${quote.durationSeconds.divide(60.toBigDecimal(), 1, RoundingMode.HALF_UP).toPlainString()} min")
                Text("Bez DPH: ${quote.netTotal.toPlainString()} € · DPH ${quote.vatPercent.toPlainString()} %: ${quote.vatTotal.toPlainString()} €")
                Text("Platí do: ${DateTimeFormatter.ofPattern("d. M. yyyy HH:mm:ss").withZone(ZoneId.systemDefault()).format(quote.expiresAt)}")
                TextButton({ model.price(quote.quoteId) }, enabled = !state.busy) { Text("Overiť existujúcu ponuku") }
            }
        }
        Text("Čas jazdy nie je čas príjazdu vodiča. Jazda ešte nie je objednaná. Objednávanie zatiaľ nie je dostupné.")
        TextButton({ model.step(2) }) { Text("Zmeniť kategóriu") }
        TextButton({ model.step(1) }) { Text("Upraviť body trasy") }
    }
}

@Composable
private fun GoogleAttribution() {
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

@Composable
private fun DiagnosticCoordinates(target: String, model: RouteViewModel) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text("Diagnostika / test súradníc") }
    if (!open) return
    var latitude by remember(target) { mutableStateOf("") }
    var longitude by remember(target) { mutableStateOf("") }
    var invalid by remember(target) { mutableStateOf(false) }
    Text("Testovací režim. Ručné súradnice nenahrádzajú adresné UX taxislužby.")
    OutlinedTextField(latitude, { latitude = it.take(32); invalid = false }, Modifier.fillMaxWidth(), label = { Text("Zemepisná šírka") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
    OutlinedTextField(longitude, { longitude = it.take(32); invalid = false }, Modifier.fillMaxWidth(), label = { Text("Zemepisná dĺžka") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
    if (invalid) Notice("Neplatné súradnice. Šírka −90 až 90, dĺžka −180 až 180; bodka, najviac 7 desatinných miest.")
    TextButton({
        val coordinates = Coordinates.parse(latitude.trim(), longitude.trim())
        if (coordinates == null) invalid = true else model.point(RoutePoint(coordinates, "Ručne zadaný testovací bod"))
    }) { Text("Potvrdiť testovací bod") }
}
