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
    @Test fun zeroThroughEightViaAndContiguousWireOrder() {
        var draft = routeDraft()
        for (count in 0..8) {
            assertNull(draft.error())
            assertEquals(count + 2, draft.entries().size)
            val request = Json.parseToJsonElement(draft.request()).jsonObject
            assertEquals(count, request.getValue("stops").jsonArray.size)
            assertEquals("TAXI", request.getValue("serviceType").jsonPrimitive.content)
            if (count < 8) { draft = draft.add(); draft = draft.point(draft.stops.last().id, routePoint("48.${count + 3}", "17.3")) }
        }
        assertSame(draft, draft.add())
    }
    @Test fun onlyConsecutiveDuplicatesAreRejected() {
        val draft = routeDraft().add(); val id = draft.stops.single().id
        assertNotNull(draft.point(id, routePoint()).error())
        assertNotNull(draft.point(id, draft.dropoff).error())
        assertNull(draft.copy(dropoff = draft.pickup).point(id, routePoint("48.3", "17.3")).error())
        assertNotNull(RouteDraft().error())
    }
    @Test fun reorderRemovalAndTargetUseStableIds() {
        val first = routeDraft().add(); val a = first.stops.single().id
        val second = first.point(a, routePoint("48.3", "17.3")).add(); val b = second.stops.last().id
        val draft = second.point(b, routePoint("48.4", "17.4"))
        assertEquals(listOf(b, a), draft.move(b, -1).stops.map { it.id })
        assertEquals(listOf(a), draft.remove(b).stops.map { it.id })
        assertSame(draft, draft.move(a, -1)); assertSame(draft, draft.remove("unknown"))
        assertEquals(draft.dropoff, draft.point(a, routePoint()).dropoff)
    }
    @Test fun everyMutationInvalidatesQuoteAndAdvancesRevision() {
        val draft = routeDraft().add().copy(quoteReference = java.util.UUID.randomUUID())
        val id = draft.stops.single().id
        for (updated in listOf(draft.point("pickup", routePoint("48.6", "17.6")), draft.remove(id), draft.add(), draft.category(VehicleCategory.XX7))) {
            assertNull(updated.quoteReference); assertEquals(draft.revision + 1, updated.revision)
        }
    }
}
