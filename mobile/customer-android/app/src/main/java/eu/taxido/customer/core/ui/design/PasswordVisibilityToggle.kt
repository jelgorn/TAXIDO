package eu.taxido.customer.core.ui.design

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The icon shows the action. Compose's motion duration scale also handles disabled system animations. */
@Composable
fun PasswordVisibilityToggle(visible: Boolean, enabled: Boolean, toggle: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    IconButton(onClick = toggle, enabled = enabled, interactionSource = interactions, modifier = Modifier.size(48.dp)
        .taxidoFocusRing(interactions, CircleShape).taxidoPressScale(interactions).semantics {
        contentDescription = if (visible) "Skryť heslo" else "Zobraziť heslo"
    }) {
        Crossfade(visible, animationSpec = TaxidoMotionTokens.standardTween(), label = "passwordVisibility") {
            TaxidoGlyph(if (it) TaxidoIcons.HidePassword else TaxidoIcons.ShowPassword)
        }
    }
}
