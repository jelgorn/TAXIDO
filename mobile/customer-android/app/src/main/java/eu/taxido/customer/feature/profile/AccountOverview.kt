package eu.taxido.customer.feature.profile

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.app.CustomerDestination
import eu.taxido.customer.core.ui.design.*

@Composable
fun AccountOverview(state: ProfileState, open: (CustomerDestination) -> Unit, logout: () -> Unit) {
    TaxidoFormLayout("Účet", "") {
        TaxidoSurface(Modifier.fillMaxWidth()) {
            Text(state.profile?.let { "${it.firstName} ${it.lastName}" } ?: "Váš zákaznícky účet", style = TaxidoType.stepHeading)
            Text(if (state.profile != null) "Osobné údaje a jazyk" else "Doplňte alebo načítajte svoj profil", color = LocalTaxidoColors.current.mutedForeground)
        }
        TaxidoMenuRow(R.drawable.ui_user, "Osobné údaje", "Profil a preferovaný jazyk") { open(CustomerDestination.PROFILE) }
        TaxidoMenuRow(R.drawable.ui_bell, "Upozornenia") { open(CustomerDestination.NOTIFICATIONS) }
        TaxidoMenuRow(R.drawable.ui_shield, "Nastavenia a súkromie") { open(CustomerDestination.SETTINGS) }
        TaxidoMenuRow(R.drawable.ui_help, "Pomoc a podpora") { open(CustomerDestination.SUPPORT) }
        TaxidoButton("Odhlásiť sa", logout, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT)
    }
}

@Composable
fun CustomerAccountPage(destination: CustomerDestination, back: () -> Unit, rides: () -> Unit, profile: () -> Unit,
    notificationControls: (@Composable () -> Unit)? = null) {
    val context = LocalContext.current
    val title = when (destination) {
        CustomerDestination.NOTIFICATIONS -> "Upozornenia"
        CustomerDestination.SETTINGS -> "Nastavenia a súkromie"
        else -> "Pomoc a podpora"
    }
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar(title, back)
        TaxidoFormLayout("", "", showBrand = false) {
            when (destination) {
                CustomerDestination.NOTIFICATIONS -> {
                    if (notificationControls != null) notificationControls()
                    else TaxidoIllustratedEmpty(R.drawable.empty_inbox, "Upozornenia zatiaľ nie sú dostupné",
                            "Stav jazdy nájdete v Mojich jazdách.")
                    TaxidoButton("Otvoriť moje jazdy", rides, Modifier.fillMaxWidth())
                    TaxidoMenuRow(R.drawable.ui_bell, "Systémové upozornenia", "Nastavenia Androidu") {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
                CustomerDestination.SETTINGS -> {
                    TaxidoMenuRow(R.drawable.ui_user, "Preferovaný jazyk", "Zmeniť v osobných údajoch", profile)
                    TaxidoMenuRow(R.drawable.ui_target, "Poloha a povolenia", "Spravovať v nastaveniach Androidu") {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")))
                    }
                    Text("Polohu pri plánovaní cesty aplikácia zisťuje až po vašom súhlase. Body trasy môžete vybrať aj bez aktuálnej polohy.", color = LocalTaxidoColors.current.mutedForeground)
                }
                else -> {
                    Faq("Ako objednám jazdu?", "Vyberte cieľ a miesto nástupu, skontrolujte kategóriu a cenu. Objednávku potvrdí služba až po autorizácii karty cez GoPay.")
                    Faq("Čo ak sa preruší pripojenie?", "Otvorte Moje jazdy alebo Overiť objednávku na Domove. Najprv načítajte stav pôvodnej požiadavky, aby nevznikla duplicitná objednávka.")
                    Faq("Ako zruším hľadanie vodiča?", "V detaile hľadanej jazdy zvoľte Zrušiť jazdu. Výsledok potvrdzuje server; po prijatí vodičom nemusí byť zrušenie dostupné.")
                    TaxidoButton("Moje jazdy", rides, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                }
            }
        }
    }
}

@Composable
private fun Faq(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        HorizontalDivider(color = LocalTaxidoColors.current.divider)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(TaxidoSpacing.sm))
        Text(body, color = LocalTaxidoColors.current.mutedForeground)
    }
}
