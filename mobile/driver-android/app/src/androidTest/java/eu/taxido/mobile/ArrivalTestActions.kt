package eu.taxido.mobile

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

private val arrivalSlider = hasTestTag("arrival-confirmation")

internal fun ComposeTestRule.confirmArrival() {
    waitUntil(30_000) { onAllNodes(arrivalSlider and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    onNode(arrivalSlider).performTouchInput { swipe(Offset(10f, centerY), Offset(right - 2f, centerY)) }
}

internal fun ComposeTestRule.checkUnfinishedArrival() {
    waitUntil(30_000) { onAllNodes(arrivalSlider and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    onNode(arrivalSlider).performTouchInput { swipe(Offset(10f, centerY), center) }.assertIsEnabled()
}
