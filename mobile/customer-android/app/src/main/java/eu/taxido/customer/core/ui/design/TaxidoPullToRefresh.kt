package eu.taxido.customer.core.ui.design

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import kotlinx.coroutines.delay

/**
 * Material3 pull-to-refresh with an [enabled] switch, which PullToRefreshBox lacks in 1.4.0. Only for refreshable lists and
 * account data; never around a map, the route editor, checkout, payment or an active ride.
 * The indicator belongs to the gesture: a background read ([refreshing] without a pull) stays silent, and a pull the host
 * ignores is released. The same refresh is an accessibility action, and the host keeps a small refresh icon in its header.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaxidoPullToRefresh(refreshing: Boolean, refresh: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit) {
    val c = LocalTaxidoColors.current
    val state = rememberPullToRefreshState()
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled, refreshing) {
        if (pulled && !refreshing) {
            delay(TaxidoMotionTokens.standardMs.toLong())
            pulled = false
        }
    }
    // One tick when the pull is long enough to refresh, never for a background read.
    val view = LocalView.current
    LaunchedEffect(state, enabled) {
        snapshotFlow { state.distanceFraction >= 1f }.collect { reached ->
            if (reached && enabled && !pulled) ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.GESTURE_THRESHOLD_ACTIVATE)
        }
    }
    // The library checks `enabled` only while dragging, so a gesture disabled before release is stopped here.
    Box(modifier.fillMaxSize().semantics {
        if (enabled) customActions = listOf(CustomAccessibilityAction("Obnoviť") { refresh(); true })
    }.pullToRefresh(pulled, state, enabled, onRefresh = { pulled = true; if (enabled) refresh() })) {
        content()
        PullToRefreshDefaults.Indicator(state, pulled, Modifier.align(Alignment.TopCenter), containerColor = c.surface, color = c.primary)
    }
}
