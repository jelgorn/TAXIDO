package eu.taxido.customer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import eu.taxido.customer.core.ui.design.*

enum class Concept(val title: String) {
    Home("Domov"), Route("Kam cestujete?"), Vehicles("Vyberte si jazdu"), Checkout("Potvrďte jazdu"),
    Searching("Hľadáme vodiča"), Assigned("Príchod o 4 min"), Riding("Na ceste"), Done("Ste v cieli"),
    History("Jazdy"), Account("Účet"), Components("Prvky"), Feedback("Stavy")
}

class Concepts : PreviewParameterProvider<Concept> {
    override val values = Concept.entries.asSequence()
}

@Preview(widthDp = 393, heightDp = 850)
@Preview(widthDp = 320, heightDp = 680, fontScale = 1.5f, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CustomerPreview(@PreviewParameter(Concepts::class) screen: Concept) {
    TaxidoDesignTheme { CustomerConcept(screen) }
}

private data class Option(val image: Int, val name: String, val price: String)

private val options = listOf(
    Option(R.drawable.vehicle_comfort_v2, "Economy", "8,90 €"),
    Option(R.drawable.vehicle_business_v2, "Business", "12,40 €"),
    Option(R.drawable.vehicle_first_class_v2, "First Class", "18,60 €"),
    Option(R.drawable.vehicle_xxl_v2, "XXL", "14,20 €"),
)

@Composable
fun CustomerConcept(screen: Concept) {
    val tabs = listOf(Concept.Home to TaxidoIcons.Home, Concept.History to TaxidoIcons.Rides, Concept.Account to TaxidoIcons.Account)
    val map = screen in listOf(Concept.Home, Concept.Vehicles, Concept.Searching, Concept.Assigned, Concept.Riding)
    Surface(Modifier.fillMaxSize()) {
        Column {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (map) MapSketch(screen != Concept.Home)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = if (map) Arrangement.Bottom else Arrangement.Top) {
                    if (map) Spacer(Modifier.height(128.dp))
                    else TaxidoTopBar(screen.title, if (tabs.any { it.first == screen }) null else ({}))
                    if (map) TaxidoSheet {
                        if (screen != Concept.Home) Text(screen.title, style = TaxidoType.stepHeading)
                        Details(screen)
                    } else Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base),
                        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                        Details(screen)
                    }
                }
            }
            if (tabs.any { it.first == screen }) NavigationBar(windowInsets = WindowInsets(0)) {
                tabs.forEach { (page, icon) ->
                    NavigationBarItem(page == screen, {}, icon = { TaxidoGlyph(icon) },
                        label = { Text(page.title, style = TaxidoType.supporting) })
                }
            }
        }
    }
}

