package eu.taxido.customer.feature.booking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.R
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.route.displayName
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val slovak = Locale.forLanguageTag("sk-SK")
internal fun BookingStatus.badgeLabel() = when (this) {
    BookingStatus.SEARCHING -> "Hľadanie vodiča"
    BookingStatus.ASSIGNED -> "Vodič priradený"
    BookingStatus.ARRIVED -> "Vodič dorazil"
    BookingStatus.IN_PROGRESS -> "Prebieha jazda"
    BookingStatus.COMPLETED -> "Dokončená"
    BookingStatus.CANCELLED -> "Zrušená"
    BookingStatus.EXPIRED -> "Vypršala"
    BookingStatus.ABORTED -> "Predčasne ukončená"
    BookingStatus.WAITING_PAYMENT -> "Čaká na platbu"
    BookingStatus.UNKNOWN -> "Stav sa overuje"
}

@Composable
internal fun RideBadge(status: BookingStatus) {
    val c = LocalTaxidoColors.current
    val color = when (status) {
        BookingStatus.COMPLETED, BookingStatus.ARRIVED -> c.success
        BookingStatus.CANCELLED -> c.danger
        BookingStatus.ABORTED, BookingStatus.EXPIRED -> c.warning
        else -> c.primary
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(androidx.compose.ui.res.painterResource(when (status) {
            BookingStatus.COMPLETED -> R.drawable.ui_check
            BookingStatus.ARRIVED -> R.drawable.ui_pin
            else -> R.drawable.ui_car
        }), null,
            Modifier.size(13.dp), tint = color)
        Text(status.badgeLabel(), color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** The two marker shapes are the native equivalent of MagicPath Stops.tsx. */
@Composable
internal fun RideStopSymbol(destination: Boolean) {
    val color = LocalTaxidoColors.current.primary
    val flagColor = LocalTaxidoColors.current.onPrimary
    Canvas(Modifier.size(23.dp)) {
        val s = size.width / 32f
        if (!destination) {
            drawCircle(color.copy(alpha = .12f), radius = 10.7f * s)
            drawCircle(color, radius = 7.25f * s, style = Stroke(1.85f * s))
            drawCircle(color, radius = 3.35f * s)
        } else {
            val pin = Path().apply {
                moveTo(16*s,3.6f*s); cubicTo(3*s,3.6f*s,4*s,17*s,16*s,27*s)
                cubicTo(28*s,17*s,29*s,3.6f*s,16*s,3.6f*s); close()
            }
            drawPath(pin, color)
            val flag = Path().apply { moveTo(12.4f*s,18.2f*s); lineTo(12.4f*s,8.7f*s); moveTo(12.8f*s,9.4f*s); lineTo(19.6f*s,9.4f*s); lineTo(18.15f*s,11.6f*s); lineTo(19.6f*s,13.8f*s); lineTo(12.8f*s,13.8f*s) }
            drawPath(flag, flagColor, style = Stroke(1.6f*s))
        }
    }
}

@Composable
internal fun RideRouteRow(title: String, destination: Boolean, subtitle: String? = null) {
    val c = LocalTaxidoColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RideStopSymbol(destination)
        Column(Modifier.weight(1f)) {
            Text(title, color = if (destination) c.foreground else c.mutedForeground,
                fontSize = if (destination) 17.sp else 14.sp, fontWeight = if (destination) FontWeight.Black else FontWeight.Normal,
                lineHeight = if (destination) 23.sp else 20.sp)
            subtitle?.takeIf { it != title }?.let { Text(it, color = c.mutedForeground, fontSize = 13.sp, lineHeight = 19.sp) }
        }
    }
}

internal fun BookingListItem.pickupText(): String =
    stops.firstOrNull { it.kind == "PICKUP" }?.let { it.name ?: it.formattedAddress } ?: "Miesto nástupu"
internal fun BookingListItem.destinationText(): String =
    stops.lastOrNull { it.kind == "DROPOFF" }?.let { it.name ?: it.formattedAddress } ?: "Cieľ jazdy"
/** The list only carries the authoritative gross total; it is shown for completed rides only. */
internal fun BookingListItem.priceText(): String? =
    if (status == BookingStatus.COMPLETED) "${gross.toPlainString().replace('.', ',')} €" else null
/** Category plus chosen payment method. The method is a choice, never a statement that the fare was paid. */
internal fun BookingListItem.metaText(): String =
    "${category.displayName()} │ ${if (paymentMethod == "CARD") "Karta" else "Hotovosť"}"

@Composable
fun BookingHistoryRow(item: BookingListItem, open: () -> Unit) {
    val c = LocalTaxidoColors.current
    val active = item.status.active() || item.status == BookingStatus.WAITING_PAYMENT
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().testTag("booking-${item.id}")
        .semantics { contentDescription = "Detail jazdy" },
        color = if (active) c.selected else c.surface, shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, if (active) c.border else c.surfaceRaised)) {
        Column(Modifier.padding(start = 17.dp, end = 17.dp, top = 17.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (active) "Práve teraz" else DateTimeFormatter.ofPattern("d. MMMM · HH:mm", slovak).withZone(ZoneId.systemDefault()).format(item.createdAt),
                    Modifier.weight(1f), color = c.mutedForeground, fontSize = 13.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                item.priceText()?.takeIf { !active }?.let { price -> Text(price, fontSize = 18.sp, fontWeight = FontWeight.Black, color = c.foreground) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RideRouteRow(item.pickupText(), false)
                RideRouteRow(item.destinationText(), true)
            }
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = c.border.copy(alpha = .4f))
            Row(Modifier.fillMaxWidth().heightIn(min = 47.dp).padding(vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RideBadge(item.status)
                    if (!active) Text("│  ${item.metaText()}", color = c.mutedForeground, fontSize = 12.sp)
                }
                if (active) Text("Otvoriť jazdu", color = c.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ui_chevron), null, Modifier.size(18.dp), tint = c.mutedForeground)
            }
        }
    }
}

