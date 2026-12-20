package eu.taxido.mobile.feature.driver

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.offers.OfferStatus
import eu.taxido.mobile.feature.offers.offerCategory
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private val offerExpiry = DateTimeFormatter.ofPattern("d. M. HH:mm:ss").withZone(ZoneId.systemDefault())

@Composable
internal fun DriverOfferList(state: DriverState, now: Instant, elapsedNanos: Long, back: () -> Unit,
    refresh: () -> Unit, page: (Int) -> Unit, notice: String? = null, open: (UUID) -> Unit) {
    val result = state.offers
    val failure = state.failure ?: state.offerFailure
    val enabled = state.fresh && !state.busy && state.pending == null && failure == null
    LazyColumn(Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding(),
        contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { DriverTextButton("Späť na mapu", back); DriverHeading("Ponuky jázd") }
        item {
            notice?.let { DriverText(it, 15, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            when {
                state.pending != null -> DriverFeedback("pending", PENDING_COMMAND_MESSAGE)
                failure != null -> DriverFeedback(if (failure == Failure.NETWORK) "connection" else "server",
                    readinessFailure(failure))
                !state.fresh || result == null -> DriverText("Overujeme ponuky…", 15)
                result.items.isEmpty() -> DriverEmptyState(eu.taxido.mobile.R.drawable.empty_inbox, "Žiadne ponuky", "Nové ponuky sa zobrazia tu.")
            }
            DriverTextButton(if (state.pending == null) "Obnoviť ponuky" else "Overiť pôvodný príkaz",
                refresh, enabled = !state.busy && !state.refreshing)
        }
        items(result?.items.orEmpty(), key = { it.offerId }) { offer ->
            val remaining = offer.remaining(now, elapsedNanos)
            val status = when (offer.effectiveStatus) {
                OfferStatus.ACCEPTED -> "Prijatá"
                OfferStatus.DECLINED -> "Odmietnutá"
                OfferStatus.EXPIRED -> "Vypršala"
                OfferStatus.REVOKED -> "Stiahnutá"
                OfferStatus.OFFERED -> when {
                    remaining <= Duration.ZERO -> "Čas na prijatie uplynul"
                    !state.fresh || failure != null -> "Dostupnosť neoverená"
                    offer.actionable -> "Dostupná"
                    else -> "Nedostupná"
                }
            }
            HorizontalDivider(color = DriverStyle.border)
            DriverText(offerCategory(offer.vehicleCategory), 17, true)
            DriverText("$status · Platnosť do ${offerExpiry.format(offer.expiresAt)}", 14)
            DriverTextButton("Otvoriť ponuku", { open(offer.offerId) }, Modifier.testTag("offer-open-${offer.offerId}"),
                enabled = enabled && offer.canRespond(now, elapsedNanos))
        }
        item {
            if (state.page > 0) DriverTextButton("Predchádzajúca strana", { page(state.page - 1) }, enabled = enabled)
            if (result?.hasNext == true && state.page < 10000)
                DriverTextButton("Ďalšia strana", { page(state.page + 1) }, enabled = enabled)
        }
    }
}
