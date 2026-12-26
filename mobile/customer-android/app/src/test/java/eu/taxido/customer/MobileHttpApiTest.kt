package eu.taxido.customer

import eu.taxido.customer.core.network.*
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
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

    @Test fun activeSnapshotAndEventProofUseEpochBearerAndAnExplicitProofCursor() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val id = java.util.UUID.randomUUID()
            val cursor = "A".repeat(66)
            server.enqueue(json("{}"))
            assertEquals("{}", api.activeCustomerSnapshot(access, 10))
            val snapshot = server.takeRequest()
            assertEquals("/api/v1/realtime/customer/active-v2/snapshot", snapshot.url.encodedPath)
            assertEquals("Bearer $access", snapshot.headers["Authorization"])
            assertNull(snapshot.headers["X-Realtime-Cursor"])
            server.enqueue(json("{}"))
            assertEquals("{}", api.activeCustomerChange(id, cursor, access, 10))
            val proof = server.takeRequest()
            assertEquals("/api/v1/realtime/customer/active-v2/events/$id", proof.url.encodedPath)
            assertNull(proof.url.query)
            assertEquals("GET", proof.method)
            assertEquals(cursor, proof.headers["X-Realtime-Cursor"])
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            expect(Failure.UNAVAILABLE) { api.activeCustomerSnapshot(access, 10) }
            server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120").build())
            try {
                api.activeCustomerSnapshot(access, 10)
                fail("Expected rate limiting")
            } catch (error: AuthException) {
                assertEquals(Failure.RATE_LIMITED, error.failure)
                assertEquals(120000L, error.retryAfterMillis)
            }
            api.cancelBefore(11)
            expect(Failure.STALE) { api.activeCustomerChange(id, cursor, access, 10) }
            assertEquals(4, server.requestCount)
        }
    }

    private fun configure(api: MobileHttpApi, change: (OkHttpClient) -> OkHttpClient): OkHttpClient {
        val field = MobileHttpApi::class.java.getDeclaredField("client").apply { isAccessible = true }
        return change(field.get(api) as OkHttpClient).also { field.set(api, it) }
    }

    @Test fun epochInvalidationCancelsRunningAndQueuedCallsAndDiscardsOldResult() = runBlocking {
        MockWebServer().use { server ->
            val received = CountDownLatch(1)
            val releaseResponse = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.url.encodedPath == "/api/v1/auth/logout") return MockResponse(code = 204)
                    received.countDown()
                    check(releaseResponse.await(5, TimeUnit.SECONDS))
                    return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("{}").build()
                }
            }
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val client = configure(api) { original -> original.newBuilder()
                .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 1 }).build() }
            suspend fun send(): Failure? = try { api.request("POST", "/api/v1/customers/me", "{}", access, 10); null }
                catch (error: AuthException) { error.failure }
            try {
                val running = async(Dispatchers.IO) { send() }
                assertTrue(received.await(5, TimeUnit.SECONDS))
                withContext(Dispatchers.IO) {
                    val queued = async(start = CoroutineStart.UNDISPATCHED) { send() }
                    assertEquals(1, client.dispatcher.queuedCallsCount())
                    api.cancelBefore(11)
                    releaseResponse.countDown()
                    assertEquals(Failure.STALE, running.await())
                    assertEquals(Failure.STALE, queued.await())
                }
                assertEquals(1, server.requestCount)
                api.logout(refresh, 11)
                assertEquals(2, server.requestCount)
            } finally {
                releaseResponse.countDown()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdownNow()
            }
        }
    }

    @Test fun invalidatedOrCancelledCallWaitingBeforeEnqueueCannotSendMutation() = runBlocking {
        for (cancel in listOf(false, true)) {
            MockWebServer().use { server ->
                server.start()
                val api = MobileHttpApi(server.url("/").toString(), true)
                val beforeAdmission = CountDownLatch(1)
                val release = CountDownLatch(1)
                val starts = AtomicInteger()
                val client = configure(api) { original -> original.newBuilder().eventListenerFactory { call ->
                    if (call.request().tag(Long::class.javaObjectType) == 10L) {
                        beforeAdmission.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                    }
                    object : EventListener() {
                        override fun callStart(call: Call) { starts.incrementAndGet() }
                    }
                }.build() }
                try {
                    val request = async(Dispatchers.IO) {
                        try { api.request("POST", "/api/v1/customers/me", "{}", access, 10); null } catch (error: AuthException) { error.failure }
                    }
                    try {
                        assertTrue(beforeAdmission.await(5, TimeUnit.SECONDS))
                        if (cancel) request.cancel() else {
                            api.cancelBefore(11)
                            api.cancelBefore(9)
                        }
                    } finally {
                        release.countDown()
                    }
                    request.join()
                    if (cancel) assertTrue(request.isCancelled) else assertEquals(Failure.STALE, request.await())
                    assertEquals(0, starts.get())
                    assertEquals(0, server.requestCount)

                    server.enqueue(MockResponse(code = 204))
                    api.logout(refresh, 11)
                    assertEquals(1, starts.get())
                    assertEquals(1, server.requestCount)
                    assertEquals("/api/v1/auth/logout", server.takeRequest().url.encodedPath)
                } finally {
                    client.connectionPool.evictAll()
                    client.dispatcher.executorService.shutdownNow()
                }
            }
        }
    }

    @Test fun cancellationAndOwnDeadlineFinishWhileDnsCallbackIsBlocked() = runBlocking {
        for (cancel in listOf(false, true)) {
            val api = MobileHttpApi("http://localhost:18139", true, requestTimeoutMillis = if (cancel) 25_000 else 1_000)
            val inDns = CountDownLatch(1)
            val release = CountDownLatch(1)
            val callback = CountDownLatch(1)
            val client = configure(api) { original -> original.newBuilder().dns(Dns {
                inDns.countDown()
                release.await()
                throw UnknownHostException("Released synthetic DNS")
            }).eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: java.io.IOException) { callback.countDown() }
            }).build() }
            try {
                val request = async(Dispatchers.IO) {
                    try { api.refresh(refresh, "s".repeat(43), 1); null } catch (error: AuthException) { error.failure }
                }
                assertTrue(inDns.await(5, TimeUnit.SECONDS))
                if (cancel) request.cancel()
                withTimeout(3_000) { request.join() }
                if (cancel) assertTrue(request.isCancelled) else assertEquals(Failure.NETWORK, request.await())
                assertEquals(1L, callback.count)
            } finally {
                release.countDown()
                assertTrue(callback.await(5, TimeUnit.SECONDS))
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdownNow()
            }
        }
    }

    @Test fun deviceAndRotationSecretsGoOnlyToTheirOwnEndpoints() = runTest {
        val device = object : eu.taxido.customer.core.security.DeviceTokenStore {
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

    @Test fun exactMobileTransportNeverMixesCredentialsCookiesOrCsrf() = runTest {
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
    @Test fun publicRideOptionsRequestNeverCarriesAuthorizationCookiesOrCsrfWhileOtherCallsStayAuthenticated() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json(tokens()).newBuilder().addHeader("Set-Cookie", "session=must-not-return; Path=/").build())
            api.login("test@example.test", "synthetic-password", 1)
            server.enqueue(json("""{"ok":true}""").newBuilder().addHeader("Set-Cookie", "estimate=must-not-return; Path=/").build())
            val body = """{"pickup":{"latitude":48.1,"longitude":17.1},"dropoff":{"latitude":48.2,"longitude":17.2}}"""
            assertEquals("""{"ok":true}""", api.rideOptions(body))
            server.enqueue(json(me)); api.me(access, 1)
            server.takeRequest()
            val estimate = server.takeRequest(); val identity = server.takeRequest()
            assertEquals("POST", estimate.method); assertEquals("/api/v1/public/ride-options", estimate.url.encodedPath)
            assertEquals(body, estimate.body!!.utf8())
            assertNull(estimate.headers["Authorization"]); assertNull(estimate.headers["Cookie"]); assertNull(estimate.headers["X-XSRF-TOKEN"])
            assertEquals("Bearer $access", identity.headers["Authorization"]) // other endpoints keep their authentication
            assertNull(identity.headers["Cookie"])
        }
    }
    @Test fun publicRideOptionsFailuresCarryTheServerCodeAndNoBody() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json("""{"code":"PUBLIC_ESTIMATES_DISABLED","message":"secret detail"}""", 404))
            try { api.rideOptions("{}"); fail("Expected failure") } catch (error: AuthException) {
                assertEquals("PUBLIC_ESTIMATES_DISABLED", error.code); assertFalse(error.toString().contains("secret"))
            }
        }
    }
    @Test fun statusMappingNeverExposesServerErrorBody() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            for ((code, reason) in mapOf(400 to Failure.BAD_REQUEST, 401 to Failure.UNAUTHORIZED, 403 to Failure.FORBIDDEN,
                409 to Failure.CONFLICT, 429 to Failure.RATE_LIMITED, 503 to Failure.UNAVAILABLE)) {
                server.enqueue(json("secret-error-body", code))
                expect(reason) { api.login("test@example.test", "password", 1) }
            }
        }
    }
    @Test fun malformedSuccessStatusContentTypeAndOversizedBodyAreRejected() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            for (response in listOf(MockResponse(code = 204), json("{}"), json(tokens(), 201),
                MockResponse(body = tokens()), json("a".repeat(65537)), json("[]"), json("not json"))) {
                server.enqueue(response); expect(Failure.PROTOCOL) { api.login("test@example.test", "password", 1) }
            }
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
    @Test fun refreshResponseLossHasNoTransportRetry() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
            expect(Failure.NETWORK) { api.refresh(refresh, "s".repeat(43), 1) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun timeoutDoesNotRetryOneUseCredential() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json(tokens()).newBuilder().headersDelay(30, TimeUnit.SECONDS).build())
            expect(Failure.NETWORK) { api.refresh(refresh, "s".repeat(43), 1) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun retryAfterZeroCannotReplayRefresh() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            server.enqueue(json("{}", 503).newBuilder().addHeader("Retry-After", "0").build())
            server.enqueue(json(tokens()))
            expect(Failure.UNAVAILABLE) { api.refresh(refresh, "s".repeat(43), 1) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun retryAfterZeroCannotReplayAnyBusinessMutation() = runTest {
        for (method in listOf("POST", "PATCH")) {
            MockWebServer().use { server ->
                server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
                server.enqueue(json("{}", 503).newBuilder().addHeader("Retry-After", "0").build())
                server.enqueue(json("{}"))
                expect(Failure.UNAVAILABLE) { api.request(method, "/api/v1/customers/me", "{}", access, 1) }
                assertEquals(1, server.requestCount)
            }
        }
    }
    @Test fun releaseRequiresHttpsAndExactApiScope() = runTest {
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
