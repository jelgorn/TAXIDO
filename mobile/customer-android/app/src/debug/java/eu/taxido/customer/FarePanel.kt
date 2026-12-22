package eu.taxido.customer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.design.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import eu.taxido.customer.BookingCase.*

internal data class Fare(val name: String, val description: String, val image: Int, val price: String)

internal val fares = listOf(
    Fare("Comfort", "Na každý deň", R.drawable.vehicle_comfort_v2, "8,90 €"),
    Fare("Business", "Vyššia trieda", R.drawable.vehicle_business_v2, "12,40 €"),
    Fare("First Class", "Najvyššia trieda", R.drawable.vehicle_first_class_v2, "18,60 €"),
    Fare("XXL", "Viac batožiny", R.drawable.vehicle_xxl_v2, "14,20 €"),
)

@Composable
internal fun FarePanel(page: BookingCase, selected: Fare, select: (Fare) -> Unit, navigate: (BookingCase) -> Unit) {
    var expanded by remember { mutableStateOf(page == Expanded) }
    val large = LocalDensity.current.fontScale > 1.2f
    val error = page == Expired || page == RouteError
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val limit = maxHeight * (if (expanded) .85f else if (large) .77f else .66f)
        Column {
            BookingMap(Modifier.weight(1f),
                route = page != RouteError, back = { navigate(Confirmed) })
            Surface(Modifier.heightIn(max = limit), shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                shadowElevation = TaxidoDimensions.sheetElevation) {
                Column(Modifier.padding(horizontal = 12.dp)) {
                    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sheet")
                        .pointerInput(Unit) { detectVerticalDragGestures { _, amount -> expanded = amount < 0 } }
                        .clickable(onClickLabel = if (expanded) "Zbaliť" else "Rozbaliť") { expanded = !expanded },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Surface(Modifier.padding(vertical = 7.dp).size(40.dp, 4.dp), shape = CircleShape,
                            color = LocalTaxidoColors.current.divider) {}
                        Text("Vyberte si jazdu", style = TaxidoType.sectionHeading)
                        if (page != RouteError) Text("4,2 km  ·  12 min", style = TaxidoType.supporting,
                            color = LocalTaxidoColors.current.mutedForeground)
                    }
                    Column(Modifier.weight(1f, fill = false).fillMaxWidth().testTag("fares").verticalScroll(rememberScrollState())
                        .selectableGroup().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (page) {
                            Pricing -> {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("Načítavame ponuky…")
                                TaxidoLoadingSkeleton { TaxidoSkeletonBlock(Modifier.fillMaxWidth().height(16.dp)) }
                            }
                            RouteError -> {
                                TaxidoFormFeedback("Trasu sa nepodarilo načítať.", TaxidoFeedbackTone.ERROR)
                                TaxidoButton("Upraviť trasu", { navigate(Confirmed) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                            }
                            else -> fares.forEachIndexed { index, original ->
                                val active = original.image == selected.image
                                val fare = if (active) selected else original
                                val unavailable = when {
                                    page == Expired -> "Ponuka vypršala"
                                    page == SoldOut && index == 1 -> "Nedostupné"
                                    page == NoPrice && index == 1 -> "Cena nie je dostupná"
                                    else -> null
                                }
                                FareCard(fare, active, unavailable, large) {
                                    select(fare)
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    if (page != RouteError) CardMethod()
                    TaxidoButton(when {
                        error -> if (page == Expired) "Obnoviť ceny" else "Skúsiť znova"
                        page == Pricing -> "Čakáme na ceny"
                        else -> "Vybrať " + selected.name
                    }, { navigate(if (error) Prices else Checkout) },
                        Modifier.fillMaxWidth().padding(bottom = 4.dp), enabled = page != Pricing)
                }
            }
        }
    }
}

@Composable
private fun FareCard(fare: Fare, selected: Boolean, unavailable: String?, large: Boolean, choose: () -> Unit) {
    val c = LocalTaxidoColors.current
    Surface(selected = selected, onClick = choose, enabled = unavailable == null,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton },
        shape = MaterialTheme.shapes.large, color = if (selected) c.selected else c.surface,
        contentColor = c.foreground, border = if (selected) BorderStroke(2.dp, c.primary) else BorderStroke(1.dp, c.divider)) {
        Column(Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(painterResource(fare.image), null, Modifier.width(94.dp).aspectRatio(1.5f))
                Column(Modifier.weight(1f)) {
                    Text(fare.name, style = TaxidoType.button)
                    Text(fare.description, style = TaxidoType.supporting, color = c.mutedForeground)
                }
                if (!large && unavailable == null) Text(fare.price, style = TaxidoType.button)
            }
            if (large || unavailable != null) Text(unavailable ?: fare.price, Modifier.align(Alignment.End),
                style = TaxidoType.button, color = if (unavailable == null) c.foreground else c.danger)
        }
    }
}
