package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.LogoutResult
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import java.net.InetAddress
import java.net.UnknownHostException
import java.io.Closeable
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.*
import org.junit.Test

class HttpTransportDeadlineTest {
    @Test fun anIdleConnectionIsDroppedBeforeThePeerClosesItSoTheNextReadDoesNotFail() = runBlocking {
        java.net.ServerSocket(0).use { server ->
            val accepted = AtomicInteger()
            val both = CountDownLatch(2)
            // Like a relay or proxy: answers keep-alive requests and closes a connection that stays idle.
            Thread {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    accepted.incrementAndGet()
                    Thread { runCatching { socket.use {
                        it.soTimeout = 1_000
                        val input = it.getInputStream()
                        while (true) {
                            val head = StringBuilder()
                            while (!head.endsWith("\r\n\r\n")) {
                                val next = input.read(); if (next < 0) return@use
                                head.append(next.toChar())
                            }
                            both.countDown(); both.await(2, TimeUnit.SECONDS)
                            it.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: 2\r\n\r\n{}").toByteArray())
                        }
                    } } }.start()
                }
            }.apply { isDaemon = true }.start()
            val api = MobileHttpApi("http://127.0.0.1:${server.localPort}/", true, idleConnectionMillis = 200)
            suspend fun read() = api.request("GET", "/api/v1/drivers/me/readiness", null, "synthetic", 1, null)
            (1..2).map { async(Dispatchers.IO) { read() } }.awaitAll()
            // Beyond the peer's idle limit and OkHttp's ten-second window without a health check for GET.
            delay(11_000)
            assertEquals("{}", read())
            assertEquals(3, accepted.get())
        }
    }

    private fun configure(api: MobileHttpApi, change: (OkHttpClient) -> OkHttpClient): OkHttpClient {
        val field = MobileHttpApi::class.java.getDeclaredField("client").apply { isAccessible = true }
        return change(field.get(api) as OkHttpClient).also { field.set(api, it) }
    }
    private class DnsWait : Dns {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun lookup(hostname: String): List<InetAddress> {
            entered.countDown()
            release.await()
            throw UnknownHostException("Released synthetic DNS")
        }
    }
    private inner class PendingHttp : Closeable {
        val dns = DnsWait()
        val cancelled = CountDownLatch(1)
        val callback = CountDownLatch(1)
        val starts = AtomicInteger()
        val api = MobileHttpApi("http://localhost:18139", true, requestTimeoutMillis = 1_000)
        val client = configure(api) { original -> original.newBuilder().dns(dns)
            .callTimeout(5, TimeUnit.SECONDS).eventListener(object : EventListener() {
                override fun callStart(call: Call) { starts.incrementAndGet() }
                override fun canceled(call: Call) { cancelled.countDown() }
                override fun callFailed(call: Call, ioe: java.io.IOException) { callback.countDown() }
            }).build() }
        override fun close() {
            dns.release.countDown()
            if (starts.get() > 0) assertTrue(callback.await(5, TimeUnit.SECONDS))
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }
    private class RefreshStorage {
        @Volatile var bytes: ByteArray? = null
        private var key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val blob = object : AtomicBlob {
            override fun read() = bytes
            override fun replace(bytes: ByteArray) { this@RefreshStorage.bytes = bytes }
            override fun delete() { bytes = null }
        }
        private val keys = object : SecretKeyProvider {
            override fun get() = key
            override fun delete() { key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        }
        fun store() = EncryptedSessionStore(blob, keys)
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
            suspend fun send(): Failure? = try { api.request("POST", "/api/v1/drivers/me/offers/test/accept", "{}", "a".repeat(43), 10); null }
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
                api.logout("r".repeat(43), 11)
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
                        try { api.request("POST", "/api/v1/drivers/me/offers/test/accept", "{}", "a".repeat(43), 10); null } catch (error: AuthException) { error.failure }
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
                    api.logout("r".repeat(43), 11)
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

    @Test fun cancellationInsideDriverAdmissionDoesNotEnqueue() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val starts = AtomicInteger()
            val client = configure(api) { original -> original.newBuilder().eventListener(object : EventListener() {
                override fun callStart(call: Call) { starts.incrementAndGet() }
            }).build() }
            try {
                var visited = false
                val request = launch {
                    val owner = currentCoroutineContext().job
                    api.requestChecked("PUT", "/api/v1/drivers/me/location", "{}", "a".repeat(43), 1, null) {
                        visited = true
                        owner.cancel()
                    }
                }
                request.join()
                assertTrue(visited)
                assertTrue(request.isCancelled)
                assertEquals(0, starts.get())
                assertEquals(0, server.requestCount)
            } finally {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdownNow()
            }
        }
    }

    @Test fun nestedDeadlineFinishesNonCancellableAwaitWithoutAnyCallback() = runBlocking {
        PendingHttp().use { pending ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val outcome = CompletableDeferred<Failure>()
            try {
                val request = scope.launch { withContext(NonCancellable) {
                    try { pending.api.me("a".repeat(43), 1); fail("Expected deadline") }
                    catch (error: AuthException) { outcome.complete(error.failure) }
                } }
                assertTrue(pending.dns.entered.await(5, TimeUnit.SECONDS))
                scope.cancel()
                assertEquals(Failure.NETWORK, withTimeout(3_000) { outcome.await() })
                withTimeout(3_000) { request.join() }
                assertEquals(0L, pending.cancelled.count)
                assertEquals(1L, pending.callback.count)
                assertEquals(1L, pending.dns.release.count)
                assertEquals(1, pending.starts.get())
            } finally { pending.dns.release.countDown(); scope.cancel(); withTimeout(5_000) { scope.coroutineContext.job.join() } }
        }
    }

    @Test fun parentCancellationAndOuterTimeoutAreNotOwnedNetworkDeadlines() = runBlocking {
        for (outerTimeout in listOf(false, true)) PendingHttp().use { pending ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val outcome = CompletableDeferred<Throwable>()
            try {
                val request = scope.launch {
                    try {
                        if (outerTimeout) withTimeout(200) { pending.api.me("a".repeat(43), 1) }
                        else pending.api.me("a".repeat(43), 1)
                        fail("Expected cancellation")
                    } catch (error: Throwable) { outcome.complete(error) }
                }
                assertTrue(pending.dns.entered.await(5, TimeUnit.SECONDS))
                if (!outerTimeout) request.cancel(CancellationException("Synthetic owner cancellation"))
                val error = withTimeout(3_000) { outcome.await() }
                assertTrue(error is CancellationException)
                if (outerTimeout) assertTrue(error is TimeoutCancellationException)
                else assertEquals("Synthetic owner cancellation", error.message)
                assertEquals(0L, pending.cancelled.count)
                assertEquals(1L, pending.callback.count)
                withTimeout(3_000) { request.join() }
            } finally { pending.dns.release.countDown(); scope.cancel(); withTimeout(5_000) { scope.coroutineContext.job.join() } }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun successAndDeadlineOrderingClosesLateResponseWithoutDoubleCompletion() = runBlocking {
        for (order in listOf("success", "timeout", "race")) {
            val scheduler = TestCoroutineScheduler()
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val crashes = AtomicReference<Throwable>()
            val calls = AtomicInteger()
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "deadline-test-http").apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error -> crashes.set(error) } }
            }
            val api = MobileHttpApi("http://localhost:18139", true, requestTimeoutMillis = 1_000)
            val body = object : ResponseBody() {
                private val source = object : Source {
                    private val data = Buffer().writeUtf8("""{"accountId":"23e4567e-e89b-12d3-a456-426614174000","email":"driver@example.test","roles":["DRIVER"]}""")
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        entered.countDown(); release.await(); return data.read(sink, byteCount)
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() { closed.countDown() }
                }.buffer()
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength() = -1L
                override fun source() = source
            }
            val client = configure(api) { original -> original.newBuilder().dispatcher(okhttp3.Dispatcher(executor))
                .addInterceptor { chain -> calls.incrementAndGet(); Response.Builder().request(chain.request())
                    .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build() }.build() }
            try {
                val result = scope.async {
                    try { api.me("a".repeat(43), 1).email }
                    catch (error: AuthException) { error.failure.name }
                }
                scheduler.runCurrent()
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                when (order) {
                    "success" -> { release.countDown(); assertTrue(closed.await(5, TimeUnit.SECONDS)); executor.submit {}.get(5, TimeUnit.SECONDS); scheduler.runCurrent() }
                    "timeout" -> { scheduler.advanceTimeBy(1_000); scheduler.runCurrent(); assertTrue(result.isCompleted); release.countDown() }
                    else -> { release.countDown(); scheduler.advanceTimeBy(1_000); scheduler.runCurrent() }
                }
                assertTrue(closed.await(5, TimeUnit.SECONDS))
                executor.submit {}.get(5, TimeUnit.SECONDS)
                scheduler.runCurrent()
                val value = result.await()
                if (order == "success") assertEquals("driver@example.test", value)
                else if (order == "timeout") assertEquals(Failure.NETWORK.name, value)
                else assertTrue(value in listOf("driver@example.test", Failure.NETWORK.name))
                assertNull(crashes.get())
                assertEquals(1, calls.get())
            } finally {
                release.countDown(); scope.cancel(); scheduler.runCurrent()
                client.connectionPool.evictAll(); executor.shutdownNow()
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun postTimeoutDoesNotReplayAndLogoutTimeoutRemainsUnconfirmed() = runBlocking {
        for (logout in listOf(false, true)) MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true, requestTimeoutMillis = 1_000)
            val storage = RefreshStorage()
            val auth = AuthRepository(api, storage.store())
            if (logout) {
                server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(AuthJson.body(
                    "accessToken" to "a".repeat(43), "tokenType" to "Bearer", "expiresAt" to Instant.now().plusSeconds(900).toString(),
                    "refreshToken" to "r".repeat(43), "refreshExpiresAt" to Instant.now().plusSeconds(86400).toString())).build())
                server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"accountId":"23e4567e-e89b-12d3-a456-426614174000","email":"driver@example.test","roles":["DRIVER"]}""").build())
                auth.login("driver@example.test", "synthetic")
                server.takeRequest(); server.takeRequest()
            }
            server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).code(if (logout) 204 else 200).build())
            if (logout) {
                auth.logout()
                assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
                assertEquals(Failure.NETWORK, auth.state.value.failure)
                assertNull(auth.state.value.logoutResult)
                assertEquals(Recovery.LOGOUT_PENDING, storage.store().load()!!.recovery)
                val restarted = AuthRepository(api, storage.store()); restarted.bootstrap()
                assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, restarted.state.value.status)
            } else {
                try { api.request("POST", "/api/v1/bookings", "{}", "a".repeat(43), 1); fail("Expected deadline") }
                catch (error: AuthException) { assertEquals(Failure.NETWORK, error.failure) }
            }
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("POST", request.method)
            assertEquals(if (logout) 3 else 1, server.requestCount)
        }
    }

    @Test fun blockedMeDnsCannotKeepRefreshMutexOrPreventLogoutCleanup() = runBlocking {
        val blockDns = AtomicBoolean()
        val dnsEntered = CountDownLatch(1)
        val dnsRelease = CountDownLatch(1)
        val lateCallback = CountDownLatch(1)
        val refreshes = AtomicInteger()
        val logouts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storage = RefreshStorage()
        val oldRefresh = "r".repeat(43)
        val rotatedRefresh = "s".repeat(43)
        fun tokens(refresh: String) = AuthJson.body("accessToken" to (if (refresh == oldRefresh) "a" else "b").repeat(43), "tokenType" to "Bearer",
            "expiresAt" to Instant.now().plusSeconds(900).toString(), "refreshToken" to refresh,
            "refreshExpiresAt" to Instant.now().plusSeconds(86400).toString())
        fun response(body: String, code: Int = 200) = MockResponse.Builder().code(code)
            .addHeader("Content-Type", "application/json").body(body).build()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/api/v1/auth/login" -> response(tokens(oldRefresh))
                    "/api/v1/auth/refresh" -> {
                        refreshes.incrementAndGet()
                        blockDns.set(true)
                        response(tokens(rotatedRefresh)).newBuilder().addHeader("Connection", "close").build()
                    }
                    "/api/v1/auth/me" -> response("""{"accountId":"23e4567e-e89b-12d3-a456-426614174000","email":"driver@example.test","roles":["DRIVER"]}""")
                    "/api/v1/auth/logout" -> {
                        assertEquals(AuthJson.body("refreshToken" to rotatedRefresh), request.body!!.utf8())
                        logouts.incrementAndGet()
                        MockResponse(code = 204)
                    }
                    else -> response("{}", 401)
                }
            }
            server.start()
            val api = MobileHttpApi("http://localhost:${server.port}", true, requestTimeoutMillis = 1_000)
            val field = MobileHttpApi::class.java.getDeclaredField("client").apply { isAccessible = true }
            val client = (field.get(api) as OkHttpClient).newBuilder()
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (blockDns.compareAndSet(true, false)) {
                            dnsEntered.countDown()
                            dnsRelease.await()
                        }
                        return listOf(InetAddress.getLoopbackAddress())
                    }
                })
                .eventListener(object : EventListener() {
                    override fun callStart(call: Call) {
                        if (call.request().url.encodedPath.endsWith("/me") && blockDns.get())
                            call.timeout().timeout(150, TimeUnit.MILLISECONDS)
                    }
                    override fun callFailed(call: Call, ioe: java.io.IOException) {
                        if (dnsEntered.count == 0L && call.request().url.encodedPath.endsWith("/me")) lateCallback.countDown()
                    }
                }).build()
            field.set(api, client)
            try {
                val auth = AuthRepository(api, storage.store())
                auth.login("driver@example.test", "synthetic-password")
                val request = scope.async {
                    try { auth.request("GET", "/api/v1/drivers/me"); null }
                    catch (error: AuthException) { error.failure }
                }
                assertTrue("/me did not reach controlled DNS", dnsEntered.await(5, TimeUnit.SECONDS))
                assertEquals(1, refreshes.get())
                assertEquals(Recovery.READY, storage.store().load()!!.recovery)
                assertTrue(storage.store().load()!!.token == rotatedRefresh)
                val logout = scope.async { auth.logout() }
                withTimeout(2_000) { auth.state.first { it.status == SessionStatus.LOGGING_OUT } }
                assertFalse(logout.isCompleted)
                val completed = withTimeoutOrNull(3_000) { request.await(); logout.await(); true }
                assertEquals("Transport await retained auth mutex while DNS stayed blocked", true, completed)
                assertEquals(1L, dnsRelease.count)
                assertEquals(Failure.NETWORK, request.await())
                assertEquals(1, logouts.get())
                assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
                val restarted = AuthRepository(api, storage.store())
                restarted.bootstrap()
                assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status)
                assertEquals(1, refreshes.get())
                dnsRelease.countDown()
                assertTrue("Late callback did not finish", lateCallback.await(5, TimeUnit.SECONDS))
                assertNull(auth.state.value.identity)
                assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
            } finally {
                dnsRelease.countDown()
                scope.cancel()
                withTimeout(5_000) { scope.coroutineContext.job.join() }
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdownNow()
            }
        }
    }
}
