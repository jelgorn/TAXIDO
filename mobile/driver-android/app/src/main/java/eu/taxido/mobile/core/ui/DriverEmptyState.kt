package eu.taxido.mobile.core.ui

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
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.network.Failure

/**
 * A successful read without records; never a failed one, see [DriverErrorState]. One short [message] and one [action] at most.
 * [illustration] is approved product art and keeps its own colours; without one the Duotone [icon] is used.
 */
@Composable
fun DriverEmptyState(title: String, message: String? = null, @DrawableRes icon: Int? = null,
    @DrawableRes illustration: Int? = null, action: @Composable () -> Unit = {}) = CenteredState(title, message, action) {
    if (illustration != null) Image(painterResource(illustration), null, Modifier.size(128.dp))
    else if (icon != null) DriverIcon(icon, 64, DriverStyle.muted)
}

/** Nothing could be loaded. [retry] is null when only a new sign-in helps. */
@Composable
internal fun DriverErrorState(failure: Failure, title: String, message: String, retry: (() -> Unit)?) {
    val offline = failure == Failure.NETWORK
    CenteredState(title, message, { retry?.let { DriverButton("Skúsiť znova", it, secondary = true) } },
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        DriverIcon(if (offline) DriverIcons.offline else DriverIcons.error, 48,
            if (offline) DriverStyle.palette.warning else DriverStyle.palette.scheme.error)
    }
}

@Composable
private fun CenteredState(title: String, message: String?, action: @Composable () -> Unit, modifier: Modifier = Modifier,
    art: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        art()
        Text(title, style = DriverStyle.style(20, true, DriverStyle.text), textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        message?.let { Text(it, style = DriverStyle.style(15, color = DriverStyle.muted), textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 320.dp)) }
        Spacer(Modifier.height(4.dp))
        action()
    }
}
