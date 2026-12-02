package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.LogoutResult
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.push.*
import eu.taxido.mobile.core.push.PushOpenInbox.Admission.*
import eu.taxido.mobile.core.security.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class PushTest {
    private class OpenBlob : AtomicBlob {
        var data: ByteArray? = null
        var failWrite = false
        override fun read() = data
        override fun replace(bytes: ByteArray) { check(!failWrite); data = bytes }
        override fun delete() { data = null }
    }

    @Test fun clockRollbackCannotReadmitAPrunedEventInTheSameInbox() {
        clockRollbackCannotReadmitAPrunedEvent(reconstruct = false)
    }

    @Test fun clockRollbackCannotReadmitAPrunedEventAfterReconstruction() {
        clockRollbackCannotReadmitAPrunedEvent(reconstruct = true)
    }

    private fun clockRollbackCannotReadmitAPrunedEvent(reconstruct: Boolean) {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob()
        val inbox = PushOpenInbox(blob)
        val x = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        val y = x.copy(eventId = UUID.randomUUID(), expiresAt = now.plusSeconds(640))
        assertEquals(ADMITTED, inbox.admit(x, now))
        val oneRecordSize = blob.data!!.size
        assertEquals(ADMITTED, inbox.admit(y, now.plusSeconds(620)))
        assertEquals("Y replaces pruned X in the persisted records", oneRecordSize, blob.data!!.size)
        val reader = if (reconstruct) PushOpenInbox(blob) else inbox
        assertEquals("The original X must stay expired after the clock goes back", OUTSIDE_WINDOW, reader.admit(x, now.plusSeconds(21)))
        assertEquals(DUPLICATE, reader.admit(y, now.minusSeconds(3600)))
    }

    @Test fun openingAnEventHasOneWinnerAndSurvivesLedgerReconstruction() = runBlocking {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob()
        val signal = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        val inbox = PushOpenInbox(blob)
        val start = CompletableDeferred<Unit>()
        val attempts = List(12) { async(Dispatchers.Default) { start.await(); inbox.admit(signal, now) } }
        start.complete(Unit)
        val outcomes = attempts.awaitAll()
        assertEquals(1, outcomes.count { it == ADMITTED })
        assertEquals(11, outcomes.count { it == DUPLICATE })
        val restored = PushOpenInbox(blob)
        assertEquals(DUPLICATE, restored.admit(signal, now.plusSeconds(21)))
        assertEquals(DUPLICATE, restored.admit(signal.copy(offerId = UUID.randomUUID()), now))
        assertEquals(ADMITTED, restored.admit(signal.copy(contextId = UUID.randomUUID()), now))
        assertEquals(ADMITTED, restored.admit(signal.copy(eventId = UUID.randomUUID()), now))
    }

    @Test fun openLedgerKeepsLiveEntriesAtCapacityAndRejectsTooOldAndFutureEvents() {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob()
        val inbox = PushOpenInbox(blob)
        val signal = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        assertEquals(ADMITTED, inbox.admit(signal, now.plusSeconds(21))) // First tap during the post-expiry grace.
        repeat(63) { assertEquals(ADMITTED, inbox.admit(signal.copy(eventId = UUID.randomUUID()), now.plusSeconds(21))) }
        val fresh = signal.copy(eventId = UUID.randomUUID())
        val full = blob.data!!.copyOf()
        assertEquals(CAPACITY_FULL, inbox.admit(fresh, now.plusSeconds(21)))
        assertArrayEquals(full, blob.data)
        assertEquals(DUPLICATE, inbox.admit(signal, now.plusSeconds(619)))
        assertEquals(CAPACITY_FULL, inbox.admit(fresh, now.plusSeconds(20)))
        assertEquals(OUTSIDE_WINDOW, inbox.admit(signal, now.plusSeconds(620)))
        assertEquals(OUTSIDE_WINDOW, inbox.admit(fresh.copy(expiresAt = now.plusSeconds(1221)), now.plusSeconds(620)))
        assertEquals(ADMITTED, inbox.admit(fresh.copy(expiresAt = now.plusSeconds(1220)), now.plusSeconds(620)))
        assertEquals(53, blob.data!!.size)
    }

    @Test fun failedAdmissionStorageDoesNotAuthorizeATap() {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob().apply { failWrite = true }
        val inbox = PushOpenInbox(blob)
        val signal = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        assertEquals(STORAGE_ERROR, inbox.admit(signal, now))
        assertNull(blob.data)
        blob.failWrite = false
        blob.data = byteArrayOf(1, 0)
        assertEquals(STORAGE_ERROR, inbox.admit(signal, now))
        assertArrayEquals(byteArrayOf(1, 0), blob.data)
    }

    @Test fun validV1RecordsSurviveMigrationAndSmallClockRollback() {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val x = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        val hash = MessageDigest.getInstance("SHA-256").digest("${x.contextId}:${x.eventId}".toByteArray(Charsets.UTF_8))
        val v1 = ByteBuffer.allocate(41).put(1.toByte()).put(hash).putLong(now.plusSeconds(620).toEpochMilli()).array()
        val blob = OpenBlob().apply { data = v1 }
        val inbox = PushOpenInbox(blob)
        assertEquals(DUPLICATE, inbox.admit(x, now))
        assertArrayEquals(v1, blob.data)
        val y = x.copy(eventId = UUID.randomUUID())
        assertEquals(ADMITTED, inbox.admit(y, now.plusSeconds(2)))
        val migrated = blob.data!!
        assertEquals(2.toByte(), migrated[0])
        assertArrayEquals(hash, migrated.copyOfRange(9, 41))
        assertEquals(now.plusSeconds(620).toEpochMilli(), ByteBuffer.wrap(migrated).getLong(41))
        val restored = PushOpenInbox(blob)
        assertEquals(DUPLICATE, restored.admit(x, now.plusSeconds(1)))
        assertEquals(ADMITTED, restored.admit(y.copy(eventId = UUID.randomUUID()), now.plusSeconds(1)))
        assertEquals(now.plusSeconds(2).toEpochMilli(), ByteBuffer.wrap(blob.data!!).getLong(1))
    }

    @Test fun failedPruningWriteKeepsBothTheOldRecordsAndTheirBoundary() {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob()
        val inbox = PushOpenInbox(blob)
        val x = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        val y = x.copy(eventId = UUID.randomUUID(), expiresAt = now.plusSeconds(640))
        assertEquals(ADMITTED, inbox.admit(x, now))
        val before = blob.data!!.copyOf()
        blob.failWrite = true
        assertEquals(STORAGE_ERROR, inbox.admit(y, now.plusSeconds(620)))
        assertArrayEquals(before, blob.data)
        assertEquals(DUPLICATE, PushOpenInbox(blob).admit(x, now.plusSeconds(21)))
        blob.failWrite = false
        assertEquals(ADMITTED, inbox.admit(y, now.plusSeconds(620)))
        assertEquals(OUTSIDE_WINDOW, PushOpenInbox(blob).admit(x, now.plusSeconds(21)))
    }

    @Test fun corruptedWatermarkTruncationAndUnknownVersionFailClosed() {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob()
        val inbox = PushOpenInbox(blob)
        val x = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        assertEquals(ADMITTED, inbox.admit(x, now))
        val bytes = blob.data!!
        val corrupted = bytes.copyOf().apply { this[8] = (this[8].toInt() xor 1).toByte() }
        val truncated = bytes.copyOf(bytes.size - 1)
        val unsupported = bytes.copyOf().apply { this[0] = 3 }
        for (invalid in listOf(corrupted, truncated, unsupported)) {
            blob.data = invalid
            assertEquals(STORAGE_ERROR, PushOpenInbox(blob).admit(x.copy(eventId = UUID.randomUUID()), now))
            assertArrayEquals(invalid, blob.data)
        }
        blob.data = bytes
        assertEquals(OUTSIDE_WINDOW, inbox.admit(x.copy(expiresAt = Instant.MAX), now))
        assertArrayEquals(bytes, blob.data)
    }

    @Test fun concurrentPruningAndAdmissionCannotEvictLiveEventsOrOverflow() = runBlocking {
        val now = Instant.parse("2026-11-05T12:00:00Z")
        val blob = OpenBlob()
        val inbox = PushOpenInbox(blob)
        val x = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        val live = x.copy(expiresAt = now.plusSeconds(40))
        assertEquals(ADMITTED, inbox.admit(x, now))
        repeat(63) { assertEquals(ADMITTED, inbox.admit(live.copy(eventId = UUID.randomUUID()), now)) }
        val start = CompletableDeferred<Unit>()
        val others = List(8) {
            async(Dispatchers.Default) {
                start.await()
                inbox.admit(live.copy(eventId = UUID.randomUUID()), now.plusSeconds(620))
            }
        }
        val replay = async(Dispatchers.Default) { start.await(); inbox.admit(x, now.plusSeconds(21)) }
        start.complete(Unit)
        val results = others.awaitAll()
        assertEquals(1, results.count { it == ADMITTED })
        assertEquals(7, results.count { it == CAPACITY_FULL })
        assertTrue(replay.await() in setOf(DUPLICATE, OUTSIDE_WINDOW))
        assertEquals(2573, blob.data!!.size)
        assertEquals(OUTSIDE_WINDOW, inbox.admit(x, now.plusSeconds(21)))
    }

    private val account = DriverFixtures.account
    private val fid = "c" + "a".repeat(21)
    private val context = UUID.randomUUID()
    private val expiry = Instant.now().plusSeconds(20)
    private fun data() = mapOf("eventType" to "OFFER_AVAILABLE", "version" to "1", "eventId" to UUID.randomUUID().toString(),
        "offerId" to DriverFixtures.offer.toString(), "contextId" to context.toString(), "expiresAt" to expiry.toString(),
        "applicationId" to "eu.taxido.mobile.debug", "environment" to "test")
    private class Store : PushStore {
        var binding = PushBinding(UUID.randomUUID())
        override fun load() = binding
        override fun save(binding: PushBinding) { this.binding = binding }
    }
    private fun receipt() = """{"registrationId":"${UUID.randomUUID()}","generation":1,"active":true}"""
    private fun response(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private fun tokens() = """{"accessToken":"${"a".repeat(43)}","tokenType":"Bearer","expiresAt":"${Instant.now().plusSeconds(900)}","refreshToken":"${"r".repeat(43)}","refreshExpiresAt":"${Instant.now().plusSeconds(86400)}"}"""
    private fun me(id: UUID = account) = """{"accountId":"$id","email":"synthetic@example.test","roles":["DRIVER"]}"""
    @Test fun parserRejectsMalformedUnknownExpiredForeignAndOversizedLifetime() {
        val valid = data()
        assertNotNull(PushSignal.parse(valid, "eu.taxido.mobile.debug", "test", Instant.now()))
        for (bad in listOf(valid + ("version" to "2"), valid + ("eventType" to "ACCEPT"), valid + ("offerId" to "1-1-1-1-1"),
            valid + ("expiresAt" to Instant.now().minusSeconds(1).toString()), valid + ("expiresAt" to Instant.now().plusSeconds(601).toString()),
            valid + ("environment" to "production"), valid + ("applicationId" to "eu.taxido.mobile"), valid + ("phone" to "private")))
            assertNull(PushSignal.parse(bad, "eu.taxido.mobile.debug", "test", Instant.now()))
    }
    @Test fun mobilePutAndDeleteUseBearerNoIdentityAndNoCredentialReplay() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            val auth = AuthRepository(api, DriverFixtures.RefreshStore()); val store = Store()
            val registration = PushRegistration(auth, store, "eu.taxido.mobile.debug", "test")
            server.enqueue(response(tokens())); server.enqueue(response(me())); auth.login("synthetic@example.test", "synthetic")
            server.takeRequest(); server.takeRequest()
            server.enqueue(response(receipt())); registration.synchronize(fid, false)
            val put = server.takeRequest(); assertEquals("PUT", put.method); assertEquals("/api/v1/drivers/me/devices/${store.binding.installationId}", put.url.encodedPath)
            assertEquals("Bearer " + "a".repeat(43), put.headers["Authorization"]); assertNull(put.headers["Cookie"])
            val body = Json.parseToJsonElement(put.body!!.utf8()).jsonObject
            assertEquals(setOf("applicationId", "environment", "contextId", "firebaseInstallationId", "notificationsEnabled", "installationSecret"), body.keys)
            assertFalse(body.getValue("notificationsEnabled").jsonPrimitive.boolean); assertEquals(fid, body.getValue("firebaseInstallationId").jsonPrimitive.content)
            val signal = PushSignal(UUID.randomUUID(), DriverFixtures.offer, store.binding.contextId!!, expiry)
            assertTrue(registration.accepts(signal)); assertEquals(3, server.requestCount) // Reception performs no HTTP, especially no POST.
            auth.revokeDevice = { access, epoch ->
                registration.clearContext()
                api.request("DELETE", "/api/v1/drivers/me/devices/${store.binding.installationId}", null, access, epoch)
            }
            server.enqueue(response("""{"registrationId":"${UUID.randomUUID()}","generation":1,"active":false}""")); server.enqueue(MockResponse(code = 204))
            // Real HTTP must use real deadlines rather than runTest's automatically advanced clock.
            withContext(Dispatchers.IO) { auth.logout() }
            assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
            assertEquals("DELETE", server.takeRequest().method); assertEquals("POST", server.takeRequest().method)
            assertFalse(registration.accepts(signal)); assertNull(store.binding.contextId)
        }
    }
    @Test fun deniedRegistrationDoesNotClaimSuccessOrRetryMutations() = runBlocking {
        for (code in listOf(401, 403, 429, 503)) MockWebServer().use { server ->
            server.start(); val auth = AuthRepository(MobileHttpApi(server.url("/").toString(), true), DriverFixtures.RefreshStore()); val store = Store()
            val registration = PushRegistration(auth, store, "eu.taxido.mobile.debug", "test")
            server.enqueue(response(tokens())); server.enqueue(response(me())); auth.login("synthetic@example.test", "synthetic")
            server.enqueue(response("{}", code))
            if (code == 401) { server.enqueue(response(tokens())); server.enqueue(response(me())) }
            try { registration.synchronize(fid, true); fail() } catch (_: AuthException) { }
            assertNull(store.binding.contextId)
            val requests = (1..server.requestCount).map { server.takeRequest() }
            assertEquals(1, requests.count { it.method == "PUT" }); assertEquals(1, requests.count { it.method == "POST" && it.url.encodedPath.endsWith("login") })
        }
    }
    @Test fun rotationAndAccountSwitchNeverAcceptTheOldContext() = runTest {
        val delegate = DriverFixtures.Api()
        val next = receipt().replaceFirst("{", """{"metadata":{"hint":true},""")
        val api = object : AuthApi by delegate {
            override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?) = next
        }
        val auth = AuthRepository(api, DriverFixtures.RefreshStore()); val store = Store()
        val registration = PushRegistration(auth, store, "eu.taxido.mobile.debug", "test")
        auth.login("synthetic@example.test", "synthetic"); registration.synchronize(fid, true)
        val first = store.binding; val signal = PushSignal(UUID.randomUUID(), DriverFixtures.offer, first.contextId!!, expiry)
        registration.synchronize("d" + "b".repeat(21), true); assertEquals(first.contextId, store.binding.contextId); assertEquals(first.installationId, store.binding.installationId)
        auth.logout(); assertFalse(registration.accepts(signal))
        delegate.identity = delegate.identity.copy(accountId = UUID.randomUUID())
        auth.login("other@example.test", "synthetic"); assertFalse(registration.accepts(signal)); registration.synchronize(fid, true)
        assertNotEquals(first.contextId, store.binding.contextId); assertEquals(first.installationId, store.binding.installationId); assertFalse(registration.accepts(signal))
        delegate.identity = delegate.identity.copy(roles = setOf(Role.CUSTOMER)); auth.revalidate()
        assertFalse(registration.accepts(PushSignal(UUID.randomUUID(), DriverFixtures.offer, store.binding.contextId!!, expiry)))
    }
    @Test fun responseFromAnOldEpochCannotPublishRouting() = runTest {
        val delegate = DriverFixtures.Api(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val api = object : AuthApi by delegate {
            override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
                entered.complete(Unit); release.await(); return receipt()
            }
        }
        val auth = AuthRepository(api, DriverFixtures.RefreshStore()); val store = Store()
        val registration = PushRegistration(auth, store, "eu.taxido.mobile.debug", "test"); auth.login("a@example.test", "synthetic")
        val request = async { try { registration.synchronize(fid, true); false } catch (e: AuthException) { e.failure == Failure.STALE } }
        entered.await(); auth.logout(); release.complete(Unit); assertTrue(request.await()); assertNull(store.binding.accountId)
    }
    @Test fun encryptedRoutingStoreSurvivesRecreationAndRejectsTampering() {
        val blob = object : AtomicBlob {
            var bytes: ByteArray? = null
            override fun read() = bytes
            override fun replace(bytes: ByteArray) { this.bytes = bytes }
            override fun delete() { bytes = null }
        }
        val keys = object : SecretKeyProvider {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            override fun get() = key
            override fun delete() { }
        }
        val store = EncryptedPushStore(blob, keys); val installation = store.load().installationId
        store.save(PushBinding(installation, account, context, fid)); assertFalse(blob.bytes!!.toString(Charsets.UTF_8).contains(fid))
        assertEquals(context, EncryptedPushStore(blob, keys).load().contextId); assertEquals("PushBinding[redacted]", store.load().toString())
        blob.bytes!![20] = (blob.bytes!![20].toInt() xor 1).toByte()
        try { store.load(); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
    }
    @Test fun dedupSurvivesRecreationAndRemainsBounded() {
        val blob = object : AtomicBlob {
            var bytes: ByteArray? = null
            override fun read() = bytes
            override fun replace(bytes: ByteArray) { this.bytes = bytes }
            override fun delete() { bytes = null }
        }
        val now = Instant.now(); val signal = PushSignal(UUID.randomUUID(), DriverFixtures.offer, context, now.plusSeconds(20))
        assertTrue(PushInbox(blob).record(signal, now)); assertFalse(PushInbox(blob).record(signal, now))
        for (i in 1..100) assertTrue(PushInbox(blob).record(signal.copy(eventId = UUID.randomUUID()), now))
        assertEquals(1537, blob.bytes!!.size)
        assertTrue(PushInbox(blob).record(signal.copy(eventId = UUID.randomUUID(), expiresAt = now.plusSeconds(40)), now.plusSeconds(21)))
        assertEquals(25, blob.bytes!!.size)
    }
}
