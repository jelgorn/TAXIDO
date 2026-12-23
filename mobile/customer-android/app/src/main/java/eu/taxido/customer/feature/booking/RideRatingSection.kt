package eu.taxido.customer.feature.booking

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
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
                    Box(Modifier.size(48.dp).clip(CircleShape).selectable(stars == score, enabled = enabled, role = Role.RadioButton) {
                        // Confirms the choice only; the saved rating is confirmed by the server.
                        if (stars != score) ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.SEGMENT_TICK)
                        stars = score
                    }.semantics { contentDescription = "$score z 5 hviezdičiek" }, contentAlignment = Alignment.Center) {
                        TaxidoGlyph(if (score <= stars) TaxidoIcons.StarChosen else TaxidoIcons.Star, size = 28.dp)
                    }
                }
            }
            TaxidoFormFeedback("Výsledok hodnotenia sa nepodarilo potvrdiť. Načítajte aktuálny stav jazdy."
                .takeIf { state.ratingFailure != null }, TaxidoFeedbackTone.WARNING)
            TaxidoButton("Potvrdiť hodnotenie", { rate(stars) }, Modifier.fillMaxWidth(),
                enabled = enabled && stars != 0, loading = state.ratingBusy, loadingLabel = "Ukladáme hodnotenie…")
            TaxidoButton("Preskočiť", { skipped = true; stars = 0 }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT,
                enabled = !state.ratingBusy)
        }
    }
}
