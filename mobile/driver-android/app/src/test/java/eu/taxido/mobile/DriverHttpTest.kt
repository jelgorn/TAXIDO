package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.LocationSample
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

class DriverHttpTest {
    private val f = DriverFixtures
    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private suspend fun repository(server: MockWebServer, timeout: Long = 25_000): DriverRepository {
        val api = MobileHttpApi(server.url("/").toString(), true, requestTimeoutMillis = timeout)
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
        for ((method, path) in listOf("POST" to "/api/v1/drivers/me/earnings", "GET" to "/api/v1/drivers/me/earnings/summary",
            "GET" to "/api/v1/drivers/me/earnings?driverId=other", "GET" to "/api/v1/drivers/me/earnings/")) {
            try { api.request(method, path, null, "a".repeat(43), 1, OfferQuery(0)); fail() } catch (_: IllegalArgumentException) { }
        }
        val day = java.time.LocalDate.of(2026, 11, 26)
        for ((method, path) in listOf("GET" to "/api/v1/drivers/me/earnings/sandbox", "GET" to "/api/v1/drivers/me/earnings/summary",
            "POST" to "/api/v1/drivers/me/earnings/sandbox/summary")) {
            try { api.request(method, path, null, "a".repeat(43), 1, OfferQuery(0, date = day)); fail() } catch (_: IllegalArgumentException) { }
        }
        try { OfferQuery(1, date = day); fail() } catch (_: IllegalArgumentException) { }
    }

    @Test fun earningsDayIsRequestedByDateAndAnotherDayIsRejected() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val base = DriverFixtures.Api()
            val auth = AuthRepository(object : AuthApi by base {
                override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?) =
                    api.request(method, path, body, access, epoch, query)
            }, DriverFixtures.RefreshStore())
            auth.login("driver@example.test", "test-only")
            val repo = DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch)
            repeat(2) { server.enqueue(json(EarningsFixture.sandboxSummary)) }
            val day = java.time.LocalDate.of(2026, 11, 26)
            assertEquals(day, repo.sandboxEarningsSummary(day).sandbox?.date)
            assertEquals("/api/v1/drivers/me/earnings/sandbox/summary?date=2026-11-26",
                server.takeRequest().url.let { it.encodedPath + "?" + it.encodedQuery })
            try { repo.sandboxEarningsSummary(day.minusDays(1)); fail() }
            catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
    }

    @Test fun earningsUsesOnlyPinnedBearerReadsAndNeverConvertsFailuresToZero() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val repo = repository(server)
            server.enqueue(json(EarningsFixture.summary))
            server.enqueue(json(EarningsFixture.body(page = 3, size = 10)))
            assertEquals(1L, repo.earningsSummary().totalCompletedRides)
            assertEquals(3, repo.earnings(3, 10).page)
            for (path in listOf("/api/v1/drivers/me/earnings/summary", "/api/v1/drivers/me/earnings?page=3&size=10")) {
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals(path, request.target)
                assertEquals("Bearer " + "a".repeat(43), request.headers["Authorization"])
                assertEquals("no-store", request.headers["Cache-Control"])
                assertEquals(0L, request.bodySize)
            }
            for ((code, failure) in listOf(403 to Failure.FORBIDDEN, 503 to Failure.UNAVAILABLE, 200 to Failure.PROTOCOL)) {
                server.enqueue(json("{}", code))
                try { repo.earningsSummary(); fail() } catch (error: AuthException) { assertEquals(failure, error.failure) }
            }
            val stale = DriverRepository(repo.auth, repo.identity, repo.epoch - 1)
            try { stale.earningsSummary(); fail() } catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
            assertEquals(7, server.requestCount)
        }
    }

    @Test fun earningsDeadlineAndExpiredBearerAreDistinct() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val repo = repository(server, timeout = 1_000)
            server.enqueue(json(EarningsFixture.summary).newBuilder().headersDelay(30, TimeUnit.SECONDS).build())
            try { repo.earningsSummary(); fail() } catch (error: AuthException) { assertEquals(Failure.NETWORK, error.failure) }
            assertEquals(3, server.requestCount)
            server.enqueue(json("{}", 401))
            server.enqueue(json("{}", 401))
            try { repo.earningsSummary(); fail() } catch (error: AuthException) { assertEquals(Failure.UNAUTHORIZED, error.failure) }
            assertEquals(eu.taxido.mobile.core.auth.SessionStatus.SESSION_EXPIRED, repo.auth.state.value.status)
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun oldEarningsPageCannotCrossLogoutAndAccountSwitch() = runBlocking {
        val base = DriverFixtures.Api()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val api = object : AuthApi by base {
            override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
                assertEquals("GET", method)
                assertEquals("/api/v1/drivers/me/earnings", path)
                assertEquals(OfferQuery(1), query)
                started.complete(Unit)
                release.await()
                return EarningsFixture.body(page = 1)
            }
        }
        val auth = AuthRepository(api, DriverFixtures.RefreshStore())
        val absent = DriverRepository(auth, base.identity, auth.state.value.epoch)
        try { absent.earningsSummary(); fail() } catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
        assertFalse(started.isCompleted)
        auth.login("synthetic@example.test", "synthetic")
        val old = DriverRepository(auth, base.identity, auth.state.value.epoch)
        val inFlight = async { runCatching { old.earnings(1, 20) } }
        started.await()
        try {
            auth.logout()
            base.identity = base.identity.copy(accountId = UUID.randomUUID(), email = "another@example.test")
            auth.login("another@example.test", "synthetic")
        } finally { release.complete(Unit) }
        assertEquals(Failure.STALE, (inFlight.await().exceptionOrNull() as AuthException).failure)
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
                    DriverOperation.ABORT -> repo.abort(f.intent(operation))
                }
                fail()
            } catch (e: AuthException) { assertEquals(Failure.UNAVAILABLE, e.failure); assertFalse(e.toString().contains("sensitive")) }
            assertEquals(3, server.requestCount) // login, me, exactly one command
        }
    }
}
