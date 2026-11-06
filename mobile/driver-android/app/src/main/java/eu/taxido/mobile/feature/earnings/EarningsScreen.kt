package eu.taxido.mobile.feature.earnings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*

@Composable
fun EarningsScreen() {
    Spacer(Modifier.height(28.dp)); DriverText("Zárobky",14,color = DriverStyle.muted,height = 1.25f); Spacer(Modifier.height(12.dp)); DriverText("Údaje zatiaľ nie sú dostupné.",21,true,height = 1.4f)
    Spacer(Modifier.height(24.dp)); HorizontalDivider(color = Color(0xFF34353F))
    Row(Modifier.fillMaxWidth().padding(vertical = 20.dp),horizontalArrangement = Arrangement.SpaceBetween) { DriverText("Dokončené jazdy",16,color = Color(0xFFECEBF0)); DriverText("Počet nie je dostupný",13,color = DriverStyle.muted) }
    HorizontalDivider(color = Color(0xFF34353F)); Spacer(Modifier.height(28.dp)); DriverHeading("Posledné jazdy",18); Spacer(Modifier.height(20.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { DriverIcon("car",22,Color(0xFFA7A8B3)); DriverText("História jázd zatiaľ nie je dostupná.",15,color = DriverStyle.muted,height = 1.5f) }
}
