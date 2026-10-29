package eu.taxido.mobile

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsActions

/** A pinned offer action has no scrolling ancestor. Offscreen content still must scroll into view. */
fun SemanticsNodeInteraction.reveal(): SemanticsNodeInteraction {
    if (generateSequence(fetchSemanticsNode().parent) { it.parent }.any { SemanticsActions.ScrollBy in it.config })
        performScrollTo()
    return assertIsDisplayed()
}
