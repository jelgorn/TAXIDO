package eu.taxido.customer.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import eu.taxido.customer.app.HomeSheet
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.ui.design.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(map: CustomerMapAdapter, sheet: HomeSheet, changeSheet: (HomeSheet) -> Unit, route: () -> Unit, profile: () -> Unit,
    recovery: (() -> Unit)? = null, rides: (() -> Unit)? = null) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("TAXIDO", style = MaterialTheme.typography.titleMedium)
            TaxidoButton("Profil", profile, variant = TaxidoButtonVariant.TEXT)
        }
        rides?.let { TaxidoButton("Moje jazdy", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY) }
        recovery?.let { TaxidoButton("Overiť objednávku", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY) }
        var viewportTop by remember { mutableIntStateOf(-1) }
        var sheetTop by remember { mutableIntStateOf(-1) }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { viewportTop = it.boundsInRoot().top.roundToInt() }) {
            val density = LocalDensity.current
            var collapsedHeight by remember(density.fontScale) { mutableStateOf(TaxidoDimensions.touchMin * 3) }
            val maximum = (maxHeight - TaxidoDimensions.touchMin).coerceAtLeast(TaxidoDimensions.touchMin)
            val peek = collapsedHeight.coerceAtMost(maximum)
            val state = rememberStandardBottomSheetState()
            val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = state)
            LaunchedEffect(sheet, peek) {
                if (sheet == HomeSheet.EXPANDED) state.expand() else state.partialExpand()
            }
            BackHandler(sheet == HomeSheet.EXPANDED) { changeSheet(HomeSheet.COLLAPSED) }
            // The actual SDK viewport ends above the moving sheet, including its attribution.
            val mapHeight = with(density) { if (viewportTop >= 0 && sheetTop >= 0) (sheetTop - viewportTop).toDp() else maxHeight - peek }
                .coerceIn(0.dp, maxHeight)
            BottomSheetScaffold(scaffoldState = scaffold, sheetPeekHeight = peek,
                sheetMaxWidth = maxWidth, sheetSwipeEnabled = false, sheetDragHandle = null,
                sheetContainerColor = LocalTaxidoColors.current.surface,
                containerColor = LocalTaxidoColors.current.surfaceAlt,
                sheetContent = {
                    CustomerHomeSheet(sheet, changeSheet, route, Modifier.heightIn(max = maximum)
                        .onGloballyPositioned { sheetTop = it.boundsInRoot().top.roundToInt() }) { collapsedHeight = it }
                }) {
                map.HomeViewport(Modifier.fillMaxWidth().height(mapHeight))
            }
        }
    }
}
