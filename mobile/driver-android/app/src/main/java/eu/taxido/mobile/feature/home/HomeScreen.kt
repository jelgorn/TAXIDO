package eu.taxido.mobile.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.ui.design.*

@Composable
fun HomeScreen(identity: Identity, onLogout: () -> Unit, onRevalidate: () -> Unit, driverContent: @Composable () -> Unit = {}) {
    if (Role.DRIVER in identity.roles) driverContent()
    else DriverSessionPanel("Účet nemá vodičské oprávnenie", "Pre túto aplikáciu potrebujete serverom overenú rolu DRIVER.") {
        TaxidoButton("Overiť prístup", onRevalidate)
        TaxidoButton("Odhlásiť sa", onLogout, variant = TaxidoButtonVariant.SECONDARY)
    }
}

@Composable
fun DriverSessionPanel(title: String, message: String, actions: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
        Text("TAXIDO · DRIVER", style = TaxidoType.sectionHeading)
        TaxidoSurface(Modifier.fillMaxWidth()) {
            Text(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = TaxidoType.stepHeading)
            Text(message)
            actions()
        }
    }
}
