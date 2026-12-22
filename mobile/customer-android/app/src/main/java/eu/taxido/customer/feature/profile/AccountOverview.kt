package eu.taxido.customer.feature.profile

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.app.CustomerDestination
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.message

@Composable
fun AccountOverview(state: ProfileState, open: (CustomerDestination) -> Unit, logout: () -> Unit,
    history: () -> Unit = { open(CustomerDestination.BOOKING_HISTORY) }, refresh: () -> Unit = {}) {
    TaxidoFormLayout("Účet", "", showBrand = false, refreshing = state.refreshing, refreshEnabled = !state.busy, refresh = refresh) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            Box(Modifier.size(54.dp).background(LocalTaxidoColors.current.surfaceAlt, CircleShape), contentAlignment = Alignment.Center) {
                TaxidoGlyph(R.drawable.ui_user)
            }
            if (state.presentation() == ProfilePresentation.LOADING) TaxidoLoadingSkeleton(Modifier.weight(1f), "Načítavame údaje účtu") {
                TaxidoSkeletonBlock(Modifier.fillMaxWidth(.7f).height(24.dp))
            } else Text(state.profile?.let { "${it.firstName} ${it.lastName}" } ?: "Váš zákaznícky účet",
                Modifier.weight(1f), style = TaxidoType.sectionHeading)
        }
        // The menu stays usable; only the name depends on this read.
        TaxidoFormFeedback(state.failure?.message(), TaxidoFeedbackTone.ERROR)
        if (state.failure != null) TaxidoButton("Skúsiť znova", refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY,
            enabled = !state.busy && !state.refreshing)
        TaxidoMenuRow(R.drawable.ui_user, "Osobné údaje", "Profil a preferovaný jazyk") { open(CustomerDestination.PROFILE) }
        TaxidoMenuRow(R.drawable.ui_rides, "Platby za jazdy", "Stav platby v detaile jazdy", history)
        TaxidoMenuRow(R.drawable.ui_bell, "Upozornenia") { open(CustomerDestination.NOTIFICATIONS) }
        TaxidoMenuRow(R.drawable.ui_shield, "Nastavenia a súkromie") { open(CustomerDestination.SETTINGS) }
        TaxidoMenuRow(R.drawable.ui_help, "Pomoc a podpora") { open(CustomerDestination.SUPPORT) }
        TextButton(logout, Modifier.fillMaxWidth().heightIn(min = TaxidoDimensions.touchMin)) {
            Icon(painterResource(R.drawable.ui_logout), null, Modifier.size(22.dp))
            Spacer(Modifier.width(TaxidoSpacing.sm))
            Text("Odhlásiť sa", style = TaxidoType.button)
        }
    }
}

@Composable
fun CustomerAccountPage(destination: CustomerDestination, back: () -> Unit, profile: () -> Unit,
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
