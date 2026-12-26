package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.location.placeName
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.account.DriverAccountScreen
import eu.taxido.mobile.feature.account.DriverHelpScreen
import eu.taxido.mobile.feature.earnings.EarningsScreen
import eu.taxido.mobile.feature.earnings.EarningsState
import eu.taxido.mobile.feature.ride.AbortReason
import eu.taxido.mobile.feature.ride.ArrivalMode

/**
 * The map stays outside every page transition, so there is one map view and it survives a visit to another section.
 * [bottomInset] is the height covered by the navigation pill. [nested] shows [nestedPage] instead of the page of [ui].
 */
@Composable
fun DriverScreen(ui: DriverUiState, actions: DriverActions, modifier: Modifier = Modifier,
    map: @Composable (Modifier, Int, Int) -> Unit = { m, _, _ -> Box(m) },
    earnings: @Composable (() -> Unit) -> Unit = { _ ->
        EarningsScreen(EarningsState.Initial, {}, {}, {})
    },
    history: @Composable (() -> Unit) -> Unit = { DriverAccountScreen(ui, actions) },
    completionEarning: @Composable () -> Unit = {},
    navigationControls: (@Composable () -> Unit)? = null,
    navigationMapAvailable: Boolean = true,
    stopNavigationOnBack: (() -> Unit)? = null,
    bottomInset: Dp = 0.dp,
    nested: DriverDestination? = null,
    nestedPage: @Composable (DriverDestination) -> Unit = {},
    accountLoading: Boolean = false,
    accountRefreshing: Boolean = false,
    refreshAccount: (() -> Unit)? = null,
    account: eu.taxido.mobile.feature.account.AccountUi = eu.taxido.mobile.feature.account.AccountUi()) {
    var expanded by remember(ui.page) { mutableStateOf(false) }
    var callAction by remember(ui.page, ui.rideBookingId, ui.customer != null) { mutableStateOf<(() -> Unit)?>(null) }
    var backNotice by remember(ui.page) { mutableStateOf("") }
    val notice = ui.snackbar.ifEmpty { backNotice }.ifEmpty { ui.linkNotice.orEmpty() }
    var measuredSheet by remember { mutableIntStateOf(0) }
    val layer = nested ?: when (ui.page) {
        DriverPage.PROFILE -> DriverDestination.PROFILE
        DriverPage.VEHICLE -> DriverDestination.VEHICLE
        DriverPage.EARNINGS -> DriverDestination.EARNINGS
        DriverPage.HISTORY -> DriverDestination.HISTORY
        DriverPage.HELP -> DriverDestination.HELP
        else -> null
    }
    val secondaryPage = layer != null
    val layers = updateTransition(layer, label = "driverPage")
    val pages = rememberSaveableStateHolder()
    // Plain holders: the last home panel stays under a page that is still coming in, and the map stays under all pages.
    val lastHome = remember { arrayOfNulls<DriverUiState>(1) }
    val mapUsed = remember { booleanArrayOf(false) }
    if (!secondaryPage) {
        lastHome[0] = ui.takeIf { it.page in setOf(DriverPage.OFFLINE, DriverPage.ONLINE) }
        mapUsed[0] = navigationControls == null && ui.page != DriverPage.SESSION
    }
    val panelUi = if (!secondaryPage) ui else lastHome[0].takeIf { layers.currentState == null }
    val home = panelUi != null && panelUi.page in setOf(DriverPage.OFFLINE, DriverPage.ONLINE)
    val homeColors = if (home) DriverStyle.palette.scheme else null
    val mapControlShape = RoundedCornerShape(12.dp)
    val mapControlSurface = if (homeColors == null) Modifier else Modifier
        .background(homeColors.surface, mapControlShape).border(1.dp, homeColors.outline, mapControlShape)
    BackHandler(callAction != null || expanded || secondaryPage || ui.page in setOf(DriverPage.OFFER,DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE,DriverPage.COMPLETED,DriverPage.CANCELLED,DriverPage.ABORTED)) {
        when { callAction != null -> callAction = null; expanded -> expanded = false; stopNavigationOnBack != null -> stopNavigationOnBack(); secondaryPage || ui.page in setOf(DriverPage.COMPLETED,DriverPage.ABORTED,DriverPage.CANCELLED) -> actions.back(); ui.page==DriverPage.OFFER -> actions.offers?.invoke() ?: run { backNotice="Použite Prijať jazdu alebo Odmietnuť" }; ui.page in setOf(DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE) -> backNotice=if (ui.rideStale) "Stav jazdy sa overuje." else "Jazda pokračuje"; else -> Unit }
    }
    BoxWithConstraints(modifier.fillMaxSize().background(homeColors?.background ?: DriverStyle.background).semantics { testTagsAsResourceId = true }.testTag("driver-screen")) {
        val landscape = maxWidth > maxHeight
        val short = maxHeight < 640.dp
        val sideSheetWidth = if (home || secondaryPage) minOf(316.dp, maxWidth * .6f) else 316.dp
        if (mapUsed[0]) {
            map(Modifier.fillMaxSize(), if(landscape) with(LocalDensity.current) { bottomInset.roundToPx() } else measuredSheet, if(landscape) with(LocalDensity.current) { sideSheetWidth.roundToPx() } else 0)
        }
        if (panelUi?.page == DriverPage.OFFER) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 2f/15f)))
        if (panelUi == null) Unit
        else if (panelUi.page == DriverPage.SESSION) Column(Modifier.fillMaxSize().padding(start=20.dp,end=20.dp,top=32.dp,bottom=24.dp)) {
            DriverBrand(28)
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                Column(Modifier.fillMaxWidth()) { DriverHeading("Prihlásenie vypršalo",24,heavy=true); Spacer(Modifier.height(24.dp)); DriverButton("Prihlásiť sa", actions.back); Spacer(Modifier.height(24.dp)); SupportContact() }
            }
        }
        else if (navigationControls != null) {
            @Composable fun ridePanel(panelModifier: Modifier) {
                BoxWithConstraints(panelModifier.testTag("ride-business-panel")) {
                    // Keep the main action visible when the pane can fit it and a useful body.
                    val scrollAll = maxHeight < (190f * LocalDensity.current.fontScale).dp
                    val panelScroll = if (scrollAll) Modifier.verticalScroll(rememberScrollState()) else Modifier
                    Column(panelScroll.fillMaxWidth()) {
                        if (notice.isNotEmpty()) DriverSnackbar(notice) { backNotice = ""; actions.linkNoticeShown() }
                        DriverBottomSheet(ui, actions, expanded, { expanded = !expanded }, { callAction = actions.call },
                            landscape, short, completionEarning, homeColors = null,
                            navigationControls = navigationControls, scrollOutside = scrollAll)
                    }
                }
            }
            @Composable fun viewport(viewportModifier: Modifier) {
                Box(viewportModifier.testTag("ride-map-region")) { map(Modifier.fillMaxSize(), 0, 0) }
            }
            if (!navigationMapAvailable) {
                ridePanel(Modifier.fillMaxSize())
            } else if (landscape) {
                Row(Modifier.fillMaxSize()) {
                    viewport(Modifier.weight(3f).fillMaxHeight())
                    ridePanel(Modifier.weight(2f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    viewport(Modifier.weight(if (short) 1f else 3f).fillMaxWidth())
                    ridePanel(Modifier.weight(if (short) 1f else 2f).fillMaxWidth())
                }
            }
        } else {
            if (!ui.routePreview && ui.page in setOf(DriverPage.PICKUP, DriverPage.ACTIVE)) {
                Row(Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 16.dp, end = 16.dp)
                    .then(if (landscape) Modifier.width(288.dp) else Modifier.fillMaxWidth())
                    .heightIn(min = 80.dp).background(DriverStyle.surface, RoundedCornerShape(12.dp)).border(1.dp, DriverStyle.border, RoundedCornerShape(12.dp))
                    .then(if (ui.page == DriverPage.ARRIVED) Modifier else Modifier.clickable(onClick = actions.navigation))
                    .padding(16.dp, 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DriverIcon(if (ui.page == DriverPage.ACTIVE) DriverIcons.turn else DriverIcons.straight, 36)
                    Column { DriverText(if (ui.page == DriverPage.ARRIVED) "Čakáte na zákazníka" else ui.instruction ?: "Trasa nie je dostupná", 20, true, height = 1.2f)
                        DriverText(if (ui.page == DriverPage.ARRIVED) "Miesto vyzdvihnutia" else ui.instructionDetail ?: "Pokyny sa načítavajú", 14, color = DriverStyle.muted) }
                }
            }
            if (landscape && ui.page != DriverPage.OFFER) actions.recenter?.let {
                DriverIconButton(DriverIcons.recenter, "Vycentrovať mapu na vozidlo", it,
                    Modifier.align(Alignment.TopStart).offset(x=(maxWidth - sideSheetWidth - 64.dp).coerceAtLeast(16.dp), y=108.dp)
                        .then(mapControlSurface), filled = !home, color = homeColors?.onSurface ?: DriverStyle.text)
            }
            Column(Modifier.align(if (landscape) Alignment.TopEnd else Alignment.BottomCenter)
                .then(if (landscape) Modifier.width(sideSheetWidth).fillMaxHeight().padding(top = 12.dp)
                    else Modifier.fillMaxWidth().heightIn(max = if (home) (maxHeight - 76.dp).coerceAtLeast(0.dp)
                        else (maxHeight - 124.dp).coerceAtLeast(200.dp)))
                .onSizeChanged { measuredSheet = it.height }) {
                if (notice.isNotEmpty() || !landscape && ui.page != DriverPage.OFFER && actions.recenter != null) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Bottom) {
                    if (notice.isNotEmpty()) { Box(Modifier.weight(1f)) { DriverSnackbar(notice) { backNotice = ""; actions.linkNoticeShown() } }; Spacer(Modifier.width(12.dp)) }
                    actions.recenter?.let { DriverIconButton(DriverIcons.recenter, "Vycentrovať mapu na vozidlo", it,
                        mapControlSurface, filled = !home, color = homeColors?.onSurface ?: DriverStyle.text) }
                }
                DriverBottomSheet(panelUi, actions, expanded, { expanded = !expanded }, { callAction = actions.call }, landscape, short,
                    completionEarning, homeColors, bottomInset = bottomInset)
            }
        }
        // Pages crossfade over their own background instead of showing the map through.
        if (secondaryPage && layers.currentState != null) Box(Modifier.fillMaxSize().background(DriverStyle.background))
        layers.AnimatedContent(Modifier.fillMaxSize(), transitionSpec = {
            val opened = targetState?.nested == true && initialState?.nested != true
            val closed = initialState?.nested == true && targetState?.nested != true
            when {
                // An offer or a ride replaces the page at once.
                targetState == null && !home -> EnterTransition.None togetherWith ExitTransition.None
                opened -> slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, DriverMotion.screen()) { it / 4 } +
                    fadeIn(DriverMotion.screen()) togetherWith fadeOut(DriverMotion.screen())
                closed -> fadeIn(DriverMotion.screen()) togetherWith
                    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, DriverMotion.screen()) { it / 4 } +
                    fadeOut(DriverMotion.screen())
                else -> fadeIn(DriverMotion.screen()) togetherWith fadeOut(DriverMotion.screen())
            }
        }) { page ->
            // An empty layer has no pointer input, so the map and the panel below stay usable.
            if (page == null) Box(Modifier.fillMaxSize())
            else Box(Modifier.fillMaxSize().background(DriverStyle.background).pointerInput(Unit) {}) {
                // A leaving page keeps its last content.
                val last = remember { arrayOf(ui) }
                if (page == layer) last[0] = ui
                val content: @Composable () -> Unit = {
                    when (page) {
                        DriverDestination.EARNINGS -> earnings(actions.back)
                        DriverDestination.HISTORY -> history(actions.back)
                        DriverDestination.HELP -> DriverHelpScreen(actions.back, bottomInset)
                        DriverDestination.PROFILE, DriverDestination.VEHICLE -> DriverAccountScreen(last[0], actions, bottomInset,
                            accountLoading, accountRefreshing, refreshAccount, account)
                        else -> nestedPage(page)
                    }
                }
                // Main sections keep their scroll position; nested pages always open at the top.
                if (page.nested) content() else pages.SaveableStateProvider(page.name) { content() }
            }
        }
        val abort = remember { arrayOfNulls<java.util.UUID>(1) }
        ui.abortBookingId?.let { abort[0] = it }
        val abortOpen = ui.abortBookingId != null
        DialogLayer(abortOpen) { key(abort[0]) {
            var selected by remember { mutableStateOf<AbortReason?>(null) }
            val view = LocalView.current
            val incident = ui.page == DriverPage.ACTIVE
            DriverDialog(if (incident) "Nahlásiť problém s jazdou" else "Zrušiť jazdu?",
                if (incident) "Vyberte dôvod. Po potvrdení sa rozbehnutá jazda predčasne ukončí, nedá sa obnoviť a prejdete do režimu offline. Pri ohrození volajte 112."
                else "Vyberte dôvod. Zákazník dostane možnosť náhradného vodiča. Po poruche, bezpečnostnom dôvode alebo ak nemôžete pokračovať prejdete do režimu offline.",
                if (incident) "Ukončiť jazdu" else "Potvrdiť zrušenie", { if (abortOpen) selected?.let { DriverHaptics.confirm(view); actions.confirmAbort(it) } }, { if (abortOpen) actions.cancel() }, ui.busy,
                confirmEnabled = selected != null, destructive = true) {
                Column(Modifier.selectableGroup()) {
                    AbortReason.entries.filterNot { incident && it.beforeStartOnly }.forEach { reason ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(selected == reason, enabled = ui.busy.isEmpty(), role = Role.RadioButton) { selected = reason },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == reason, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
                            DriverText(reason.label, 16)
                        }
                    }
                }
            }
        } }
        DialogLayer(callAction != null && !abortOpen) {
            DriverDialog("Zavolať zákazníkovi", "Kontakt je dostupný až po pridelení jazdy.",
                "Rozumiem", { callAction?.invoke(); callAction = null }, { callAction = null }, ui.busy)
        }
    }
}

