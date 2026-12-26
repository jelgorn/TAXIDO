package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.Assert.*
import org.junit.Test

class MobileHttpApiTest {
    private val access = "a".repeat(43)
    private val refresh = "r".repeat(43)
    private fun tokens() = AuthJson.body("accessToken" to access, "tokenType" to "Bearer", "expiresAt" to Instant.now().plusSeconds(900).toString(),
        "refreshToken" to refresh, "refreshExpiresAt" to Instant.now().plusSeconds(86400).toString())
    private val me = """{"accountId":"23e4567e-e89b-12d3-a456-426614174000","email":"test@example.test","roles":["DRIVER"]}"""
    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private suspend fun expect(reason: Failure, block: suspend () -> Unit) {
        try { block(); fail("Expected failure") } catch (error: AuthException) { assertEquals(reason, error.failure) }
    }

    @Test fun staleEpochAndExpiredAdmissionCannotEnqueueWrites() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val path = "/api/v1/drivers/me/location"
            api.cancelBefore(5)
            expect(Failure.STALE) { api.request("PUT", path, "{}", access, 4) }
            expect(Failure.STALE) {
                api.requestChecked("PUT", path, "{}", access, 5, null) { throw AuthException(Failure.STALE) }
            }
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
            server.enqueue(MockResponse(code = 204))
            api.logout(refresh, 5)
            assertEquals("/api/v1/auth/logout", server.takeRequest().url.encodedPath)
        }
    }

    @Test fun deviceAndRotationSecretsGoOnlyToTheirOwnEndpoints() = runBlocking {
        val device = object : eu.taxido.mobile.core.security.DeviceTokenStore {
            var value: String? = null
            override fun load() = value
            override fun save(value: String) { this.value = value }
        }
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true, device = device)
            repeat(2) {
                server.enqueue(json(tokens()).newBuilder().addHeader("X-Device-Token", "d".repeat(43)).build())
                api.login("test@example.test", "synthetic-password", 1)
            }
            server.enqueue(json(tokens())); api.refresh(refresh, "s".repeat(43), 1)
            server.enqueue(json(me)); api.me(access, 1)
            val first = server.takeRequest(); val second = server.takeRequest(); val rotate = server.takeRequest(); val identity = server.takeRequest()
            assertNull(first.headers["X-Device-Token"]); assertEquals("d".repeat(43), second.headers["X-Device-Token"])
            assertEquals("s".repeat(43), rotate.headers["X-Refresh-Attempt"]); assertNull(rotate.headers["X-Device-Token"])
            assertNull(identity.headers["X-Device-Token"]); assertNull(identity.headers["X-Refresh-Attempt"])
        }
    }

    @Test fun exactMobileTransportNeverMixesCredentialsCookiesOrCsrf() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json(tokens()).newBuilder().addHeader("Set-Cookie", "session=must-not-return; Path=/").build())
            api.login("test@example.test", "synthetic-password", 1)
            server.enqueue(json(me)); api.me(access, 1)
            server.enqueue(json(tokens())); api.refresh(refresh, "s".repeat(43), 1)
            server.enqueue(MockResponse(code = 204)); api.logout(refresh, 1)
            val login = server.takeRequest(); val identity = server.takeRequest(); val rotate = server.takeRequest(); val logout = server.takeRequest()
            assertEquals("/api/v1/auth/login", login.url.encodedPath)
            assertEquals("/api/v1/auth/me", identity.url.encodedPath)
            assertEquals("Bearer $access", identity.headers["Authorization"])
            for (request in listOf(login, rotate, logout)) {
                assertNull(request.headers["Authorization"])
                assertNull(request.headers["Cookie"]); assertNull(request.headers["X-XSRF-TOKEN"])
            }
            assertNull(identity.headers["Cookie"])
            assertEquals(AuthJson.body("refreshToken" to refresh), rotate.body!!.utf8())
            assertEquals(AuthJson.body("refreshToken" to refresh), logout.body!!.utf8())
        }
    }
    @Test fun statusMappingNeverExposesServerErrorBody() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            for ((code, reason) in mapOf(400 to Failure.BAD_REQUEST, 401 to Failure.UNAUTHORIZED, 403 to Failure.FORBIDDEN,
                409 to Failure.CONFLICT, 429 to Failure.RATE_LIMITED, 503 to Failure.UNAVAILABLE)) {
                server.enqueue(json("secret-error-body", code))
                expect(reason) { api.login("test@example.test", "password", 1) }
            }
        }
    }

    @Test fun activeBookingAbsenceRequiresTheExactEndpointAndBackendErrorCode() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val path = "/api/v1/drivers/me/active-booking"
            val absence = """{"status":404,"code":"ACTIVE_BOOKING_NOT_FOUND","message":"synthetic"}"""
            for ((target, response, confirmed) in listOf(
                Triple(path, json(absence, 404), true),
                Triple(path, json(absence.replace("ACTIVE_BOOKING_NOT_FOUND", "BOOKING_NOT_FOUND"), 404), false),
                Triple(path, json(absence.replace("404", "409"), 404), false),
                Triple(path, MockResponse(code = 404, body = absence), false),
                Triple(path, json("{", 404), false),
                Triple(path, json("x".repeat(65_537), 404), false),
                Triple("$path/customer-contact", json(absence, 404), false)
            )) {
                server.enqueue(response)
                val error = runCatching { api.request("GET", target, null, access, 1) }.exceptionOrNull() as AuthException
                assertEquals(Failure.NOT_FOUND, error.failure)
                assertEquals(confirmed, error.activeBookingAbsent)
                assertEquals("NOT_FOUND", error.message)
            }
        }
    }

    @Test fun recoverableDispatchStalenessRequiresExactMethodPathStatusAndErrorCode() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val path = "/api/v1/drivers/me/location"
            val stale = """{"status":422,"code":"LOCATION_STALE","message":"synthetic"}"""
            suspend fun rejected(method: String, target: String, response: MockResponse): AuthException {
                server.enqueue(response)
                return runCatching { api.request(method, target, "{}".takeIf { method == "PUT" }, access, 1) }
                    .exceptionOrNull() as AuthException
            }
            val known = rejected("PUT", path, json(stale, 422))
            assertEquals(Failure.UNPROCESSABLE, known.failure)
            assertTrue(known.dispatchLocationStale)
            assertFalse(rejected("PUT", path, json(stale.replace("LOCATION_STALE", "LOCATION_INACCURATE"), 422)).dispatchLocationStale)
            assertFalse(rejected("PUT", path, json(stale.replace("422", "403"), 422)).dispatchLocationStale)
            val forbidden = rejected("PUT", path, json(stale, 403))
            assertEquals(Failure.FORBIDDEN, forbidden.failure)
            assertFalse(forbidden.dispatchLocationStale)
            assertFalse(rejected("PUT", "/api/v1/drivers/me/bookings/23e4567e-e89b-12d3-a456-426614174000/location",
                json(stale, 422)).dispatchLocationStale)
            assertFalse(rejected("GET", path, json(stale, 422)).dispatchLocationStale)
            assertFalse(rejected("PUT", path, json("{", 422)).dispatchLocationStale)
        }
    }
    @Test fun malformedSuccessStatusContentTypeAndOversizedBodyAreRejected() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            for (response in listOf(MockResponse(code = 204), json("{}"), json(tokens(), 201),
                MockResponse(body = tokens()), json("a".repeat(65537)), json("[]"), json("not json"))) {
                server.enqueue(response); expect(Failure.PROTOCOL) { api.login("test@example.test", "password", 1) }
            }
        }
    }

    @Test fun geographyRejectionIsReadOnlyFromTheArrivalConflictContract() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val path = "/api/v1/drivers/me/bookings/23e4567e-e89b-12d3-a456-426614174000/arrive"
            val body = """{"status":409,"code":"ARRIVAL_GPS_STALE","message":"synthetic"}"""
            suspend fun rejected(target: String, status: Int = 409, payload: String = body): AuthException {
                server.enqueue(json(payload, status))
                return runCatching { api.request("POST", target, """{"mode":"STANDARD"}""", access, 1) }
                    .exceptionOrNull() as AuthException
            }
            val stale = rejected(path)
            assertEquals(Failure.CONFLICT, stale.failure)
            assertEquals("ARRIVAL_GPS_STALE", stale.arrivalRejectionCode)
            assertNull(rejected(path.replace("/arrive", "/start")).arrivalRejectionCode)
            assertNull(rejected(path, 503).arrivalRejectionCode)
            assertNull(rejected(path, payload = body.replace("409", "403")).arrivalRejectionCode)
        }
    }
    @Test fun invalidTokenTypeAndTimestampsAreRejected() {
        for (body in listOf(tokens().replace("Bearer", "bearer"), tokens().replace("Bearer", "JWT"),
            tokens().replace(access, "short"), tokens().replace(refresh, access), tokens().replace(Regex("\"expiresAt\":\"[^\"]+\""), "\"expiresAt\":\"invalid\""),
            tokens().replace(Regex("\"refreshExpiresAt\":\"[^\"]+\""), "\"refreshExpiresAt\":\"2000-01-01T00:00:00Z\""))) {
            try { AuthJson.tokens(body); fail() } catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
    }
    @Test fun invalidUuidRolesEmailAndTypesAreRejected() {
        for (body in listOf(me.replace("23e4567e-e89b-12d3-a456-426614174000", "1-1-1-1-1"), me.replace("DRIVER", "SUPERUSER"),
            me.replace("\"DRIVER\"", "true"), me.replace("test@example.test", "bad"), me.replace("[\"DRIVER\"]", "null"))) {
            try { AuthJson.identity(body); fail() } catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
        assertEquals("test@example.test", AuthJson.identity(me).email)
    }
    @Test fun refreshResponseLossHasNoTransportRetry() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
            expect(Failure.NETWORK) { api.refresh(refresh, "s".repeat(43), 1) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun timeoutDoesNotRetryOneUseCredential() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true, requestTimeoutMillis = 1_000)
            server.enqueue(json(tokens()).newBuilder().headersDelay(30, TimeUnit.SECONDS).build())
            expect(Failure.NETWORK) { api.refresh(refresh, "s".repeat(43), 1) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun retryAfterZeroCannotReplayRefresh() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json("{}", 503).newBuilder().addHeader("Retry-After", "0").build())
            server.enqueue(json(tokens()))
            expect(Failure.UNAVAILABLE) { api.refresh(refresh, "s".repeat(43), 1) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun retryAfterZeroCannotReplayAnyBusinessMutation() = runBlocking {
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
            MockWebServer().use { server ->
                server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
                server.enqueue(json("{}", 503).newBuilder().addHeader("Retry-After", "0").build())
                server.enqueue(json("{}"))
                expect(Failure.UNAVAILABLE) { api.request(method, "/api/v1/bookings", "{}", access, 1) }
                assertEquals(1, server.requestCount)
            }
        }
    }
    @Test fun releaseRequiresHttpsAndExactApiScope() = runBlocking {
        for (url in listOf("http://127.0.0.1/", "https://example.test/path", "https://user:password@example.test/", "https://example.test/?q=1")) {
            try { MobileHttpApi(url, false); fail() } catch (_: IllegalArgumentException) { }
        }
        try { MobileHttpApi("http://example.test/", true); fail() } catch (_: IllegalArgumentException) { }
        val api = MobileHttpApi("https://example.test/", false)
        for (path in listOf("https://evil.test/", "/api/v1/web/auth/me", "/api/v1/auth/refresh", "/api/v1/../web/auth/me", "/api/v1/%2e%2e")) {
            try { api.request("GET", path, null, access, 1); fail() } catch (_: IllegalArgumentException) { }
        }
    }
}
