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
        var code: String? = null
        var hold: CompletableDeferred<Unit>? = null
        private suspend fun call(name: String) { synchronized(calls) { calls += name }; hold?.await(); failure?.let { throw AuthException(it, code) } }
        override suspend fun startRegistration(email: String, epoch: Long): StartedRegistration {
            call("start"); return StartedRegistration("s".repeat(43), java.time.Instant.now().plusSeconds(3600))
        }
        override suspend fun verify(token: String, email: String, code: String, epoch: Long): String { call("verify"); return "c".repeat(43) }
        override suspend fun resend(token: String, email: String, epoch: Long) = call("resend")
        override suspend fun requestReset(email: String, epoch: Long) = call("request")
        override suspend fun confirmReset(token: String, password: String, epoch: Long) = call("confirm")
    }
    private fun withModels(test: suspend TestScope.(CustomerApi, AuthRepository, Accounts, AccountViewModel, ProfileViewModel) -> Unit) = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); val accounts = Accounts()
        auth.bootstrap()
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val account = AccountViewModel(auth, AccountRepository(accounts)); val profile = ProfileViewModel(auth, ProfileRepository(auth))
        try { runCurrent(); test(api, auth, accounts, account, profile) }
        finally {
            val jobs = listOf(account.viewModelScope.coroutineContext.job, profile.viewModelScope.coroutineContext.job)
            try {
                // IO continuations can still return to Main after the scope is cancelled.
                withContext(NonCancellable) {
                    jobs.forEach { it.cancel() }
                    jobs.joinAll()
                }
            } finally {
                Dispatchers.resetMain()
            }
        }
    }
    private fun TestScope.until(predicate: () -> Boolean) {
        repeat(1000) { runCurrent(); if (predicate()) return; Thread.sleep(5) }
        fail("Presentation did not settle")
    }
    @Test fun everyAccountStepHasTitleActionAndBackWithoutRequests() {
        for (page in AccountPage.entries) {
            assertTrue(page.title() != 0); assertTrue(page.action() != 0)
            if (page in setOf(AccountPage.LOGIN, AccountPage.REGISTER)) assertEquals(R.string.auth_empty, page.supporting())
            else assertTrue(page.supporting() != 0) // Code/reset instructions remain available.
            assertEquals(if (page == AccountPage.LOGIN) null else AccountPage.LOGIN, AccountForm(page).previousPage())
            assertNull(AccountForm(page, busy = true).previousPage())
        }
    }
    @Test fun loginAndRegistrationMapDifferentPasswordRequirements() {
        val login = AccountForm(email = "a@example.test", password = "a")
        assertTrue(login.inputErrors().isEmpty()); assertEquals(setOf("password"), login.copy(page = AccountPage.FINISH).inputErrors().keys); assertTrue(login.copy(page = AccountPage.REGISTER, password = "").inputErrors().isEmpty())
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
        assertEquals(setOf("email"), account.form.value.errors.keys)
        account.email("a@example.test"); assertFalse(account.form.value.errors.containsKey("email")); assertTrue(calls.calls.isEmpty())
    }
    @Test fun errorsShowOnlyForLeftFilledFieldsOrAfterSubmit() {
        val typing = AccountForm(AccountPage.LOGIN, email = "a", password = "")
        assertTrue(typing.visibleErrors(emptySet()).isEmpty())
        assertEquals(setOf("email"), typing.visibleErrors(setOf("email", "password")).keys)
        assertEquals(setOf("password"), typing.copy(errors = mapOf("password" to R.string.auth_password_error)).visibleErrors(emptySet()).keys)
        val profile = ProfileState(form = ProfileForm("Zuzana", "", "0900"), loaded = true, editing = true)
        assertTrue(profile.visibleErrors(emptySet()).isEmpty())
        assertEquals(setOf("phoneNumber"), profile.visibleErrors(setOf("firstName", "phoneNumber")).keys)
        // A save marks every wrong field, including empty ones, as finished.
        assertEquals(profile.form.inputErrors(), profile.visibleErrors(profile.form.inputErrors().keys))
    }
    private class Pending(@Volatile var value: PendingRegistration? = null) : PendingRegistrationStore {
        override fun load() = value
        override fun save(value: PendingRegistration?) { this.value = value }
    }
    private fun pending(completion: String? = null) = Pending(PendingRegistration("a@example.test", "s".repeat(43),
        System.currentTimeMillis() + 3_600_000, 0, completion))
    @Test fun registrationProvesTheEmailBeforeAskingForAPasswordAndSignsIn() = withModels { api, auth, calls, account, _ ->
        account.open(AccountPage.REGISTER); account.email("a@example.test"); account.submit()
        until { !account.form.value.busy }; assertEquals(AccountPage.VERIFY, account.form.value.page)
        account.code("012345"); account.submit()
        until { !account.form.value.busy }; assertEquals(AccountPage.FINISH, account.form.value.page)
        assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status); assertEquals(listOf("start", "verify"), calls.calls)
        account.submit(); assertEquals(setOf("password"), account.form.value.errors.keys); assertEquals(0, api.completions)
        account.password("a".repeat(12)); account.submit(); assertEquals("", account.form.value.password)
        until { !account.form.value.busy }; assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(1, api.completions); assertEquals(AccountForm(), account.form.value)
    }
    @Test fun aRefusedPasswordStepReturnsToTheStepThatCanStillSucceed() = withModels { api, auth, calls, _, _ ->
        for ((error, page) in listOf(AuthException(Failure.BAD_REQUEST, "INVALID_REGISTRATION") to AccountPage.VERIFY,
            AuthException(Failure.CONFLICT, "EMAIL_ALREADY_REGISTERED") to AccountPage.LOGIN, AuthException(Failure.NETWORK) to AccountPage.FINISH)) {
            val store = pending("c".repeat(43)); val account = AccountViewModel(auth, AccountRepository(calls), store)
            assertEquals(AccountPage.FINISH, account.form.value.page)
            api.completionFailure = error; account.password("a".repeat(12)); account.submit()
            until { !account.form.value.busy }; assertEquals(page, account.form.value.page); assertEquals("a@example.test", account.form.value.email)
            assertEquals(page == AccountPage.FINISH, store.value?.completionToken != null)
            assertEquals(page == AccountPage.LOGIN, store.value == null)
            assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
            account.viewModelScope.cancel()
        }
    }
    @Test fun anExpiredRegistrationStartsAgainWithTheSameEmail() = withModels { _, auth, calls, _, _ ->
        val store = pending(); val account = AccountViewModel(auth, AccountRepository(calls), store)
        calls.failure = Failure.BAD_REQUEST; calls.code = "INVALID_REGISTRATION"
        account.resend(); until { !account.form.value.busy }
        assertEquals(AccountPage.REGISTER, account.form.value.page); assertEquals("a@example.test", account.form.value.email)
        assertEquals(R.string.auth_registration_expired, account.form.value.message)
        until { store.value == null }
        account.viewModelScope.cancel()
    }
    @Test fun aStoredRegistrationIsEncryptedAndExpires() {
        var bytes: ByteArray? = null
        val blob = object : eu.taxido.customer.core.security.AtomicBlob {
            override fun read() = bytes
            override fun replace(value: ByteArray) { bytes = value }
            override fun delete() { bytes = null }
        }
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 1 }, "AES")
        var now = 0L
        val store = EncryptedPendingRegistrationStore(blob, object : eu.taxido.customer.core.security.SecretKeyProvider {
            override fun get() = key
            override fun delete() {}
        }) { now }
        val value = PendingRegistration("a@example.test", "s".repeat(43), 1000, 5, "c".repeat(43))
        store.save(value); assertEquals(value, store.load())
        assertFalse(bytes!!.toString(Charsets.ISO_8859_1).contains("example")); assertFalse(value.toString().contains("example"))
        now = 1000; assertNull(store.load()); assertNull(bytes)
    }
    @Test fun resendIsExplicitSingleFlightAndServerRateLimitRemainsAuthoritative() = withModels { _, auth, calls, _, _ ->
        val account = AccountViewModel(auth, AccountRepository(calls), pending())
        runCurrent(); assertTrue(calls.calls.isEmpty())
        calls.hold = CompletableDeferred(); calls.failure = Failure.RATE_LIMITED
        account.resend(); account.resend(); account.submit(); account.open(AccountPage.LOGIN)
        until { calls.calls.isNotEmpty() }; assertEquals(AccountPage.VERIFY, account.form.value.page); assertTrue(account.form.value.busy)
        calls.hold!!.complete(Unit); until { !account.form.value.busy }
        assertEquals(listOf("resend"), calls.calls); assertEquals(Failure.RATE_LIMITED, account.form.value.failure)
        account.viewModelScope.cancel()
    }
    @Test fun resetRequestIsGenericThenLinkConfirmClearsSecrets() = withModels { _, auth, calls, account, _ ->
        account.open(AccountPage.RESET_REQUEST); account.email("a@example.test"); account.submit(); until { !account.form.value.busy }
        assertEquals(AccountPage.RESET_SENT, account.form.value.page); assertEquals(R.string.auth_reset_sent_description, account.form.value.message)
        account.resetLink("t".repeat(43)); account.password("a".repeat(12)); account.confirmation("a".repeat(12)); account.submit()
        assertEquals("", account.form.value.password)
        until { !account.form.value.busy }; assertEquals(AccountPage.RESET_SUCCESS, account.form.value.page)
        assertEquals("", account.form.value.token)
        assertEquals(listOf("request", "confirm"), calls.calls); assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
    }
    @Test fun failedResetDoesNotClaimSuccessOrReplay() = withModels { _, _, calls, account, _ ->
        calls.failure = Failure.UNAUTHORIZED; account.open(AccountPage.RESET_CONFIRM); account.resetLink("t".repeat(43)); account.password("a".repeat(12)); account.confirmation("a".repeat(12)); account.submit()
        until { !account.form.value.busy }; assertEquals(AccountPage.RESET_CONFIRM, account.form.value.page)
        assertEquals(Failure.UNAUTHORIZED, account.form.value.failure); assertEquals(listOf("confirm"), calls.calls)
    }
    @Test fun backDropsPasswordAndResetTokenWithoutMutating() = withModels { _, _, calls, account, _ ->
        for (page in AccountPage.entries.filter { it != AccountPage.LOGIN }) {
            account.open(page); account.password("private-password"); account.resetLink("private-token"); account.open(account.form.value.previousPage()!!)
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
    @Test fun aStoredEnglishPreferenceSurvivesProfileEditsWithoutBeingSent() = withModels { api, auth, _, _, profile ->
        val english = profileBody.replace("\"preferredLanguage\":\"sk\"", "\"preferredLanguage\":\"en\"")
        assertNotEquals(profileBody, english)
        val known = api.respond
        api.respond = { method, path -> if (method == "GET") english else known(method, path) }
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        assertEquals("en", profile.state.value.form.preferredLanguage)
        profile.edit(); profile.change(profile.state.value.form.copy(phoneNumber = "+421900000002")); profile.save()
        until { !profile.state.value.busy }
        assertEquals("{\"phoneNumber\":\"+421900000002\"}", api.bodies.last())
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
    @Test fun refreshKeepsProfileOnErrorAndIgnoresAConcurrentRefresh() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        val loaded = profile.state.value; val reads = api.reads
        val release = CompletableDeferred<Unit>()
        api.respond = { _, _ -> release.await(); throw AuthException(Failure.NETWORK) }
        profile.reload(); profile.reload(); until { api.reads > reads }; profile.reload(); runCurrent()
        assertTrue(profile.state.value.refreshing); assertFalse(profile.state.value.busy)
        assertEquals(loaded.profile, profile.state.value.profile)
        assertEquals(ProfilePresentation.PROFILE_READY, profile.state.value.presentation())
        release.complete(Unit); until { !profile.state.value.refreshing }
        assertEquals(reads + 1, api.reads); assertEquals(Failure.NETWORK, profile.state.value.failure)
        assertEquals(loaded.profile, profile.state.value.profile); assertTrue(profile.state.value.loaded)
        api.respond = { _, _ -> throw AuthException(Failure.FORBIDDEN) }
        profile.reload(); until { !profile.state.value.refreshing }
        assertNull(profile.state.value.profile); assertFalse(profile.state.value.loaded)
    }
    @Test fun revalidationKeepsUnsavedEditsAndTakesOtherFieldsFromTheServer() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        profile.edit(); profile.change(profile.state.value.form.copy(firstName = "Zuzana"))
        api.respond = { _, _ -> profileBody.replace("+421900000001", "+421900000002") }
        auth.revalidate(); until { profile.state.value.profile?.phoneNumber == "+421900000002" }
        assertTrue(profile.state.value.editing); assertFalse(profile.state.value.refreshing)
        assertEquals("Zuzana", profile.state.value.form.firstName); assertEquals("+421900000002", profile.state.value.form.phoneNumber)
        profile.save(); until { !profile.state.value.busy }
        assertEquals("{\"firstName\":\"Zuzana\"}", api.bodies.last())
    }
    @Test fun revalidationKeepsUnsavedOnboardingFormAndSaveInFlight() = withModels { api, auth, _, _, profile ->
        api.respond = { _, _ -> throw AuthException(Failure.NOT_FOUND, "CUSTOMER_NOT_FOUND") }
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        val form = ProfileJson.parse(profileBody).form(); profile.change(form)
        val reads = api.reads
        auth.revalidate(); until { api.reads > reads && !profile.state.value.refreshing }
        assertEquals(form, profile.state.value.form); assertTrue(profile.state.value.editing)
        val release = CompletableDeferred<Unit>(); api.respond = { _, _ -> release.await(); profileBody }
        profile.save(); until { api.mutations == 1 }
        auth.revalidate(); runCurrent(); assertEquals(ProfilePresentation.SAVING, profile.state.value.presentation())
        release.complete(Unit); until { !profile.state.value.busy }
        assertEquals(ProfilePresentation.SAVED_CONFIRMED, profile.state.value.presentation()); assertEquals(1, api.mutations)
    }
    @Test fun accountChangeDropsUnsavedEditsImmediately() = withModels { api, auth, _, _, profile ->
        auth.login(customer.email, "synthetic-password"); until { profile.state.value.loaded }
        profile.edit(); profile.change(profile.state.value.form.copy(firstName = "Private"))
        val release = CompletableDeferred<Unit>(); api.respond = { _, _ -> release.await(); throw AuthException(Failure.NETWORK) }
        api.identity = customer.copy(accountId = java.util.UUID.randomUUID(), email = "other@example.test")
        auth.revalidate(); runCurrent() // The fresh /me reports another account, so the epoch changes.
        assertNull(profile.state.value.profile); assertEquals(ProfileForm(), profile.state.value.form); assertFalse(profile.state.value.editing)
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

    @Test fun restartContinuesTheRegistrationAndKeepsTheResendCooldown() = withModels { _, auth, calls, _, _ ->
        val store = Pending()
        val first = AccountViewModel(auth, AccountRepository(calls), store)
        first.open(AccountPage.REGISTER); first.email("restore@example.test"); first.submit()
        until { !first.form.value.busy }
        first.code("012345")
        val restored = AccountViewModel(auth, AccountRepository(calls), store)
        assertEquals(AccountPage.VERIFY, restored.form.value.page)
        assertEquals("restore@example.test", restored.form.value.email)
        assertEquals("", restored.form.value.code); assertEquals("", restored.form.value.password); assertEquals("", restored.form.value.token)
        restored.resend(); runCurrent(); assertEquals(listOf("start"), calls.calls)
        restored.code("012345"); restored.submit(); until { !restored.form.value.busy }
        val again = AccountViewModel(auth, AccountRepository(calls), store)
        assertEquals(AccountPage.FINISH, again.form.value.page)
        again.password("a".repeat(12)); again.submit(); until { !again.form.value.busy }; assertNull(store.value)
        listOf(first, restored, again).forEach { it.viewModelScope.cancel() }
    }

    @Test fun incomingLinkCannotBeReplacedByAnOlderRequestCompletion() = withModels { _, _, calls, account, _ ->
        calls.hold = CompletableDeferred()
        account.open(AccountPage.RESET_REQUEST); account.email("a@example.test"); account.submit()
        until { calls.calls.isNotEmpty() }
        account.resetLink("t".repeat(43)); calls.hold!!.complete(Unit)
        until { !account.form.value.busy }
        assertEquals(AccountPage.RESET_CONFIRM, account.form.value.page)
        assertEquals("t".repeat(43), account.form.value.token)
    }
}