/** The dialog brings its own entrance. While it fades out its callbacks must do nothing. */
@Composable
private fun DialogLayer(open: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(open, enter = EnterTransition.None, exit = fadeOut(DriverMotion.state())) { content() }
}

@Composable
private fun DriverBottomSheet(ui: DriverUiState, a: DriverActions, expanded: Boolean, expand: () -> Unit, call: () -> Unit,
    landscape: Boolean, short: Boolean, completionEarning: @Composable () -> Unit, homeColors: ColorScheme?,
    navigationControls: (@Composable () -> Unit)? = null, scrollOutside: Boolean = false, bottomInset: Dp = 0.dp) {
    val horizontal = if(landscape) 16.dp else 20.dp
    val shape = RoundedCornerShape(topStart = if(landscape) 16.dp else 20.dp, topEnd = if(landscape) 0.dp else 20.dp)
    val offer = ui.page == DriverPage.OFFER
    val entrance = remember(ui.page) { androidx.compose.animation.core.Animatable(if(offer) 0f else 1f) }
    LaunchedEffect(ui.page) { if(offer) entrance.animateTo(1f, DriverMotion.spatial()) }
    Column(Modifier.fillMaxWidth().then(if (offer) Modifier.testTag("incoming-offer-sheet") else Modifier)
        .graphicsLayer { if(offer) { translationY=(1f-entrance.value)*24.dp.toPx();alpha=.5f+.5f*entrance.value } }.clip(shape)
        .background(homeColors?.surface ?: DriverStyle.surface)
        .border(1.dp, DriverStyle.border, shape)) {
        if (homeColors != null) {
            AvailabilityContent(ui, a, homeColors, horizontal, bottomInset)
            return@Column
        }
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.padding(top = 9.dp).size(30.dp, 3.dp).background(DriverStyle.palette.scheme.outline, RoundedCornerShape(3.dp)))
        }
        if (ui.feedback.isNotEmpty()) Box(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) { DriverFeedback(ui.feedback,ui.feedbackMessage) }
        if (offer) IncomingOfferContent(ui, a)
        else {
            val body = if (scrollOutside) Modifier else Modifier.weight(1f, false).verticalScroll(rememberScrollState())
            Column(body.fillMaxWidth().padding(horizontal = horizontal)) {
                when (ui.page) {
                    DriverPage.COMPLETED -> {
                        DriverHeading("Jazda dokončená", heavy = true)
                        Spacer(Modifier.height(8.dp))
                        DriverText(listOfNotNull("Dokončené o ${ui.completedAt}".takeUnless { ui.completedAt == "—" },
                            ui.completedTripTime).joinToString(" · "), 14, color = DriverStyle.muted)
                        Spacer(Modifier.height(12.dp)); completionEarning()
                    }
                    DriverPage.CANCELLED -> {
                        Spacer(Modifier.height(8.dp))
                        DriverHeading("Jazda už nie je aktívna", heavy = true)
                        DriverText("Táto jazda vám už nie je pridelená.", 15)
                        Spacer(Modifier.height(12.dp))
                    }
                    DriverPage.ABORTED -> {
                        DriverHeading("Zrušenie potvrdené", heavy = true)
                        Spacer(Modifier.height(8.dp))
                        DriverText("Jazda je ukončená a vozidlo je voľné.", 15, height = 1.5f)
                        // The server takes the Driver offline after an incident on a started ride.
                        if (!ui.vehicleLocked) DriverText("Ste offline. Nové jazdy začnete dostávať, až keď sa znova prepnete do online.", 15, height = 1.5f)
                    }
                    else -> {
                        Row(Modifier.fillMaxWidth().heightIn(min=28.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            DriverHeading(when (ui.page) { DriverPage.PICKUP -> "Na ceste k zákazníkovi"; DriverPage.ARRIVED -> "Čakáte na zákazníka"; else -> "Prebieha jazda" }, 21, Modifier.weight(1f), heavy = true)
                            if (ui.page == DriverPage.ACTIVE) RideDetailsButton(expanded,expand)
                        }
                        if (ui.rideStale) DriverText("Posledné overené údaje jazdy", 13, color = DriverStyle.muted)
                        if (ui.endRequested) DriverText("Zákazník žiada predčasne ukončiť jazdu. Zastavte na bezpečnom mieste a jazdu dokončite.", 15, true,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        ui.arrivedAtLabel?.let { DriverText("Potvrdený príchod o $it", 14, color = DriverStyle.muted) }
                        Spacer(Modifier.height(12.dp)); RouteStopRow(if (ui.page == DriverPage.ACTIVE) "Cieľ" else "Vyzdvihnutie", if (ui.page == DriverPage.ACTIVE) placeName(ui.destinationPoint, ui.destination) else placeName(ui.pickupPoint, ui.pickup), ui.page == DriverPage.ACTIVE, compact = true)
                        if (ui.eta != null && ui.page != DriverPage.ARRIVED) { Spacer(Modifier.height(10.dp)); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DriverText(ui.eta.substringBefore(" · "),21,true,color = DriverStyle.palette.success,modifier = Modifier.alignByBaseline(),height = 1.3f)
                            if(ui.eta.contains(" · ")) DriverText("· "+ui.eta.substringAfter(" · "),16,color = DriverStyle.muted,modifier = Modifier.alignByBaseline(),height = 1.3f)
                        } }
                        if (ui.page != DriverPage.ACTIVE) Row(Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) { DriverText(ui.customer ?: "Kontakt na zákazníka", 16, true); ui.contactStatus?.let { DriverText(it, 13, color = DriverStyle.muted) } }
                            DriverIconButton(DriverIcons.call, "Zavolať zákazníkovi", call, filled = true, enabled = ui.customer != null, size = 20)
                            RideDetailsButton(expanded,expand)
                        }
                        if (expanded) {
                            Spacer(Modifier.height(16.dp))
                            ui.tripEstimate?.let { DriverText("Odhad jazdy · $it", 14, color = DriverStyle.muted) }
                            RouteStopRow(if (ui.page == DriverPage.ACTIVE) "Vyzdvihnutie" else "Cieľ", if (ui.page == DriverPage.ACTIVE) placeName(ui.pickupPoint, ui.pickup) else placeName(ui.destinationPoint, ui.destination), ui.page != DriverPage.ACTIVE,compact=true)
                            if(ui.page==DriverPage.ACTIVE) Row(verticalAlignment=Alignment.CenterVertically) {
                                DriverText(ui.contactStatus ?: "Zákazník: ${ui.customer ?: "—"}",14,modifier=Modifier.weight(1f))
                                if(ui.customer!=null) DriverIconButton(DriverIcons.call,"Zavolať zákazníkovi",call,filled=true,size=20)
                            }
                            DriverText("Kategória: ${ui.category}",14)
                        }
                        if (ui.page == DriverPage.PICKUP) ArrivalLocationStatus(ui, a)
                        navigationControls?.invoke()
                        if (navigationControls != null && ui.page != DriverPage.PICKUP) RideLocationStatus(ui, a)
                        if (ui.canAbort) DriverTextButton(if (ui.page == DriverPage.ACTIVE) "Nahlásiť problém s jazdou" else "Zrušiť jazdu",
                            a.abort, Modifier.fillMaxWidth())
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = horizontal, end = horizontal, top = if(short) 8.dp else 10.dp, bottom = if(short) 12.dp else 16.dp)) {
                RetryAction(ui.feedback,a.retry,a.gps, enabled = ui.busy.isEmpty())
                if (navigationControls == null && ui.page != DriverPage.PICKUP) RideLocationStatus(ui, a)
                if (ui.page == DriverPage.PICKUP) {
                    val outcome = ui.arrivalOutcome
                    val bookingId = ui.rideBookingId
                    key(bookingId, outcome.mode) {
                        DriverSlideConfirmation(ui.busy.ifEmpty {
                            if (outcome.warning == null) "Som na mieste" else "Potvrdiť manuálny príchod"
                        },
                            onConfirm = { bookingId?.let { a.arrive(it, outcome.mode) } },
                            modifier = Modifier.testTag("arrival-confirmation"),
                            enabled = ui.enabled && bookingId != null && !ui.arrivalLocationChecking,
                            loading = ui.busy.isNotEmpty(), hint = if (outcome.warning == null) null else "Manuálny príchod")
                    }
                } else if (ui.page == DriverPage.ARRIVED || ui.page == DriverPage.ACTIVE) {
                    val starting = ui.page == DriverPage.ARRIVED
                    key(ui.rideBookingId, ui.page) {
                        DriverSlideConfirmation(ui.busy.ifEmpty { if (starting) "Začať jazdu" else "Dokončiť jazdu" },
                            if (starting) a.start else a.complete,
                            Modifier.testTag(if (starting) "start-confirmation" else "complete-confirmation"),
                            enabled = ui.enabled, loading = ui.busy.isNotEmpty())
                    }
                } else DriverButton(ui.busy.ifEmpty { "Späť na mapu" }, a.back, enabled = ui.enabled, loading = ui.busy.isNotEmpty())
            }
        }
    }
}

