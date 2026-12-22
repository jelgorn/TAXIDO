package eu.taxido.customer.core.ui.design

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
import kotlinx.coroutines.delay

/**
 * Material3 pull-to-refresh with an [enabled] switch, which PullToRefreshBox lacks in 1.4.0. Only for refreshable lists and
 * account data; never around a map, the route editor, checkout, payment or an active ride.
 * The indicator belongs to the gesture: a background read ([refreshing] without a pull) stays silent, and a pull the host
 * ignores is released. Keep a visible refresh or retry action for users who cannot make the gesture.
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
    // The library checks `enabled` only while dragging, so a gesture disabled before release is stopped here.
    Box(modifier.fillMaxSize().pullToRefresh(pulled, state, enabled, onRefresh = { pulled = true; if (enabled) refresh() })) {
        content()
        PullToRefreshDefaults.Indicator(state, pulled, Modifier.align(Alignment.TopCenter), containerColor = c.surface, color = c.primary)
    }
}
