package eu.taxido.mobile.feature.driver

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.account.DriverAccountScreen
import eu.taxido.mobile.feature.vehicle.VehicleSummaryRow
import eu.taxido.mobile.feature.earnings.EarningsScreen
import eu.taxido.mobile.feature.earnings.EarningsState
import eu.taxido.mobile.feature.ride.AbortReason

@Composable
fun DriverScreen(ui: DriverUiState, actions: DriverActions, modifier: Modifier = Modifier,
    map: @Composable (Modifier, Int, Int) -> Unit = { m, _, _ -> Box(m.background(DriverStyle.background)) },
    earnings: @Composable (() -> Unit) -> Unit = { back -> EarningsScreen(EarningsState.Initial, back, {}, {}) },
    history: @Composable (() -> Unit) -> Unit = { DriverAccountScreen(ui, actions) },
    completionEarning: @Composable () -> Unit = {}) {
    var drawer by remember { mutableStateOf(false) }
    var expanded by remember(ui.page) { mutableStateOf(false) }
    var callAction by remember(ui.page, ui.rideBookingId, ui.customer != null) { mutableStateOf<(() -> Unit)?>(null) }
    var backNotice by remember(ui.page) { mutableStateOf("") }
    val notice = ui.snackbar.ifEmpty { backNotice }
    var measuredSheet by remember { mutableIntStateOf(0) }
    val account = ui.page in setOf(DriverPage.PROFILE, DriverPage.VEHICLE, DriverPage.EARNINGS, DriverPage.HISTORY)
    val home = ui.page in setOf(DriverPage.OFFLINE, DriverPage.ONLINE)
    LaunchedEffect(ui.page) { drawer = false }
    BackHandler(drawer || callAction != null || expanded || account || ui.page in setOf(DriverPage.OFFER,DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE,DriverPage.COMPLETED,DriverPage.CANCELLED,DriverPage.ABORTED)) {
        when { drawer -> drawer = false; callAction != null -> callAction = null; expanded -> expanded = false; account || ui.page in setOf(DriverPage.COMPLETED,DriverPage.ABORTED) -> actions.back(); ui.page==DriverPage.OFFER -> actions.offers?.invoke() ?: run { backNotice="Použite Prijať jazdu alebo Odmietnuť" }; ui.page in setOf(DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE) -> backNotice="Jazda pokračuje"; else -> Unit }
    }
    BoxWithConstraints(modifier.fillMaxSize().background(DriverStyle.background).semantics { testTagsAsResourceId = true }.testTag("driver-screen")) {
        val landscape = maxWidth > maxHeight
        val short = maxHeight < 640.dp
        if (!account && ui.page != DriverPage.SESSION) map(Modifier.fillMaxSize(), if(landscape) 0 else measuredSheet, if(landscape) with(LocalDensity.current) { 316.dp.roundToPx() } else 0)
        if (ui.page == DriverPage.OFFER) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 2f/15f)))
        if (ui.page == DriverPage.EARNINGS) earnings(actions.back)
        else if (ui.page == DriverPage.HISTORY) history(actions.back)
        else if (account) DriverAccountScreen(ui, actions)
        else if (ui.page == DriverPage.SESSION) Column(Modifier.fillMaxSize().padding(start=20.dp,end=20.dp,top=32.dp,bottom=24.dp)) {
            DriverBrand(28)
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                Column(Modifier.fillMaxWidth()) { DriverHeading("Prihlásenie vypršalo",24,heavy=true); Spacer(Modifier.height(24.dp)); DriverButton("Prihlásiť sa", actions.back) }
            }
        }
        else {
            if (!ui.routePreview && ui.page in setOf(DriverPage.PICKUP, DriverPage.ARRIVED, DriverPage.ACTIVE)) {
                Row(Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 16.dp, end = 16.dp)
                    .then(if (landscape) Modifier.width(288.dp) else Modifier.fillMaxWidth())
                    .heightIn(min = 80.dp).background(DriverStyle.surface, RoundedCornerShape(12.dp)).border(1.dp, DriverStyle.border, RoundedCornerShape(12.dp))
                    .clickable(onClick = actions.navigation).padding(16.dp, 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DriverIcon(if (ui.page == DriverPage.ARRIVED) "pin" else if (ui.page == DriverPage.ACTIVE) "turn" else "arrow", if (ui.page == DriverPage.ARRIVED) 28 else 36)
                    Column { DriverText(if (ui.page == DriverPage.ARRIVED) "Čakáte na zákazníka" else ui.instruction ?: "Trasa nie je dostupná", 20, true, height = 1.2f)
                        DriverText(if (ui.page == DriverPage.ARRIVED) "Miesto vyzdvihnutia" else ui.instructionDetail ?: "Pokyny sa načítavajú", 14, color = DriverStyle.muted) }
                }
            }
            if (home) DriverIconButton("menu", "Otvoriť menu", { drawer = true },
                Modifier.align(Alignment.TopStart).padding(top = 16.dp, start = 16.dp).background(Color(0xFF25262D), RoundedCornerShape(12.dp)).border(1.dp, DriverStyle.border, RoundedCornerShape(12.dp)), enabled = ui.busy.isEmpty())
            if (landscape && ui.page != DriverPage.OFFER) actions.recenter?.let {
                DriverIconButton("target", "Vycentrovať mapu na vozidlo", it,
                    Modifier.align(Alignment.TopStart).offset(x=(maxWidth-380.dp).coerceAtLeast(16.dp),y=108.dp),filled=true)
            }
            Column(Modifier.align(if (landscape) Alignment.TopEnd else Alignment.BottomCenter)
                .then(if (landscape) Modifier.width(316.dp).fillMaxHeight().padding(top = 12.dp) else Modifier.fillMaxWidth().heightIn(max = (maxHeight - 124.dp).coerceAtLeast(200.dp)))
                .onSizeChanged { measuredSheet = it.height }) {
                if (!landscape && (notice.isNotEmpty() || ui.page != DriverPage.OFFER && actions.recenter != null)) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Bottom) {
                    if (notice.isNotEmpty()) { Box(Modifier.weight(1f)) { DriverSnackbar(notice) { backNotice="" } }; Spacer(Modifier.width(12.dp)) }
                    actions.recenter?.let { DriverIconButton("target", "Vycentrovať mapu na vozidlo", it, filled = true) }
                }
                DriverBottomSheet(ui, actions, expanded, { expanded = !expanded }, { callAction = actions.call },landscape,short,completionEarning)
            }
        }
        if (drawer && home) DriverDrawer(ui, { drawer = false }, actions)
        val dialog = ui.confirmation ?: "call".takeIf { callAction != null }
        if (ui.abortBookingId != null) key(ui.abortBookingId) {
            var selected by remember { mutableStateOf<AbortReason?>(null) }
            DriverDialog("Zrušiť jazdu?", "Vyberte dôvod. Server ukončí jazdu a uvoľní rezervované vozidlo.",
                "Potvrdiť zrušenie", { selected?.let(actions.confirmAbort) }, actions.cancel, ui.busy,
                confirmEnabled = selected != null) {
                Column(Modifier.selectableGroup()) {
                    AbortReason.entries.forEach { reason ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(selected == reason, enabled = ui.busy.isEmpty(), role = Role.RadioButton) { selected = reason },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == reason, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
                            DriverText(reason.label, 16)
                        }
                    }
                }
            }
        } else if (dialog != null) DriverDialog(if (dialog == "call") "Zavolať zákazníkovi" else dialog,
            if (dialog == "Dokončiť jazdu?") "Potvrďte, že zákazník vystúpil na cieľovom mieste."
            else if (dialog == "call") "Kontakt je dostupný až po pridelení jazdy." else "Potvrďte vykonanie úkonu.",
            if (dialog == "call") "Rozumiem" else if (dialog == "Dokončiť jazdu?") "Potvrdiť dokončenie" else "Potvrdiť",
            { if (dialog == "call") { callAction?.invoke(); callAction = null } else actions.confirm() },
            { actions.cancel(); callAction = null }, ui.busy)
    }
}

