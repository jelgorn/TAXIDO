package eu.taxido.mobile.feature.driver

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*

@Composable
fun DriverDrawer(ui: DriverUiState, close: () -> Unit, a: DriverActions) {
    androidx.activity.compose.BackHandler(onBack = close)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .53f)).clickable(onClick = close))
        Column(Modifier.fillMaxHeight().width(minOf(320.dp,maxWidth - 48.dp)).background(DriverStyle.surface)
            .clickable(enabled = false, onClick = {}).verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight).padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 16.dp)
            .semantics { paneTitle = "Navigácia vodiča" }) {
            Row(Modifier.padding(horizontal = 12.dp).padding(bottom = 28.dp)) { DriverText("TAXIDO", 25, true, height = 1.1f); DriverText(".", 25, true, Color(0xFFC2A8CA), height = 1.1f) }
            Row(Modifier.padding(horizontal = 12.dp).padding(bottom = 28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DriverAvatar(ui.name, 40); Column { DriverText(ui.name, 17, true); Spacer(Modifier.height(2.dp)); DriverText("Vodič TAXIDO", 13, color = DriverStyle.muted) }
            }
            for ((page, icon, label) in listOf(Triple(DriverPage.OFFLINE,"home","Domov"), Triple(DriverPage.HISTORY,"pin","História jázd"), Triple(DriverPage.EARNINGS,"earnings","Zárobky"),Triple(DriverPage.VEHICLE,"car","Moje vozidlo"),Triple(DriverPage.PROFILE,"user","Môj profil"))) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (page == DriverPage.OFFLINE) Color(0xFF34303C) else Color.Transparent)
                    .clickable(role = Role.Button) { close(); a.navigate(page) }.padding(16.dp,12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    DriverIcon(icon,22,Color(0xFFBDB4C6)); DriverText(label,16,color = Color(0xFFD3D0D9))
                }
                Spacer(Modifier.height(4.dp))
            }
            Spacer(Modifier.weight(1f)); HorizontalDivider(color = Color(0xFF3B3943))
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button,onClick = a.logout).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) { DriverIcon("logout",22,Color(0xFFD4CBDC)); DriverText("Odhlásiť sa",16,color = Color(0xFFD4CBDC)) }
        }
    }
}
