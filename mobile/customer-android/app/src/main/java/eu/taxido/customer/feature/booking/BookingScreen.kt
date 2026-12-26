package eu.taxido.customer.feature.booking

import eu.taxido.customer.feature.rideoptions.formatEuro
import eu.taxido.customer.feature.rideoptions.formatDecimal
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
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
import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteState
import eu.taxido.customer.feature.route.displayName
import eu.taxido.customer.feature.route.stopLines

/** Fast while the customer is paying, then unhurried: an open payment is never left waiting for a tap. */
internal suspend fun pollCheckout(read: () -> Unit) {
    repeat(300) { delay(3000); read() }
    while (true) { delay(30_000); read() }
}

private fun launchGateway(context: android.content.Context, url: java.net.URI): Boolean = try {
    CustomTabsIntent.Builder().build().launchUrl(context, android.net.Uri.parse(url.toASCIIString())); true
} catch (_: android.content.ActivityNotFoundException) { false } catch (_: SecurityException) { false }

@Composable
fun BookingScreen(state: BookingState, route: RouteState, profile: ProfileState, model: BookingViewModel,
    back: () -> Unit, openProfile: () -> Unit, openBooking: ((java.util.UUID) -> Unit)? = null,
    reloadProfile: () -> Unit = {},
    /** Runs its argument with a price the server still honours; see RouteViewModel.order. */
    order: ((RouteState) -> Unit) -> Unit = { it(route) }) {
    // A price renewed after the customer left this screen must not start a payment.
    val open = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) { onDispose { open.set(false) } }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var launchFailed by remember(state.pending?.key) { mutableStateOf(false) }
    // The gateway opens by itself only for an intent created in this screen session; a restored one waits for the customer.
    var created by rememberSaveable { mutableStateOf(false) } // set by this screen's own create/replay, never by a restore
    var opened by rememberSaveable(state.payment?.id?.toString()) { mutableStateOf(false) }
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) model.restore() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.pending?.intentId, lifecycle) {
        if (state.pending != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            pollCheckout(model::restore)
        }
    }
    if (state.committing) created = true
    // The first check runs under the finished checkout with its action loading, so titles and content do not swap.
    val confirming = state.pending == null && state.booking == null && (state.ready || state.busy && state.failure == null)
    val gateway = state.payment?.takeIf { it.status in setOf(PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN) && it.gwUrl != null }
    // A covered checkout opens nothing and goes nowhere: both wait until the session is confirmed again.
    val shown = LocalContentShown.current
    LaunchedEffect(gateway?.id, gateway?.gwUrl, created, shown) {
        if (shown && gateway != null && created && !opened && java.time.Instant.now().isBefore(gateway.expiresAt)) {
            opened = true; launchFailed = !launchGateway(context, gateway.gwUrl!!)
        }
    }
    // Only a server-created booking continues to the existing active ride; returning from GoPay alone proves nothing.
    val confirmed = state.booking?.id
    LaunchedEffect(confirmed, shown) { if (shown && confirmed != null) openBooking?.invoke(confirmed) }
    // Only a command in flight holds the customer here; a background read continues without the screen.
    val leave = { if (!state.committing) back() }
    BackHandler { leave() }
    // A check the customer asked for shows its progress; the periodic one stays silent.
    var asked by remember(state.pending?.key) { mutableStateOf(false) }
    LaunchedEffect(state.busy) { if (!state.busy) asked = false }
    Column(Modifier.fillMaxSize()) {
    TaxidoTopBar(if (state.booking != null) "Objednávka je potvrdená" else if (!confirming) "Overenie objednávky" else "Potvrďte svoju jazdu", leave)
    TaxidoFormLayout("", "", showBrand = false) {
        state.failure?.let {
            TaxidoFormFeedback(if (it == Failure.STORAGE) "Uložená objednávka sa nedá overiť, preto teraz nemôžete objednať ďalšiu. Skontrolujte Moje jazdy alebo kontaktujte podporu. Odinštalovanie aplikácie objednávku nezruší."
                else if (state.code == "QUOTE_EXPIRED") "Cenu treba overiť znova. Objednávka nevznikla, skúste pokračovať ešte raz."
                else if (state.code == "PAYMENT_RECOVERY_REQUIRED") stringResource(R.string.payment_previous_open)
                else if (state.code == "INTENT_NOT_FOUND" && state.pending == null) stringResource(R.string.payment_never_created)
                else it.message(), TaxidoFeedbackTone.ERROR)
            if (it == Failure.STORAGE) eu.taxido.customer.core.ui.SupportContact()
        }
        // The outcome mark sits above its explanation. An order without a known payment result is still being verified.
        (state.payment?.illustration() ?: R.drawable.illustration_payment_pending.takeIf { state.payment == null && state.pending != null })
            ?.let { TaxidoIllustration(it, Modifier.align(Alignment.CenterHorizontally)) }
        state.payment?.let { payment ->
            if (payment.environment == "SANDBOX") TaxidoFormFeedback("GoPay Sandbox · testovacia platba bez skutočného prevodu peňazí.")
            val message = when (payment.status) {
                PaymentIntentStatus.PENDING_AUTHORIZATION -> if (payment.gwUrl == null) "Otvárame platobnú bránu…" else "Overujeme rezerváciu platby. Ak ste ju nedokončili, otvorte GoPay."
                PaymentIntentStatus.UNKNOWN -> "Výsledok platby sa zatiaľ overuje. Neplaťte znova, pôvodná platba zostáva zachovaná."
                PaymentIntentStatus.AUTHORIZED -> "Suma rezervovaná. Vytvárame objednávku…"
                PaymentIntentStatus.BOOKING_CREATED -> "Suma rezervovaná. Objednávka vznikla."
                PaymentIntentStatus.REJECTED -> when (payment.providerState) {
                    "CANCELED" -> stringResource(R.string.payment_canceled)
                    "TIMEOUTED" -> stringResource(R.string.payment_timed_out)
                    else -> "Platba zamietnutá. Objednávka nevznikla."
                }
                PaymentIntentStatus.EXPIRED -> if (payment.checkoutResolved) "Čas na platbu vypršal a objednávka nevznikla. Vyžiadajte novú cenu."
                    else stringResource(R.string.payment_release_pending)
            }
            TaxidoFormFeedback(message, when {
                payment.status == PaymentIntentStatus.REJECTED -> TaxidoFeedbackTone.ERROR
                payment.status == PaymentIntentStatus.EXPIRED -> TaxidoFeedbackTone.WARNING
                else -> TaxidoFeedbackTone.INFO
            })
            if (payment.status in setOf(PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN) && payment.gwUrl != null)
                TaxidoButton("Otvoriť GoPay", {
                    opened = true; launchFailed = !launchGateway(context, payment.gwUrl)
                }, Modifier.fillMaxWidth(), enabled = !state.committing && java.time.Instant.now().isBefore(payment.expiresAt))
        }
        if (launchFailed) TaxidoFormFeedback("Platobnú bránu sa nepodarilo otvoriť. Skúste to znova; nová platba tým nevznikne.", TaxidoFeedbackTone.ERROR)
        when {
            confirming -> RideConfirmation(route, profile, state, { order { if (open.get()) model.create(it, profile) } }, model::restore, openProfile, reloadProfile)
            state.pending != null -> {
                // Without a known payment the one check also resends the original order: same key, so never a second payment.
                val unknown = state.payment == null && state.pending.bookingId == null && state.failure != Failure.STORAGE
                if (state.payment == null) TaxidoFormFeedback("Výsledok pôvodnej objednávky nie je potvrdený. Mohla už vzniknúť, preto zostáva uložená a novú platbu neponúkame.", TaxidoFeedbackTone.WARNING)
                if (unknown) TaxidoButton("Overiť pôvodnú objednávku", { model.replay() }, Modifier.fillMaxWidth(),
                    loading = state.committing, loadingLabel = "Overujeme objednávku…")
                else TaxidoButton("Načítať stav objednávky", { asked = true; model.restore() }, Modifier.fillMaxWidth(), enabled = !state.committing,
                    loading = asked && state.busy && !state.committing, loadingLabel = "Načítavame stav…")
            }
            state.busy -> TaxidoFormFeedback("Overujeme objednávku…")
            state.booking != null -> {
                BookingReceipt(state.booking)
                openBooking?.let { TaxidoButton("Sledovať jazdu", { it(state.booking.id) }, Modifier.fillMaxWidth()) }
            }
            else -> TaxidoButton("Skúsiť znova", model::restore, Modifier.fillMaxWidth())
        }
    }
    }
}