@Composable
private fun DriverBottomSheet(ui: DriverUiState, a: DriverActions, expanded: Boolean, expand: () -> Unit, call: () -> Unit,
    landscape: Boolean, short: Boolean, completionEarning: @Composable () -> Unit) {
    val horizontal = if(landscape) 16.dp else 20.dp
    val shape = RoundedCornerShape(topStart = if(landscape) 16.dp else 20.dp, topEnd = if(landscape) 0.dp else 20.dp)
    val offer = ui.page == DriverPage.OFFER
    val entrance = remember(ui.page) { androidx.compose.animation.core.Animatable(if(offer) 0f else 1f) }
    LaunchedEffect(ui.page) { if(offer) entrance.animateTo(1f, androidx.compose.animation.core.tween(180, easing=androidx.compose.animation.core.CubicBezierEasing(0f,0f,.58f,1f))) }
    Column(Modifier.fillMaxWidth().graphicsLayer { if(offer) { translationY=(1f-entrance.value)*24.dp.toPx();alpha=.5f+.5f*entrance.value } }.clip(shape)
        .background(DriverStyle.surface).border(androidx.compose.foundation.BorderStroke(1.dp, if (offer) Color(0xFF57515F) else Color(0xFF42434C)), shape)) {
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.padding(top = 9.dp).size(30.dp, 3.dp).background(Color(0xFF5B5B65), RoundedCornerShape(3.dp)))
        }
        if (ui.feedback.isNotEmpty()) Box(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) { DriverFeedback(ui.feedback,ui.feedbackMessage) }
        if (offer) IncomingOfferContent(ui, a)
        else {
            Column(Modifier.weight(1f, false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = horizontal)) {
                when (ui.page) {
                    DriverPage.OFFLINE, DriverPage.ONLINE -> {
                        Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            DriverHeading(if (ui.page == DriverPage.ONLINE) "Ste online" else "Ste offline", heavy = true)
                            Box(Modifier.size(10.dp).background(if (ui.page == DriverPage.ONLINE) Color(0xFF9BCEB1) else Color(0xFF90949F), RoundedCornerShape(10.dp)))
                        }
                        if (ui.vehicle.name.isNotBlank() && ui.vehicle.name != "—") { Spacer(Modifier.height(12.dp)); VehicleSummaryRow(ui.vehicle) }
                        a.offers?.let { DriverTextButton("Ponuky jázd", it) }
                        if (ui.inlineError.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            DriverText(ui.inlineError, 14, color = DriverStyle.muted, modifier = Modifier.weight(1f)); DriverTextButton(if (ui.inlineError.contains("poloh", ignoreCase = true)) "Zapnúť polohu" else "Môj profil", { if(ui.inlineError.contains("poloh", ignoreCase = true)) a.gps() else a.navigate(DriverPage.PROFILE) }, color = DriverStyle.accent, size = 14)
                        }
                    }
                    DriverPage.COMPLETED -> {
                        Box(Modifier.size(40.dp).background(Color(0xFF2A4035), RoundedCornerShape(40.dp)), contentAlignment = Alignment.Center) { DriverIcon("check", 24, Color(0xFF9BCEB1)) }
                        Spacer(Modifier.height(12.dp)); DriverHeading("Jazda dokončená", heavy = true); Spacer(Modifier.height(6.dp)); DriverText("Jazda bola úspešne ukončená.", 15)
                        Spacer(Modifier.height(16.dp)); RouteStopRow("Vyzdvihnutie", ui.pickup,compact=true); Spacer(Modifier.height(12.dp)); RouteStopRow("Cieľ", ui.destination, true,compact=true)
                        Spacer(Modifier.height(16.dp)); HorizontalDivider(color=DriverStyle.border); Spacer(Modifier.height(14.dp)); Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { DriverText(ui.category, 14, color = DriverStyle.muted); DriverText("Dokončené o ${ui.completedAt}", 14, color = DriverStyle.muted) }
                        Spacer(Modifier.height(12.dp)); completionEarning()
                    }
                    DriverPage.CANCELLED -> { Spacer(Modifier.height(8.dp)); DriverHeading("Jazda bola zrušená",heavy=true); Spacer(Modifier.height(8.dp)); DriverText("Zákazník zrušil objednávku.", 15,height=1.5f); Spacer(Modifier.height(12.dp)) }
                    DriverPage.ABORTED -> {
                        DriverHeading("Zrušenie potvrdené", heavy = true)
                        Spacer(Modifier.height(8.dp))
                        DriverText("Server potvrdil ukončenie jazdy a uvoľnil vozidlo.", 15, height = 1.5f)
                    }
                    else -> {
                        Row(Modifier.fillMaxWidth().heightIn(min=28.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            DriverHeading(when (ui.page) { DriverPage.PICKUP -> "Na ceste k zákazníkovi"; DriverPage.ARRIVED -> "Ste na mieste"; else -> "Prebieha jazda" }, 21, Modifier.weight(1f), heavy = true)
                            if (ui.page == DriverPage.ACTIVE) RideDetailsButton(expanded,expand)
                        }
                        if (ui.rideStale) DriverText("Posledné overené údaje jazdy", 13, color = DriverStyle.muted)
                        if (ui.page == DriverPage.ARRIVED) { Spacer(Modifier.height(6.dp)); DriverText("Počkajte, kým zákazník nastúpi.", 15) }
                        Spacer(Modifier.height(12.dp)); RouteStopRow(if (ui.page == DriverPage.ACTIVE) "Cieľ" else "Vyzdvihnutie", if (ui.page == DriverPage.ACTIVE) ui.destination else ui.pickup, ui.page == DriverPage.ACTIVE, compact = true)
                        if (ui.eta != null && ui.page != DriverPage.ARRIVED) { Spacer(Modifier.height(10.dp)); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DriverText(ui.eta.substringBefore(" · "),21,true,color = Color(0xFFB4D3C0),modifier = Modifier.alignByBaseline(),height = 1.3f)
                            if(ui.eta.contains(" · ")) DriverText("· "+ui.eta.substringAfter(" · "),16,color = DriverStyle.muted,modifier = Modifier.alignByBaseline(),height = 1.3f)
                        } }
                        if (ui.page != DriverPage.ACTIVE) Row(Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) { DriverText(ui.customer ?: "—", 16, true); DriverText(ui.contactStatus ?: "Zákazníčka", 13, color = DriverStyle.muted) }
                            DriverIconButton("call", "Zavolať zákazníkovi", call, filled = true, enabled = ui.customer != null, size = 20)
                            RideDetailsButton(expanded,expand)
                        }
                        if (expanded) {
                            Spacer(Modifier.height(16.dp))
                            ui.tripEstimate?.let { DriverText("Odhad jazdy · $it", 14, color = DriverStyle.muted) }
                            RouteStopRow(if (ui.page == DriverPage.ACTIVE) "Vyzdvihnutie" else "Cieľ", if (ui.page == DriverPage.ACTIVE) ui.pickup else ui.destination, ui.page != DriverPage.ACTIVE,compact=true)
                            ui.viaStops.forEachIndexed { index, stop ->
                                Spacer(Modifier.height(12.dp)); RouteStopRow("Medzizastávka ${index+1}",stop,compact=true)
                            }
                            if(ui.page==DriverPage.ACTIVE) Row(verticalAlignment=Alignment.CenterVertically) {
                                DriverText(ui.contactStatus ?: "Zákazníčka: ${ui.customer ?: "—"}",14,modifier=Modifier.weight(1f))
                                if(ui.customer!=null) DriverIconButton("call","Zavolať zákazníkovi",call,filled=true,size=20)
                            }
                            DriverText("Kategória: ${ui.category}",14)
                        }
                        if (ui.page == DriverPage.ARRIVED) { Spacer(Modifier.height(8.dp)); DriverText("Začnite jazdu po nastúpení zákazníka.", 13, color = DriverStyle.muted) }
                        if (ui.canAbort) DriverTextButton("Zrušiť jazdu", a.abort, Modifier.fillMaxWidth())
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = horizontal, end = horizontal, top = if(short) 8.dp else 10.dp, bottom = if(short) 12.dp else 16.dp)) {
                RetryAction(ui.feedback,a.retry,a.gps)
                if (ui.locationWarning.isNotEmpty()) DriverText(ui.locationWarning, 13, color = DriverStyle.muted,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (ui.locationRecovery) DriverTextButton("Obnoviť polohu", a.gps, enabled = ui.enabled)
                if (ui.page == DriverPage.PICKUP) {
                    val outcome = ui.arrivalOutcome
                    val bookingId = ui.rideBookingId
                    outcome.warning?.let {
                        DriverText(it, 14, color = DriverStyle.muted, modifier = Modifier.padding(bottom = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    key(bookingId, outcome.mode) {
                        DriverSlideConfirmation(ui.busy.ifEmpty { "Potvrdiť príchod" },
                            onConfirm = { bookingId?.let { a.arrive(it, outcome.mode) } },
                            modifier = Modifier.testTag("arrival-confirmation"),
                            enabled = ui.enabled && bookingId != null, loading = ui.busy.isNotEmpty(),
                            hint = if (outcome.warning == null) null else "Manuálne potvrdenie")
                    }
                } else DriverButton(ui.busy.ifEmpty { when (ui.page) { DriverPage.OFFLINE -> "Prejsť online"; DriverPage.ONLINE -> "Prejsť offline"; DriverPage.ARRIVED -> "Začať jazdu"; DriverPage.ACTIVE -> "Dokončiť jazdu"; else -> "Späť na mapu" } },
                    { when (ui.page) { DriverPage.OFFLINE, DriverPage.ONLINE -> a.presence(); DriverPage.ARRIVED -> a.start(); DriverPage.ACTIVE -> a.complete(); else -> a.back() } },
                    enabled = ui.enabled, loading = ui.busy.isNotEmpty(), secondary = ui.page == DriverPage.ONLINE)
            }
        }
    }
}

@Composable
private fun ColumnScope.IncomingOfferContent(ui: DriverUiState, a: DriverActions) {
    Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) { DriverHeading("Nová ponuka jazdy", 22,bold = true,tracking = -.3f); Spacer(Modifier.height(8.dp)); Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { VehicleIllustration(ui.category, 52, 28); DriverText(ui.category, 14, color = Color(0xFFC6BDCE)) } }
            Box(Modifier.size(72.dp).semantics { contentDescription = "Zostáva ${ui.seconds} sekúnd" }, contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) { val stroke = androidx.compose.ui.graphics.drawscope.Stroke(3.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round); drawArc(Color(0xFF46404D), -90f, 360f, false, topLeft = androidx.compose.ui.geometry.Offset(5.4.dp.toPx(),5.4.dp.toPx()), size = androidx.compose.ui.geometry.Size(61.2.dp.toPx(),61.2.dp.toPx()), style = stroke); drawArc(DriverStyle.accent, -90f, 360f*(ui.seconds.toFloat()/ui.lifetime.coerceAtLeast(1)).coerceIn(0f,1f), false, topLeft = androidx.compose.ui.geometry.Offset(5.4.dp.toPx(),5.4.dp.toPx()), size = androidx.compose.ui.geometry.Size(61.2.dp.toPx(),61.2.dp.toPx()), style = stroke) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) { DriverText(ui.seconds.toString(), 30, true, height = 1f); DriverText("sekúnd", 11, color = Color(0xFFBFB8C7)) }
            }
        }
        RouteStopRow("Vyzdvihnutie", ui.pickup, metric = ui.pickupMetric, modifier = Modifier.drawBehind {
            drawLine(Color(0xFF504657), androidx.compose.ui.geometry.Offset(13.dp.toPx(),28.dp.toPx()), androidx.compose.ui.geometry.Offset(13.dp.toPx(),size.height+20.dp.toPx()),strokeWidth=1.dp.toPx())
        }); Spacer(Modifier.height(20.dp)); RouteStopRow("Cieľ", ui.destination, true, ui.tripMetric); Spacer(Modifier.height(4.dp))
    }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 14.dp)) {
        RetryAction(ui.feedback,a.retry,a.gps)
        if (!ui.offerLocationReady)
            DriverText("Na prijatie jazdy potrebujete aktuálnu presnú polohu.", 13, color = DriverStyle.muted)
        DriverButton(ui.busy.ifEmpty { "Prijať jazdu" }, a.accept, enabled = ui.enabled && ui.offerLocationReady, loading = ui.busy.isNotEmpty())
        DriverTextButton("Odmietnuť", a.decline, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = ui.enabled && ui.busy.isEmpty())
        a.offers?.let { DriverTextButton("Späť na ponuky", it, Modifier.fillMaxWidth()) }
        Spacer(Modifier.height(2.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0xFF3D3544), RoundedCornerShape(3.dp)).semantics { contentDescription = "Zostávajúci čas na prijatie"; progressBarRangeInfo = ProgressBarRangeInfo(ui.seconds.toFloat().coerceIn(0f,ui.lifetime.coerceAtLeast(1).toFloat()),0f..ui.lifetime.coerceAtLeast(1).toFloat()) }) {
            Box(Modifier.fillMaxWidth((ui.seconds.toFloat()/ui.lifetime.coerceAtLeast(1)).coerceIn(0f,1f)).fillMaxHeight().background(DriverStyle.accent))
        }
    }
}
