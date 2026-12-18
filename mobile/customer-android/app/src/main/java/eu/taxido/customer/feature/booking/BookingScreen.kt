package eu.taxido.customer.feature.booking

import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import eu.taxido.customer.R
import androidx.compose.ui.semantics.*
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteState
import eu.taxido.customer.feature.route.displayName

internal suspend fun pollCheckout(read: () -> Unit, exhausted: () -> Unit) {
    repeat(300) { delay(3000); read() }
    exhausted()
}

@Composable
fun BookingScreen(state: BookingState, route: RouteState, profile: ProfileState, model: BookingViewModel,
    back: () -> Unit, openProfile: () -> Unit, openBooking: ((java.util.UUID) -> Unit)? = null) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var launchFailed by remember(state.pending?.key) { mutableStateOf(false) }
    var pollingPaused by remember(state.pending?.key) { mutableStateOf(false) }
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) model.restore() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.pending?.intentId, lifecycle) {
        if (state.pending?.intentId != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            pollingPaused = false
            pollCheckout(model::restore) { pollingPaused = true }
        }
    }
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
        state.payment?.let { payment ->
            if (payment.environment == "SANDBOX") TaxidoFormFeedback("GoPay Sandbox · testovacia platba bez skutočného prevodu peňazí.")
            val message = when (payment.status) {
                PaymentIntentStatus.PENDING_AUTHORIZATION -> if (payment.gwUrl == null) "Pripravujeme platbu na GoPay…" else "Čakáme na autorizáciu karty."
                PaymentIntentStatus.UNKNOWN -> "Overenie platby prebieha. Nevytvárajte náhradný zámer."
                PaymentIntentStatus.AUTHORIZED -> "Karta je autorizovaná. Server vytvára objednávku."
                PaymentIntentStatus.BOOKING_CREATED -> "Objednávku potvrdil server."
                PaymentIntentStatus.REJECTED -> when (payment.providerState) {
                    "CANCELED" -> stringResource(R.string.payment_canceled)
                    "TIMEOUTED" -> stringResource(R.string.payment_timed_out)
                    else -> "Platba bola zamietnutá. Objednávka nevznikla."
                }
                PaymentIntentStatus.EXPIRED -> if (payment.checkoutResolved) "Platobný zámer vypršal. Vyžiadajte a potvrďte novú cenu."
                    else stringResource(R.string.payment_release_pending)
            }
            TaxidoFormFeedback(message)
            if (payment.status in setOf(PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN) && payment.gwUrl != null)
                TaxidoButton("Pokračovať na GoPay", {
                    try { CustomTabsIntent.Builder().build().launchUrl(context, android.net.Uri.parse(payment.gwUrl.toASCIIString())); launchFailed = false }
                    catch (_: android.content.ActivityNotFoundException) { launchFailed = true }
                    catch (_: SecurityException) { launchFailed = true }
                }, Modifier.fillMaxWidth(), enabled = !state.busy && java.time.Instant.now().isBefore(payment.expiresAt))
        }
        if (launchFailed) TaxidoFormFeedback("Platobnú bránu sa nepodarilo otvoriť. Stav môžete bezpečne overiť bez nového zámeru.", TaxidoFeedbackTone.ERROR)
        if (pollingPaused) TaxidoFormFeedback(stringResource(R.string.payment_polling_paused), TaxidoFeedbackTone.WARNING)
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
            state.ready -> RideConfirmation(route, profile, state.cardAvailable, { model.create(route, profile) }, openProfile)
            else -> TaxidoButton("Overiť bezpečný záznam", model::restore, Modifier.fillMaxWidth())
        }
        TaxidoButton("Späť na úvod", back, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled = !state.busy)
    }
}

@Composable
private fun RideConfirmation(route: RouteState, profile: ProfileState, cardAvailable: Boolean, confirm: () -> Unit, openProfile: () -> Unit) {
    val quote = route.quote
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            Text("Vaša trasa", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            route.draft.entries().forEachIndexed { index, entry ->
                Text("${entry.title}\n${entry.point?.label ?: "Vyberte miesto"}")
                val resolved = quote?.operationalPoints?.getOrNull(index) ?: entry.point?.coordinates
                if (resolved != null && (resolved != entry.point?.coordinates || entry.point?.googlePlace == false)) {
                    Text("${resolved.latitude.toPlainString()}, ${resolved.longitude.toPlainString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (quote != null) {
                Text(quote.category.displayName())
                Text("${quote.grossTotal.toPlainString()} € s DPH", style = TaxidoType.price)
            }
            Text("Platba kartou cez GoPay", style = MaterialTheme.typography.titleMedium)
            Text("Objednávka vznikne až po overenej autorizácii od GoPay. Vodiča zatiaľ nemáme potvrdeného.")
            if (profile.profile == null || !profile.loaded) {
                Text("Pred objednaním doplňte a načítajte zákaznícky profil.")
                TaxidoButton("Otvoriť profil", openProfile, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
            }
            if (quote == null || route.expired) Text("Cenová ponuka už nie je platná. Vráťte sa na trasu.")
            if (cardAvailable) TaxidoButton("Pokračovať na GoPay", confirm, Modifier.fillMaxWidth(), enabled = quote != null && !route.expired && profile.loaded && !profile.busy && profile.profile != null)
            else Text("Platba kartou momentálne nie je dostupná. Novú jazdu zatiaľ nemožno objednať.")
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
        Text("${if (booking.paymentMethod == "CARD") "Karta" else "Hotovosť"} · ${booking.price.category.displayName()}")
        Text("Pridelenie vodiča potvrdí až server. Čas príchodu zatiaľ nie je dostupný.")
    }
}
