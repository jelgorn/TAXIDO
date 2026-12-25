package eu.taxido.mobile.feature.registration

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*

/** One step: heading, scrolling form and one dominant action that stays above the keyboard. */
@Composable
internal fun StepScreen(title: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier,
    back: (() -> Unit)? = null, step: Int? = null, loading: Boolean = false, enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding().testTag("registration-step")) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            back?.let { DriverIconButton(DriverIcons.back, "Späť", it) }
            step?.let {
                val progress by animateFloatAsState(it / 4f, DriverMotion.state(), label = "registrationProgress")
                Column(Modifier.semantics(mergeDescendants = true) { }) {
                    DriverText("Krok $it zo 4", 13, color = DriverStyle.muted)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = DriverStyle.accent,
                        trackColor = DriverStyle.border, drawStopIndicator = {})
                }
            }
            DriverHeading(title, 22, heavy = true)
            content()
        }
        Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            DriverButton(action, onAction, enabled = enabled, loading = loading)
        }
    }
}

@Composable
internal fun Field(label: String, value: String, onValue: (String) -> Unit, error: String? = null,
    keyboard: KeyboardType = KeyboardType.Text, last: Boolean = false, password: Boolean = false,
    enabled: Boolean = true, modifier: Modifier = Modifier) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    DriverTextField(label, value, onValue, modifier, password = password, enabled = enabled, keyboardType = keyboard,
        imeAction = if (last) ImeAction.Done else ImeAction.Next,
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next) },
            onDone = { focus.clearFocus() }),
        error = error, showError = true)
}

@Composable
internal fun PhoneFields(prefix: String, number: String, onPrefix: (String) -> Unit, onNumber: (String) -> Unit,
    error: String?, enabled: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Field("Predvoľba", prefix, onPrefix, keyboard = KeyboardType.Phone, enabled = enabled, modifier = Modifier.weight(1f))
        Field("Telefónne číslo", number, onNumber, error = error, keyboard = KeyboardType.Phone, enabled = enabled,
            modifier = Modifier.weight(2f))
    }
}

@Composable
internal fun TermsAcceptance(accepted: Boolean, onChange: (Boolean) -> Unit, error: String?, open: (String) -> Unit,
    enabled: Boolean = true) {
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(accepted, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Checkbox(accepted, null, enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = TaxidoYellow, checkmarkColor = TaxidoBlack))
            DriverText("Prijímam podmienky používania.", 15)
        }
        error?.let { DriverText(it, 13, color = DriverStyle.palette.scheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        DriverTextButton("Podmienky používania", { open(TERMS_PATH) }, color = DriverStyle.accent, size = 14)
        DriverTextButton("Ochrana osobných údajov", { open(PRIVACY_PATH) }, color = DriverStyle.accent, size = 14)
    }
}

const val TERMS_PATH = "pravne"
const val PRIVACY_PATH = "pravne/sukromie"

/** Opens an existing page of the web application in the browser. */
@Composable
fun rememberWebPage(): (String) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    return { path ->
        val base = eu.taxido.mobile.BuildConfig.WEB_BASE_URL.ifEmpty { eu.taxido.mobile.BuildConfig.API_BASE_URL }
        try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(base.trimEnd('/') + "/" + path)))
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(context, "Na zariadení nie je prehliadač.", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
