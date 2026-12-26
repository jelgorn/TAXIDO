package eu.taxido.mobile.feature.session

import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.feature.session.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.*
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.CircularProgressIndicator

/** Existing security gates have no full reference screen; reuse its session-recovery composition. */
@Composable
fun SessionStatusScreen(title: String, message: String, primary: String? = null, onPrimary: () -> Unit = {},
    secondary: String? = null, onSecondary: () -> Unit = {}, loading: Boolean = false,
    primaryLoading: Boolean = false, brand: Boolean = true) {
    BoxWithConstraints(Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding()) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min=maxHeight).padding(24.dp),verticalArrangement=Arrangement.SpaceBetween) {
        // The brand belongs to a fresh start; a check of a session already open must not look like one.
        if (brand) DriverBrand() else Spacer(Modifier)
        Column(Modifier.padding(top=24.dp)) {
            if(loading) { Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) { CircularProgressIndicator(Modifier.size(20.dp),color=DriverStyle.accent,strokeWidth=2.dp); DriverText(title,16) } }
            else { DriverHeading(title,heavy=true); Spacer(Modifier.height(12.dp)); DriverText(message,15,color=DriverStyle.muted) }
            if(primary!=null) { Spacer(Modifier.height(24.dp)); DriverButton(primary,onPrimary,loading=primaryLoading) }
            if(secondary!=null) { Spacer(Modifier.height(12.dp)); DriverButton(secondary,onSecondary,secondary=true) }
            if(!loading) { Spacer(Modifier.height(24.dp)); SupportContact() }
        }
    }
    }
}

@Composable
fun DriverAccessGate(identity: Identity, onLogout: () -> Unit, onRevalidate: () -> Unit,
    registration: (@Composable () -> Unit)? = null, driverContent: @Composable () -> Unit = {}) {
    if (Role.DRIVER in identity.roles) driverContent()
    else if (registration != null) registration()
    else eu.taxido.mobile.feature.session.SessionStatusScreen("Účet nemá vodičské oprávnenie", "Prístup pre tento účet overte znova.",
        "Overiť prístup", onRevalidate, "Odhlásiť sa", onLogout)
}

enum class DriverSessionPresentation { BOOTSTRAPPING, LOGIN, AUTHENTICATED, ROLE_DENIED, REFRESHING,
    SESSION_EXPIRED, LOGGING_OUT, LOGOUT_UNCONFIRMED }

fun SessionState.driverPresentation(): DriverSessionPresentation = when (status) {
    SessionStatus.BOOTSTRAPPING -> DriverSessionPresentation.BOOTSTRAPPING
    SessionStatus.ANONYMOUS -> DriverSessionPresentation.LOGIN
    SessionStatus.AUTHENTICATED -> if (identity?.roles?.contains(Role.DRIVER) == true)
        DriverSessionPresentation.AUTHENTICATED else DriverSessionPresentation.ROLE_DENIED
    SessionStatus.REFRESHING -> DriverSessionPresentation.REFRESHING
    SessionStatus.SESSION_EXPIRED -> DriverSessionPresentation.SESSION_EXPIRED
    SessionStatus.LOGGING_OUT -> DriverSessionPresentation.LOGGING_OUT
    SessionStatus.LOGOUT_UNCONFIRMED -> DriverSessionPresentation.LOGOUT_UNCONFIRMED
}
