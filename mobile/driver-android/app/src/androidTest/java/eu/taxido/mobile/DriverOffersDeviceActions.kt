package eu.taxido.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.semantics.SemanticsActions

/** A pinned offer action has no scrolling ancestor. Offscreen content still must scroll into view. */
fun SemanticsNodeInteraction.reveal(): SemanticsNodeInteraction {
    if (generateSequence(fetchSemanticsNode().parent) { it.parent }.any { SemanticsActions.ScrollBy in it.config })
        performScrollTo()
    return assertIsDisplayed()
}

fun ComposeTestRule.openDriverOffersMenu() {
    val offers = hasText("Ponuky jázd") and hasClickAction() and isEnabled()
    waitUntil(30_000) { onAllNodes(offers).fetchSemanticsNodes().isNotEmpty() }
    onNode(offers).reveal().performClick()
}
