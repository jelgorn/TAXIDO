package eu.taxido.customer.app

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import eu.taxido.customer.core.ui.LocalContentShown

/**
 * One owner's screens. They stay composed while that owner's session is checked or the app is away, but nobody can
 * reach them: not drawn, not on screen, not touchable, not focusable and absent from the semantics tree. Their lifecycle is capped,
 * so the map pauses, back handlers switch off and screens stop reading, as if they had left the screen.
 *
 * [verified] is the server-checked permission of the current session; [away] is the activity outside the foreground.
 */
@Composable
internal fun ProtectedContent(verified: Boolean, away: Boolean, content: @Composable () -> Unit) {
    val covered = !verified || away
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(covered) {
        if (covered) {
            keyboard?.hide()
            focus.clearFocus(force = true)
        }
    }
    val lifecycle = rememberLifecycleOwner(when {
        !verified -> Lifecycle.State.CREATED
        away -> Lifecycle.State.STARTED
        else -> Lifecycle.State.RESUMED
    })
    Box(Modifier.fillMaxSize()
        .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)
        .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
        .focusGroup()
        // A gesture that was already down when the cover arrived ends here as well.
        .pointerInput(covered) {
            if (covered) awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
        .drawWithContent { if (!covered) drawContent() }
        // Hosted views (the map) answer the view system, hover and assistive hit tests by their own position,
        // so covered content is also placed beside the window. It is measured as before and stays attached.
        .layout { measurable, constraints ->
            val screens = measurable.measure(constraints)
            layout(screens.width, screens.height) { screens.place(if (covered) screens.width * 2 else 0, 0) }
        }) {
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycle, LocalContentShown provides !covered, content = content)
    }
}
