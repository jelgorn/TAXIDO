package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.authentication.*
import eu.taxido.customer.feature.profile.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountProfilePresentationTest {
    private class Accounts : AccountApi {
        val calls = mutableListOf<String>()
        var failure: Failure? = null
        var hold: CompletableDeferred<Unit>? = null
        private suspend fun call(name: String) { synchronized(calls) { calls += name }; hold?.await(); failure?.let { throw AuthException(it) } }
        override suspend fun register(email: String, password: String, epoch: Long) = call("register")
        override suspend fun verify(email: String, code: String, epoch: Long) = call("verify")
        override suspend fun resend(email: String, epoch: Long) = call("resend")
        override suspend fun requestReset(email: String, epoch: Long) = call("request")
        override suspend fun confirmReset(token: String, password: String, epoch: Long) = call("confirm")
    }
    private fun withModels(test: suspend TestScope.(CustomerApi, AuthRepository, Accounts, AccountViewModel, ProfileViewModel) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); val accounts = Accounts()
        auth.bootstrap()
        val account = AccountViewModel(auth, AccountRepository(accounts)); val profile = ProfileViewModel(auth, ProfileRepository(auth))
        try { runCurrent(); test(api, auth, accounts, account, profile) }
        finally { account.viewModelScope.cancel(); profile.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    private fun TestScope.until(predicate: () -> Boolean) {
        repeat(1000) { runCurrent(); if (predicate()) return; Thread.sleep(5) }
        fail("Presentation did not settle")
    }
    @Test fun everyAccountStepHasTitleActionAndBackWithoutRequests() {
        for (page in AccountPage.entries) {
            assertTrue(page.title().isNotBlank()); assertTrue(page.action().isNotBlank())
            if (page in setOf(AccountPage.LOGIN, AccountPage.REGISTER)) assertEquals("", page.supporting())
            else assertTrue(page.supporting().isNotBlank()) // Code/reset instructions remain available.
            assertEquals(if (page == AccountPage.LOGIN) null else AccountPage.LOGIN, AccountForm(page).previousPage())
            assertNull(AccountForm(page, busy = true).previousPage())
        }
    }
    @Test fun loginAndRegistrationMapDifferentPasswordRequirements() {
        val login = AccountForm(email = "a@example.test", password = "a")
        assertTrue(login.inputErrors().isEmpty()); assertEquals(setOf("password"), login.copy(page = AccountPage.REGISTER).inputErrors().keys)
        assertFalse(login.enabled(SessionState(busy = true))); assertFalse(login.copy(busy = true).enabled(SessionState()))
    }
    @Test fun pastedCodeIsValidatedAsOneWholeAsciiValue() = withModels { _, _, _, account, _ ->
        account.open(AccountPage.VERIFY); account.code("012345"); assertEquals("012345", account.form.value.code)
        assertFalse(account.form.value.inputErrors().containsKey("code"))
        account.code("１２３４５６"); assertTrue(account.form.value.inputErrors().containsKey("code"))
        account.code("1234567"); assertEquals("1234567", account.form.value.code); assertTrue(account.form.value.inputErrors().containsKey("code"))
    }
    @Test fun validationAssociatesErrorsWithFieldsWithoutSubmitting() = withModels { _, _, calls, account, _ ->
        account.open(AccountPage.REGISTER); account.submit()
        assertEquals(setOf("email", "password"), account.form.value.errors.keys)
        account.email("a@example.test"); assertFalse(account.form.value.errors.containsKey("email")); assertTrue(calls.calls.isEmpty())
    }
    @Test fun registrationIsGenericAndDoesNotLogin() = withModels { _, auth, calls, account, _ ->
        account.open(AccountPage.REGISTER); account.email("a@example.test"); account.password("a".repeat(12)); account.submit()
        until { !account.form.value.busy }; assertEquals(AccountPage.VERIFY, account.form.value.page)
        assertTrue(account.form.value.message!!.startsWith("Ak je registrácia dostupná")); assertEquals("", account.form.value.password)
        assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status); assertEquals(listOf("register"), calls.calls)
    }
    @Test fun verificationReturnsToLoginOnlyAfterSuccess() = withModels { _, _, _, account, _ ->
        account.open(AccountPage.VERIFY); account.email("a@example.test"); account.code("012345"); account.submit()
        until { !account.form.value.busy }; assertEquals(AccountPage.LOGIN, account.form.value.page)
        assertEquals("E-mail bol overený. Teraz sa prihláste.", account.form.value.message)
    }
    @Test fun resendIsExplicitSingleFlightAndServerRateLimitRemainsAuthoritative() = withModels { _, _, calls, account, _ ->
        account.open(AccountPage.VERIFY); account.email("a@example.test"); runCurrent(); assertTrue(calls.calls.isEmpty())
        calls.hold = CompletableDeferred(); calls.failure = Failure.RATE_LIMITED
        account.resend(); account.resend(); account.submit(); account.open(AccountPage.LOGIN)
        until { calls.calls.isNotEmpty() }; assertEquals(AccountPage.VERIFY, account.form.value.page); assertTrue(account.form.value.busy)
        calls.hold!!.complete(Unit); until { !account.form.value.busy }
        assertEquals(listOf("resend"), calls.calls); assertEquals(Failure.RATE_LIMITED, account.form.value.failure)
    }
    @Test fun resetRequestIsGenericThenManualConfirmClearsSecrets() = withModels { _, auth, calls, account, _ ->
        account.open(AccountPage.RESET_REQUEST); account.email("a@example.test"); account.submit(); until { !account.form.value.busy }
        assertEquals(AccountPage.RESET_CONFIRM, account.form.value.page); assertTrue(account.form.value.message!!.startsWith("Ak je obnova"))
        account.token("t".repeat(43)); account.password("a".repeat(12)); account.submit()
        assertEquals("", account.form.value.token); assertEquals("", account.form.value.password)
        until { !account.form.value.busy }; assertEquals(AccountPage.LOGIN, account.form.value.page)
        assertEquals(listOf("request", "confirm"), calls.calls); assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
    }
    @Test fun failedResetDoesNotClaimSuccessOrReplay() = withModels { _, _, calls, account, _ ->
        calls.failure = Failure.UNAUTHORIZED; account.open(AccountPage.RESET_CONFIRM); account.token("t".repeat(43)); account.password("a".repeat(12)); account.submit()
        until { !account.form.value.busy }; assertEquals(AccountPage.RESET_CONFIRM, account.form.value.page)
        assertEquals(Failure.UNAUTHORIZED, account.form.value.failure); assertEquals(listOf("confirm"), calls.calls)
    }
    @Test fun backDropsPasswordAndResetTokenWithoutMutating() = withModels { _, _, calls, account, _ ->
        for (page in AccountPage.entries.filter { it != AccountPage.LOGIN }) {
            account.open(page); account.password("private-password"); account.token("private-token"); account.open(account.form.value.previousPage()!!)
            assertEquals("", account.form.value.password); assertEquals("", account.form.value.token)
        }
        assertTrue(calls.calls.isEmpty())
    }
    @Test fun profileLoadingMissingAndOther404AreDistinct() = withModels { api, auth, _, _, profile ->
        assertEquals(ProfilePresentation.LOADING, profile.state.value.presentation())
        api.respond = { _, _ -> throw AuthException(Failure.NOT_FOUND, "CUSTOMER_NOT_FOUND") }
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        assertEquals(ProfilePresentation.PROFILE_MISSING, profile.state.value.presentation())
        api.respond = { _, _ -> throw AuthException(Failure.NOT_FOUND) }; profile.reload(); until { !profile.state.value.busy }
        assertEquals(ProfilePresentation.ERROR, profile.state.value.presentation()); assertFalse(profile.state.value.editing)
    }
    @Test fun editCancelRestoresServerValuesAndUnchangedSaveDoesNotPatch() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        val original = profile.state.value.form; profile.edit(); profile.change(original.copy(firstName = "Zuzana"))
        assertEquals(ProfilePresentation.EDITING, profile.state.value.presentation()); profile.cancel()
        assertEquals(original, profile.state.value.form); assertFalse(profile.state.value.editing)
        profile.edit(); profile.save(); assertFalse(profile.state.value.editing); assertEquals(0, api.mutations)
    }
    @Test fun confirmedPatchOnlyContainsChangedPhoneAndExactLanguage() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        profile.edit(); profile.change(profile.state.value.form.copy(phoneNumber = "+421900000002", preferredLanguage = "en")); profile.save()
        until { !profile.state.value.busy }; assertEquals(ProfilePresentation.SAVED_CONFIRMED, profile.state.value.presentation())
        assertEquals("{\"phoneNumber\":\"+421900000002\",\"preferredLanguage\":\"en\"}", api.bodies.last()); assertEquals(1, api.mutations)
    }
    @Test fun responseLossMapsToUnconfirmedAndOnlyReadsForReconciliation() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        api.respond = { method, _ -> if (method == "GET") profileBody else throw AuthException(Failure.NETWORK) }
        profile.edit(); profile.change(profile.state.value.form.copy(firstName = "Zuzana")); profile.save()
        until { !profile.state.value.busy }; assertEquals(ProfilePresentation.SAVE_UNCONFIRMED, profile.state.value.presentation())
        assertEquals("Žofia", profile.state.value.profile!!.firstName); assertEquals(1, api.mutations); assertEquals(2, api.reads)
    }
    @Test fun savingBlocksCancelAndDuplicateSubmission() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        val release = CompletableDeferred<Unit>(); api.respond = { _, _ -> release.await(); profileBody }
        profile.edit(); profile.change(profile.state.value.form.copy(firstName = "Zuzana")); profile.save(); profile.save(); profile.cancel()
        assertEquals(ProfilePresentation.SAVING, profile.state.value.presentation()); assertTrue(profile.state.value.editing)
        release.complete(Unit); until { !profile.state.value.busy }; assertEquals(1, api.mutations)
    }
    @Test fun profileEpochBoundaryDropsOldFormAndLateResponse() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        val release = CompletableDeferred<Unit>(); api.respond = { _, _ -> release.await(); profileBody }
        profile.edit(); profile.change(profile.state.value.form.copy(firstName = "Private")); profile.save()
        auth.logout(); runCurrent(); assertNull(profile.state.value.profile); assertEquals(ProfileForm(), profile.state.value.form)
        release.complete(Unit); until { !profile.state.value.busy }; assertNull(profile.state.value.profile)
    }
    @Test fun logoutOutcomesRemainDifferentUserMessages() {
        assertEquals(3, LogoutResult.entries.map { it.message() }.toSet().size)
        assertTrue(LogoutResult.LOCAL_ONLY.message().contains("nebolo potvrdené"))
    }
    @Test fun fieldErrorsDoNotSilentlyRewriteInternationalPhoneOrLanguage() {
        val form = ProfileJson.parse(profileBody).form().copy(phoneNumber = "0900000000", preferredLanguage = "de")
        assertEquals(setOf("phoneNumber", "preferredLanguage"), form.inputErrors().keys)
        assertEquals("0900000000", form.phoneNumber); assertEquals("de", form.preferredLanguage)
    }
    @Test fun allProfileMeaningsAreDerivedWithoutTreatingInformationAsError() {
        val profile = ProfileJson.parse(profileBody)
        val ready = ProfileState(profile, profile.form(), loaded = true)
        assertEquals(ProfilePresentation.PROFILE_READY, ready.presentation())
        assertEquals(ProfilePresentation.LOADING, ProfileState(busy = true).presentation())
        assertEquals(ProfilePresentation.PROFILE_READY, ready.copy(message = "Profil neobsahuje zmeny.").presentation())
        assertEquals(ProfilePresentation.ERROR, ready.copy(failure = Failure.NETWORK).presentation())
        assertEquals(ProfilePresentation.SAVED_CONFIRMED, ready.copy(saveConfirmed = true).presentation())
        assertEquals(ProfilePresentation.SAVE_UNCONFIRMED, ready.copy(saveConfirmed = false).presentation())
    }
    @Test fun successfulLoginAndExplicitLogoutDropAccountFormIdentity() = withModels { _, auth, _, account, _ ->
        account.email(customer.email); account.password("synthetic-password"); account.submit()
        until { !account.form.value.busy }; assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(AccountForm(), account.form.value)
        account.email("stale@example.test"); account.logout(); assertEquals(AccountForm(), account.form.value)
        until { auth.state.value.status == SessionStatus.ANONYMOUS }
    }
}
