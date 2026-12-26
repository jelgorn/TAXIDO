package eu.taxido.mobile

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.feature.registration.*
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class RegistrationTest {
    @Test fun phoneBecomesE164OrNothing() {
        assertEquals("+421900000000", e164("+421", "0900 000 000"))
        assertEquals("+421900000000", e164("00421", "900-000-000"))
        assertEquals("+420700000000", fullPhone("+421", "+420 700 000 000"))
        assertNull(e164("421", "900000000"))
        assertNull(fullPhone("+421", "abc"))
        assertEquals("+421" to "900000000", splitPhone("+421900000000"))
    }

    @Test fun aResumedDraftContinuesAtTheFirstMissingStep() {
        val empty = Registration.parse("""{"email":"a@example.test","firstName":null,"lastName":null,"phone":null,
            "termsAccepted":false,"vehicle":null,"files":{},"completed":false}""")
        assertEquals(RegistrationStep.PERSONAL, empty.resumeStep())
        val draft = empty.copy(firstName = "A", lastName = "B", phone = "+421900000000", termsAccepted = true,
            files = mapOf(PhotoKind.PROFILE to "1", PhotoKind.LICENCE_FRONT to "2"))
        assertEquals(RegistrationStep.LICENCE, draft.resumeStep())
        val stored = Registration.parse("""{"email":"a@example.test","firstName":"A","lastName":"B","phone":"+421900000000",
            "termsAccepted":true,"vehicle":{"brand":"X","model":"Y","year":2022,"color":"Z","plate":"BA000AA","seats":4},
            "files":{"PROFILE":"1","LICENCE_FRONT":"2","LICENCE_BACK":"3","VEHICLE":"4"},"completed":true}""")
        assertTrue(stored.completed)
        assertEquals("2022", stored.vehicle?.year)
        assertTrue(RegistrationStep.entries.all(stored::done))
        assertThrows(AuthException::class.java) { Registration.parse("{}") }
    }

    @Test fun vehicleInputIsCheckedBeforeSending() {
        assertEquals(setOf("brand", "model", "year", "color", "plate", "seats"), RegistrationVehicle().errors(2026).keys)
        assertTrue(RegistrationVehicle("X", "Y", "2027", "Z", "BA 000-AA", "8").errors(2026).isEmpty())
    }

    @Test fun cropStaysInsideThePhoto() {
        assertEquals(CropArea(200, 0, 600), cropArea(1000, 600, 300f, 1f, 0f, 0f))
        val (x, y) = clampPan(1000, 600, 300f, 2f, 9999f, -9999f)
        assertEquals(CropArea(0, 300, 300), cropArea(1000, 600, 300f, 2f, x, y))
    }

    @Test fun interruptedUploadIsReportedAndTheSameBytesCanBeSentAgain() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi("http://127.0.0.1:${server.port}/", true)
            val jpeg = ByteArray(100_000) { 7 }
            server.enqueue(MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build())
            val failed = runCatching { api.upload(PhotoKind.VEHICLE.path, jpeg, "access", 1, {}) }.exceptionOrNull()
            assertEquals(Failure.NETWORK, (failed as AuthException).failure)
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("{}").build())
            var sent = 0f
            assertEquals("{}", api.upload(PhotoKind.VEHICLE.path, jpeg, "access", 1) { sent = it })
            assertEquals(1f, sent)
            server.takeRequest()
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("image/jpeg", request.headers["Content-Type"])
            assertEquals(jpeg.size.toLong(), request.bodySize)
        }
    }

    @Test fun aRefusedPhotoIsToldApartFromAFailedUpload() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi("http://127.0.0.1:${server.port}/", true)
            for ((code, failure) in listOf(400 to Failure.BAD_REQUEST, 413 to Failure.BAD_REQUEST, 415 to Failure.BAD_REQUEST,
                429 to Failure.RATE_LIMITED, 503 to Failure.UNAVAILABLE)) {
                // The ingress answers 413 with an HTML page, not with the JSON of the backend.
                server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "text/html").body("<html></html>").build())
                val failed = runCatching { api.upload(PhotoKind.PROFILE.path, ByteArray(10), "access", 1, {}) }.exceptionOrNull()
                assertEquals("$code", failure, (failed as AuthException).failure)
            }
        }
        assertTrue(photoError(Failure.BAD_REQUEST).startsWith("Túto fotografiu nemožno použiť."))
        assertEquals(4, listOf(Failure.BAD_REQUEST, Failure.RATE_LIMITED, Failure.NETWORK, Failure.UNAVAILABLE).map(::photoError).toSet().size)
    }

    private val token = "s".repeat(43)
    private val right = "c".repeat(43)
    private class Kept(@Volatile var value: PendingRegistration? = null) : PendingRegistrationStore {
        override fun load() = value
        override fun save(value: PendingRegistration?) { this.value = value }
    }

    @Test fun theEmailIsProvenBeforeThePasswordAndARestartContinues() = runBlocking {
        val calls = mutableListOf<String>()
        val store = Kept()
        val post: AnonymousPost = { path, body ->
            calls += path; assertFalse(body.contains("password"))
            when (path.substringAfterLast('/')) {
                "registration" -> """{"registrationToken":"$token","expiresAt":"2099-01-01T00:00:00Z"}"""
                "verify" -> """{"completionToken":"$right","expiresAt":"2099-01-01T00:00:00Z"}"""
                else -> ""
            }
        }
        RegistrationAccount(post, store = store).run {
            assertFalse(active); start(" driver@example.test "); assertTrue(active); assertNull(pending!!.completionToken); resend()
        }
        RegistrationAccount(post, store = store).verify("012345")
        val signed = mutableListOf<Pair<PendingRegistration, String>>()
        val last = RegistrationAccount(post, { started, password -> signed += started to password; null }, store)
        assertTrue(last.active); last.complete("synthetic-password")
        assertEquals("driver@example.test", signed.single().first.email); assertEquals(right, signed.single().first.completionToken)
        assertFalse(last.active); assertNull(store.value)
        assertEquals(listOf("registration", "resend", "verify"), calls.map { it.substringAfterLast('/') })
    }

    @Test fun aRefusedPasswordStepReturnsToTheStepThatCanStillSucceed() = runBlocking {
        for ((failure, step) in listOf(Failure.BAD_REQUEST to "code", Failure.CONFLICT to "login", Failure.NETWORK to "password")) {
            val store = Kept(PendingRegistration("driver@example.test", token, Long.MAX_VALUE, right))
            val account = RegistrationAccount(signIn = { _, _ -> failure }, store = store)
            account.complete("synthetic-password")
            assertEquals(step, if (!account.active) "login" else if (account.pending?.completionToken == null) "code" else "password")
            assertEquals(account.pending, store.value); assertEquals(step == "code", account.notice != null)
        }
        val store = Kept(PendingRegistration("driver@example.test", token, Long.MAX_VALUE))
        val expired = RegistrationAccount({ _, _ -> throw AuthException(Failure.BAD_REQUEST) }, store = store)
        assertThrows(AuthException::class.java) { runBlocking { expired.verify("012345") } }; assertNotNull(expired.pending)
        expired.resend(); assertNull(store.value); assertTrue(expired.active); assertNotNull(expired.notice)
    }

    @Test fun aStoredRegistrationIsEncryptedAndExpires() {
        var bytes: ByteArray? = null
        val blob = object : eu.taxido.mobile.core.security.AtomicBlob {
            override fun read() = bytes
            override fun replace(value: ByteArray) { bytes = value }
            override fun delete() { bytes = null }
        }
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 1 }, "AES")
        var now = 0L
        val store = EncryptedPendingRegistrationStore(blob, object : eu.taxido.mobile.core.security.SecretKeyProvider {
            override fun get() = key
            override fun delete() {}
        }) { now }
        val value = PendingRegistration("driver@example.test", token, 1000, right)
        store.save(value); assertEquals(value, store.load())
        assertFalse(bytes!!.toString(Charsets.ISO_8859_1).contains("example")); assertFalse(value.toString().contains("example"))
        now = 1000; assertNull(store.load()); assertNull(bytes)
    }

    @Test fun onlyAllowListedRequestsGoOutWithoutASession() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi("http://127.0.0.1:${server.port}/", true)
            server.enqueue(MockResponse.Builder().code(202).build())
            api.anonymous("/api/v1/auth/password-reset/request", emailBody("a@example.test"), 1)
            assertNull(server.takeRequest().headers["Authorization"])
            val started = """{"registrationToken":"$token","expiresAt":"2099-01-01T00:00:00Z"}"""
            server.enqueue(MockResponse.Builder().code(202).addHeader("Content-Type", "application/json").body(started).build())
            assertEquals(started, api.anonymous("/api/v1/auth/registration", emailBody("a@example.test"), 1))
            server.enqueue(MockResponse.Builder().code(202).build())
            assertEquals("", api.anonymous("/api/v1/auth/registration/resend", "{}", 1))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.anonymous("/api/v1/auth/registration/complete", "{}", 1) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.anonymous("/api/v1/bookings", "{}", 1) } }
        }
        Unit
    }
}
