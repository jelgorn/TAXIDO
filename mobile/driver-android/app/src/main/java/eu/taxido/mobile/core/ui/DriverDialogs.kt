package eu.taxido.mobile.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.flow.first

/** Modal sheet. Long content goes to [lazyDetails]: it scrolls with the text while the buttons stay in place. */
@Composable
fun DriverDialog(title: String, message: String, button: String, confirm: () -> Unit, back: () -> Unit,
    busy: String = "", confirmEnabled: Boolean = true, destructive: Boolean = false,
    lazyDetails: (LazyListScope.() -> Unit)? = null, details: (@Composable () -> Unit)? = null) {
    BackHandler { if(busy.isEmpty()) back() }
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entrance.animateTo(1f, DriverMotion.spatial()) }
    // The empty pointer input keeps touches on the scrim from reaching the screen or map below.
    Box(Modifier.fillMaxSize().pointerInput(Unit) {}
        .drawBehind { drawRect(Color.Black, alpha = .6f * entrance.value) }, contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().graphicsLayer { translationY = (1f - entrance.value) * size.height }
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(DriverStyle.raised)
            .then(if (lazyDetails == null) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp)
            .semantics { paneTitle = title }) {
            if (lazyDetails != null) LazyColumn(Modifier.weight(1f, fill = false)) {
                item { Column { DialogText(title, message) } }
                lazyDetails()
            } else DialogText(title, message)
            if(details!=null) { Spacer(Modifier.height(16.dp)); details() }
            Spacer(Modifier.height(24.dp))
            DriverButton(busy.ifEmpty { button }, confirm, enabled = confirmEnabled, loading = busy.isNotEmpty(),
                destructive = destructive)
            DriverTextButton("Späť", back, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = busy.isEmpty())
        }
    }
}

@Composable
private fun DialogText(title: String, message: String) {
    DriverHeading(title,24); Spacer(Modifier.height(12.dp)); DriverText(message, 15, color = DriverStyle.muted,height = 1.5f)
}

@Composable
fun DriverSnackbar(message: String, onDismiss: () -> Unit = {}) {
    val shown = remember(message) { MutableTransitionState(false) }
    val dismiss by rememberUpdatedState(onDismiss)
    var paused by remember { mutableStateOf(false) }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(message,paused) {
        shown.targetState = true
        if(paused) return@LaunchedEffect
        kotlinx.coroutines.delay(accessibility?.calculateRecommendedTimeoutMillis(4000, containsText = true, containsIcons = false, containsControls = false) ?: 4000)
        shown.targetState = false
        snapshotFlow { shown.isIdle && !shown.currentState }.first { it }
        dismiss()
    }
    AnimatedVisibility(shown, enter = fadeIn(DriverMotion.state()) + slideInVertically(DriverMotion.state()) { it / 2 },
        exit = fadeOut(DriverMotion.state())) { Box(Modifier.fillMaxWidth().onFocusChanged { paused=it.isFocused }.focusable().background(DriverStyle.surface,RoundedCornerShape(8.dp)).padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        DriverText(message,14,color=DriverStyle.text)
    } }
}
