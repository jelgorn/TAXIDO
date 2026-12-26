package eu.taxido.customer

import eu.taxido.customer.core.auth.LogoutResult
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.authentication.AccountValidation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AccountHttpTest {
    private fun json(body: String, code: Int) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private val registration = "s".repeat(43)
    private val completion = "c".repeat(43)
    private val started = AuthJson.body("registrationToken" to registration, "expiresAt" to "2099-01-01T00:00:00Z")
    private val verified = AuthJson.body("completionToken" to completion, "expiresAt" to "2099-01-01T00:00:00Z")
    private fun tokens() = AuthJson.body("accessToken" to "a".repeat(43), "tokenType" to "Bearer",
        "expiresAt" to java.time.Instant.now().plusSeconds(900).toString(), "refreshToken" to "r".repeat(43),
        "refreshExpiresAt" to java.time.Instant.now().plusSeconds(3600).toString())
    @Test fun registrationAndEmailTokenResetUseTheMobileContract() = runTest {
        MockWebServer().use { server ->
            var device: String? = null
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true, device = object : eu.taxido.customer.core.security.DeviceTokenStore {
                override fun load() = device
                override fun save(value: String) { device = value }
            })
            server.enqueue(json(started, 202)); assertEquals(registration, api.startRegistration("customer@example.test", 1).token)
            server.enqueue(MockResponse(code = 202)); api.resend(registration, "customer@example.test", 1)
            server.enqueue(json(verified, 200)); assertEquals(completion, api.verify(registration, "customer@example.test", "123456", 1))
            server.enqueue(json(tokens(), 200).newBuilder().addHeader("X-Device-Token", "d".repeat(43)).build())
            api.completeRegistration(registration, completion, "customer@example.test", "synthetic-password", 1)
            assertEquals("d".repeat(43), device)
            server.enqueue(json("{\"message\":\"generic\"}", 202)); api.requestReset("customer@example.test", 1)
            server.enqueue(MockResponse(code = 204)); api.confirmReset("t".repeat(43), "new-synthetic-password", 1)
            for (path in listOf("registration", "registration/resend", "registration/verify", "registration/complete", "password-reset/request", "password-reset/confirm")) {
                val request = server.takeRequest()
                assertEquals("/api/v1/auth/$path", request.url.encodedPath)
                val body = request.body!!.utf8()
                // Only the last step carries a password, and never without the proof of the address.
                assertEquals(path == "registration/complete", body.contains("synthetic-password") && body.contains(completion))
                assertNull(request.headers["Cookie"]); assertNull(request.headers["X-XSRF-TOKEN"]); assertNull(request.headers["Authorization"])
            }
        }
    }
    @Test fun registrationRateLimitAndUnavailableNeverReplayOrRevealExistence() = runTest {
        for ((status, reason) in listOf(429 to Failure.RATE_LIMITED, 503 to Failure.UNAVAILABLE)) {
            MockWebServer().use { server ->
                server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
                server.enqueue(json("{\"message\":\"private-email-exists\"}", status).newBuilder().addHeader("Retry-After", "0").build())
                server.enqueue(json(started, 202))
                try { api.startRegistration("customer@example.test", 1); fail() }
                catch (error: AuthException) { assertEquals(reason, error.failure); assertFalse(error.toString().contains("private")) }
                assertEquals(1, server.requestCount)
            }
        }
    }
    @Test fun profileCreateAccepts201And200PatchOmitsNullAnd404PreservesOnlyKnownCode() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            for (status in listOf(201, 200)) {
                server.enqueue(json(profileBody, status))
                assertEquals(profileBody, api.request("POST", "/api/v1/customers/me", "{}", "a".repeat(43), 1))
            }
            server.enqueue(json("{\"code\":\"CUSTOMER_NOT_FOUND\",\"message\":\"private\"}", 404))
            try { api.request("GET", "/api/v1/customers/me", null, "a".repeat(43), 1); fail() }
            catch (error: AuthException) { assertEquals(Failure.NOT_FOUND, error.failure); assertEquals("CUSTOMER_NOT_FOUND", error.code) }
            server.enqueue(json("{\"code\":\"OTHER\"}", 404))
            try { api.request("GET", "/api/v1/customers/me", null, "a".repeat(43), 1); fail() }
            catch (error: AuthException) { assertNull(error.code) }
        }
    }
    @Test fun passwordLengthUsesJavaUtf16UnitsWithoutNewComplexityPolicy() {
        assertTrue(AccountValidation.password("a".repeat(12), true))
        assertFalse(AccountValidation.password("a".repeat(11), true))
        assertTrue(AccountValidation.password("🚕".repeat(64), true))
        assertFalse(AccountValidation.password("🚕".repeat(65), true))
        assertTrue(AccountValidation.password("a", false))
        assertTrue(AccountValidation.password("\u00a0".repeat(12), true)) // Java NotBlank: NBSP is not Character.isWhitespace.
        assertFalse(AccountValidation.password(" ".repeat(12), true))
        assertTrue(AccountValidation.code("012345")); assertFalse(AccountValidation.code("１２３４５６"))
    }
    @Test fun cancelledEpochCannotEnqueueALateMutationButTheCurrentEpochCan() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            api.cancelBefore(2)
            try { api.startRegistration("customer@example.test", 1); fail() }
            catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
            assertEquals(0, server.requestCount)
            server.enqueue(json(started, 202))
            api.startRegistration("customer@example.test", 2)
            assertEquals(1, server.requestCount)
        }
    }
    // Virtual time can expire the logout timeout before the real HTTP socket responds.
    @Test fun confirmedLogoutStillAllowsRegistrationFromTheNewAnonymousSession() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json(tokens(), 200))
            server.enqueue(json("""{"accountId":"${customer.accountId}","email":"customer@example.test","roles":["CUSTOMER"]}""", 200))
            val auth = eu.taxido.customer.core.auth.AuthRepository(api, MemorySession())
            auth.login("customer@example.test", "synthetic-password")
            assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
            server.enqueue(MockResponse(code = 204)); auth.logout()
            assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
            assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
            server.enqueue(json(started, 202))
            api.startRegistration("next@example.test", auth.state.value.epoch)
            assertEquals(4, server.requestCount)
        }
    }
}
