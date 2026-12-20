package eu.taxido.customer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.customer.BookingCase.*
import eu.taxido.customer.core.ui.design.*

private fun BookingCase.title() = when (this) {
    Searching -> "Hľadáme vodiča"
    Arrived -> "Vodič je na mieste"
    Riding -> "Prebieha jazda"
    ResumeRide -> "Obnovujeme stav jazdy"
    NoDriver -> "Vodič sa nenašiel"
    DriverCancelled -> "Vodič zrušil jazdu"
    CustomerCancelled -> "Jazda zrušená"
    ConfirmCancel -> "Zrušiť jazdu?"
    Cancelling -> "Rušíme jazdu"
    CancelUnknown -> "Zrušenie zatiaľ nie je potvrdené"
    else -> "Vodič je na ceste"
}

private fun BookingCase.home() = when (this) {
    Searching -> HomeSearch
    Assigned -> MapActive
    Arrived -> HomeArrived
    Riding -> HomeRiding
    ResumeRide -> HomeResume
    ConfirmCancel -> Searching
    CustomerCancelled -> MapHome
    else -> HomeResume
}

@Composable
internal fun RideCard(ride: BookingCase, open: () -> Unit) {
    val context = when (ride) {
        Assigned -> "O 4 min · AA 000 AA · Nivy"
        Arrived -> "AA 000 AA · Nivy"
        Riding -> "Hlavná stanica · o 8 min"
        Searching -> "Nivy · Comfort · 8,90 €"
        else -> "Kontrolujeme poslednú objednávku"
    }
    TaxidoMenuRow(R.drawable.ui_car, ride.title(), context, open)
}

@Composable
private fun Identity(page: BookingCase, photo: ImageBitmap?) {
    val c = LocalTaxidoColors.current
    val plate = when (page) {
        LongIdentity -> "BA-1234 XYZ"
        MinimalIdentity -> "AB123CD"
        else -> "AA 000 AA"
    }
    Column(Modifier.fillMaxWidth().background(c.surfaceAlt, MaterialTheme.shapes.large).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(plate, Modifier.border(1.dp, c.foreground, MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 3.dp).clearAndSetSemantics {
                contentDescription = "EČV " + plate.filter { it.isLetterOrDigit() }.toList().joinToString(" ")
            }, style = TaxidoType.pageHeading)
        Text(if (page == MinimalIdentity) "Škoda Octavia" else "Škoda Octavia · biela", style = TaxidoType.button)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (photo != null) Image(photo, "Fotografia vodiča", Modifier.size(48.dp).clip(CircleShape),
            contentScale = ContentScale.Crop)
        else Box(Modifier.size(48.dp).background(c.surfaceAlt, CircleShape), contentAlignment = Alignment.Center) {
            TaxidoGlyph(R.drawable.ui_user)
        }
        Text(if (page == LongIdentity) "Martin Alexander Novotný-Kováč" else "Martin", style = TaxidoType.body)
    }
}

