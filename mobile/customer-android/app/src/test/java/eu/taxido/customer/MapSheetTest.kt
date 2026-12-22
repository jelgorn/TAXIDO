package eu.taxido.customer

import eu.taxido.customer.core.maps.sheetExpands
import org.junit.Assert.*
import org.junit.Test

class MapSheetTest {
    private fun release(expanded: Boolean, travelled: Float, velocity: Float = 0f) = sheetExpands(expanded, travelled, velocity, 8f, 125f)

    @Test fun aDragDecidesByItsDirection() {
        assertTrue(release(false, -8f))
        assertFalse(release(true, 8f))
    }

    @Test fun aTinyMoveKeepsTheState() {
        assertTrue(release(true, 7f)); assertFalse(release(false, -7f))
    }

    @Test fun aFlingBackWinsOverTheDistance() {
        assertFalse(release(false, -100f, velocity = 300f))
        assertTrue(release(true, 100f, velocity = -300f))
    }
}
