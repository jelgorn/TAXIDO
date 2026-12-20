package eu.taxido.mobile.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp

@Composable
fun DriverEmptyState(@DrawableRes image: Int, title: String, message: String? = null, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(painterResource(image), null, Modifier.size(144.dp), colorFilter = DriverStyle.neutralArtwork)
        Text(title, style = DriverStyle.style(20, true, DriverStyle.text), textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        message?.let { Text(it, style = DriverStyle.style(14, color = DriverStyle.muted), textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 280.dp)) }
        action()
    }
}
