package eu.taxido.mobile.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.taxido.mobile.core.ui.*

@Composable
fun LocationConsentDialog(onConfirm: (Boolean) -> Unit, onDismiss: () -> Unit, rideAvailable: Boolean = false,
    automaticRideTracking: Boolean = false) {
    var customer by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
            DriverPanel {
                DriverHeading("Poloha počas vašej služby", 22)
                DriverText("Po vedomom prechode ONLINE používame presnú GPS polohu na ponuky jázd, aj keď je aplikácia na pozadí. Android zobrazí notifikáciu aktívnej služby.")
                if (automaticRideTracking) {
                    DriverText("Po potvrdení jazdy sa vaša poloha sprístupní iba pridelenému zákazníkovi počas jeho aktívnej jazdy.")
                } else if (rideAvailable) {
                    DriverText("Voliteľne môžete zdieľať polohu so zákazníkom iba počas jeho priradenej aktívnej jazdy. Po dokončení sa toto zdieľanie skončí; ONLINE služba pokračuje pre ďalšie ponuky.")
                    Row(Modifier.fillMaxWidth().toggleable(customer, role = Role.Checkbox, onValueChange = { customer = it })) {
                        Checkbox(customer, null)
                        DriverText("Zdieľať polohu aj so zákazníkom aktívnej jazdy (voliteľné)", modifier = Modifier.weight(1f))
                    }
                }
                if (automaticRideTracking) {
                    DriverText("Zdieľanie so zákazníkom môžete zastaviť samostatne v nastaveniach alebo v notifikácii. Zastaviť GPS službu ukončí celý zber. Prechod OFFLINE zastaví nové ponuky. Zdieľanie počas aktívnej jazdy môže pokračovať až do jej konca.")
                } else DriverText("Zber ihneď zastavíte voľbou Zastaviť zdieľanie, notifikáciou, prechodom OFFLINE alebo odhlásením. Nastavenie si zapamätáme pre tento účet; samo nikdy nespustí GPS ani nenahrádza povolenie Androidu.")
                DriverButton("Rozumiem, pokračovať ONLINE", { onConfirm(customer) })
                DriverTextButton("Teraz nie", onDismiss)
            }
        }
    }
}
