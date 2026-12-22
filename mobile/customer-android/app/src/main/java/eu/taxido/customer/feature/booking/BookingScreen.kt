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
import androidx.compose.foundation.Image
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import eu.taxido.customer.feature.rideoptions.rideOptionImage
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

private fun launchGateway(context: android.content.Context, url: java.net.URI): Boolean = try {
    CustomTabsIntent.Builder().build().launchUrl(context, android.net.Uri.parse(url.toASCIIString())); true
} catch (_: android.content.ActivityNotFoundException) { false } catch (_: SecurityException) { false }

@Composable
fun BookingScreen(state: BookingState, route: RouteState, profile: ProfileState, model: BookingViewModel,
    back: () -> Unit, openProfile: () -> Unit, openBooking: ((java.util.UUID) -> Unit)? = null, editRoute: (() -> Unit)? = null) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var launchFailed by remember(state.pending?.key) { mutableStateOf(false) }
    var pollingPaused by remember(state.pending?.key) { mutableStateOf(false) }
    // The gateway opens by itself only for an intent created in this screen session; a restored one waits for the customer.
    var created by rememberSaveable { mutableStateOf(false) } // set by this screen's own create/replay, never by a restore
    var opened by rememberSaveable(state.payment?.id?.toString()) { mutableStateOf(false) }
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
    if (state.committing) created = true
    val gateway = state.payment?.takeIf { it.status in setOf(PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN) && it.gwUrl != null }
    LaunchedEffect(gateway?.id, gateway?.gwUrl, created) {
        if (gateway != null && created && !opened && java.time.Instant.now().isBefore(gateway.expiresAt)) {
            opened = true; launchFailed = !launchGateway(context, gateway.gwUrl!!)
        }
    }
    // Only a server-created booking continues to the existing active ride; returning from GoPay alone proves nothing.
    val confirmed = state.booking?.id
    LaunchedEffect(confirmed) { if (confirmed != null) openBooking?.invoke(confirmed) }
    BackHandler { if (!state.busy) back() }
    var replay by remember(state.pending?.key) { mutableStateOf(false) }
    if (replay) AlertDialog(onDismissRequest = { replay = false }, title = { Text("Overiť pôvodnú objednávku?") },
        text = { Text("Odošleme znova tú istú objednávku. Druhá jazda ani druhá platba tým nevznikne.") },
        confirmButton = { TaxidoButton("Opätovne odoslať pôvodnú objednávku", { replay = false; model.replay() }) },
        dismissButton = { TaxidoButton("Späť", { replay = false }, variant = TaxidoButtonVariant.TEXT) })
    Column(Modifier.fillMaxSize()) {
    TaxidoTopBar(if (state.booking != null) "Objednávka je potvrdená" else if (state.pending != null || !state.ready) "Overenie objednávky" else "Potvrďte svoju jazdu", { if (!state.busy) back() })
    TaxidoFormLayout("", "", showBrand = false) {
        state.failure?.let {
            TaxidoFormFeedback(if (it == Failure.STORAGE) "Uložená objednávka sa nedá overiť, preto teraz nemôžete objednať ďalšiu. Skontrolujte Moje jazdy alebo kontaktujte podporu. Odinštalovanie aplikácie objednávku nezruší."
                else if (state.code == "QUOTE_EXPIRED") "Cenová ponuka už neplatí. Vráťte sa na trasu a vyžiadajte novú cenu."
                else it.message(), TaxidoFeedbackTone.ERROR)
        }
        // The outcome mark sits above its explanation. An order without a known payment result is still being verified.
        (state.payment?.illustration() ?: R.drawable.illustration_payment_pending.takeIf { state.payment == null && state.pending != null })
            ?.let { TaxidoIllustration(it, Modifier.align(Alignment.CenterHorizontally)) }
        state.payment?.let { payment ->
            if (payment.environment == "SANDBOX") TaxidoFormFeedback("GoPay Sandbox · testovacia platba bez skutočného prevodu peňazí.")
            val message = when (payment.status) {
                PaymentIntentStatus.PENDING_AUTHORIZATION -> if (payment.gwUrl == null) "Pripravujeme platbu na GoPay…" else "Čakáme na autorizáciu karty."
                PaymentIntentStatus.UNKNOWN -> "Overujeme výsledok platby. Neplaťte znova, pôvodná platba zostáva zachovaná."
                PaymentIntentStatus.AUTHORIZED -> "Karta je overená. Vytvárame objednávku…"
                PaymentIntentStatus.BOOKING_CREATED -> "Karta je overená a objednávka vznikla."
                PaymentIntentStatus.REJECTED -> when (payment.providerState) {
                    "CANCELED" -> stringResource(R.string.payment_canceled)
                    "TIMEOUTED" -> stringResource(R.string.payment_timed_out)
                    else -> "Platba bola zamietnutá. Objednávka nevznikla."
                }
                PaymentIntentStatus.EXPIRED -> if (payment.checkoutResolved) "Čas na platbu vypršal a objednávka nevznikla. Vyžiadajte novú cenu."
                    else stringResource(R.string.payment_release_pending)
            }
            TaxidoFormFeedback(message)
            if (payment.status in setOf(PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN) && payment.gwUrl != null)
                TaxidoButton("Otvoriť GoPay", {
                    opened = true; launchFailed = !launchGateway(context, payment.gwUrl)
                }, Modifier.fillMaxWidth(), enabled = !state.busy && java.time.Instant.now().isBefore(payment.expiresAt))
        }
        if (launchFailed) TaxidoFormFeedback("Platobnú bránu sa nepodarilo otvoriť. Skúste to znova; nová platba tým nevznikne.", TaxidoFeedbackTone.ERROR)
        if (pollingPaused) TaxidoFormFeedback(stringResource(R.string.payment_polling_paused), TaxidoFeedbackTone.WARNING)
        when {
            state.busy && !(state.ready && state.committing && state.pending == null && state.booking == null) ->
                TaxidoFormFeedback("Overujeme objednávku…")
            state.pending != null -> {
                TaxidoFormFeedback("Výsledok pôvodnej objednávky nie je potvrdený. Mohla už vzniknúť, preto zostáva uložená a novú platbu neponúkame.", TaxidoFeedbackTone.WARNING)
                TaxidoButton("Načítať stav objednávky", model::restore, Modifier.fillMaxWidth())
                if (state.pending.bookingId == null && state.failure != Failure.STORAGE) TaxidoButton("Overiť pôvodnú objednávku opätovným odoslaním", { replay = true }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
            }
            state.booking != null -> {
                BookingReceipt(state.booking)
                openBooking?.let { TaxidoButton("Sledovať jazdu", { it(state.booking.id) }, Modifier.fillMaxWidth()) }
            }
            state.ready -> RideConfirmation(route, profile, state.cardAvailable, state.busy, { model.create(route, profile) }, openProfile, editRoute)
            else -> TaxidoButton("Skúsiť znova", model::restore, Modifier.fillMaxWidth())
        }
    }
    }
}

