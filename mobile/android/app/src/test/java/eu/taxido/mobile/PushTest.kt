package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.push.*
import eu.taxido.mobile.core.security.*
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
    @Test fun mobilePutAndDeleteUseBearerNoIdentityAndNoCredentialReplay() = runTest {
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
            auth.logout(); assertEquals("DELETE", server.takeRequest().method); assertEquals("POST", server.takeRequest().method)
            assertFalse(registration.accepts(signal)); assertNull(store.binding.contextId)
        }
    }
    @Test fun deniedRegistrationDoesNotClaimSuccessOrRetryMutations() = runTest {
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
        val delegate = DriverFixtures.Api(); var next = receipt()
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
