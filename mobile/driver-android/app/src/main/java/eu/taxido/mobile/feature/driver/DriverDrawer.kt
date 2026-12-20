package eu.taxido.mobile.feature.driver

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*

@Composable
fun DriverDrawer(ui: DriverUiState, close: () -> Unit, a: DriverActions) {
    val colors = DriverStyle.palette.scheme
    androidx.activity.compose.BackHandler(onBack = close)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .53f)).clickable(onClick = close))
        Column(Modifier.fillMaxHeight().width(minOf(320.dp,maxWidth - 48.dp)).background(colors.surface)
            .clickable(enabled = false, onClick = {}).verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight).padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 16.dp)
            .semantics { paneTitle = "Navigácia vodiča" }) {
            DriverWordmark(25, Modifier.padding(horizontal = 12.dp).padding(bottom = 28.dp))
            if (ui.name != "—") {
                Row(Modifier.padding(horizontal = 12.dp).padding(bottom = 20.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DriverAvatar(ui.name, 40)
                    DriverText(ui.name, 17, true, colors.onSurface)
                }
            }
            for ((page, icon, label) in listOf(
                Triple(DriverPage.OFFLINE, "home", "Jazdiť"),
                Triple(DriverPage.EARNINGS, "earnings", "Zárobky"),
                Triple(DriverPage.PROFILE, "user", "Môj účet"),
                Triple(DriverPage.HELP, "info", "Pomoc"),
            )) {
                val selected = page == DriverPage.OFFLINE
                val shape = RoundedCornerShape(8.dp)
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape)
                    .then(if (selected) Modifier.background(colors.secondary).border(1.dp, colors.primary, shape) else Modifier)
                    .clickable(role = Role.Button) { close(); a.navigate(page) }.padding(16.dp,12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    DriverIcon(icon, 22, colors.onSurface); DriverText(label, 16, color = colors.onSurface)
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