internal const val RIDE_LIST_TAG = "ride-history"

/** Shown under "Aktuálna jazda" when the server did not split the list itself. */
private fun BookingListItem.current() = status.active() || status == BookingStatus.WAITING_PAYMENT
private fun List<BookingListItem>.newestFirst() = distinctBy { it.id }.sortedByDescending { it.createdAt }

@Composable
fun RideListScreen(state: RideState, scope: BookingScope, select: (UUID) -> Unit,
    list: (BookingScope) -> Unit, more: () -> Unit, refresh: () -> Unit, home: () -> Unit,
    openItem: ((BookingListItem) -> Unit)? = null) {
    val c = LocalTaxidoColors.current
    val active = remember(state.overview, state.activeItems, state.items) {
        (if (state.overview) state.activeItems else state.items.filter { it.current() }).newestFirst()
    }
    val months = remember(state.overview, state.items) {
        (if (state.overview) state.items else state.items.filterNot { it.current() }).newestFirst()
            .groupBy { it.createdAt.atZone(ZoneId.systemDefault()).toLocalDate().withDayOfMonth(1) }.toList()
    }
    val open: (BookingListItem) -> Unit = { item -> openItem?.invoke(item) ?: select(item.id) }
    val firstLoad = state.loading && !state.loaded
    Surface(Modifier.fillMaxSize(), color = c.background) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Moje jazdy", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.foreground, modifier = Modifier.semantics { heading() })
            }
            // Above the list, so a failed refresh is visible without scrolling and the previous rides stay in place.
            Box(Modifier.padding(horizontal = 20.dp)) { TaxidoFormFeedback(state.failure?.message(), TaxidoFeedbackTone.ERROR) }
            TaxidoPullToRefresh(state.refreshing, refresh, Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize().testTag(RIDE_LIST_TAG),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 13.dp, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (active.isNotEmpty()) rideSection("active", "Aktuálna jazda", true, active, open)
                    if (firstLoad) item("skeleton") {
                        Text("Načítavame jazdy…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c.mutedForeground)
                        TaxidoLoadingSkeleton(label = null) { repeat(3) { BookingRowSkeleton() } }
                    }
                    if (state.loaded && months.isEmpty()) item("empty") {
                        Column(Modifier.fillMaxWidth().heightIn(min = if (active.isEmpty()) 400.dp else 290.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                            TaxidoIllustratedEmpty(R.drawable.empty_rides, if (active.isEmpty()) "Zatiaľ žiadne jazdy" else "Zatiaľ bez histórie",
                                "Dokončené jazdy nájdete tu.") {
                                if (active.isEmpty()) TaxidoButton("Objednať jazdu", home, Modifier.widthIn(max = 320.dp).fillMaxWidth())
                            }
                        }
                    }
                    months.forEachIndexed { index, (month, rides) ->
                        val title = month.format(DateTimeFormatter.ofPattern("LLLL yyyy", slovak)).replaceFirstChar { it.titlecase(slovak) }
                        rideSection(month.toString(), title, index == 0 && active.isEmpty(), rides, open)
                    }
                    item("actions") {
                        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                            if (state.cursor != null || state.activeCursor != null) TaxidoButton("Načítať ďalšie", more, Modifier.fillMaxWidth(),
                                TaxidoButtonVariant.SECONDARY, enabled = !state.loading, loading = state.loadingMore)
                            // The same refresh for users who cannot make the pull gesture, and the retry after a failure.
                            if (state.failure != null || active.isNotEmpty() || months.isNotEmpty()) TaxidoButton("Obnoviť zoznam", refresh,
                                Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled = !state.loading)
                        }
                    }
                }
            }
        }
    }
}

/** The key prefix keeps items unique even if a ride is briefly reported in both sections. */
private fun LazyListScope.rideSection(key: String, title: String, first: Boolean, rides: List<BookingListItem>, open: (BookingListItem) -> Unit) {
    item("$key-title") {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = LocalTaxidoColors.current.mutedForeground,
            modifier = Modifier.padding(top = if (first) 0.dp else 16.dp).semantics { heading() })
    }
    items(rides, { "$key-${it.id}" }) { item -> BookingHistoryRow(item) { open(item) } }
}

/** Same outline and line heights as [BookingHistoryRow]. */
@Composable
private fun BookingRowSkeleton() {
    Column(Modifier.fillMaxWidth().border(1.dp, LocalTaxidoColors.current.surfaceRaised, RoundedCornerShape(20.dp)).padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        TaxidoSkeletonBlock(Modifier.fillMaxWidth(.4f).height(16.dp))
        TaxidoSkeletonBlock(Modifier.fillMaxWidth(.7f).height(20.dp))
        TaxidoSkeletonBlock(Modifier.fillMaxWidth(.85f).height(23.dp))
        TaxidoSkeletonBlock(Modifier.fillMaxWidth(.5f).height(16.dp))
    }
}
