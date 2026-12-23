package eu.taxido.mobile.feature.earnings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*
import java.math.RoundingMode
import java.time.LocalDate
import kotlin.math.roundToInt

private val shortDays = listOf("Po", "Ut", "St", "Št", "Pi", "So", "Ne")

/**
 * One bar per calendar day of the period. Days after today keep an empty place and cannot be selected.
 * The bars of a month are narrower than a finger, so the whole chart is one target that picks the nearest day,
 * and one adjustable control for TalkBack. The list "Po dňoch" next to it holds the same values as text.
 */
@Composable
internal fun EarningsChart(period: EarningsPeriod, days: List<Pair<LocalDate, EarningsSummary>>, selected: LocalDate?,
    modifier: Modifier = Modifier, select: (LocalDate?) -> Unit) {
    val first = days.first().first
    val slots = if (period == EarningsPeriod.WEEK) 7 else first.lengthOfMonth()
    val highest = days.maxOf { it.second.totalDriverEarnings }
    val index = days.indexOfFirst { it.first == selected }
    val current by rememberUpdatedState(days)
    val picked by rememberUpdatedState(selected)
    val change by rememberUpdatedState(select)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun pick(slot: Int, toggle: Boolean) {
        val day = current.getOrNull(slot)?.first ?: return
        change(if (toggle && day == picked) null else day)
    }
    Column(modifier.fillMaxWidth().testTag("earnings-chart").clearAndSetSemantics {
        contentDescription = "Graf zárobkov po dňoch"
        stateDescription = days.getOrNull(index)?.let { (date, value) -> dayDescription(date, value) } ?: "Celé obdobie"
        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), -1f..days.lastIndex.toFloat(), days.size - 1)
        setProgress { target ->
            // A single day has no steps, so the service asks for a fraction: move towards it.
            val slot = (if (target > index) kotlin.math.ceil(target) else kotlin.math.floor(target)).toInt().coerceIn(-1, days.lastIndex)
            if (slot != index) select(days.getOrNull(slot)?.first)
            true
        }
    }.pointerInput(slots, rtl) {
        detectTapGestures { tap ->
            val slot = (tap.x / size.width * slots).toInt().coerceIn(0, slots - 1)
            pick(if (rtl) slots - 1 - slot else slot, toggle = true)
        }
    }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().height(120.dp), verticalAlignment = Alignment.Bottom) {
            repeat(slots) { slot ->
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    days.getOrNull(slot)?.second?.takeIf { it.totalCompletedRides > 0 }?.let { value ->
                        val share = if (highest.signum() == 0) 0f
                            else value.totalDriverEarnings.divide(highest, 4, RoundingMode.HALF_UP).toFloat()
                        val height by animateFloatAsState(share, DriverMotion.state(), label = "earningsBar")
                        EarningsBar(slot == index, if (period == EarningsPeriod.WEEK) 28 else 8, height)
                    }
                }
            }
        }
        HorizontalDivider(color = DriverStyle.border)
        Row(Modifier.fillMaxWidth()) {
            repeat(slots) { slot ->
                val label = if (period == EarningsPeriod.WEEK) shortDays[slot] else (slot + 1).toString().takeIf { slot % 7 == 0 }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    label?.let {
                        DriverText(it, 12, bold = slot == index, color = if (slot == index) DriverStyle.text else DriverStyle.muted,
                            modifier = Modifier.wrapContentWidth(unbounded = true))
                    }
                }
            }
        }
    }
}

/** Neutral; the selected day is yellow and outlined, so it does not depend on the colour alone. */
@Composable
private fun EarningsBar(selected: Boolean, width: Int, share: Float) {
    val shape = RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)
    val scheme = DriverStyle.palette.scheme
    Box(Modifier.widthIn(max = width.dp).heightIn(min = 3.dp).fillMaxWidth(.8f).fillMaxHeight(share.coerceIn(0f, 1f))
        .background(if (selected) TaxidoYellow else scheme.outline, shape)
        .then(if (selected) Modifier.border(1.5.dp, scheme.onSurface, shape) else Modifier))
}