/** Compact checkout: vehicle, A -> B, payment, authoritative price and exactly one action, the next step that is really possible. */
@Composable
private fun RideConfirmation(route: RouteState, profile: ProfileState, state: BookingState, confirm: () -> Unit, recheck: () -> Unit,
    openProfile: () -> Unit, reloadProfile: () -> Unit) {
    val c = LocalTaxidoColors.current
    val quote = route.quote
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            if (quote != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                Image(painterResource(quote.category.rideOptionImage()), null, Modifier.size(width = 72.dp, height = 44.dp), contentScale = ContentScale.Fit)
                Text(quote.category.displayName(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            }
            TaxidoRouteStops(route.draft.stopLines())
            HorizontalDivider(color = c.divider)
            Text("Platba kartou cez GoPay", style = MaterialTheme.typography.bodyMedium)
            if (quote != null) Column {
                Text("${formatEuro(quote.grossTotal)} s DPH", style = TaxidoType.price)
                Text("z toho DPH ${formatEuro(quote.vatTotal)} (${formatDecimal(quote.vatPercent)} %)",
                    style = MaterialTheme.typography.bodySmall, color = c.mutedForeground)
            }
        }
    }
    val view = LocalView.current
    // Acknowledges the tap that starts the payment, not its result.
    val pay = { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM); confirm() }
    // The first reason that stops the order is the only one shown.
    val full = Modifier.fillMaxWidth()
    when {
        state.busy -> TaxidoButton("Pokračovať k platbe", confirm, full, enabled = false, loading = true,
            loadingLabel = if (state.committing) "Pripravujeme platbu…" else "Overujeme objednávku…")
        route.busy -> TaxidoButton("Pokračovať k platbe", confirm, full, enabled = false, loading = true, loadingLabel = "Overujeme cenu…")
        quote == null || route.message != null -> {
            TaxidoFormFeedback(route.message ?: "Cenu sa nepodarilo overiť.", TaxidoFeedbackTone.WARNING)
            TaxidoButton("Skúsiť znova", confirm, full)
        }
        profile.profile == null && !profile.loaded && profile.failure != null -> {
            TaxidoFormFeedback("Profil sa nepodarilo načítať. " + profile.failure.message(), TaxidoFeedbackTone.ERROR)
            TaxidoButton("Skúsiť znova", reloadProfile, full, loading = profile.busy, loadingLabel = "Načítavame profil…")
        }
        !profile.loaded || profile.busy -> TaxidoButton("Pokračovať k platbe", confirm, full, enabled = false, loading = true, loadingLabel = "Načítavame profil…")
        profile.profile == null -> {
            TaxidoFormFeedback("Na objednanie potrebujeme vaše meno a telefón. Jazda vás tu počká.")
            TaxidoButton("Doplniť profil", openProfile, full)
        }
        !state.cardAvailable -> {
            TaxidoFormFeedback("Platba kartou teraz nie je dostupná. Trasa zostáva pripravená.", TaxidoFeedbackTone.WARNING)
            TaxidoButton("Skúsiť znova", recheck, full)
        }
        route.priceBefore != null -> {
            TaxidoFormFeedback("Cena jazdy sa zmenila z ${formatEuro(route.priceBefore)} na ${formatEuro(quote.grossTotal)}.", TaxidoFeedbackTone.WARNING)
            TaxidoButton("Súhlasím s cenou ${formatEuro(quote.grossTotal)} a pokračovať", pay, full)
        }
        else -> TaxidoButton("Pokračovať k platbe", pay, full, loadingLabel = "Pripravujeme platbu…")
    }
}

@Composable
private fun BookingReceipt(booking: BookingView) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Text(booking.status.label(),
            style = TaxidoType.stepHeading, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(TaxidoSpacing.base))
        Text("${formatEuro(booking.price.gross)} s DPH", style = TaxidoType.price)
        Text(booking.price.category.displayName())
        Text("Hľadáme vodiča. Čas príchodu zatiaľ nepoznáme.")
    }
}
