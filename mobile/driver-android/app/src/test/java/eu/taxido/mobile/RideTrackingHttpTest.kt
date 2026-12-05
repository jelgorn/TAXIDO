package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.LocationSample
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.DriverRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

class RideTrackingHttpTest {
    private val f = DriverFixtures
    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private suspend fun repository(server: MockWebServer): DriverRepository {
        server.enqueue(json(AuthJson.body("accessToken" to "a".repeat(43), "tokenType" to "Bearer", "expiresAt" to Instant.now().plusSeconds(900).toString(),
            "refreshToken" to "r".repeat(43), "refreshExpiresAt" to Instant.now().plusSeconds(86400).toString())))
        server.enqueue(json("""{"accountId":"${f.account}","email":"synthetic@example.test","roles":["DRIVER"]}"""))
        val auth = AuthRepository(MobileHttpApi(server.url("/").toString(), true), DriverFixtures.RefreshStore()); auth.login("synthetic@example.test", "synthetic")
        server.takeRequest(); server.takeRequest()
        return DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch)
    }
    private val receipt get() = """{"observedAt":"${f.time}","receivedAt":"${f.time}","expiresAt":"${f.time.plusSeconds(45)}"}"""
    private fun sample() = LocationSample(48.0, 17.0, 5.0, f.time, 100_000_000_000)
    @Test fun exactBookingPutFourFieldsNoIdempotencyAndStrictReceipt() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server); server.enqueue(json(receipt))
            assertEquals(f.time.plusSeconds(45), repo.rideLocation(f.booking, sample()).expiresAt)
            val request = server.takeRequest()
            assertEquals("PUT", request.method); assertEquals("/api/v1/drivers/me/bookings/${f.booking}/location", request.url.encodedPath)
            assertEquals("""{"latitude":48.0,"longitude":17.0,"accuracyMeters":5.0,"observedAt":"${f.time}"}""", request.body!!.utf8())
            assertNull(request.headers["Idempotency-Key"]); assertEquals("no-store", request.headers["Cache-Control"])
            assertEquals("Bearer " + "a".repeat(43), request.headers["Authorization"])
            for (body in listOf("{}", "null", receipt.replace("\"observedAt\"", "\"extra\":1,\"observedAt\""),
                receipt.replace("\"${f.time}\"", "123"), receipt.replace(f.time.plusSeconds(45).toString(), f.time.plusSeconds(300).toString()),
                receipt.replace("\"observedAt\":\"${f.time}\"", "\"observedAt\":\"${f.time.minusSeconds(1)}\""))) {
                server.enqueue(json(body))
                try { repo.rideLocation(f.booking, sample()); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
            }
        }
    }
    @Test fun allHttpFailuresAreSingleAttemptIncludingRetryAfterZero() = runBlocking {
        for ((code, expected) in mapOf(401 to Failure.UNAUTHORIZED, 403 to Failure.FORBIDDEN, 404 to Failure.NOT_FOUND,
            409 to Failure.CONFLICT, 429 to Failure.RATE_LIMITED, 503 to Failure.UNAVAILABLE)) MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            server.enqueue(json("{}", code).newBuilder().addHeader("Retry-After", "0").build())
            // Existing auth may rotate on 401, but must never replay the unsafe PUT.
            if (code == 401) server.enqueue(json("{}", 401))
            try { repo.rideLocation(f.booking, sample()); fail() } catch (e: AuthException) { assertEquals(expected, e.failure) }
            val requests = (1..(server.requestCount - 2)).map { server.takeRequest() }
            assertEquals(1, requests.count { it.method == "PUT" })
        }
    }

    @Test fun onlyTypedTrackingConflictsCarryRecoveryEvidence() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val repo = repository(server)
            val ticket = UUID.randomUUID()
            val expired = """{"status":409,"code":"RIDE_TRACKING_GRANT_EXPIRED"}"""
            suspend fun reject(body: String, expected: TrackingConflict?, request: suspend () -> Unit) {
                server.enqueue(json(body, 409))
                val error = runCatching { request() }.exceptionOrNull() as AuthException
                assertEquals(Failure.CONFLICT, error.failure)
                assertEquals(expected, error.trackingConflict)
                server.takeRequest()
            }
            reject(expired, TrackingConflict.EXPIRED) { repo.confirmTracking(f.booking, ticket) {} }
            reject(expired, TrackingConflict.EXPIRED) { repo.renewTracking(f.booking, ticket, f.time) {} }
            reject(expired, TrackingConflict.EXPIRED) { repo.rideLocation(f.booking, sample(), ticket) }
            reject(expired, null) { repo.prepareTracking(f.booking, UUID.randomUUID()) {} }
            reject(expired, null) { repo.revokeTracking(f.booking, ticket, repo.auth.state.value.revision) }
            reject(expired.replace("409", "403"), null) { repo.confirmTracking(f.booking, ticket) {} }
            reject("""{"status":409,"code":"RIDE_TRACKING_INACTIVE"}""", null) { repo.confirmTracking(f.booking, ticket) {} }
            reject("""{"status":409,"code":"LOCATION_OUT_OF_ORDER"}""", TrackingConflict.OUT_OF_ORDER) {
                repo.rideLocation(f.booking, sample(), ticket)
            }
        }
    }
}
