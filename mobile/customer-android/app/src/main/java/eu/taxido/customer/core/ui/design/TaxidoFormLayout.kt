package eu.taxido.customer.core.ui.design

import androidx.compose.animation.*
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

/** The shell owns safeDrawing/IME insets. Every form action participates in this scroll. Pull-to-refresh is opt-in through [refresh]. */
@Composable
fun TaxidoFormLayout(title: String, supporting: String, showBrand: Boolean = true, entry: Boolean = false,
    refreshing: Boolean = false, refreshEnabled: Boolean = true, refresh: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    if (refresh == null) FormPage(title, supporting, showBrand, entry, content)
    else TaxidoPullToRefresh(refreshing, refresh, enabled = refreshEnabled) { FormPage(title, supporting, showBrand, entry, content) }
}

@Composable
private fun FormPage(title: String, supporting: String, showBrand: Boolean, entry: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (entry) TaxidoSpacing.gutter else TaxidoSpacing.lg, vertical = TaxidoSpacing.lg), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
            if (entry) TaxidoWordmark(Modifier.padding(vertical = TaxidoSpacing.base).width(128.dp)) else if (showBrand) Text("TAXIDO", style = TaxidoType.price, color = c.foreground)
            if (title.isNotBlank() || supporting.isNotBlank()) Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                if (title.isNotBlank()) Text(title, style = if (entry) TaxidoType.pageHeading else TaxidoType.stepHeading, color = c.foreground, modifier = Modifier.semantics { heading(); paneTitle = title })
                if (supporting.isNotBlank()) Text(supporting, color = c.mutedForeground, style = MaterialTheme.typography.bodyMedium)
            }
            content()
        }
    }
}

enum class TaxidoFeedbackTone { INFO, SUCCESS, WARNING, ERROR }

/**
 * The only inline status and error message. Keep it composed and pass null when there is nothing to say: it then
 * appears and leaves smoothly, holding its last text and tone while it closes.
 */
@Composable
fun TaxidoFormFeedback(message: String?, tone: TaxidoFeedbackTone = TaxidoFeedbackTone.INFO) {
    var shown by remember { mutableStateOf(message?.let { it to tone }) }
    if (message != null) shown = message to tone
    AnimatedVisibility(message != null,
        enter = expandVertically(TaxidoMotionTokens.standardTween()) + fadeIn(TaxidoMotionTokens.standardTween()),
        exit = shrinkVertically(TaxidoMotionTokens.standardTween()) + fadeOut(TaxidoMotionTokens.standardTween()),
        label = "feedback") {
        shown?.let { (text, lastTone) -> FeedbackPanel(text, lastTone) }
    }
}

@Composable
private fun FeedbackPanel(message: String, tone: TaxidoFeedbackTone) {
    val c = LocalTaxidoColors.current
    val (background, foreground) = when (tone) {
        TaxidoFeedbackTone.INFO -> c.surfaceAlt to c.foreground
        TaxidoFeedbackTone.SUCCESS -> c.successBackground to c.success
        TaxidoFeedbackTone.WARNING -> c.warningBackground to c.warning
        TaxidoFeedbackTone.ERROR -> c.dangerBackground to c.danger
    }
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.small) {
        Row(Modifier.fillMaxWidth().padding(TaxidoSpacing.md), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            // The shape names the tone without relying on colour.
            TaxidoGlyph(when (tone) {
                TaxidoFeedbackTone.INFO -> TaxidoIcons.Info
                TaxidoFeedbackTone.SUCCESS -> TaxidoIcons.Success
                TaxidoFeedbackTone.WARNING -> TaxidoIcons.Warning
                TaxidoFeedbackTone.ERROR -> TaxidoIcons.Error
            }, size = 20.dp)
            Text(message, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