@Composable
private fun Details(screen: Concept) {
    val full = Modifier.fillMaxWidth()
    when (screen) {
        Concept.Home -> {
            TaxidoDestinationSearch("Kam cestujete?") {}
            TaxidoMenuRow(TaxidoIcons.Place, "Hlavná stanica", "Námestie Franza Liszta") {}
            TaxidoMenuRow(TaxidoIcons.Place, "Letisko Bratislava", "Ivanská cesta") {}
        }
        Concept.Route -> {
            TaxidoTextField("Nivy", {}, "Nástup", trailingIcon = { Clear() })
            TextButton({}, full.heightIn(min = 48.dp)) { Text("⇅  Vymeniť miesta") }
            TaxidoTextField("Hlavná", {}, "Cieľ", trailingIcon = { Clear() })
            TaxidoMenuRow(TaxidoIcons.ChooseOnMap, "Vybrať na mape") {}
            HorizontalDivider()
            TaxidoMenuRow(TaxidoIcons.Place, "Hlavná stanica", "Bratislava, Staré Mesto") {}
            TaxidoMenuRow(TaxidoIcons.Place, "Hlavná pošta", "Námestie SNP, Bratislava") {}
        }
        Concept.Vehicles -> {
            var choice by remember { mutableStateOf(options.first()) }
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { item ->
                    TaxidoVehicleOption(item.image, item.name, item.price, item == choice) { choice = item }
                }
            }
            TaxidoButton("Pokračovať · " + choice.price, {}, full)
        }
        Concept.Checkout, Concept.Done -> {
            Image(painterResource(options.first().image), "Economy", full.height(128.dp))
            Text("Economy", style = TaxidoType.sectionHeading)
            Stops()
            HorizontalDivider()
            Text(if (screen == Concept.Done) "Zaplatené kartou" else "Platba kartou")
            Text("8,90 €", style = TaxidoType.price)
            TaxidoButton(if (screen == Concept.Done) "Domov" else "Objednať jazdu", {}, full)
        }
        Concept.Searching -> {
            LinearProgressIndicator(modifier = full)
            Stops()
            TextButton({}, full.heightIn(min = 48.dp)) { Text("Zrušiť objednávku", color = MaterialTheme.colorScheme.error) }
        }
        Concept.Assigned, Concept.Riding -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(options.first().image), null, Modifier.width(96.dp).aspectRatio(1.5f))
                Column(Modifier.weight(1f)) {
                    Text("AA 000 AA", style = TaxidoType.stepHeading)
                    Text("Martin · biela Škoda")
                }
            }
            HorizontalDivider()
            if (screen == Concept.Assigned) TaxidoRouteStops(listOf(RouteStopLine(RouteStop.PICKUP, "Nivy", "Miesto nástupu")))
            else TaxidoRouteStops(listOf(RouteStopLine(RouteStop.DESTINATION, "Hlavná stanica", "Cieľ jazdy")))
        }
        Concept.History -> {
            Text("Dnes · 14:32", style = TaxidoType.supporting)
            Stops()
            Text("Economy   ·   8,90 €", style = TaxidoType.button)
            HorizontalDivider()
            TaxidoFormFeedback("Jazda dokončená", TaxidoFeedbackTone.SUCCESS)
        }
        Concept.Account -> {
            TaxidoMenuRow(TaxidoIcons.Account, "Osobné údaje") {}
            TaxidoMenuRow(TaxidoIcons.Settings, "Bezpečnosť") {}
            TaxidoMenuRow(TaxidoIcons.Help, "Pomoc") {}
            LogoutAction {}
        }
        Concept.Components -> {
            TaxidoDestinationSearch("Kam cestujete?") {}
            TaxidoTextField("", {}, "E-mail")
            TaxidoButton("Pokračovať", {}, full)
            TaxidoButton("Upraviť trasu", {}, full, TaxidoButtonVariant.SECONDARY)
            TaxidoButton("Zrušiť jazdu", {}, full, TaxidoButtonVariant.DESTRUCTIVE)
            TaxidoFormFeedback("Miesto potvrdené", TaxidoFeedbackTone.SUCCESS)
            TaxidoFormFeedback("Cena sa môže zmeniť", TaxidoFeedbackTone.WARNING)
            TaxidoFormFeedback("Miesto sa nenašlo", TaxidoFeedbackTone.ERROR)
        }
        Concept.Feedback -> {
            TaxidoEmptyState("Zatiaľ žiadne jazdy", illustration = R.drawable.illustration_ride_history)
            TaxidoLoadingSkeleton { TaxidoSkeletonBlock(Modifier.fillMaxWidth().height(16.dp)) }
            Snackbar { Text("Pripojenie sa prerušilo") }
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.padding(16.dp)) {
                    Text("Zrušiť jazdu?", style = TaxidoType.sectionHeading)
                    TaxidoButton("Ponechať jazdu", {}, full)
                    TaxidoButton("Zrušiť jazdu", {}, full, TaxidoButtonVariant.DESTRUCTIVE)
                }
            }
        }
    }
}

@Composable
private fun Clear() {
    IconButton({}, Modifier.size(TaxidoDimensions.touchMin).semantics { contentDescription = "Vymazať" }) { Text("×", style = TaxidoType.stepHeading) }
}

@Composable
private fun Stops() {
    TaxidoRouteStops(listOf(RouteStopLine(RouteStop.PICKUP, "Nivy", "Bratislava")))
    TaxidoRouteStops(listOf(RouteStopLine(RouteStop.DESTINATION, "Hlavná stanica", "Bratislava")))
}

@Composable
private fun MapSketch(route: Boolean) {
    val c = LocalTaxidoColors.current
    Canvas(Modifier.fillMaxSize().background(c.surfaceRaised)) {
        val w = size.width
        val h = if (route) minOf(size.height * .42f, 290.dp.toPx()) else size.height * .63f
        rotate(-21f) {
            for (i in -12..12) {
                val x = i * 58.dp.toPx()
                drawLine(c.surface, Offset(x, -w), Offset(x, size.height + w), 6.dp.toPx())
                drawLine(c.surface, Offset(-w, x), Offset(w * 2, x), 8.dp.toPx())
            }
        }
        drawLine(c.divider, Offset(0f, h * .58f), Offset(w, h * .86f), 22.dp.toPx())
        val start = Offset(w * (if (route) .23f else .5f), h * (if (route) .68f else .5f))
        val end = Offset(w * .77f, h * .24f)
        if (route) {
            val path = Path().apply {
                moveTo(start.x, start.y)
                lineTo(w * .46f, h * .56f)
                lineTo(w * .58f, h * .32f)
                lineTo(end.x, end.y)
            }
            drawPath(path, c.primary, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
            drawCircle(c.primary, 10.dp.toPx(), end)
        }
        drawCircle(c.primary.copy(alpha = .14f), 24.dp.toPx(), start)
        drawCircle(c.primary, 11.dp.toPx(), start)
        drawCircle(c.surface, 6.dp.toPx(), start)
    }
}
