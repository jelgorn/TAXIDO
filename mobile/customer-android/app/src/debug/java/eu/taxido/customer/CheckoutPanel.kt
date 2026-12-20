package eu.taxido.customer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import eu.taxido.customer.BookingCase.*
import eu.taxido.customer.core.ui.design.*

@Composable
internal fun CardMethod() {
    val ink = LocalTaxidoColors.current.foreground
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Canvas(Modifier.size(24.dp, 18.dp)) {
            val line = 2.dp.toPx()
            drawRoundRect(ink, cornerRadius = CornerRadius(3.dp.toPx()), style = Stroke(line))
            drawLine(ink, Offset(0f, size.height * .32f), Offset(size.width, size.height * .32f), line)
            drawLine(ink, Offset(size.width * .15f, size.height * .72f), Offset(size.width * .42f, size.height * .72f), line)
        }
        Text("Platobná karta · GoPay", style = TaxidoType.button)
    }
}

@Composable
private fun RouteSummary(stops: Pair<String, String>, edit: () -> Unit) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxWidth().background(c.surfaceAlt, MaterialTheme.shapes.large).padding(16.dp)) {
        listOf(stops.first, stops.second).forEachIndexed { index, place ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Canvas(Modifier.width(16.dp).fillMaxHeight()) {
                    val r = 5.dp.toPx()
                    val point = Offset(center.x, 11.dp.toPx())
                    if (index == 0) {
                        drawCircle(c.foreground, r, point, style = Stroke(2.dp.toPx()))
                        drawLine(c.border, point.copy(y = point.y + r), Offset(center.x, size.height), 1.dp.toPx())
                    } else {
                        drawLine(c.border, Offset(center.x, 0f), point, 1.dp.toPx())
                        drawRect(c.foreground, point - Offset(r, r), Size(2*r, 2*r))
                    }
                }
                Column(Modifier.weight(1f).padding(bottom = if (index == 0) 16.dp else 0.dp)) {
                    Text(if (index == 0) "Nástup" else "Cieľ", color = c.mutedForeground, style = TaxidoType.supporting)
                    Text(place, style = TaxidoType.button)
                }
            }
        }
        TextButton(edit, Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text("Upraviť trasu") }
    }
}

@Composable
internal fun CheckoutPanel(page: BookingCase, fare: Fare, stops: Pair<String, String>,
    navigate: (BookingCase) -> Unit, update: (Fare) -> Unit) {
    if (page in Opening..Offline) {
        PaymentStage(page, navigate)
        return
    }
    val changed = page == ChangedPrice
    val checking = page == CheckingPrice
    val expired = page == QuoteExpired
    val price = if (changed) "9,60 €" else fare.price
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("Potvrďte jazdu", { navigate(Prices) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(painterResource(fare.image), null, Modifier.width(92.dp).aspectRatio(1.5f))
                Column {
                    Text(fare.name, style = TaxidoType.sectionHeading)
                    Text("4,2 km · približne 12 min", style = TaxidoType.supporting)
                }
            }
            RouteSummary(stops) { navigate(Confirmed) }
            CardMethod()
            HorizontalDivider()
            Text("Sumu najprv rezervujeme na karte. Zaúčtujeme ju po dokončení jazdy.",
                style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground)
            Spacer(Modifier.height(8.dp))
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(12.dp).testTag("checkout-footer")) {
            when {
                changed -> TaxidoFormFeedback("Cena sa zmenila. Pôvodná cena bola " + fare.price + ".", TaxidoFeedbackTone.WARNING)
                expired -> TaxidoFormFeedback("Ponuka vypršala. Overte cenu znova.", TaxidoFeedbackTone.WARNING)
                checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (checking || expired) "Predošlá cena s DPH" else "Spolu s DPH",
                    Modifier.weight(1f), style = TaxidoType.body)
                Text(price, style = TaxidoType.price)
            }
            val action = when {
                checking -> "Overujeme cenu…"
                expired -> "Overiť cenu znova"
                changed -> "Odsúhlasiť novú cenu"
                else -> "Pokračovať k platbe"
            }
            TaxidoButton(action, {
                when {
                    expired -> navigate(CheckingPrice)
                    changed -> {
                        update(fare.copy(price = price))
                        navigate(Checkout)
                    }
                    else -> navigate(Opening)
                }
            }, Modifier.fillMaxWidth(), enabled = !checking)
        }
    }
}

@Composable
private fun PaymentStage(page: BookingCase, navigate: (BookingCase) -> Unit) {
    val (title, message) = when (page) {
        Opening -> "Otvárame platobnú bránu" to "Platbu dokončíte cez GoPay."
        Verifying -> "Overujeme platbu" to "Platbu neopakujte."
        Cancelled -> "Platba bola zrušená" to "Jazda nebola objednaná."
        Failed -> "Platba zlyhala" to "Kartu sa nepodarilo autorizovať. Jazda nebola objednaná."
        Unknown -> "Výsledok platby ešte nepoznáme" to "Platbu neopakujte. Najskôr overte jej stav."
        Restore -> "Obnovujeme platbu" to "Kontrolujeme váš posledný pokus. Platbu neopakujte."
        Offline -> "Spojenie sa prerušilo" to "Platbu neopakujte. Po obnovení pripojenia overte jej stav."
        else -> error("Expected payment stage")
    }
    val busy = page in listOf(Opening, Verifying, Restore)
    if (busy) {
        val dark = LocalTaxidoColors.current.surface.luminance() < .5f
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
            Image(painterResource(if (dark) R.drawable.taxido_wordmark_dark else R.drawable.taxido_wordmark_light),
                "TAXIDO", Modifier.width(128.dp))
            CircularProgressIndicator(color = LocalTaxidoColors.current.primary)
            Text(title, Modifier.fillMaxWidth(), style = TaxidoType.sectionHeading, textAlign = TextAlign.Center)
            Text(message, Modifier.fillMaxWidth(), style = TaxidoType.body, textAlign = TextAlign.Center)
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
            TaxidoGlyph(if (page == Offline) R.drawable.ui_help else R.drawable.ui_shield)
            Text(title, style = TaxidoType.pageHeading)
            Text(message, style = TaxidoType.body, color = LocalTaxidoColors.current.mutedForeground)
        }
        if (page == Unknown || page == Offline) {
            TaxidoButton("Overiť stav platby", { navigate(Verifying) }, Modifier.fillMaxWidth())
        } else if (page == Cancelled || page == Failed) {
            TaxidoButton("Späť k objednávke", { navigate(QuoteExpired) }, Modifier.fillMaxWidth())
        }
    }
}
