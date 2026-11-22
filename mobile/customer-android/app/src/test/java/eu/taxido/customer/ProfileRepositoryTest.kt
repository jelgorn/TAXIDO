package eu.taxido.customer

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.profile.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ProfileRepositoryTest {
    private suspend fun failure(expected: Failure, block: suspend () -> Unit) {
        try { block(); fail("Expected failure") } catch (error: AuthException) { assertEquals(expected, error.failure) }
    }
    @Test fun onlyDocumented404MeansOnboardingOtherFailuresRemainErrors() = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val repo = ProfileRepository(auth); val epoch = auth.state.value.epoch
        api.respond = { _, _ -> throw AuthException(Failure.NOT_FOUND, "CUSTOMER_NOT_FOUND") }
        assertNull(repo.load(epoch))
        for (reason in listOf(Failure.NOT_FOUND, Failure.FORBIDDEN, Failure.CONFLICT, Failure.RATE_LIMITED, Failure.UNAVAILABLE, Failure.NETWORK)) {
            api.respond = { _, _ -> throw AuthException(reason) }
            failure(reason) { repo.load(epoch) }
        }
    }
    @Test fun unicodeProfileCreateAndPatchOmitUnchangedFieldsAndNeverEmitNull() = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val repo = ProfileRepository(auth); val epoch = auth.state.value.epoch
        val created = repo.save(ProfileJson.parse(profileBody).form(), null, epoch)
        assertTrue(created.confirmed); assertEquals("Žofia", created.profile!!.firstName)
        api.respond = { _, _ -> profileBody.replace("Žofia", "Zuzana") }
        val saved = repo.save(created.profile.form().copy(firstName = "Zuzana"), created.profile, epoch)
        assertTrue(saved.confirmed)
        assertEquals("{\"firstName\":\"Zuzana\"}", api.bodies.last())
        assertFalse(api.bodies.last()!!.contains("null")); assertEquals(2, api.mutations)
    }
    @Test fun uncertainWritesOnlyReconcileWithGetAndNeverClaimConfirmedSuccess() = runTest {
        for (previous in listOf(null, ProfileJson.parse(profileBody))) {
            val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
            api.respond = { method, _ -> if (method == "GET") profileBody else throw AuthException(Failure.NETWORK) }
            val result = ProfileRepository(auth).save(ProfileJson.parse(profileBody).form(), previous, auth.state.value.epoch)
            assertFalse(result.confirmed); assertNotNull(result.profile)
            assertEquals(1, api.mutations); assertEquals(1, api.reads)
        }
    }
    @Test fun wrongOwnerAndMalformedServerDtosNeverPopulateProfile() = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val repo = ProfileRepository(auth); val epoch = auth.state.value.epoch
        for (body in listOf("{}", "[]", profileBody.replace(customer.accountId.toString(), UUID.randomUUID().toString()),
            profileBody.replace("\"sk\"", "null"), profileBody.replace("+421900000001", "123"))) {
            api.respond = { _, _ -> body }; failure(Failure.PROTOCOL) { repo.load(epoch) }
        }
    }
    @Test fun lateProfileReadAfterAccountSwitchCannotEnterTheNewAccount() = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val epoch = auth.state.value.epoch; val repo = ProfileRepository(auth)
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.respond = { _, _ -> started.complete(Unit); release.await(); profileBody }
        val pending = async { failure(Failure.STALE) { repo.load(epoch) } }; started.await()
        api.identity = customer.copy(accountId = UUID.randomUUID(), email = "other@example.test")
        auth.login(api.identity.email, "synthetic-password")
        release.complete(Unit); pending.await()
        assertEquals(api.identity, auth.state.value.identity)
    }
    @Test fun validationMatchesNamePhoneLanguageAndUtf16Limits() {
        val form = ProfileJson.parse(profileBody).form()
        assertTrue(form.valid()); assertTrue(form.copy(firstName = "á".repeat(100)).valid())
        for (invalid in listOf(form.copy(firstName = "á".repeat(101)), form.copy(firstName = "A\nB"),
            form.copy(phoneNumber = "+01234567"), form.copy(phoneNumber = "+123456"), form.copy(preferredLanguage = "de"))) assertFalse(invalid.valid())
        assertFalse(form.toString().contains(form.phoneNumber))
        assertFalse(ProfileJson.parse(profileBody).toString().contains("Žofia"))
    }
}
