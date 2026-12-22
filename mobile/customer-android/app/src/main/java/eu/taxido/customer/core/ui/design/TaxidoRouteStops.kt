package eu.taxido.customer.core.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** [label] is spoken where no visible label stands next to the mark. */
enum class RouteStop(val label: String) { PICKUP("Nástup"), VIA("Zastávka"), DESTINATION("Cieľ") }

class RouteStopLine(val stop: RouteStop, val title: String, val detail: String? = null, val label: String? = null)

/** The marks differ in shape, so pickup and destination are told apart without colour. */
class RouteStopMarks(@DrawableRes val pickup: Int = TaxidoIcons.Pickup, @DrawableRes val via: Int = TaxidoIcons.Via,
    @DrawableRes val destination: Int = TaxidoIcons.Destination)

private val MarkSize = 24.dp

/**
 * One end of a route: its mark, joined to its neighbours by a quiet dashed line, and any [content] beside it.
 * Rows stack without gaps, so the line stays continuous; they bring their own vertical padding.
 */
@Composable
fun TaxidoRouteStopRow(stop: RouteStop, first: Boolean, last: Boolean, modifier: Modifier = Modifier, described: Boolean = false,
    marks: RouteStopMarks = RouteStopMarks(), content: @Composable RowScope.() -> Unit) {
    val line = LocalTaxidoColors.current.mutedForeground
    Row(modifier.fillMaxWidth().drawBehind {
        val x = MarkSize.toPx() / 2; val gap = MarkSize.toPx() / 2 + 2.dp.toPx(); val middle = size.height / 2
        val dashes = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
        val visualX = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - x else x
        if (!first && middle > gap) drawLine(line, Offset(visualX, middle - gap), Offset(visualX, 0f), 1.5.dp.toPx(), pathEffect = dashes, alpha = .6f)
        if (!last && middle > gap) drawLine(line, Offset(visualX, middle + gap), Offset(visualX, size.height), 1.5.dp.toPx(), pathEffect = dashes, alpha = .6f)
    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
        TaxidoGlyph(when (stop) {
            RouteStop.PICKUP -> marks.pickup
            RouteStop.VIA -> marks.via
            RouteStop.DESTINATION -> marks.destination
        }, if (stop == RouteStop.VIA) Modifier.padding(5.dp) else Modifier, stop.label.takeIf { described },
            if (stop == RouteStop.VIA) MarkSize - 10.dp else MarkSize)
        content()
    }
}

/** The read-only route of the quote, checkout, active ride, history and ride detail. */
@Composable
fun TaxidoRouteStops(stops: List<RouteStopLine>, modifier: Modifier = Modifier, marks: RouteStopMarks = RouteStopMarks()) {
    val c = LocalTaxidoColors.current
    Column(modifier.fillMaxWidth()) {
        stops.forEachIndexed { index, line ->
            TaxidoRouteStopRow(line.stop, index == 0, index == stops.lastIndex, Modifier.semantics(mergeDescendants = true) {},
                described = line.label == null, marks = marks) {
                Column(Modifier.weight(1f).heightIn(min = 40.dp).padding(vertical = TaxidoSpacing.sm), verticalArrangement = Arrangement.Center) {
                    line.label?.let { Text(it, style = TaxidoType.supporting, color = c.mutedForeground) }
                    Text(line.title, style = TaxidoType.body, fontWeight = FontWeight.SemiBold)
                    line.detail?.takeIf { it != line.title }?.let { Text(it, style = TaxidoType.supporting, color = c.mutedForeground) }
                }
            }
        }
    }
}