@Composable
private fun ArrivalLocationStatus(ui: DriverUiState, actions: DriverActions) {
    val outcome = ui.arrivalOutcome
    val waitingForServer = ui.feedback in setOf("connection", "server", "pending")
    val message = if (ui.locationRecovery) ui.locationWarning else ui.arrivalLocationResult ?: outcome.warning
    message?.let {
        DriverText(it, 14, color = DriverStyle.muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (ui.locationRecovery && !waitingForServer) {
        DriverTextButton(ui.locationRecoveryLabel, actions.gps, enabled = ui.busy.isEmpty())
    } else if (!waitingForServer && outcome.canRecheckLocation && actions.recheckArrivalLocation != null) {
        DriverTextButton(if (ui.arrivalLocationChecking) "Overujeme polohu…" else "Obnoviť GPS polohu",
            actions.recheckArrivalLocation, enabled = ui.enabled && !ui.arrivalLocationChecking)
    }
    if (outcome.mode == ArrivalMode.MANUAL) {
        DriverText("Výnimku použite iba vtedy, ak ste na dohodnutom mieste nástupu.", 13, color = DriverStyle.muted)
    }
}

@Composable
private fun RideLocationStatus(ui: DriverUiState, actions: DriverActions) {
    if (ui.locationWarning.isNotEmpty()) DriverText(ui.locationWarning, 13, color = DriverStyle.muted,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (ui.locationRecovery && ui.feedback !in setOf("connection", "server", "pending"))
        DriverTextButton(ui.locationRecoveryLabel, actions.gps, enabled = ui.busy.isEmpty())
}

@Composable
private fun ColumnScope.AvailabilityContent(ui: DriverUiState, actions: DriverActions, colors: ColorScheme, horizontal: Dp, bottomInset: Dp) {
    val view = LocalView.current
    val online = ui.page == DriverPage.ONLINE
    val issue = ui.homeReadinessIssue
    val loading = ui.busy.isNotEmpty() && issue?.action != ReadinessAction.RECOVERY
    val canGoOffline = online && ui.enabled
    fun fixIssue() {
        when (issue?.action) {
            ReadinessAction.PROFILE -> actions.navigate(DriverPage.PROFILE)
            ReadinessAction.VEHICLE -> actions.navigate(DriverPage.VEHICLE)
            ReadinessAction.PERMISSION, ReadinessAction.GPS, ReadinessAction.RESUME_LOCATION -> actions.gps()
            ReadinessAction.RETRY, ReadinessAction.RECOVERY -> actions.retry()
            null -> Unit
        }
    }

    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(start = horizontal, end = horizontal, top = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val unverified = !ui.availabilityVerified || issue?.action in setOf(ReadinessAction.RETRY, ReadinessAction.RECOVERY)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Decorative: the heading and the line below say the same in words, so large text gets the room.
            if (LocalDensity.current.fontScale < 1.5f) DriverIcon(when {
                ui.feedback == "connection" || ui.homeLink == HomeLink.NETWORK -> DriverIcons.offline
                issue?.action in setOf(ReadinessAction.PERMISSION, ReadinessAction.GPS, ReadinessAction.RESUME_LOCATION) -> DriverIcons.locationOff
                issue != null -> DriverIcons.error
                ui.homeLink == HomeLink.WEAK_GPS -> DriverIcons.locationOff
                ui.homeLink == HomeLink.CONNECTING -> DriverIcons.info
                unverified -> DriverIcons.info
                online -> DriverIcons.online
                else -> DriverIcons.offlineShift
            }, 28, when {
                issue != null || ui.homeLink != null -> DriverStyle.palette.warning
                online && !unverified -> DriverStyle.palette.success
                else -> colors.onSurfaceVariant
            })
            DriverHeading(when {
                ui.homeLink != null -> ui.homeLink.title
                online && !unverified && issue?.action in setOf(ReadinessAction.PERMISSION, ReadinessAction.GPS,
                    ReadinessAction.RESUME_LOCATION) -> "Nedostávate jazdy"
                unverified -> if (online) "Naposledy online" else "Dostupnosť sa overuje"
                online -> "Ste online"
                else -> "Ste offline"
            }, heavy = true, color = colors.onSurface,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        DriverText(issue?.message ?: ui.homeLink?.message ?: when {
            ui.feedback.isNotEmpty() && ui.feedback != "operation" -> "Overujeme dostupnosť…"
            online -> "Čakáte na objednávky"
            ui.availabilityNotice != null -> ui.availabilityNotice
            else -> "Prejdite online a prijímajte objednávky."
        }, 15, color = colors.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            // Stable handle for the integration gate; the wording may change.
            .then(if (issue?.action == ReadinessAction.RECOVERY) Modifier.testTag("driver-pending-command") else Modifier))
        if (ui.feedback == "operation") DriverFeedback(ui.feedback, ui.feedbackMessage)
        ui.confirmedEarningsToday?.let {
            DriverText("Dnes potvrdené v testovacej evidencii · $it", 14, color = colors.onSurfaceVariant)
        }
        if (canGoOffline && issue != null && !loading) {
            DriverTextButton(issue.action.label, ::fixIssue, color = colors.onSurface, size = 15)
        }
        if (online && ui.availabilityVerified && issue?.action != ReadinessAction.RECOVERY)
            actions.offers?.let { DriverTextButton("Ponuky jázd", it, enabled = ui.busy.isEmpty()) }
    }
    val remedy = issue?.action?.takeUnless { canGoOffline || loading }
    DriverButton(remedy?.label ?: ui.busy.takeIf { loading } ?: if (online) "Prejsť offline" else "Prejsť online",
        if (remedy != null) ::fixIssue else ({ DriverHaptics.confirm(view); actions.presence() }),
        Modifier.padding(start = horizontal, end = horizontal, bottom = 12.dp + bottomInset).testTag("driver-availability-action"),
        secondary = online && remedy == null, enabled = if (remedy != null) ui.busy.isEmpty() else ui.enabled, loading = loading)
}

@Composable
private fun ColumnScope.IncomingOfferContent(ui: DriverUiState, a: DriverActions) {
    val colors = DriverStyle.palette.scheme
    val canDecide = ui.enabled && ui.busy.isEmpty() && ui.seconds > 0
    val view = LocalView.current
    // The pane title makes TalkBack announce the offer the moment it appears.
    Column(Modifier.weight(1f, false).fillMaxWidth().semantics { paneTitle = "Nová ponuka jazdy" }.verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DriverHeading("Nová ponuka jazdy", 22, bold = true)
        // The booked ride price and how it is paid; the Driver's earnings are never estimated here.
        if (ui.offerPrice != null) DriverText("Cena jazdy ${ui.offerPrice}", 18, bold = true)
        else DriverText("Cena jazdy nie je dostupná", 15, color = colors.onSurfaceVariant)
        HorizontalDivider(color = colors.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(stopSpacing)) {
            // No time or distance to the pickup is offered, so the area is the pickup information.
            RouteStopRow("Nástup", ui.pickupMetric ?: ("Oblasť nástupu · " + placeName(ui.offerPickupArea, "Názov nie je dostupný", areaOnly = true)),
                compact = true, connected = true)
            RouteStopRow("Jazda", ui.tripMetric ?: "Čas a vzdialenosť nie sú dostupné", destination = true,
                metric = "Oblasť cieľa · " + placeName(ui.offerDestinationArea, "Názov nie je dostupný", areaOnly = true), compact = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VehicleIllustration(ui.category, 52, 28)
            DriverText(ui.category, 15, color = colors.onSurfaceVariant)
        }
        if (ui.feedback !in setOf("connection", "server", "pending", "expired") &&
            (!ui.offerLocationReady || ui.offerLocationMessage != null)) {
            DriverText(ui.offerLocationMessage ?: "Na prijatie jazdy potrebujete aktuálnu presnú polohu.", 13,
                color = DriverStyle.muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            ui.offerLocationAction?.let { DriverTextButton(it, a.gps, Modifier.fillMaxWidth(), enabled = ui.busy.isEmpty()) }
        }
    }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp)) {
        DriverText("Zostávajúci čas · ${ui.seconds} s", 15, bold = true)
        val progress = (ui.seconds.toFloat() / ui.lifetime.coerceAtLeast(1)).coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
            color = colors.primary, trackColor = colors.outlineVariant)
        RetryAction(ui.feedback, a.retry, a.gps, enabled = ui.busy.isEmpty())
        DriverButton(ui.busy.ifEmpty { "Prijať jazdu" }, { DriverHaptics.confirm(view); a.accept() }, enabled = canDecide && ui.offerLocationReady,
            loading = ui.busy.isNotEmpty() && ui.feedback != "pending")
        DriverTextButton("Odmietnuť", a.decline, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = canDecide)
        a.offers?.let { DriverTextButton("Späť na ponuky", it, Modifier.fillMaxWidth(), enabled = ui.busy.isEmpty()) }
    }
}
