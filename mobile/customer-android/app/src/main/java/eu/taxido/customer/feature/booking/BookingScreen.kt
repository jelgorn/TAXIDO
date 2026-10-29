package eu.taxido.customer.feature.booking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteState

@Composable
fun BookingScreen(state: BookingState, route: RouteState, profile: ProfileState, model: BookingViewModel,
    back: () -> Unit, openProfile: () -> Unit, openBooking: ((java.util.UUID) -> Unit)? = null) {
    BackHandler { if (!state.busy) back() }
    var replay by remember(state.pending?.key) { mutableStateOf(false) }
    if (replay) AlertDialog(onDismissRequest = { replay = false }, title = { Text("Overiť pôvodnú objednávku?") },
        text = { Text("Opätovne odošleme rovnaký zámer s pôvodným kľúčom. Nevytvoríme nový zámer.") },
        confirmButton = { TaxidoButton("Opätovne odoslať pôvodnú objednávku", { replay = false; model.replay() }) },
        dismissButton = { TaxidoButton("Späť", { replay = false }, variant = TaxidoButtonVariant.TEXT) })
    TaxidoFormLayout(if (state.booking != null) "Objednávka je potvrdená" else if (state.pending != null || !state.ready) "Overenie objednávky" else "Potvrďte svoju jazdu",
        "Údaje a stav jazdy potvrdzuje služba TAXIDO.") {
        state.failure?.let {
            TaxidoFormFeedback(if (it == Failure.STORAGE) "Bezpečný záznam objednávky sa nedá overiť. Nové objednávanie je zablokované. Skontrolujte svoje jazdy a kontaktujte podporu; vymazanie aplikácie neruší serverovú objednávku."
                else if (state.code == "QUOTE_EXPIRED") "Cenová ponuka už neplatí. Vráťte sa na trasu a vyžiadajte novú cenu."
                else it.message(), TaxidoFeedbackTone.ERROR)
        }
        when {
            state.busy -> TaxidoFormFeedback("Overujeme objednávku… Neodosielajte nový zámer.")
            state.pending != null -> {
                TaxidoFormFeedback("Výsledok pôvodnej objednávky nie je potvrdený. Mohla už vzniknúť. Pôvodný zámer zostáva bezpečne uložený.", TaxidoFeedbackTone.WARNING)
                TaxidoButton("Načítať stav objednávky", model::restore, Modifier.fillMaxWidth())
                if (state.pending.bookingId == null && state.failure != Failure.STORAGE) TaxidoButton("Overiť pôvodnú objednávku opätovným odoslaním", { replay = true }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
            }
            state.booking != null -> {
                BookingReceipt(state.booking)
                openBooking?.let { TaxidoButton("Sledovať jazdu", { it(state.booking.id) }, Modifier.fillMaxWidth()) }
            }
            state.ready -> RideConfirmation(route, profile, { model.create(route, profile) }, openProfile)
            else -> TaxidoButton("Overiť bezpečný záznam", model::restore, Modifier.fillMaxWidth())
        }
        TaxidoButton("Späť na úvod", back, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled = !state.busy)
    }
}

@Composable
private fun RideConfirmation(route: RouteState, profile: ProfileState, confirm: () -> Unit, openProfile: () -> Unit) {
    val quote = route.quote
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            Text("Vaša trasa", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            route.draft.entries().forEach { Text("${it.title}\n${it.point?.label ?: "Vyberte miesto"}") }
            if (quote != null) {
                Text(quote.category.name)
                Text("${quote.grossTotal.toPlainString()} € s DPH", style = TaxidoType.price)
            }
            Text("Hotovosť", style = MaterialTheme.typography.titleMedium)
            Text("Potvrdením vznikne objednávka jazdy. Hotovosť neznamená potvrdenú úhradu. Vodiča zatiaľ nemáme potvrdeného.")
            if (profile.profile == null || !profile.loaded) {
                Text("Pred objednaním doplňte a načítajte zákaznícky profil.")
                TaxidoButton("Otvoriť profil", openProfile, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
            }
            if (quote == null || route.expired) Text("Cenová ponuka už nie je platná. Vráťte sa na trasu.")
            TaxidoButton("Potvrdiť objednávku", confirm, Modifier.fillMaxWidth(),
                enabled = quote != null && !route.expired && route.draft.quoteReference == quote.quoteId && profile.loaded && profile.profile != null && !profile.busy)
        }
    }
}

@Composable
private fun BookingReceipt(booking: BookingView) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Text(booking.status.label(),
            style = TaxidoType.stepHeading, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(TaxidoSpacing.base))
        Text("${booking.price.gross.toPlainString()} € s DPH", style = TaxidoType.price)
        Text("Hotovosť · ${booking.price.category.name}")
        Text("Pridelenie vodiča potvrdí až server. Čas príchodu zatiaľ nie je dostupný.")
    }
}