/** Isolated design fixtures. No timers infer booking or settlement transitions. */
@Composable
internal fun ActiveRidePanel(scene: BookingCase, fare: Fare, stops: Pair<String, String>,
    navigate: (BookingCase) -> Unit, photo: ImageBitmap? = null) {
    val c = LocalTaxidoColors.current
    val page = if (scene == RideExpanded) Riding else scene
    val assigned = page == Assigned || page == Arrived || page in Reconnecting..RideNoMap ||
        page == LongIdentity || page == MinimalIdentity
    val warning = when (page) {
        Reconnecting -> "Obnovujeme pripojenie. Zobrazený je posledný známy stav jazdy."
        Stale -> "Poloha vodiča je neaktuálna. Na mape je posledná známa poloha."
        NoPosition -> "Poloha vodiča nie je dostupná."
        NoEta -> "Odhad príchodu nie je dostupný."
        CancelUnknown -> "Jazda môže byť stále aktívna. Čakáme na potvrdenie."
        NoDriver -> "Uvoľnenie rezervovanej sumy zatiaľ nie je potvrdené."
        DriverCancelled -> "Výsledok platby zatiaľ nepoznáme."
        else -> null
    }
    var expanded by remember { mutableStateOf(scene == RideExpanded) }
    val large = LocalDensity.current.fontScale > 1.2f
    val fraction by animateFloatAsState(if (expanded) .84f else if (large) .70f else .60f)
    val home = page.home()
    val back = { navigate(home) }
    androidx.activity.compose.BackHandler(onBack = back)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val limit = if (page == RideNoMap) maxHeight else maxHeight * fraction
        Column {
            if (page == RideNoMap) {
                TaxidoTopBar("Mapa nie je dostupná", back)
            } else BookingMap(Modifier.weight(1f), ride = page,
                back = back)
            Box(Modifier.heightIn(max = limit)) {
                TaxidoSheet {
                    val fixed = page == ResumeRide || page == RideNoMap
                    val handle = if (fixed) Modifier.semantics { heading() } else Modifier
                        .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> expanded = dy < 0 } }
                        .clickable(onClickLabel = if (expanded) "Zbaliť detail" else "Rozbaliť detail") { expanded = !expanded }
                        .semantics { heading(); stateDescription = if (expanded) "Rozbalené" else "Zbalené" }
                    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("ride-sheet").then(handle),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        if (!fixed) Spacer(Modifier.size(42.dp, 4.dp).background(c.mutedForeground, CircleShape))
                        Text(page.title(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }.fillMaxWidth().padding(top = 10.dp), style = TaxidoType.stepHeading)
                    }
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (page in listOf(Searching, Cancelling, ResumeRide, Reconnecting))
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.primary)
                        if (warning != null) TaxidoFormFeedback(warning, TaxidoFeedbackTone.WARNING)
                        when (page) {
                            ResumeRide -> Text("Kontrolujeme vašu poslednú objednávku.")
                            ConfirmCancel -> Text("Po zrušení prestaneme hľadať vodiča.")
                            // Explicit CANCELLED + VOIDED fixture, independent of the cancel action.
                            CustomerCancelled -> Text(androidx.compose.ui.res.stringResource(R.string.payment_voided))
                            Riding -> Text("V cieli o 8 min", style = TaxidoType.pageHeading)
                            else -> if (assigned && page != Arrived && warning == null) Text("Príchod o 4 min", style = TaxidoType.pageHeading)
                        }
                        if (assigned) Identity(page, photo)
                        if (page == Arrived) Text("Pred nástupom skontrolujte EČV, auto a vodiča.",
                            style = TaxidoType.supporting, color = c.mutedForeground)
                        if (page == CustomerCancelled) TaxidoButton("Späť na domov", back, Modifier.fillMaxWidth())
                        if (page in listOf(NoDriver, DriverCancelled, CancelUnknown))
                            TaxidoButton("Overiť stav jazdy", { navigate(ResumeRide) }, Modifier.fillMaxWidth())
                        if (page != ResumeRide) {
                            val destination = page == Riding
                            HorizontalDivider(color = c.divider)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                TaxidoGlyph(R.drawable.ui_pin)
                                Column {
                                    Text(if (destination) "Cieľ" else "Nástup", style = TaxidoType.supporting, color = c.mutedForeground)
                                    Text(if (destination) stops.second else stops.first, style = TaxidoType.button)
                                }
                            }
                            if (page == Searching) Text(fare.name + "  ·  " + fare.price, style = TaxidoType.button)
                            if (page == Searching) TextButton({ navigate(ConfirmCancel) },
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("Zrušiť jazdu", color = c.danger, style = TaxidoType.button)
                            }
                            if (page == ConfirmCancel) {
                                TaxidoButton("Pokračovať v hľadaní", { navigate(Searching) }, Modifier.fillMaxWidth())
                                TaxidoButton("Potvrdiť zrušenie", { navigate(Cancelling) },
                                    Modifier.fillMaxWidth(), TaxidoButtonVariant.DESTRUCTIVE)
                            }
                            if (!assigned || expanded) {
                                if (page != Searching) Text(fare.name + "  ·  " + fare.price, style = TaxidoType.button)
                                if (destination || expanded) CardMethod()
                                if (expanded) {
                                    Text(if (destination) "Nástup · " + stops.first else "Cieľ · " + stops.second)
                                    if (page == Riding) Identity(page, photo)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
