package eu.taxido.customer

import androidx.lifecycle.ViewModelStore
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.BookingRequest
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.booking.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideMutationOwnershipTest {
    private val a = bookingId
    private val b = UUID.fromString("63e4567e-e89b-12d3-a456-426614174001")
    private val c = UUID.fromString("63e4567e-e89b-12d3-a456-426614174002")
    private val other = customer.copy(accountId = UUID.fromString("23e4567e-e89b-12d3-a456-426614174001"))
    private val getA = BookingRequest.Detail(a)
    private val getB = BookingRequest.Detail(b)
    private val getC = BookingRequest.Detail(c)
    private val cancelA = BookingRequest.Cancel(a)
    private val cancelB = BookingRequest.Cancel(b)
    private val rateA = BookingRequest.Rate(a, 4)

    @Test fun oldRatingCannotOpenReadsOrLetCancelBWriteIntoSelectionC() = runTest { fixture {
        val ratingReply = CompletableDeferred<String>()
        val cancelReply = CompletableDeferred<String>()
        val oldEpoch = auth.state.value.epoch
        api.reply = { request -> when (request) {
            getA -> customerDetailBody(rating = null)
            rateA -> withContext(NonCancellable) { ratingReply.await() }
            getB -> detail(b, if (cancelReply.isCompleted) "CANCELLED" else "SEARCHING")
            cancelB -> cancelReply.await()
            getC -> detail(c, "EXPIRED")
            else -> error("Unexpected booking request")
        } }
        try {
            model.show(BookingScope.HISTORY, a, true)
            runCurrent()
            model.rate(4)
            runCurrent()
            model.show(BookingScope.HISTORY, a, false)
            api.identity = other
            auth.login(other.email, "synthetic-password")
            runCurrent()
            val epoch = auth.state.value.epoch
            model.show(BookingScope.ACTIVE, b, true)
            runCurrent()
            ratingReply.complete(customerDetailBody(rating = 4))
            model.cancel()
            runCurrent()

            model.show(BookingScope.ACTIVE, c, true)
            model.refreshFromPush(c)
            runCurrent()
            assertEquals(c, model.state.value.id)
            assertNull(model.state.value.detail)
            model.cancel()
            val before = calls(oldEpoch, getA, getA, rateA) + calls(epoch, getB, cancelB, account = other.accountId)
            assertEquals(before, api.admissions)

            cancelReply.complete(detail(b, "CANCELLED"))
            runCurrent()
            assertEquals(before + calls(epoch, getB, getC, account = other.accountId), api.admissions)
            assertEquals(c, model.state.value.detail?.id)
            assertEquals(BookingStatus.EXPIRED, model.state.value.detail?.status)
        } finally {
            ratingReply.complete(customerDetailBody(rating = 4))
        }
    } }

    @Test fun foregroundAndPushBeforeReconciliationShareItsAuthoritativeSnapshot() = runTest { fixture {
        val post = startCancel()
        val epoch = auth.state.value.epoch
        revalidateWhileHidden()
        repeat(3) {
            model.show(BookingScope.ACTIVE, a, false)
            model.show(BookingScope.ACTIVE, a, true)
            model.refreshFromPush(a)
        }
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA), api.admissions)
        post.complete(detail(a, "CANCELLED"))
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA), api.admissions)
        assertTrue(model.state.value.fresh)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
    } }

    @Test fun pushesDuringReconciliationShareOneLaterRead() = runTest { fixture {
        val reconciliation = CompletableDeferred<String>()
        val post = startCancel { if (api.admissions.count { it.request == getA } == 2) reconciliation.await() else detail(a, "CANCELLED") }
        val epoch = auth.state.value.epoch
        post.complete(detail(a, "CANCELLED"))
        runCurrent()
        repeat(4) { model.refreshFromPush(a) }
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA), api.admissions)

        reconciliation.complete(detail(a, "CANCELLED"))
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA, getA), api.admissions)
        assertTrue(model.state.value.fresh)
    } }

    @Test fun cancelUnauthorizedRotatesCredentialsAndRefreshesTheCurrentSelection() = runTest { fixture {
        val post = startCancel()
        val epoch = auth.state.value.epoch
        val revision = auth.state.value.revision
        val respond = api.reply
        api.reply = { if (it == getB) detail(b, "EXPIRED") else respond(it) }
        val me = CompletableDeferred<Unit>()
        base.onMe = { me.await() }

        post.completeExceptionally(AuthException(Failure.UNAUTHORIZED))
        runCurrent()
        assertEquals(SessionStatus.REFRESHING, auth.state.value.status)
        model.show(BookingScope.HISTORY, b, true)
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA), api.admissions)

        me.complete(Unit)
        runCurrent()
        assertEquals(1, base.refreshes)
        assertEquals(epoch, auth.state.value.epoch)
        assertTrue(auth.state.value.revision > revision)
        assertEquals(calls(epoch, getA, cancelA, getA, getB), api.admissions)
        assertEquals(b, model.state.value.detail?.id)
        assertTrue(model.state.value.fresh)
    } }

    @Test fun failedReconciliationHandsOffToLatestListOnce() = runTest { fixture {
        val reconciliation = CompletableDeferred<String>()
        val post = startCancel { reconciliation.await() }
        val epoch = auth.state.value.epoch
        repeat(3) { model.refreshFromPush(a) }
        post.complete(detail(a, "CANCELLED"))
        runCurrent()
        model.show(BookingScope.HISTORY, b, true)
        val history = BookingRequest.List(BookingScope.HISTORY)
        val respond = api.reply
        api.reply = { if (it == history) bookingPage(false) else respond(it) }
        model.show(BookingScope.HISTORY, null, true)
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA), api.admissions)
        reconciliation.completeExceptionally(AuthException(Failure.NETWORK))
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA, history), api.admissions)
        assertTrue(model.state.value.loaded && model.state.value.fresh)
        assertNull(model.state.value.detail)
    } }

    @Test fun failedDeferredReadUsesTheExistingPollingBackoff() = runTest { fixture {
        val post = startCancel {
            if (api.admissions.count { it.request == getA } <= 3) throw AuthException(Failure.NETWORK)
            detail(a, "CANCELLED")
        }
        val epoch = auth.state.value.epoch
        model.refreshFromPush(a)
        post.complete(detail(a, "CANCELLED"))
        runCurrent()
        val beforeBackoff = calls(epoch, getA, cancelA, getA, getA)
        assertEquals(beforeBackoff, api.admissions)
        assertTrue(model.state.value.cancelUnknown)
        advanceTimeBy(9_999)
        runCurrent()
        assertEquals(beforeBackoff, api.admissions)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(beforeBackoff + calls(epoch, getA), api.admissions)
        assertFalse(model.state.value.cancelUnknown)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
    } }

    @Test fun roundTripToSameUuidWaitsForItsOwnReadEvenIfCancelReconciled() = runTest { fixture {
        val currentRead = CompletableDeferred<String>()
        val post = startCancel { if (api.admissions.count { it.request == getA } == 2) detail(a, "CANCELLED") else currentRead.await() }
        val epoch = auth.state.value.epoch
        model.show(BookingScope.HISTORY, b, true)
        model.show(BookingScope.ACTIVE, a, true)
        model.refreshFromPush(a)
        post.complete(detail(a, "CANCELLED"))
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA, getA), api.admissions)
        assertNull(model.state.value.detail)
        assertFalse(model.state.value.fresh)

        currentRead.complete(detail(a, "CANCELLED"))
        runCurrent()
        assertTrue(model.state.value.fresh)
        assertEquals(a, model.state.value.detail?.id)
    } }

    @Test fun logoutBeforeCancelledCommandCleanupDiscardsQueuedRefresh() = runTest { fixture {
        val post = startCancel()
        val epoch = auth.state.value.epoch
        model.refreshFromPush(a)
        post.completeExceptionally(CancellationException("synthetic transport cancellation"))
        auth.logout()
        assertTrue(auth.state.value.epoch > epoch)
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA), api.admissions)
        assertEquals(RideState(epoch = auth.state.value.epoch), model.state.value)
    } }

    @Test fun destructionWithPendingRefreshSuppressesSnapshotAndRead() = runTest { fixture {
        val reconciliation = CompletableDeferred<String>()
        val post = startCancel { withContext(NonCancellable) { reconciliation.await() } }
        val epoch = auth.state.value.epoch
        post.complete(detail(a, "CANCELLED"))
        runCurrent()
        model.refreshFromPush(a)
        owner.clear()
        val cleared = model.state.value
        reconciliation.complete(detail(a, "CANCELLED"))
        runCurrent()
        assertEquals(calls(epoch, getA, cancelA, getA), api.admissions)
        assertEquals(cleared, model.state.value)
    } }

    @Test fun destructionDuringAdmissionPreventsTheMutationBodyFromStarting() = runTest { fixture(immediate = true) {
        val epoch = auth.state.value.epoch
        api.reply = { detail(a, "SEARCHING") }
        model.show(BookingScope.ACTIVE, a, true)
        val destroy = launch(UnconfinedTestDispatcher(testScheduler)) {
            model.state.first { it.cancelling }
            model.refreshFromPush(a)
            owner.clear()
        }
        model.cancel()
        destroy.join()
        assertEquals(calls(epoch, getA), api.admissions)
    } }

    @Test fun immediateRatingCompletionReleasesSlotForNextExplicitCancel() = runTest { fixture(immediate = true) {
        val epoch = auth.state.value.epoch
        api.reply = { request -> when (request) {
            getA -> customerDetailBody(rating = null)
            rateA -> customerDetailBody(rating = 4)
            getB -> detail(b, if (cancelB in api.calls) "CANCELLED" else "SEARCHING")
            cancelB -> detail(b, "CANCELLED")
            else -> error("Unexpected booking request")
        } }
        model.show(BookingScope.HISTORY, a, true)
        model.rate(4)
        assertFalse(model.state.value.ratingBusy)
        assertEquals(4, model.state.value.detail?.rating)
        model.show(BookingScope.ACTIVE, b, true)
        model.cancel()
        assertFalse(model.state.value.cancelling)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
        assertEquals(calls(epoch, getA, getA, rateA, getB, cancelB, getB), api.admissions)
    } }

    private fun detail(id: UUID, status: String) = bookingBody(status).replace(a.toString(), id.toString())

    private fun calls(epoch: Long, vararg requests: BookingRequest, account: UUID = customer.accountId) =
        requests.map { BookingApi.Call(it, account, epoch) }

    private inner class Fixture(val scope: TestScope, val api: BookingApi, val base: CustomerApi,
        val auth: AuthRepository, val owner: ViewModelStore, val model: RideViewModel) {
        fun startCancel(reconcile: suspend () -> String = { detail(a, "CANCELLED") }): CompletableDeferred<String> {
            val receipt = CompletableDeferred<String>()
            api.reply = { request -> when (request) {
                getA -> if (cancelA in api.calls) reconcile() else detail(a, "SEARCHING")
                cancelA -> receipt.await()
                else -> error("Unexpected booking request")
            } }
            model.show(BookingScope.ACTIVE, a, true)
            scope.runCurrent()
            model.cancel()
            scope.runCurrent()
            assertEquals(calls(auth.state.value.epoch, getA, cancelA), api.admissions)
            return receipt
        }

        suspend fun revalidateWhileHidden() {
            model.show(BookingScope.ACTIVE, a, false)
            val me = CompletableDeferred<Unit>()
            base.onMe = { me.await() }
            val revalidation = scope.launch { auth.revalidate() }
            scope.runCurrent()
            assertEquals(SessionStatus.REVALIDATING, auth.state.value.status)
            me.complete(Unit)
            scope.runCurrent()
            revalidation.join()
            assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        }
    }

    private suspend fun TestScope.fixture(immediate: Boolean = false, block: suspend Fixture.() -> Unit) {
        val dispatcher = if (immediate) UnconfinedTestDispatcher(testScheduler) else StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val base = CustomerApi()
        val api = BookingApi(base)
        val auth = AuthRepository(api, MemorySession(), UnconfinedTestDispatcher(testScheduler))
        val owner = ViewModelStore()
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher)
        owner.put("rides", model)
        try {
            auth.login(customer.email, "synthetic-password")
            runCurrent()
            Fixture(this, api, base, auth, owner, model).block()
        } finally {
            owner.clear()
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}
