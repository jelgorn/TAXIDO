package eu.taxido.customer.feature.registration

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.*

/** Six visual cells, one native editable value for paste, selection and TalkBack. */
@Composable
fun VerificationScreen(code: String, enabled: Boolean, change: (String) -> Unit,
    error: String? = null, submit: () -> Unit = {}) {
    val colors = LocalTaxidoColors.current
    var focused by remember { mutableStateOf(false) }
    val label = stringResource(R.string.auth_code)
    val cellHeight = with(LocalDensity.current) { MaterialTheme.typography.headlineSmall.lineHeight.toDp() + TaxidoSpacing.sm * 2 }.coerceAtLeast(56.dp)
    Text(label, style = MaterialTheme.typography.labelLarge, color = colors.foreground)
    BasicTextField(code, change, Modifier.fillMaxWidth().heightIn(min = cellHeight)
        .onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = label; error?.let { error(it) } },
        enabled = enabled, singleLine = true, textStyle = MaterialTheme.typography.headlineSmall,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        decorationBox = { input ->
            Box {
                Row(horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm), modifier = Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                    repeat(6) { index ->
                        Box(Modifier.weight(1f).heightIn(min = cellHeight).border(
                            if (focused && index == code.length.coerceAtMost(5)) 2.dp else 1.dp,
                            if (error != null) colors.danger else if (focused && index == code.length.coerceAtMost(5)) colors.primary else colors.border,
                            MaterialTheme.shapes.small).padding(vertical = TaxidoSpacing.sm), contentAlignment = Alignment.Center) {
                            Text(code.getOrNull(index)?.toString() ?: "", style = MaterialTheme.typography.headlineSmall, color = colors.foreground)
                        }
                    }
                }
                Box(Modifier.matchParentSize().alpha(0f), propagateMinConstraints = true) { input() }
            }
        })
    Text(error ?: stringResource(R.string.auth_code_help), color = if (error != null) colors.danger else colors.mutedForeground,
        style = MaterialTheme.typography.bodySmall)
}
