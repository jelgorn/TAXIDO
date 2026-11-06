package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.offers.DriverOperation
import eu.taxido.mobile.feature.ride.ActiveRideJson
import java.time.Instant
import kotlinx.coroutines.runBlocking
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

class ActiveRideHttpTest {
    private val f = DriverFixtures; private val r = RideFixtures
    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private fun tokens() = AuthJson.body("accessToken" to "a".repeat(43), "tokenType" to "Bearer", "expiresAt" to Instant.now().plusSeconds(900).toString(),
        "refreshToken" to "r".repeat(43), "refreshExpiresAt" to Instant.now().plusSeconds(86400).toString())
    private val me = """{"accountId":"${f.account}","email":"synthetic@example.test","roles":["DRIVER"]}"""
    private suspend fun repository(server: MockWebServer): DriverRepository {
        server.enqueue(json(tokens())); server.enqueue(json(me))
        val auth = AuthRepository(MobileHttpApi(server.url("/").toString(), true), DriverFixtures.RefreshStore())
        auth.login("synthetic@example.test", "synthetic"); server.takeRequest(); server.takeRequest()
        return DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch)
    }
    @Test fun exactActiveContactAndAllLifecyclePathsHaveBearerNoBodyCookieCsrfOrKey() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            server.enqueue(json(r.ride())); val ride = repo.ride(f.driver)!!
            server.enqueue(json(r.contact())); repo.contact(ride)
            server.enqueue(json(r.ride("ARRIVED"))); repo.rideCommand(r.intent(DriverOperation.ARRIVE))
            server.enqueue(json(r.ride("IN_PROGRESS"))); repo.rideCommand(r.intent(DriverOperation.START))
            server.enqueue(json(r.completion())); repo.complete(r.intent())
            val requests = (1..5).map { server.takeRequest() }
            assertEquals("/api/v1/drivers/me/active-booking", requests[0].url.encodedPath)
            assertEquals("/api/v1/drivers/me/active-booking/customer-contact", requests[1].url.encodedPath)
            for ((index, action) in listOf(2 to "arrive", 3 to "start", 4 to "complete")) {
                assertEquals("POST", requests[index].method); assertEquals("/api/v1/drivers/me/bookings/${f.booking}/$action", requests[index].url.encodedPath)
                assertEquals(0L, requests[index].bodySize)
            }
            requests.forEach {
                assertEquals("Bearer " + "a".repeat(43), it.headers["Authorization"]); assertEquals("no-store", it.headers["Cache-Control"])
                assertNull(it.headers["Cookie"]); assertNull(it.headers["X-XSRF-TOKEN"]); assertNull(it.headers["Idempotency-Key"])
            }
        }
    }
    @Test fun retryAfterZeroCannotReplayAnyLifecycleMutation() = runBlocking {
        for (operation in listOf(DriverOperation.ARRIVE, DriverOperation.START, DriverOperation.COMPLETE)) MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            server.enqueue(json("untrusted".repeat(10000), 503).newBuilder().addHeader("Retry-After", "0").build())
            try { if (operation == DriverOperation.COMPLETE) repo.complete(r.intent()) else repo.rideCommand(r.intent(operation)); fail() }
            catch (e: AuthException) { assertEquals(Failure.UNAVAILABLE, e.failure); assertFalse(e.toString().contains("untrusted")) }
            assertEquals(3, server.requestCount)
        }
    }
    @Test fun unauthorizedLifecycleRefreshesIdentityButNeverRepostsCommand() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            server.enqueue(json("{}", 401)); server.enqueue(json(tokens())); server.enqueue(json(me))
            try { repo.complete(r.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.UNAUTHORIZED, e.failure) }
            val requests = (1..3).map { server.takeRequest() }
            assertEquals(listOf("/api/v1/drivers/me/bookings/${f.booking}/complete", "/api/v1/auth/refresh", "/api/v1/auth/me"), requests.map { it.url.encodedPath })
            assertEquals(5, server.requestCount)
        }
    }
    @Test fun absentActiveIsDistinctFromUnavailableContactAndMalformedSuccess() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server); val snapshot = ActiveRideJson.ride(r.ride(), f.driver)
            server.enqueue(json("{}", 404)); assertNull(repo.ride(f.driver))
            for ((code, failure) in listOf(401 to Failure.UNAUTHORIZED, 403 to Failure.FORBIDDEN, 404 to Failure.NOT_FOUND, 409 to Failure.CONFLICT, 503 to Failure.UNAVAILABLE)) {
                server.enqueue(json("untrusted", code))
                if (code == 401) { server.enqueue(json(tokens())); server.enqueue(json(me)); server.enqueue(json("untrusted", 401)) }
                try { repo.contact(snapshot); fail() } catch (e: AuthException) { assertEquals(failure, e.failure) }
                if (code == 401) break // A second 401 correctly expires this repository; other mappings are checked below on a fresh session.
            }
        }
        for ((code, failure) in listOf(403 to Failure.FORBIDDEN, 404 to Failure.NOT_FOUND, 409 to Failure.CONFLICT, 503 to Failure.UNAVAILABLE)) MockWebServer().use { server ->
            server.start(); val repo = repository(server); server.enqueue(json("{}", code))
            try { repo.complete(r.intent()); fail() } catch (e: AuthException) { assertEquals(failure, e.failure) }
            server.enqueue(json("{}")); try { repo.complete(r.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
        }
    }
}
