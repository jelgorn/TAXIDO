package eu.taxido.customer

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

internal val quoteNow: Instant = Instant.parse("2026-10-28T12:00:00Z")
internal fun quoteBody(draft: RouteDraft = routeDraft(), owner: UUID = customer.accountId, now: Instant = quoteNow) = """{
 "quoteId":"43e4567e-e89b-12d3-a456-426614174000","ownerAccountId":"$owner",
 "route":{"request":${draft.request().let { Json.parseToJsonElement(it).jsonObject }.let { buildJsonObject { put("pickup",it.getValue("pickup")); put("dropoff",it.getValue("dropoff")); put("stops",it.getValue("stops")) } }},
 "distanceMeters":2000,"durationSeconds":120,"pickupRegionCode":"TEST","pickupMunicipalityCode":"TEST_CITY","dropoffMunicipalityCode":"TEST_CITY","provider":"google_test"},
 "tariff":{"id":"53e4567e-e89b-12d3-a456-426614174000","serviceType":"TAXI","vehicleCategory":"${draft.vehicleCategory}","currency":"EUR","algorithm":"LEGACY_KM_MIN_V1","vatPercent":23},
 "currency":"EUR","breakdown":{"entryFeeNet":0.00,"fixedFeeNet":0.00,"timeChargeNet":0.00,"surchargeNet":0.00,"perKmNetUsed":1,"outsideRateApplied":false,
 "distanceChargeNet":2.00,"minimumAdjustmentNet":0.00,"vatPercent":23,"netTotal":2.00,"vatTotal":0.46,"grossTotal":2.46},
 "createdAt":"$now","expiresAt":"${now.plusSeconds(300)}"} """

class QuoteTest {
    private fun rejected(body: String, draft: RouteDraft = routeDraft(), owner: UUID = customer.accountId) {
        try { QuoteJson.parse(body, draft, owner, quoteNow); fail("Malformed quote accepted") }
        catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
    }
    @Test fun exactDecimalServerPriceAndExpiry() {
        val quote = QuoteJson.parse(quoteBody(), routeDraft(), customer.accountId, quoteNow)
        assertEquals("2.46", quote.grossTotal.toPlainString()); assertEquals("0.46", quote.vatTotal.toPlainString())
        assertFalse(quote.expired(quoteNow)); assertTrue(quote.expired(quoteNow.plusSeconds(300)))
    }
    @Test fun restoresGoogleFareWithoutRouteResults() {
        val body = quoteBody().replace("\"distanceMeters\":2000,\"durationSeconds\":120",
            "\"distanceMeters\":null,\"durationSeconds\":null")
        rejected(body)
        val restored = QuoteJson.parse(body, routeDraft(), customer.accountId, quoteNow, restoring = true)
        assertEquals("2.46", restored.grossTotal.toPlainString())
        assertNull(restored.distanceMeters)
        assertNull(restored.durationSeconds)
        assertTrue(restored.googleRoute)
    }

