package eu.taxido.customer.core.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R

@Composable
fun TaxidoSheet(content: @Composable ColumnScope.() -> Unit) {
    val radius = TaxidoDimensions.sheetRadius
    Surface(shape = RoundedCornerShape(topStart = radius, topEnd = radius),
        shadowElevation = TaxidoDimensions.sheetElevation) {
        Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md), content = content)
    }
}

@Composable
fun TaxidoDestinationSearch(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalTaxidoColors.current
    Surface(onClick = onClick, modifier = modifier, color = c.surfaceAlt, shape = MaterialTheme.shapes.large) {
        Row(Modifier.fillMaxWidth().padding(TaxidoSpacing.base),
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md),
            verticalAlignment = Alignment.CenterVertically) {
            TaxidoGlyph(R.drawable.ui_search)
            Text(label, style = TaxidoType.sectionHeading)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaxidoVehicleOption(@DrawableRes image: Int, name: String, price: String, selected: Boolean, onSelect: () -> Unit) {
    val c = LocalTaxidoColors.current
    Surface(selected = selected, onClick = onSelect, modifier = Modifier.semantics { role = Role.RadioButton },
        shape = MaterialTheme.shapes.large, color = if (selected) c.selected else c.surface,
        contentColor = c.foreground, border = if (selected) BorderStroke(2.dp, c.primary) else BorderStroke(1.dp, c.divider)) {
        Row(Modifier.fillMaxWidth().padding(TaxidoSpacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            Image(painterResource(image), null, Modifier.width(78.dp).aspectRatio(1.5f), contentScale = ContentScale.Fit)
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(name, Modifier.padding(end = TaxidoSpacing.sm), style = TaxidoType.button)
                Text(price, style = TaxidoType.button)
            }
            RadioButton(selected, onClick = null)
        }
    }
}
