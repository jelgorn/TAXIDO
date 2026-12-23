package eu.taxido.customer.core.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Approved product artwork (assets/licenses/customer-ui-assets.json): shown unchanged, never tinted, always decorative. */
@Composable
fun TaxidoIllustration(@DrawableRes image: Int, modifier: Modifier = Modifier, size: Dp = 128.dp) =
    Image(painterResource(image), null, modifier.size(size))

/**
 * The only empty, blocking-error and offline presentation: one mark, a short title, at most one sentence and one action.
 * [illustration] replaces the Duotone [icon] where approved artwork exists. The host keeps the state inside its own scroll.
 */
@Composable
fun TaxidoEmptyState(title: String, message: String? = null, @DrawableRes icon: Int = TaxidoIcons.LoadFailed,
    @DrawableRes illustration: Int? = null, illustrationSize: Dp = 128.dp, action: (@Composable () -> Unit)? = null) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = TaxidoSpacing.lg), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
        if (illustration != null) TaxidoIllustration(illustration, size = illustrationSize) else TaxidoGlyph(icon, size = 64.dp)
        Text(title, style = TaxidoType.sectionHeading, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { heading(); liveRegion = LiveRegionMode.Polite })
        message?.let { Text(it, color = c.mutedForeground, style = TaxidoType.body, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth()) }
        action?.let { Box(Modifier.widthIn(max = 320.dp).fillMaxWidth()) { it() } }
    }
}