    @Test fun routeAttributionFollowsProviderEvenWithoutGeometry() {
        fun parse(provider: String) = QuoteJson.parse(
            quoteBody().replace("google_test", provider), routeDraft(), customer.accountId, quoteNow)
        assertTrue(parse("google_test").googleRoute)
        assertFalse(parse("fixture_google_test").googleRoute)
        assertFalse(parse("osrm_test").googleRoute)
    }
    @Test fun rejectsForeignAccountRouteCategoryCurrencyAndMalformedUuid() {
        val body = quoteBody()
        rejected(body, owner = UUID.randomUUID())
        rejected(body, routeDraft().category(VehicleCategory.BUSINESS))
        rejected(body, routeDraft().point("pickup", routePoint("48.7", "17.7")))
        rejected(body.replace("EUR", "USD")); rejected(body.replace("43e4567e-e89b-12d3-a456-426614174000", "1-1-1-1-1"))
        rejected(body.replace("TAXI", "OTHER")); rejected("[]"); rejected("{}")
    }
    @Test fun rejectsWrongViaOrderAndMissingPoints() {
        var draft = routeDraft().add(); draft = draft.point(draft.stops.last().id, routePoint("48.3", "17.3")).add()
        draft = draft.point(draft.stops.last().id, routePoint("48.4", "17.4"))
        val body = quoteBody(draft)
        rejected(body, draft.move(draft.stops.last().id, -1)); rejected(body, draft.remove(draft.stops.last().id))
    }
    @Test fun encodedE5UsesLatThenLonAndCorruptGeometryKeepsThePrice() {
        val draft = RouteDraft().point("pickup", routePoint("38.5", "-120.2")).add()
        val route = draft.point(draft.stops.single().id, routePoint("40.7", "-120.95"))
            .point("dropoff", routePoint("43.252", "-126.453"))
        val encoded = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"
        fun body(line: JsonElement) = quoteBody(route).replace(
            "\"provider\":\"google_test\"", "\"provider\":\"google_test\",\"encodedPolyline\":$line")
        val quote = QuoteJson.parse(body(JsonPrimitive(encoded)), route, customer.accountId, quoteNow)
        assertEquals(route.entries().map { it.point!!.coordinates }, quote.road)
        for (line in listOf(JsonNull, JsonPrimitive(encoded.dropLast(1)), JsonPrimitive("~".repeat(24_001)), JsonPrimitive(42))) {
            val fallback = QuoteJson.parse(body(line), route, customer.accountId, quoteNow)
            assertNull(fallback.road)
            assertEquals(quote.grossTotal, fallback.grossTotal)
        }
    }
    @Test fun rejectsNegativeFractionalCentsAndWrongNumericTypes() {
        for (value in listOf("-1", "0", "2.461", "\"2.46\"", "null", "1e100")) rejected(quoteBody().replace("\"grossTotal\":2.46", "\"grossTotal\":$value"))
        rejected(quoteBody().replace("\"netTotal\":2.00", "\"netTotal\":3"))
        rejected(quoteBody().replace("\"vatPercent\":23", "\"vatPercent\":101"))
        rejected(quoteBody().replace("\"distanceMeters\":2000", "\"distanceMeters\":-1"))
        rejected(quoteBody().replace("\"durationSeconds\":120", "\"durationSeconds\":604801"))
    }
    @Test fun rejectsInvalidTimestampsAndExposesExpiredSnapshotOnlyAsExpired() {
        rejected(quoteBody().replace(quoteNow.plusSeconds(300).toString(), quoteNow.toString()))
        rejected(quoteBody().replace(quoteNow.toString(), "invalid"))
        assertTrue(QuoteJson.parse(quoteBody(), routeDraft(), customer.accountId, quoteNow.plusSeconds(400)).expired(quoteNow.plusSeconds(400)))
    }
    @Test fun acceptsServerVatPrecisionAndNumeric18MoneyWithoutDoubleRounding() {
        val body = quoteBody().replace("\"vatPercent\":23", "\"vatPercent\":23.1234")
            .replace("\"netTotal\":2.00", "\"netTotal\":90071992547409.91")
            .replace("\"grossTotal\":2.46", "\"grossTotal\":90071992547410.37")
        val quote = QuoteJson.parse(body, routeDraft(), customer.accountId, quoteNow)
        assertEquals("23.1234", quote.vatPercent.toPlainString()); assertEquals("90071992547410.37", quote.grossTotal.toPlainString())
        rejected(body.replace("23.1234", "23.12345"))
    }
    @Test fun postResponseLossAnd503RetryAfterNeverRepeatBusinessPost() = runTest {
        for (response in listOf(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build(),
            MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())) {
            MockWebServer().use { server ->
                server.start(); server.enqueue(response)
                val api = MobileHttpApi(server.url("/").toString(), true)
                try { api.request("POST", "/api/v1/quotes", routeDraft().request(), "a".repeat(43), 1); fail() } catch (_: AuthException) { }
                assertEquals(1, server.requestCount)
                val request = server.takeRequest()
                assertEquals("no-store", request.headers["Cache-Control"])
                assertEquals(routeDraft().request(), request.body!!.utf8())
                assertEquals("/api/v1/quotes", request.url.encodedPath)
            }
        }
    }
    @Test fun quoteErrorCodesAreAllowlistedAndBookingPathIsRejected() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(MockResponse.Builder().code(422).addHeader("Content-Type", "application/json").body("""{"code":"ROUTING_OUTSIDE_COVERAGE","message":"private"}""").build())
            try { api.request("POST", "/api/v1/quotes", "{}", "a".repeat(43), 1); fail() }
            catch (error: AuthException) { assertEquals("ROUTING_OUTSIDE_COVERAGE", error.code); assertFalse(error.toString().contains("private")) }
            try { api.request("POST", "/api/v1/bookings", "{}", "a".repeat(43), 1); fail() } catch (_: IllegalArgumentException) { }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun knownQuoteReadChecksIdAndSameAccountRefreshCanReplayOnlyGet() = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login("a@example.test", "synthetic-password")
        val quotes = QuoteRepository(auth); val id = UUID.fromString("43e4567e-e89b-12d3-a456-426614174000")
        api.respond = { _, _ -> if (api.reads == 1) throw AuthException(Failure.UNAUTHORIZED) else quoteBody(now = Instant.now()) }
        assertEquals(id, quotes.obtain(routeDraft(), auth.state.value.epoch, id).quoteId)
        assertEquals(1, api.refreshes); assertEquals(2, api.reads); assertEquals(0, api.mutations)
        api.respond = { _, _ -> throw AuthException(Failure.UNAUTHORIZED) }
        try { quotes.obtain(routeDraft(), auth.state.value.epoch); fail() } catch (_: AuthException) { }
        assertEquals(1, api.mutations)
    }
}
