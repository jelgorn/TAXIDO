package eu.taxido.mobile.feature.profile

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
fun DriverProfileFields() {
    val values = remember { mutableStateMapOf<String,String>() }
    val docs = listOf("licence" to "Vodičský preukaz","taxi" to "Preukaz vodiča taxislužby","health" to "Zdravotná spôsobilosť","psycho" to "Psychická spôsobilosť")
    DriverHeading("Osobné údaje",18); Spacer(Modifier.height(8.dp)); DriverText("Doplňte údaje podľa dokladov.",14,color = DriverStyle.muted,height = 1.5f); Spacer(Modifier.height(20.dp))
    for(label in listOf("Telefón","Dátum narodenia","Ulica a číslo")) {
        DriverTextField(label,values[label].orEmpty(),{values[label]=it},placeholder = if(label=="Telefón") "+421" else "",profile = true,keyboardType = if(label=="Telefón") KeyboardType.Phone else KeyboardType.Text); Spacer(Modifier.height(16.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { DriverTextField("Mesto",values["Mesto"].orEmpty(),{values["Mesto"]=it},Modifier.weight(2f),profile = true); DriverTextField("PSČ",values["PSČ"].orEmpty(),{values["PSČ"]=it},Modifier.weight(1f),profile = true) }
    Spacer(Modifier.height(44.dp)); DriverHeading("Doklady vodiča",18); Spacer(Modifier.height(8.dp)); DriverText("Vyberte čitateľnú fotografiu alebo PDF. Doklady následne posúdi správca.",14,color = DriverStyle.muted,height = 1.5f); Spacer(Modifier.height(20.dp))
    for((id,title) in docs) {
        var open by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().heightIn(min = 84.dp).semantics { stateDescription = if(open) "Rozbalené" else "Zbalené" }.clickable(role = Role.Button) { open = !open }.padding(vertical = 16.dp),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).border(1.dp,Color(0xFF45404B),RoundedCornerShape(9.dp)),contentAlignment = Alignment.Center) { DriverIcon(if(id=="licence") "car" else if(id=="taxi") "user" else "check",20,Color(0xFFCDB9D6)) }
            Column(Modifier.weight(1f)) { DriverText(title,15,true); Spacer(Modifier.height(4.dp)); DriverText("Doplniť doklad",13,color = Color(0xFFB8ABC1)) }
            val rotation by androidx.compose.animation.core.animateFloatAsState(if(open) 90f else 0f, androidx.compose.animation.core.tween(150),label="document-chevron")
            Box(Modifier.rotate(rotation)) { DriverIcon("chevron",18) }
        }
        if(open) {
            DriverText(when(id) { "licence" -> "Skupina B · predná a zadná strana"; "taxi" -> "Preukaz vydaný dopravným správnym orgánom"; "health" -> "Platný doklad o zdravotnej spôsobilosti"; else -> "Platný doklad o psychickej spôsobilosti" },14,color = DriverStyle.muted)
            if(id in listOf("licence","taxi")) { Spacer(Modifier.height(16.dp)); DriverTextField("Číslo dokladu",values[id].orEmpty(),{values[id]=it},profile = true) }
            Spacer(Modifier.height(16.dp)); DriverTextField("Platnosť do",values[id+"date"].orEmpty(),{values[id+"date"]=it},profile = true)
            Spacer(Modifier.height(16.dp)); DriverButton("Vybrať doklad",{},secondary = true,enabled = false); DriverText("JPG, PNG alebo PDF · max. 10 MB",13,color = DriverStyle.muted); Spacer(Modifier.height(20.dp))
        }
        HorizontalDivider(color = Color(0xFF363740))
    }
    Row(Modifier.padding(vertical = 24.dp),horizontalArrangement = Arrangement.spacedBy(10.dp)) { DriverIcon("info",20,Color(0xFFB9B0C0)); DriverText("Bezúhonnosť a oprávnenie jazdiť overí správca pri schválení. Pridaním dokladu sa účet automaticky neschváli.",13,color = Color(0xFFB9B0C0),height = 1.5f) }
    DriverButton("Uložiť údaje",{},enabled = false)
    Spacer(Modifier.height(12.dp)); DriverText("Ukladanie údajov a dokladov zatiaľ nie je dostupné. Obráťte sa na správcu.",14,color=DriverStyle.muted)
    Spacer(Modifier.height(28.dp))
}
