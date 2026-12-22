package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import eu.taxido.customer.core.maps.CustomerMapSheet
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Geometry of the shared sheet: the map keeps its size, the footer stays on the lower edge, the handle follows a drag. */
class MapSheetDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val body = mutableStateOf(900.dp)

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
    private fun footerOnTheEdge() = assertEquals(bounds("host").bottom.value, bounds("footer").bottom.value, 1f)

    @Test fun mapKeepsItsSizeAndFooterStaysOnTheEdgeInEveryState() {
        compose.setContent {
            var expanded by remember { mutableStateOf(false) }
            TaxidoDesignTheme(false) {
                Box(Modifier.size(320.dp, 480.dp).testTag("host")) {
                    CustomerMapSheet("panel", expanded, { expanded = it }, collapsedContent = 112.dp, collapsedMap = 48.dp, expandedMap = 48.dp,
                        background = Color.White, map = { Box(it.testTag("map")) },
                        footer = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("footer")) }) {
                        Box(Modifier.fillMaxWidth().height(body.value))
                    }
                }
            }
        }
        // Handle 48 + content 112 + footer 64.
        val map = bounds("map").height
        assertEquals(480f - 224f, map.value, 1f); footerOnTheEdge()

        compose.onNodeWithContentDescription("Rozbaliť panel").performTouchInput { swipeUp(startY = bottom, endY = bottom - 100.dp.toPx()) }
        val handle = compose.onNodeWithContentDescription("Zbaliť panel").getUnclippedBoundsInRoot()
        assertEquals(bounds("host").top.value + 48f, handle.top.value, 1f)
        assertEquals(map.value, bounds("map").height.value, 1f); footerOnTheEdge()

        compose.onNodeWithContentDescription("Zbaliť panel").performClick()
        compose.onNodeWithContentDescription("Rozbaliť panel").assertExists(); footerOnTheEdge()

        // Shorter content lowers the sheet and gives the space back to the map.
        compose.runOnIdle { body.value = 40.dp }; compose.waitForIdle()
        assertEquals(480f - 152f, bounds("map").height.value, 1f); footerOnTheEdge()
    }
}
