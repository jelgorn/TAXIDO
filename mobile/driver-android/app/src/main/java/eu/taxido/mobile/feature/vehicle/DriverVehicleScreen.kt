package eu.taxido.mobile.feature.vehicle

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import eu.taxido.mobile.feature.driver.DriverVehicleUi
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*

@Composable
fun DriverVehicleScreen(ui: DriverUiState) {
    val palette = DriverStyle.palette
    val assigned = ui.vehicle.name != "—"
    val shape = RoundedCornerShape(12.dp)
    DriverText("Vybrané vozidlo",14,color = DriverStyle.muted,height=1.25f); Spacer(Modifier.height(12.dp))
    Column(Modifier.fillMaxWidth().background(DriverStyle.raised, shape)
        .border(1.dp, if (assigned) palette.scheme.primary else palette.scheme.outlineVariant, shape).padding(17.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp),horizontalArrangement = Arrangement.SpaceBetween,verticalAlignment = Alignment.CenterVertically) {
            VehicleIllustration(ui.vehicle.category,72,42)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (assigned) Box(Modifier.size(16.dp).background(TaxidoYellow, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    DriverIcon(DriverIcons.selected, 12, TaxidoBlack)
                } else DriverIcon(DriverIcons.info, 16, DriverStyle.muted)
                DriverText(if (assigned) "Vybrané" else "Nepriradené", 13, color = DriverStyle.muted)
            }
        }
        DriverHeading(ui.vehicle.name,21); Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DriverText(ui.vehicle.plate, 14, color = DriverStyle.muted)
            DriverText(ui.vehicle.category, 14, color = DriverStyle.muted)
        }
        if (assigned) DriverText(ui.vehicle.approvalLabel, 13,
            modifier = Modifier.padding(top = 6.dp), color = if (ui.vehicle.approved) palette.success else palette.warning)
    }
    if (ui.alternatives.isNotEmpty()) { Spacer(Modifier.height(24.dp)); DriverText("Dostupné vozidlá",14,color = DriverStyle.muted,height=1.25f); Spacer(Modifier.height(12.dp)) }
    ui.alternatives.forEach { car ->
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = 76.dp).border(1.dp,DriverStyle.border,shape)
            .clickable(enabled = false, role = Role.Button) {}.padding(12.dp,14.dp),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(18.dp).border(2.dp,palette.scheme.outline,RoundedCornerShape(18.dp)))
            Column(Modifier.weight(1f)) { DriverText(car.name,16,true,if(car.approved) DriverStyle.text else DriverStyle.muted); DriverText(if(car.approved) "${car.plate} · ${car.category}" else car.approvalLabel,13,color = DriverStyle.muted) }; DriverText(if(car.approved) "Dostupné" else "Nedostupné",12,color = DriverStyle.muted)
        }
    }
    Spacer(Modifier.height(16.dp)); DriverText(if(ui.vehicleLocked) "Vozidlo teraz nemožno zmeniť. Pre zmenu prejdite offline." else "Vybrané vozidlo sa použije pri ďalšej jazde.",14,color = DriverStyle.muted,height = 1.5f)
    Spacer(Modifier.height(12.dp)); DriverText("Zmenu priradeného vozidla zabezpečuje správca.",14,color=DriverStyle.muted)
}

@Composable
fun VehicleSummaryRow(vehicle: DriverVehicleUi) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        VehicleIllustration(vehicle.category)
        Column {
            DriverText(vehicle.name, 15, true)
            Spacer(Modifier.height(2.dp))
            DriverText("${vehicle.plate} · ${vehicle.category}", 13, color = DriverStyle.muted)
            vehicle.passengerCapacity?.let { DriverText("Kapacita pre cestujúcich · $it", 13, color = DriverStyle.muted) }
        }
    }
}
