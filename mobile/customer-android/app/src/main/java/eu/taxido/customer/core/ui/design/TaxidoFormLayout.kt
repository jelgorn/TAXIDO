package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

/** The shell owns safeDrawing/IME insets. Every form action participates in this scroll. */
@Composable
fun TaxidoFormLayout(title: String, supporting: String, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
            Text("TAXIDO", style = MaterialTheme.typography.titleMedium, color = c.primary)
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                Text(title, style = TaxidoType.stepHeading, color = c.foreground, modifier = Modifier.semantics { heading(); paneTitle = title })
                Text(supporting, color = c.mutedForeground)
            }
            content()
        }
    }
}

enum class TaxidoFeedbackTone { INFO, SUCCESS, WARNING, ERROR }

@Composable
fun TaxidoFormFeedback(message: String, tone: TaxidoFeedbackTone = TaxidoFeedbackTone.INFO) {
    val c = LocalTaxidoColors.current
    val (background, foreground) = when (tone) {
        TaxidoFeedbackTone.INFO -> c.surfaceAlt to c.foreground
        TaxidoFeedbackTone.SUCCESS -> c.successBackground to c.success
        TaxidoFeedbackTone.WARNING -> c.warningBackground to c.warning
        TaxidoFeedbackTone.ERROR -> c.dangerBackground to c.danger
    }
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.small) {
        Text(message, Modifier.fillMaxWidth().padding(TaxidoSpacing.base).semantics { liveRegion = LiveRegionMode.Polite })
    }
}
