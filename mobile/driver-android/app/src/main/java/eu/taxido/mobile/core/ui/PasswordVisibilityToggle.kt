package eu.taxido.mobile.core.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The icon shows the current state, the description says what a tap does. */
@Composable
fun PasswordVisibilityToggle(visible: Boolean, enabled: Boolean, toggle: () -> Unit) {
    IconButton(onClick = toggle, enabled = enabled, modifier = Modifier.size(48.dp).semantics {
        contentDescription = if (visible) "Skryť heslo" else "Zobraziť heslo"
    }) {
        Crossfade(visible, animationSpec = DriverMotion.state(), label = "passwordVisibility") {
            DriverIcon(if (it) DriverIcons.passwordVisible else DriverIcons.passwordHidden,
                color = if (enabled) DriverStyle.text else DriverStyle.palette.onDisabled)
        }
    }
}
