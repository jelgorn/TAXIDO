package eu.taxido.customer.core.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R

/** Approved wordmark, matched to the active Taxido theme rather than the system setting. */
@Composable
fun TaxidoWordmark(modifier: Modifier = Modifier) {
    val logo = if (LocalTaxidoColors.current.background.luminance() < .5f) R.drawable.taxido_wordmark_dark
        else R.drawable.taxido_wordmark_light
    Image(painterResource(logo), "TAXIDO", modifier)
}

@Composable
fun TaxidoGlyph(@DrawableRes icon: Int, modifier: Modifier = Modifier, description: String? = null) {
    Icon(painterResource(icon), description, modifier.size(24.dp))
}

@Composable
fun TaxidoIconButton(@DrawableRes icon: Int, label: String, action: () -> Unit) {
    IconButton(action, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { TaxidoGlyph(icon, description = label) }
}

@Composable
fun TaxidoTopBar(title: String, back: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Surface(color = LocalTaxidoColors.current.background) {
        Row(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            back?.let { TaxidoIconButton(R.drawable.ui_back, "Späť", it) }
            Text(title, Modifier.weight(1f).padding(vertical = TaxidoSpacing.base).semantics { heading() }, style = TaxidoType.sectionHeading)
            end()
        }
    }
}

@Composable
fun TaxidoMenuRow(@DrawableRes icon: Int, title: String, supporting: String? = null, action: () -> Unit) {
    Surface(onClick = action, color = LocalTaxidoColors.current.surface, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(TaxidoSpacing.base),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            TaxidoGlyph(icon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalTaxidoColors.current.mutedForeground) }
            }
            TaxidoGlyph(R.drawable.ui_chevron)
        }
    }
}

/** Static loading geometry respects disabled system animations and exposes no fake data. */
@Composable
fun TaxidoLoadingSkeleton() {
    Column(Modifier.fillMaxWidth().padding(vertical = TaxidoSpacing.base),
        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
        listOf(1f, .72f, .48f).forEach { width ->
            Surface(Modifier.fillMaxWidth(width).height(16.dp), color = LocalTaxidoColors.current.surfaceRaised,
                shape = MaterialTheme.shapes.small) {}
        }
    }
}
