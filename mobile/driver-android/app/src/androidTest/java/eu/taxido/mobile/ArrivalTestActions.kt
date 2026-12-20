package eu.taxido.mobile

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

private val arrivalSlider = hasTestTag("arrival-confirmation")

internal fun ComposeTestRule.confirmArrival() = confirmRideGesture("arrival-confirmation")
internal fun ComposeTestRule.confirmStart() = confirmRideGesture("start-confirmation")
internal fun ComposeTestRule.confirmCompletion() = confirmRideGesture("complete-confirmation")

private fun ComposeTestRule.confirmRideGesture(tag: String) {
    val slider = hasTestTag(tag) and isEnabled()
    waitUntil(30_000) { onAllNodes(slider).fetchSemanticsNodes().isNotEmpty() }
    onNode(slider).reveal().performTouchInput { swipe(Offset(10f, centerY), Offset(right - 2f, centerY)) }
}

internal fun ComposeTestRule.checkUnfinishedArrival() {
    waitUntil(30_000) { onAllNodes(arrivalSlider and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    onNode(arrivalSlider).performTouchInput { swipe(Offset(10f, centerY), center) }.assertIsEnabled()
}
