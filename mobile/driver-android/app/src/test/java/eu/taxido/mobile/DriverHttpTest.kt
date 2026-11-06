package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.LocationSample
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import kotlinx.coroutines.runBlocking
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

class DriverHttpTest {
    private val f = DriverFixtures
    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private suspend fun repository(server: MockWebServer): DriverRepository {
        val api = MobileHttpApi(server.url("/").toString(), true)
        server.enqueue(json(AuthJson.body("accessToken" to "a".repeat(43), "tokenType" to "Bearer", "expiresAt" to Instant.now().plusSeconds(900).toString(),
            "refreshToken" to "r".repeat(43), "refreshExpiresAt" to Instant.now().plusSeconds(86400).toString())))
        server.enqueue(json("""{"accountId":"${f.account}","email":"synthetic@example.test","roles":["DRIVER"]}"""))
        val auth = AuthRepository(api, DriverFixtures.RefreshStore()); auth.login("synthetic@example.test", "synthetic")
        server.takeRequest(); server.takeRequest()
        return DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch)
    }
    @Test fun exactPathsMethodsBooleanNumericLocationAndEmptyOfferBodies() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            server.enqueue(json(f.page())); repo.offers(0)
            server.enqueue(json(f.profile.replace("\"online\":true", "\"online\":false"))); repo.presence(f.intent(DriverOperation.PRESENCE))
            server.enqueue(json("""{"driverId":"${f.driver}","observedAt":"${f.time}","receivedAt":"${f.time}","expiresAt":"${f.time.plusSeconds(30)}"}"""))
            repo.location(f.driver, LocationSample(48.0, 17.0, 15.0, f.time, 100))
            server.enqueue(json(f.acceptance)); repo.accept(f.intent())
            server.enqueue(json(f.offer("DECLINED"))); repo.decline(f.intent(DriverOperation.DECLINE))
            val requests = (1..5).map { server.takeRequest() }
            assertEquals("/api/v1/drivers/me/offers?page=0&size=20", requests[0].url.encodedPath + "?" + requests[0].url.encodedQuery)
            assertEquals("PATCH", requests[1].method); assertEquals("{\"online\":false}", requests[1].body!!.utf8())
            assertEquals("PUT", requests[2].method)
            assertEquals("{\"latitude\":48.0,\"longitude\":17.0,\"accuracyMeters\":15.0,\"observedAt\":\"${f.time}\"}", requests[2].body!!.utf8())
            for ((index, action) in listOf(3 to "accept", 4 to "decline")) {
                assertEquals("POST", requests[index].method); assertEquals("/api/v1/drivers/me/offers/${f.offer}/$action", requests[index].url.encodedPath)
                assertEquals(0L, requests[index].bodySize); assertNull(requests[index].headers["Idempotency-Key"])
            }
            requests.forEach { assertEquals("Bearer " + "a".repeat(43), it.headers["Authorization"])
                assertEquals("no-store", it.headers["Cache-Control"]); assertNull(it.headers["Cookie"]); assertNull(it.headers["X-XSRF-TOKEN"]) }
        }
    }
    @Test fun validatedQueryNeverWeakensPathBoundary() = runBlocking {
        val api = MobileHttpApi("https://example.test/", false)
        for (path in listOf("/api/v1/drivers/me/offers?page=0", "/api/v1/drivers/me/offers%3Fpage=0", "/api/v1/drivers/me/offers\nX-Header:x")) {
            try { api.request("GET", path, null, "a".repeat(43), 1, OfferQuery(0)); fail() } catch (_: IllegalArgumentException) { }
        }
        try { api.request("GET", "/api/v1/drivers/me", null, "a".repeat(43), 1, OfferQuery(0)); fail() } catch (_: IllegalArgumentException) { }
    }
    @Test fun malformedReceiptBodyAndFeatureSuccessFailClosed() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            for (body in listOf("{}", "null", f.profile.replace("APPROVED", "SUPERUSER"), "a".repeat(65537))) {
                server.enqueue(json(body))
                try { repo.profile(); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
            }
            for (body in listOf("""{"driverId":"${f.account}","observedAt":"${f.time}","receivedAt":"${f.time}","expiresAt":"${f.time.plusSeconds(30)}"}""",
                """{"driverId":"${f.driver}","observedAt":"${f.time}","receivedAt":"${f.time}","expiresAt":"${f.time.plusSeconds(300)}"}""")) {
                server.enqueue(json(body))
                try { repo.location(f.driver, LocationSample(48.0, 17.0, 10.0, f.time, 100)); fail() }
                catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
            }
        }
    }
    @Test fun retryAfterZeroAndLostResponseNeverReplayDriverCommands() = runBlocking {
        for (operation in DriverOperation.entries) MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            server.enqueue(json("sensitive-error-body".repeat(10000), 503).newBuilder().addHeader("Retry-After", "0").build())
            try {
                when (operation) {
                    DriverOperation.PRESENCE -> repo.presence(f.intent(operation)); DriverOperation.ACCEPT -> repo.accept(f.intent()); DriverOperation.DECLINE -> repo.decline(f.intent(operation))
                    DriverOperation.ARRIVE, DriverOperation.START -> repo.rideCommand(f.intent(operation)); DriverOperation.COMPLETE -> repo.complete(f.intent(operation))
                }
                fail()
            } catch (e: AuthException) { assertEquals(Failure.UNAVAILABLE, e.failure); assertFalse(e.toString().contains("sensitive")) }
            assertEquals(3, server.requestCount) // login, me, exactly one command
        }
    }
}
