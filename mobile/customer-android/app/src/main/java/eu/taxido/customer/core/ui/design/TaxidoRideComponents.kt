package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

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
            TaxidoGlyph(TaxidoIcons.Search)
            Text(label, style = TaxidoType.sectionHeading)
        }
    }
}
