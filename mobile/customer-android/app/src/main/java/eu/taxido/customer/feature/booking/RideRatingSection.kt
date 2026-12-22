package eu.taxido.customer.feature.booking

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import eu.taxido.customer.core.ui.design.*

/** Existing rating behaviour (RideViewModel.rate, one POST per booking, recovery via GET) with a standalone presenter. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RideRatingSection(state: RideState, detail: BookingView, rate: (Int) -> Unit) {
    var stars by remember(state.epoch, detail.id) { mutableIntStateOf(0) }
    var skipped by remember(state.epoch, detail.id) { mutableStateOf(false) }
    val view = LocalView.current
    CompletedRideSection("Hodnotenie vodiča") {
        if (detail.rating != null) Text("Uložené hodnotenie · ${detail.rating} z 5")
        else if (skipped) TaxidoButton("Ohodnotiť jazdu", { skipped = false }, variant = TaxidoButtonVariant.TEXT)
        else {
            val enabled = state.fresh && !state.ratingBusy && !state.loading
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (score in 1..5) {
                    FilterChip(selected = stars == score, onClick = {
                        // Confirms the choice only; the saved rating is confirmed by the server.
                        if (stars != score) ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.SEGMENT_TICK)
                        stars = score
                    },
                        label = { Text("★ $score") }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$score z 5 hviezdičiek" })
                }
            }
            TaxidoFormFeedback("Ukladáme hodnotenie…".takeIf { state.ratingBusy })
            TaxidoFormFeedback("Výsledok hodnotenia sa nepodarilo potvrdiť. Načítajte aktuálny stav jazdy."
                .takeIf { state.ratingFailure != null }, TaxidoFeedbackTone.WARNING)
            TaxidoButton("Potvrdiť hodnotenie", { rate(stars) }, Modifier.fillMaxWidth(), enabled = enabled && stars != 0)
            TaxidoButton("Preskočiť", { skipped = true; stars = 0 }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT,
                enabled = !state.ratingBusy)
        }
    }
}
