package eu.taxido.mobile.feature.earnings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.DriverRepository
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun EarningsRoute(repository: DriverRepository, back: () -> Unit) {
    val session by repository.auth.state.collectAsState()
    if (session.status != SessionStatus.AUTHENTICATED || session.epoch != repository.epoch || session.identity != repository.identity) {
        EarningsScreen(EarningsState.Failed(Failure.STALE), back, {}, {})
        return
    }
    val scope = rememberCoroutineScope()
    val owner = remember(repository, scope) {
        EarningsOwner(scope, repository::earningsSummary, repository::earnings, repository::checkSession)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> owner.refresh()
                Lifecycle.Event.ON_PAUSE -> owner.clear()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            owner.clear()
        }
    }
    val state by owner.state.collectAsState()
    EarningsScreen(state, back, owner::refresh, owner::more)
}

private val slovak = Locale.forLanguageTag("sk-SK")
internal fun formatEarnings(amount: BigDecimal): String = NumberFormat.getCurrencyInstance(slovak).format(amount)

@Composable
fun EarningsScreen(state: EarningsState, back: () -> Unit, refresh: () -> Unit, loadMore: () -> Unit) {
    val date = remember { DateTimeFormatter.ofPattern("d. M. uuuu, HH:mm", slovak).withZone(ZoneId.systemDefault()) }
    LazyColumn(Modifier.fillMaxSize().testTag("earnings-list"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DriverIconButton("back", "Späť", back)
                DriverHeading("Zárobky", 22, Modifier.semantics { heading() }, heavy = true)
            }
            Spacer(Modifier.height(16.dp))
            DriverText("Interná DEMO evidencia. Potvrdenie DEMO neznamená výplatu ani inkaso hotovosti.",
                14, color = DriverStyle.muted, height = 1.5f)
        }
        when (state) {
            EarningsState.Initial, EarningsState.Loading, EarningsState.Refreshing -> item {
                DriverButton(if (state == EarningsState.Refreshing) "Obnovujeme zárobky…" else "Načítavame zárobky…",
                    {}, secondary = true, loading = true)
            }
            is EarningsState.Failed -> item {
                EarningsNotice(failureText(state.failure))
                if (state.failure != Failure.STALE) DriverTextButton("Skúsiť znova", refresh)
            }
            is EarningsState.Ready -> {
                item {
                    val summary = state.summary
                    DriverText("Celkové evidované zárobky", 15, color = DriverStyle.muted)
                    DriverHeading(formatEarnings(summary.totalDriverEarnings), 24, Modifier.testTag("earnings-total"), heavy = true)
                    Spacer(Modifier.height(12.dp))
                    Amount("DEMO potvrdené", summary.confirmedDemoEarnings, Modifier.testTag("earnings-confirmed"))
                    Amount("Čaká na potvrdenie", summary.pendingDemoConfirmation, Modifier.testTag("earnings-pending"))
                    Amount("Hrubá hodnota jázd", summary.grossRideValue)
                    Amount("Provízia TAXIDO", summary.totalPlatformCommission)
                    DriverText("Dokončené jazdy: ${summary.totalCompletedRides}", 15)
                    DriverTextButton("Obnoviť zárobky", refresh)
                    HorizontalDivider(color = DriverStyle.border)
                }
                item { DriverHeading("História zárobkov", 18, Modifier.semantics { heading() }) }
                if (state.history.items.isEmpty()) item {
                    DriverText("Zatiaľ nemáte evidované zárobky.", 15, color = DriverStyle.muted)
                }
                items(state.history.items, key = { it.earningId.toString() }) { earning ->
                    Column(Modifier.testTag("earnings-entry"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DriverText(date.format(earning.completedAt), 14, color = DriverStyle.muted)
                        DriverText(formatEarnings(earning.driverEarning), 18, true)
                        DriverText(if (earning.paymentMethod == EarningsPaymentMethod.CASH) "Hotovosť (CASH)" else "Karta (CARD)", 14)
                        DriverText(if (earning.status == EarningsStatus.PAYMENT_CONFIRMED_DEMO) "DEMO potvrdené"
                            else "Evidované · čaká na potvrdenie", 14, color = DriverStyle.muted)
                        HorizontalDivider(color = DriverStyle.border)
                    }
                }
                if (state.history.items.isNotEmpty()) item {
                    state.pageFailure?.let { EarningsNotice(failureText(it)) }
                    when {
                        state.history.hasMore && state.history.page < 10000 ->
                            DriverButton(if (state.pageFailure == null) "Načítať ďalšie" else "Zopakovať načítanie",
                                loadMore, secondary = true, loading = state.loadingMore)
                        state.history.hasMore -> DriverText("Dosiahli ste limit prezerania histórie.", 14, color = DriverStyle.muted)
                        else -> DriverText("Koniec histórie", 14, color = DriverStyle.muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun Amount(label: String, value: BigDecimal, modifier: Modifier = Modifier) {
    Column(modifier.padding(bottom = 8.dp)) {
        DriverText(label, 14, color = DriverStyle.muted)
        DriverText(formatEarnings(value), 16, true)
    }
}

@Composable
private fun EarningsNotice(text: String) {
    DriverText(text, 15, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

private fun failureText(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Zárobky sa nepodarilo načítať. Skontrolujte pripojenie."
    Failure.FORBIDDEN -> "Na zobrazenie zárobkov potrebujete schválený profil vodiča."
    Failure.STALE, Failure.UNAUTHORIZED -> "Na zobrazenie zárobkov sa znova prihláste."
    Failure.UNAVAILABLE, Failure.RATE_LIMITED -> "Služba zárobkov je dočasne nedostupná."
    Failure.PROTOCOL -> "Server vrátil neplatné údaje o zárobkoch."
    else -> "Zárobky sa nepodarilo načítať."
}
