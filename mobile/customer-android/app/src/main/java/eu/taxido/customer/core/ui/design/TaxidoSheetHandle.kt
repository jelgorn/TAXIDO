package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Visual grabber; TalkBack still reads and activates the action by its name. */
@Composable
fun TaxidoSheetHandle(label: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(TaxidoDimensions.touchMin).clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp, 4.dp).background(LocalTaxidoColors.current.border, RoundedCornerShape(2.dp)))
    }
}
