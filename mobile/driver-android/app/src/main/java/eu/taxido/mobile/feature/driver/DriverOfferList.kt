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
import androidx.compose.ui.unit.Dp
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

/** While a command is pending, a refresh opens its recovery; that must stay a deliberate tap, not a pull. */
internal fun DriverState.canPullOffers(): Boolean = pending == null && !busy

/** [bottomPadding] is the height covered by the floating navigation; the list adds its own spacing to it. */
@Composable
internal fun DriverOfferList(state: DriverState, now: Instant, elapsedNanos: Long, back: () -> Unit,
    refresh: () -> Unit, page: (Int) -> Unit, notice: String? = null,
    bottomPadding: Dp = 0.dp, open: (UUID) -> Unit) {
    val result = state.offers
    val failure = state.failure ?: state.offerFailure
    val enabled = state.fresh && !state.busy && state.pending == null && failure == null
    DriverRefreshBox(state.refreshing && result != null && state.canPullOffers(), refresh,
        Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding(), enabled = state.canPullOffers()) {
        LazyColumn(Modifier.fillMaxSize().testTag("offer-list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp + bottomPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { DriverSectionHeader("Ponuky jázd", back) {
                if (state.pending == null) DriverRefreshAction("Obnoviť ponuky", refresh, !state.busy && !state.refreshing)
            } }
            item {
                notice?.let { DriverText(it, 15, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                when {
                    state.pending != null -> DriverFeedback("pending", PENDING_COMMAND_MESSAGE)
                    failure != null && result == null -> DriverErrorState(failure, "Ponuky sa nenačítali", readinessFailure(failure), refresh)
                    failure != null -> DriverFeedback(if (failure == Failure.NETWORK) "connection" else "server",
                        readinessFailure(failure))
                    result == null && state.fresh && state.profile?.online == false ->
                        DriverEmptyState("Ste offline", "Ponuky sa zobrazia po prechode online.", DriverIcons.noOffers)
                    result == null -> OffersSkeleton()
                    !state.fresh -> DriverText("Overujeme ponuky…", 15)
                    result.items.isEmpty() -> DriverEmptyState("Žiadne ponuky", "Nové ponuky sa zobrazia tu.", DriverIcons.noOffers)
                }
                if (state.pending != null) DriverTextButton("Overiť poslednú zmenu", refresh, enabled = !state.busy && !state.refreshing)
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
}

/** Same lines as the offer rows. */
@Composable
private fun OffersSkeleton() {
    DriverSkeleton(Modifier.padding(vertical = 12.dp), "Overujeme ponuky…", 24.dp) {
        repeat(3) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DriverSkeletonLine(17, .35f)
                DriverSkeletonLine(14, .8f)
                DriverSkeletonLine(16, .4f)
            }
        }
    }
}
