package eu.taxido.mobile.feature.account

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.vehicle.DriverVehicleScreen

@Composable
fun DriverAccountScreen(ui: DriverUiState, a: DriverActions) {
    Column(Modifier.fillMaxSize().background(DriverStyle.background).verticalScroll(rememberScrollState()).padding(start = 20.dp,end = 20.dp,top = 12.dp,bottom = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 20.dp),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DriverIconButton("back","Späť",a.back)
            DriverHeading(when(ui.page) { DriverPage.PROFILE -> "Môj profil"; DriverPage.VEHICLE -> "Moje vozidlo"; else -> "História jázd" },22,heavy = true)
        }
        when(ui.page) {
            DriverPage.PROFILE -> {
                Row(Modifier.fillMaxWidth().padding(bottom = 28.dp),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (ui.profilePhoto == null) DriverAvatar(ui.name)
                    else Image(ui.profilePhoto.asImageBitmap(), "Profilová fotografia vodiča",
                        Modifier.size(52.dp).clip(androidx.compose.foundation.shape.CircleShape),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    Column(Modifier.weight(1f)) {
                        DriverHeading(if (ui.name == "—") "Meno nie je dostupné" else ui.name,22)
                        ui.driverRating?.let { DriverText(it, 13, color = DriverStyle.muted) }
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DriverIcon(if(ui.approval=="Schválený vodič") "check" else "info",16,Color(0xFFA8D2BA))
                            DriverText(ui.approval,13,color = Color(0xFFA8D2BA))
                        }
                    }
                }
                Column(Modifier.padding(top = 12.dp,bottom = 24.dp)) { DriverText("E-mail",13,color = DriverStyle.muted); Spacer(Modifier.height(4.dp)); DriverText(ui.email,16); Spacer(Modifier.height(12.dp)); HorizontalDivider(color = Color(0xFF30313A)) }
                DriverText("Osobné údaje a doklady spravuje správca.",14,color = DriverStyle.muted)
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(role = Role.Button) { a.navigate(DriverPage.VEHICLE) },verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    VehicleIllustration(ui.vehicle.category,52,34); Column(Modifier.weight(1f)) { DriverText("Moje vozidlo",16,true); DriverText("${ui.vehicle.name} · ${ui.vehicle.plate}",13,color = DriverStyle.muted) }; DriverIcon("chevron")
                }
                HorizontalDivider(color = DriverStyle.border)
                a.settings?.let { DriverTextButton("Poloha a upozornenia",it,Modifier.fillMaxWidth(),DriverStyle.accent) }
                Spacer(Modifier.height(28.dp)); DriverButton("Odhlásiť sa",a.logout,secondary = true)
            }
            DriverPage.VEHICLE -> DriverVehicleScreen(ui)
            else -> DriverEmptyState(eu.taxido.mobile.R.drawable.empty_rides, "História jázd zatiaľ nie je dostupná")
        }
    }
}
