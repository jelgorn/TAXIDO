package eu.taxido.mobile.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*

@Composable
fun DriverDialog(title: String, message: String, button: String, confirm: () -> Unit, back: () -> Unit,
    busy: String = "", confirmEnabled: Boolean = true, destructive: Boolean = false, details: (@Composable () -> Unit)? = null) {
    BackHandler { if(busy.isEmpty()) back() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(DriverStyle.raised)
            .clickable(enabled = false, onClick = {}).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp)
            .semantics { paneTitle = title }) {
            DriverHeading(title,24); Spacer(Modifier.height(12.dp)); DriverText(message, 15, color = DriverStyle.muted,height = 1.5f)
            if(details!=null) { Spacer(Modifier.height(16.dp)); details() }
            Spacer(Modifier.height(24.dp))
            DriverButton(busy.ifEmpty { button }, confirm, enabled = confirmEnabled, loading = busy.isNotEmpty(),
                destructive = destructive)
            DriverTextButton("Späť", back, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = busy.isEmpty())
        }
    }
}

@Composable
fun DriverSnackbar(message: String, onDismiss: () -> Unit = {}) {
    var visible by remember(message) { mutableStateOf(true) }
    var paused by remember { mutableStateOf(false) }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(message,paused) {
        if(paused) return@LaunchedEffect
        kotlinx.coroutines.delay(accessibility?.calculateRecommendedTimeoutMillis(4000, containsText = true, containsIcons = false, containsControls = false) ?: 4000)
        visible = false
        onDismiss()
    }
    if (visible) Box(Modifier.fillMaxWidth().onFocusChanged { paused=it.isFocused }.focusable().background(DriverStyle.surface,RoundedCornerShape(8.dp)).padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        DriverText(message,14,color=DriverStyle.text)
    }
}
