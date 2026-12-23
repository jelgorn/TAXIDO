package eu.taxido.mobile.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.network.Failure

/**
 * Material3 PullToRefreshBox with an [enabled] switch, which the library box lacks in 1.4.0.
 * [refreshing] is a reload over visible content; a first load shows a skeleton instead.
 * Never around the map, an active ride or navigation. Keep a refresh button for users who cannot make the gesture.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DriverRefreshBox(refreshing: Boolean, refresh: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val pull = rememberPullToRefreshState()
    val view = LocalView.current
    // The library checks `enabled` only while dragging, so a gesture disabled before release is stopped here.
    Box(modifier.pullToRefresh(refreshing, pull, enabled, onRefresh = { if (enabled) { DriverHaptics.refresh(view); refresh() } })) {
        content()
        PullToRefreshDefaults.Indicator(pull, refreshing, Modifier.align(Alignment.TopCenter),
            containerColor = DriverStyle.raised, color = DriverStyle.text)
    }
}

/** A failed reload above content that stays visible. */
@Composable
internal fun DriverRefreshFailure(failure: Failure, retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (failure == Failure.NETWORK) DriverFeedback("connection", "Bez pripojenia. Zobrazené sú predchádzajúce údaje.")
        else DriverFeedback("server", "Údaje sa nepodarilo obnoviť. Zobrazené sú predchádzajúce.")
        DriverTextButton("Skúsiť znova", retry, Modifier.offset(x = (-12).dp))
    }
}
