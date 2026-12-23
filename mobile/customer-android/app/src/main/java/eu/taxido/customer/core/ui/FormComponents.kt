package eu.taxido.customer.core.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged

/** Runs [action] when focus leaves the field, so validation waits until the user has finished typing. */
@Composable
fun Modifier.onBlur(action: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged {
        if (focused && !it.hasFocus) action()
        focused = it.hasFocus
    }
}
