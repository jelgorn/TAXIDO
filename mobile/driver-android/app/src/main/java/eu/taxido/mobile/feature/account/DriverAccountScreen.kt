package eu.taxido.mobile.feature.account

import androidx.compose.foundation.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.registration.*
import eu.taxido.mobile.feature.vehicle.DriverVehicleScreen

/** The account's own registration data; empty until it is read. Without [edit] the page is read-only. */
data class AccountUi(val registration: Registration? = null, val vehiclePhoto: android.graphics.Bitmap? = null,
    val edit: ((RegistrationStep) -> Unit)? = null, val changePassword: (() -> Unit)? = null,
    val passwordNotice: String? = null, val openWeb: ((String) -> Unit)? = null)

@Composable
private fun AccountSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DriverHeading(title, 18, bold = true)
        content()
        HorizontalDivider(color = DriverStyle.border)
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun AccountValue(label: String, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }) {
        DriverText(label, 13, color = DriverStyle.muted)
        DriverText(value, 16)
    }
}

/** [bottomPadding] is the height covered by the floating navigation. [refresh] is null while a refresh is not safe. */
@Composable
fun DriverAccountScreen(ui: DriverUiState, a: DriverActions, bottomPadding: Dp = 0.dp, loading: Boolean = false,
    refreshing: Boolean = false, refresh: (() -> Unit)? = null, account: AccountUi = AccountUi()) = DriverRefreshBox(refreshing, { refresh?.invoke() },
    Modifier.fillMaxSize().background(DriverStyle.background), enabled = refresh != null) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp,end = 20.dp,top = 12.dp,bottom = 20.dp + bottomPadding)) {
        when (ui.page) {
            DriverPage.PROFILE -> DriverSectionHeader("Môj účet") {
                refresh?.let { DriverRefreshAction("Obnoviť údaje", it, !refreshing) }
            }
            DriverPage.VEHICLE -> DriverSectionHeader("Moje vozidlo", a.back)
            else -> DriverSectionHeader("História jázd")
        }
        Spacer(Modifier.height(16.dp))
        if (ui.feedback in setOf("connection", "server")) {
            DriverFeedback(ui.feedback, ui.feedbackMessage)
            refresh?.let { DriverTextButton("Skúsiť znova", it, enabled = !refreshing) }
            Spacer(Modifier.height(12.dp))
        }
        // Without a verified read "no vehicle" would be a guess.
        val vehicleKnown = ui.vehicle.name != "—" || ui.availabilityVerified
        when(ui.page) {
            DriverPage.PROFILE -> {
                if (loading) DriverSkeleton(label = "Načítavame profil…") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        DriverSkeletonBlock(Modifier.size(72.dp), 36.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            DriverSkeletonLine(22, .6f)
                            DriverSkeletonLine(13, .35f)
                            DriverSkeletonLine(13, .5f)
                        }
                    }
                } else Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (ui.profilePhoto == null) DriverAvatar(ui.name, 72)
                    else Image(ui.profilePhoto.asImageBitmap(), "Profilová fotografia vodiča",
                        Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    Column(Modifier.weight(1f)) {
                        DriverHeading(if (ui.name == "—") "Meno nie je dostupné" else ui.name,22)
                        ui.driverRating?.let { DriverText(it, 13, color = DriverStyle.muted) }
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val approved = ui.approval == "Schválený vodič"
                            val statusColor = if (approved) DriverStyle.palette.success else DriverStyle.palette.warning
                            DriverIcon(if (approved) DriverIcons.confirmed else DriverIcons.info, 16, statusColor)
                            DriverText(ui.approval, 13, color = statusColor)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                val registration = account.registration
                AccountSection("Osobné údaje") {
                    AccountValue("Meno a priezvisko", registration?.let { "${it.firstName} ${it.lastName}".trim() }
                        ?.ifEmpty { null } ?: ui.name)
                    AccountValue("E-mail", ui.email)
                    AccountValue("Telefónne číslo", registration?.phone?.ifEmpty { null } ?: "—")
                    account.edit?.let { edit ->
                        DriverTextButton("Upraviť osobné údaje", { edit(RegistrationStep.PERSONAL) }, color = DriverStyle.accent)
                        DriverTextButton("Zmeniť profilovú fotografiu", { edit(RegistrationStep.PHOTO) }, color = DriverStyle.accent)
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(role = Role.Button) { a.navigate(DriverPage.VEHICLE) },verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    VehicleIllustration(ui.vehicle.category, 52, 34)
                    Column(Modifier.weight(1f)) {
                        DriverText("Moje vozidlo", 16, true)
                        if (ui.vehicle.name != "—") DriverText("${ui.vehicle.name} · ${ui.vehicle.plate}", 13, color = DriverStyle.muted)
                        DriverText(if (vehicleKnown) ui.vehicle.approvalLabel else "Údaje vozidla sa overujú", 13, color = DriverStyle.muted)
                    }
                    DriverIcon(DriverIcons.open)
                }
                account.vehiclePhoto?.let {
                    Image(it.asImageBitmap(), "Fotografia vozidla", Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                }
                registration?.vehicle?.let {
                    AccountValue("Značka a model", "${it.brand} ${it.model}")
                    AccountValue("EČV", it.plate)
                    AccountValue("Farba", it.color)
                    AccountValue("Rok výroby", it.year)
                    AccountValue("Počet miest pre cestujúcich", it.seats)
                }
                // Only an assigned vehicle has a category; the server decides it.
                if (ui.vehicle.name != "—") AccountValue("Kategória TAXIDO", ui.vehicle.category)
                account.edit?.let { edit ->
                    DriverTextButton("Upraviť vozidlo", { edit(RegistrationStep.VEHICLE) }, color = DriverStyle.accent)
                }
                HorizontalDivider(color = DriverStyle.border)
                Spacer(Modifier.height(16.dp))
                AccountSection("Moje dokumenty") {
                    AccountValue("Vodičský preukaz", when {
                        registration == null -> "—"
                        registration.done(RegistrationStep.LICENCE) -> "Nahratý"
                        else -> "Nenahratý"
                    })
                    account.edit?.let { edit ->
                        DriverTextButton("Aktualizovať vodičský preukaz", { edit(RegistrationStep.LICENCE) }, color = DriverStyle.accent)
                    }
                }
                AccountSection("Zabezpečenie") {
                    account.changePassword?.let { DriverTextButton("Zmeniť heslo", it) }
                    account.passwordNotice?.let { DriverText(it, 14, color = DriverStyle.muted) }
                    a.settings?.let { DriverTextButton("Poloha a upozornenia", it) }
                    a.permissions?.let { DriverTextButton("Oprávnenia aplikácie v Androide", it) }
                }
                AccountSection("Ostatné") {
                    DriverTextButton("Pomoc a podpora", { a.navigate(DriverPage.HELP) })
                    account.openWeb?.let { open ->
                        DriverTextButton("Podmienky používania", { open(TERMS_PATH) })
                        DriverTextButton("Ochrana osobných údajov", { open(PRIVACY_PATH) })
                    }
                }
                DriverText("Vzhľad", 16, true)
                DriverText(if (isSystemInDarkTheme()) "Tmavý · podľa systému" else "Svetlý · podľa systému",
                    14, color = DriverStyle.muted)
                Spacer(Modifier.height(24.dp))
                DriverButton("Odhlásiť sa", a.logout, secondary = true, enabled = a.canLogout)
            }
            DriverPage.VEHICLE -> if (vehicleKnown) DriverVehicleScreen(ui) else if (loading) VehicleSkeleton()
            else -> Unit
        }
    }
}

/** Same card as the selected vehicle. */
@Composable
private fun VehicleSkeleton() = DriverSkeleton(label = "Načítavame vozidlo…") {
    DriverSkeletonLine(14, .4f)
    DriverSkeletonBlock(Modifier.fillMaxWidth().height(150.dp), 12.dp)
}

@Composable
internal fun DriverHelpScreen(back: () -> Unit, bottomPadding: Dp = 0.dp) {
    Column(Modifier.fillMaxSize().background(DriverStyle.background).verticalScroll(rememberScrollState())
        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp + bottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        DriverSectionHeader("Pomoc", back)
        DriverPanel {
            DriverHeading("Profil a vozidlo", 18, bold = true)
            DriverText("Osobné údaje, doklady a svoje vozidlo upravíte v časti Môj účet. Vozidlo na jazdy priraďuje správca.", 15)
        }
        DriverPanel {
            DriverHeading("Kontakt pri jazde", 18, bold = true)
            DriverText("Zákazníkovi môžete zavolať z obrazovky pridelenej jazdy, keď je kontakt dostupný.", 15)
        }
        DriverPanel {
            DriverHeading("Podpora", 18, bold = true)
            DriverText("Podporu riešime iba e-mailom.", 15)
            SupportContact()
        }
    }
}
