package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun TaxidoSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalTaxidoColors.current
    Surface(modifier, color = c.surface, contentColor = c.foreground,
        shape = RoundedCornerShape(TaxidoDimensions.cardRadius)) {
        Column(Modifier.padding(TaxidoSpacing.base), content = content)
    }
}
