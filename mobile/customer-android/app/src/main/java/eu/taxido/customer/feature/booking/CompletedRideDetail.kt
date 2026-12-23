package eu.taxido.customer.feature.booking

import eu.taxido.customer.feature.rideoptions.formatEuro
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.route.displayName

/** One authoritative route line. New rides are A -> B; historic VIA rows are shown read-only if the server still returns them. */
internal data class CompletedRideStopLine(val title: String, val subtitle: String?, val destination: Boolean, val historicVia: Boolean)

internal fun BookingView.routeLines(): List<CompletedRideStopLine> = stops.map { stop ->
    CompletedRideStopLine(stop.name ?: stop.formattedAddress ?: stop.displayTitle(), stop.formattedAddress.takeIf { stop.name != null },
        stop.kind == "DROPOFF", stop.kind == "VIA")
}

internal fun BookingView.priceText() = formatEuro(price.gross)
internal fun BookingView.paymentMethodText() = if (paymentMethod == "CARD") "Karta" else "Hotovosť"

@Composable
internal fun CompletedRideSection(title: String, carded: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalTaxidoColors.current
    val body: @Composable () -> Unit = {
        Column(Modifier.padding(if (carded) TaxidoSpacing.base else 0.dp)) {
            Text(title, style = TaxidoType.supporting, fontWeight = FontWeight.Bold, color = c.mutedForeground,
                modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(TaxidoSpacing.sm))
            content()
        }
    }
    // Content that is a card itself stays bare, so borders never nest.
    Box(Modifier.fillMaxWidth().padding(bottom = TaxidoSpacing.md)) {
        if (carded) Surface(Modifier.fillMaxWidth(), color = c.surface, contentColor = c.foreground,
            shape = MaterialTheme.shapes.large, border = BorderStroke(1.dp, c.divider), content = body)
        else body()
    }
}

@Composable
internal fun CompletedRideRouteSection(detail: BookingView) = CompletedRideSection("Trasa") {
    TaxidoRouteStops(detail.routeLines().map {
        RouteStopLine(if (it.destination) RouteStop.DESTINATION else if (it.historicVia) RouteStop.VIA else RouteStop.PICKUP, it.title, it.subtitle)
    })
}

/** Price and payment: ride completion, chosen method and confirmed settlement are kept apart. */
@Composable
internal fun CompletedRidePaymentSection(detail: BookingView, fresh: Boolean) = CompletedRideSection("Platba a kategória") {
    CompletedRidePair("Cena objednávky vrátane DPH", detail.priceText())
    CompletedRidePair("Zvolená platba", detail.paymentMethodText())
    CompletedRidePair("Kategória", detail.price.category.displayName())
    PaymentResultSection(detail, fresh, Modifier.padding(top = 8.dp))
    if (detail.paymentResult(fresh)?.kind != PaymentResultKind.PAID)
        Text("Spôsob platby neznamená potvrdenú úhradu.", fontSize = 12.sp, color = LocalTaxidoColors.current.mutedForeground,
            modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun CompletedRidePair(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), color = LocalTaxidoColors.current.mutedForeground, fontSize = 14.sp)
        Text(value, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}