/** Compact checkout: vehicle, A -> B, authoritative price with VAT and one payment action. */
@Composable
private fun RideConfirmation(route: RouteState, profile: ProfileState, cardAvailable: Boolean, busy: Boolean, confirm: () -> Unit,
    openProfile: () -> Unit, editRoute: (() -> Unit)?) {
    val quote = route.quote
    val usable = quote != null && !route.expired
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            if (quote != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                Image(painterResource(quote.category.rideOptionImage()), null, Modifier.size(width = 72.dp, height = 48.dp), contentScale = ContentScale.Fit)
                Text(quote.category.displayName(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            }
            route.draft.entries().forEach { entry ->
                Column { Text(entry.title, style = MaterialTheme.typography.labelMedium, color = LocalTaxidoColors.current.mutedForeground)
                    Text(entry.point?.label ?: "Vyberte miesto") }
            }
            if (editRoute != null) TaxidoButton("Upraviť trasu", editRoute, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled = !busy)
            if (quote != null) Column {
                Text("${quote.grossTotal.toPlainString()} € s DPH", style = TaxidoType.price)
                Text("z toho DPH ${quote.vatTotal.toPlainString()} € (${quote.vatPercent.stripTrailingZeros().toPlainString()} %)",
                    style = MaterialTheme.typography.bodySmall, color = LocalTaxidoColors.current.mutedForeground)
            }
            Text("Platba kartou cez GoPay", style = MaterialTheme.typography.titleSmall)
            if (profile.profile == null || !profile.loaded) {
                Text("Pred platbou doplňte a načítajte zákaznícky profil.")
                TaxidoButton("Otvoriť profil", openProfile, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
            }
            if (!usable) Text("Cenová ponuka už nie je platná. Upravte trasu a vyžiadajte novú cenu.")
            if (cardAvailable) TaxidoButton("Pokračovať k platbe", confirm, Modifier.fillMaxWidth(), loading = busy, loadingLabel = "Pripravujeme platbu…",
                enabled = usable && !busy && profile.loaded && !profile.busy && profile.profile != null)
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
        Text("Hľadáme vodiča. Čas príchodu zatiaľ nepoznáme.")
    }
}
