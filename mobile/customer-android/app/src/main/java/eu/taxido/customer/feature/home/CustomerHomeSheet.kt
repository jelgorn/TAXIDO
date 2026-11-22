package eu.taxido.customer.feature.home

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import eu.taxido.customer.app.HomeSheet
import eu.taxido.customer.core.ui.design.*

@Composable
fun CustomerHomeSheet(value: HomeSheet, change: (HomeSheet) -> Unit, route: () -> Unit,
    modifier: Modifier = Modifier, measured: (Dp) -> Unit = {}) {
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    LaunchedEffect(value) { if (value == HomeSheet.COLLAPSED) scroll.scrollTo(0) }
    Column(modifier.fillMaxWidth().verticalScroll(scroll).semantics { paneTitle = "Príprava cesty" }) {
        Column(Modifier.fillMaxWidth().onSizeChanged { measured(with(density) { it.height.toDp() }) }) {
            var drag by remember { mutableFloatStateOf(0f) }
            TaxidoButton(if (value == HomeSheet.COLLAPSED) "Rozbaliť panel" else "Zbaliť panel",
                { change(if (value == HomeSheet.COLLAPSED) HomeSheet.EXPANDED else HomeSheet.COLLAPSED) },
                Modifier.fillMaxWidth().semantics { stateDescription = if (value == HomeSheet.COLLAPSED) "Zbalený" else "Rozbalený" }
                    .pointerInput(value) {
                        detectVerticalDragGestures(onDragStart = { drag = 0f },
                            onDragEnd = { if (kotlin.math.abs(drag) >= TaxidoSpacing.sm.toPx()) change(if (drag < 0) HomeSheet.EXPANDED else HomeSheet.COLLAPSED) }) { event, amount -> event.consume(); drag += amount }
                    }, variant = TaxidoButtonVariant.TEXT)
            Box(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.lg).padding(bottom = TaxidoSpacing.lg)) {
                TaxidoButton("Kam cestujete?", route, Modifier.fillMaxWidth())
            }
        }
        Column(Modifier.alpha(if (value == HomeSheet.EXPANDED) 1f else 0f)
            .then(if (value == HomeSheet.COLLAPSED) Modifier.clearAndSetSemantics {} else Modifier)
            .padding(horizontal = TaxidoSpacing.lg).padding(bottom = TaxidoSpacing.lg), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            Text("Pripravte si cestu", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text("Zadajte miesto vyzdvihnutia a cieľ. Potom si vyžiadajte cenovú ponuku zo servera.")
            Text("Adresy môžete zadať aj bez mapy. Samotná cenová ponuka ešte nevytvára objednávku.", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
