package eu.taxido.customer

import eu.taxido.customer.feature.route.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal fun routePoint(lat: String = "48.1", lon: String = "17.1") = RoutePoint(requireNotNull(Coordinates.parse(lat, lon)), "Synthetic test point")
internal fun routeDraft() = RouteDraft(pickup = routePoint(), dropoff = routePoint("48.2", "17.2"))

class RouteDraftTest {
    @Test fun coordinateRangesPrecisionAndNonFiniteInput() {
        for ((lat, lon) in listOf("90" to "180", "-90" to "-180", "0" to "0", "48.1234567" to "17.1234567")) assertNotNull(Coordinates.parse(lat, lon))
        for ((lat, lon) in listOf("90.0000001" to "0", "0" to "180.0000001", "NaN" to "0", "Infinity" to "0", "1e2" to "0", "48.12345678" to "17", "" to "0")) assertNull(Coordinates.parse(lat, lon))
        assertNull(Coordinates.from(Double.NaN, 17.0)); assertNull(Coordinates.from(48.0, Double.POSITIVE_INFINITY))
        assertEquals("48.1234568", Coordinates.from(48.123456789, 17.0)!!.latitude.toPlainString())
    }
    @Test fun aRideIsExactlyOneTransferFromAToBOnTheWire() {
        val draft = routeDraft()
        assertNull(draft.error()); assertEquals(listOf("pickup", "dropoff"), draft.entries().map { it.id })
        val request = Json.parseToJsonElement(draft.request()).jsonObject
        assertFalse(request.containsKey("stops")); assertEquals("TAXI", request.getValue("serviceType").jsonPrimitive.content)
        assertEquals(2, request.getValue("labels").jsonArray.size)
    }
    @Test fun onlyIdenticalEndsAreRejected() {
        val draft = routeDraft()
        assertNotNull(draft.point("dropoff", routePoint()).error())
        assertNull(draft.point("dropoff", routePoint("48.3", "17.3")).error())
        assertNotNull(RouteDraft().error())
    }
    @Test fun everyMutationInvalidatesQuoteAndAdvancesRevision() {
        val draft = routeDraft().copy(quoteReference = java.util.UUID.randomUUID())
        for (updated in listOf(draft.point("pickup", routePoint("48.6", "17.6")), draft.swap(), draft.category(VehicleCategory.XXL))) {
            assertNull(updated.quoteReference); assertEquals(draft.revision + 1, updated.revision)
        }
    }
    @Test fun swapReversesTheEndsAndInvalidatesTheQuote() {
        val draft = routeDraft().copy(quoteReference = java.util.UUID.randomUUID())
        val swapped = draft.swap()
        assertEquals(draft.dropoff, swapped.pickup); assertEquals(draft.pickup, swapped.dropoff)
        assertNull(swapped.quoteReference); assertEquals(draft.revision + 1, swapped.revision)
        assertEquals(draft, swapped.swap().copy(revision = draft.revision, quoteReference = draft.quoteReference))
        val empty = RouteDraft(); assertSame(empty, empty.swap())
    }
}
