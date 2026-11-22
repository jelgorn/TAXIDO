package eu.taxido.mobile.feature.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*

@Composable
fun LoginScreen(state: SessionState, onLogin: (String,String) -> Unit,
    modifier: Modifier = Modifier, initialRegistration: Boolean = false) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var registration by remember { mutableStateOf(initialRegistration) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf("") }
    BackHandler(registration) { registration = false; password = ""; confirmation = "" }
    BoxWithConstraints(modifier.fillMaxSize().background(DriverStyle.background)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(start = 20.dp,end = 20.dp,top = 24.dp,bottom = 32.dp),verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                if(registration) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 28.dp),verticalAlignment = Alignment.CenterVertically) { DriverIconButton("back","Späť na prihlásenie",{registration=false;password="";confirmation=""}); DriverText("TAXIDO Driver",15,color = Color(0xFFC9BECF)) }
                    DriverHeading("Registrácia vodiča",22,heavy = true); Spacer(Modifier.height(12.dp)); DriverText("Vytvorte si vodičský účet TAXIDO.",15,color = DriverStyle.muted); Spacer(Modifier.height(24.dp))
                } else {
                    Spacer(Modifier.height(20.dp)); DriverBrand(); Spacer(Modifier.height(56.dp)); DriverText("Vitajte za volantom",12,true,Color(0xFFBDA5C5)); Spacer(Modifier.height(12.dp))
                    DriverHeading("Prihlásenie vodiča",22,heavy = true); Spacer(Modifier.height(12.dp)); DriverText("Prihláste sa do svojho vodičského účtu.",15,color = DriverStyle.muted); Spacer(Modifier.height(32.dp))
                }
                DriverTextField("E-mail",email,{email=it},placeholder = "vas@email.sk",enabled = !state.busy,keyboardType = KeyboardType.Email)
                Spacer(Modifier.height(20.dp))
                DriverTextField("Heslo",password,{password=it;validation=""},placeholder = if(registration) "Vytvorte heslo" else "Zadajte heslo",password = true,visible = visible,onVisible = {visible=!visible},enabled = !state.busy,keyboardType = KeyboardType.Password)
                if(registration) { Spacer(Modifier.height(20.dp)); DriverTextField("Potvrdenie hesla",confirmation,{confirmation=it;validation=""},placeholder = "Zopakujte heslo",password = true,visible = visible,enabled = !state.busy,keyboardType = KeyboardType.Password) }
                if(validation.isNotEmpty()) { Spacer(Modifier.height(20.dp)); DriverText(validation,14,color = Color(0xFFF2B7B1)) }
                state.logoutResult?.let { result ->
                    Spacer(Modifier.height(20.dp))
                    DriverText(when(result) { LogoutResult.CONFIRMED -> "Server potvrdil odhlásenie."; LogoutResult.CREDENTIAL_REJECTED -> "Server prihlasovací údaj už neakceptuje. Lokálna session bola vymazaná."; LogoutResult.LOCAL_ONLY -> "Lokálne prihlásenie bolo vymazané. Serverová revokácia nebola potvrdená." },14,color=DriverStyle.muted)
                }
                state.failure?.let { failure -> Spacer(Modifier.height(20.dp)); DriverText(when(failure) { Failure.UNAUTHORIZED -> "Nesprávny e-mail alebo heslo."; Failure.NETWORK -> "Pripojenie zlyhalo. Skontrolujte sieť a skúste to znova."; Failure.UNAVAILABLE -> "Server je dočasne nedostupný."; Failure.STORAGE -> "Zabezpečené úložisko nie je dostupné. Prihláste sa znova."; Failure.RATE_LIMITED -> "Príliš veľa pokusov. Skúste to neskôr."; else -> "Požiadavku sa nepodarilo bezpečne dokončiť." },14,color = Color(0xFFF2B7B1)) }
                Spacer(Modifier.height(28.dp))
                DriverButton(if(registration) "Zaregistrovať sa" else if(state.busy) "Overujeme účet…" else "Prihlásiť sa",{
                    validation = if(email.trim().let { it.length !in 3..254 || !Regex("[!-~]+@[!-~]+\\.[!-~]+").matches(it) } || password.isBlank() || password.length>128) "Zadajte platný e-mail a heslo." else ""
                    if(validation.isEmpty()&&!state.busy) { val submitted=password;password="";focus.clearFocus();onLogin(email.trim(),submitted) }
                },enabled = !registration && !state.busy,loading = state.busy)
                if(!registration && state.status != SessionStatus.SESSION_EXPIRED) { Spacer(Modifier.height(12.dp)); DriverTextButton("Zaregistrovať sa",{registration=true;password=""},Modifier.fillMaxWidth(),Color(0xFFD7C0DF)) }
                if(registration) { Spacer(Modifier.height(36.dp)); DriverText("Registráciu vodiča zatiaľ zabezpečuje správca. Prijímanie jázd vyžaduje schválenie účtu.",14,color = DriverStyle.muted,height = 1.5f) }
            }
            if(!registration) Box(Modifier.fillMaxWidth().padding(top = 40.dp),contentAlignment = Alignment.Center) { DriverText("Pre schválených vodičov TAXIDO.",13,color = DriverStyle.muted) }
        }
    }
}

@Composable
fun RegistrationResultScreen(back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(DriverStyle.background).padding(start=20.dp,end=20.dp,top=24.dp,bottom=24.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) { DriverIconButton("back","Späť na prihlásenie",back); DriverText("TAXIDO Driver",15,color=Color(0xFFC9BECF)) }
        Spacer(Modifier.height(28.dp))
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
            Column(Modifier.fillMaxWidth().padding(top=48.dp,bottom=24.dp)) {
                Box(Modifier.size(48.dp).background(Color(0xFF352C3B),androidx.compose.foundation.shape.CircleShape),contentAlignment=Alignment.Center) { DriverIcon("check",28,Color(0xFFD7C0DF)) }
                Spacer(Modifier.height(20.dp)); DriverHeading("Účet čaká na schválenie",24,heavy=true)
                Spacer(Modifier.height(12.dp)); DriverText("Po schválení účtu budete môcť prijímať jazdy.",16,color=DriverStyle.muted,height=1.5f)
                Spacer(Modifier.height(28.dp)); DriverButton("Späť na prihlásenie",back)
            }
        }
    }
}
