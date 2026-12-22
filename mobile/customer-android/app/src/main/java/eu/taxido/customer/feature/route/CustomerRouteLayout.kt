package eu.taxido.customer.feature.route

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.design.*

/** A route-only sheet owner, mounted instead of Home's scaffold, never inside it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomerRouteLayout(state: RouteState, imeVisible: Boolean, mapAvailable: Boolean = true, formOnly: Boolean = false,
    mapContent: @Composable (Modifier) -> Unit, back: () -> Unit, home: () -> Unit,
    primary: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalTaxidoColors.current
    if (!mapAvailable) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val short = maxHeight < 500.dp || LocalDensity.current.fontScale > 1.3f || imeVisible
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxSize().then(if (short) Modifier.verticalScroll(scroll) else Modifier)) {
                TaxidoTopBar(if (formOnly) state.stepTitle() else "Vaša cesta", back) { TaxidoIconButton(eu.taxido.customer.R.drawable.ui_home, "Späť na úvod", home) }
                if (!formOnly && !state.searching) mapContent(Modifier.fillMaxWidth().height(96.dp))
                Column(Modifier.fillMaxWidth().then(if (short) Modifier else Modifier.weight(1f).verticalScroll(scroll))
                    .padding(TaxidoSpacing.lg), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                    if (!formOnly) {
                        if (state.step != 2) Text("Krok ${state.step} z 3", style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                        Text(state.stepTitle(), style = TaxidoType.stepHeading, modifier = Modifier.semantics { heading() })
                    }
                    content()
                }
                Box(Modifier.fillMaxWidth().padding(TaxidoSpacing.base)) { primary() }
            }
        }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(state.searching, imeVisible) { if (state.searching || imeVisible) expanded = true }
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("Vaša cesta", back) { TaxidoIconButton(eu.taxido.customer.R.drawable.ui_home, "Späť na úvod", home) }
        var viewportTop by remember { mutableIntStateOf(-1) }
        var sheetTop by remember { mutableIntStateOf(-1) }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { viewportTop = it.boundsInRoot().top.roundToInt() }) {
            val density = LocalDensity.current
            var headerHeight by remember(density.fontScale) { mutableStateOf(TaxidoDimensions.touchMin * 2) }
            var footerHeight by remember(density.fontScale) { mutableStateOf(TaxidoDimensions.touchMin + TaxidoSpacing.base) }
            val maximum = (maxHeight - TaxidoDimensions.touchMin).coerceAtLeast(TaxidoDimensions.touchMin)
            var contentHeight by remember(density.fontScale) { mutableStateOf(0.dp) }
            // The category step is as tall as its content, keeping a usable strip of map above it.
            val peek = if (state.step == 2) (headerHeight + footerHeight + contentHeight)
                .coerceAtMost((maxHeight - TaxidoDimensions.touchMin * 3).coerceAtLeast(TaxidoDimensions.touchMin))
            else (headerHeight + footerHeight + TaxidoDimensions.touchMin * 3).coerceAtMost(maximum)
            val sheet = rememberStandardBottomSheetState()
            val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = sheet)
            LaunchedEffect(expanded, peek) { if (expanded) sheet.expand() else sheet.partialExpand() }
            val mapHeight = with(density) { if (viewportTop >= 0 && sheetTop >= 0) (sheetTop - viewportTop).toDp() else maxHeight - peek }.coerceIn(0.dp, maxHeight)
            BottomSheetScaffold(scaffoldState = scaffold, sheetPeekHeight = peek, sheetMaxWidth = maxWidth,
                sheetSwipeEnabled = false, sheetDragHandle = null,
                sheetContainerColor = colors.surface, containerColor = colors.surfaceAlt,
                sheetContent = {
                    // The entire panel can scroll in a short landscape/IME window. No fixed-height CTA clipping.
                    val scroll = rememberScrollState()
                    LaunchedEffect(state.step, state.searching) { scroll.scrollTo(0) }
                    val header: @Composable () -> Unit = {
                        Column(Modifier.fillMaxWidth().onSizeChanged { headerHeight = with(density) { it.height.toDp() } }) {
                            var drag by remember { mutableFloatStateOf(0f) }
                            Box(Modifier.semantics { stateDescription = if (expanded) "Rozbalený" else "Zbalený" }
                                .pointerInput(expanded) {
                                    detectVerticalDragGestures(onDragStart = { drag = 0f }, onDragEnd = {
                                        if (kotlin.math.abs(drag) >= TaxidoSpacing.sm.toPx()) expanded = drag < 0
                                    }) { event, amount -> event.consume(); drag += amount }
                                }) {
                                TaxidoSheetHandle(if (expanded) "Zbaliť panel trasy" else "Rozbaliť panel trasy") { expanded = !expanded }
                            }
                            Column(Modifier.padding(horizontal = TaxidoSpacing.lg).padding(bottom = TaxidoSpacing.base)) {
                                if (state.step != 2) Text("Krok ${state.step} z 3 · Návrh jazdy", style = MaterialTheme.typography.bodyMedium,
                                    color = colors.mutedForeground, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                Text(state.stepTitle(), style = TaxidoType.stepHeading, modifier = Modifier.semantics { heading() })
                            }
                        }
                    }
                    val footer: @Composable () -> Unit = {
                        Box(Modifier.fillMaxWidth().padding(TaxidoSpacing.base).onSizeChanged { footerHeight = with(density) { it.height.toDp() } }) { primary() }
                    }
                    val available = if (expanded) maximum else peek
                    val shortWindow = available < headerHeight + footerHeight + TaxidoDimensions.touchMin
                    Column(Modifier.fillMaxWidth().heightIn(max = available)
                        .onGloballyPositioned { sheetTop = it.boundsInRoot().top.roundToInt() }
                        .then(if (shortWindow) Modifier.verticalScroll(scroll) else Modifier)
                        .semantics { paneTitle = state.stepTitle() }) {
                        header()
                        Column(Modifier.fillMaxWidth()
                            .then(if (shortWindow) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll))
                            .onSizeChanged { contentHeight = with(density) { it.height.toDp() } }
                            .padding(horizontal = TaxidoSpacing.lg),
                            verticalArrangement = Arrangement.spacedBy(if (state.step == 2) TaxidoSpacing.sm else TaxidoSpacing.base), content = content)
                        footer()
                    }
                }) { mapContent(Modifier.fillMaxWidth().height(mapHeight)) }
        }
    }
}
