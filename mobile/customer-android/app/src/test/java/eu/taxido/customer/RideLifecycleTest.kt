package eu.taxido.customer

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.app.CustomerShellViewModel
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.booking.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

internal fun lifecycleBody(status: String): String {
    val times = when (status) {
        "ARRIVED" -> "\"arrivedAt\":\"2026-10-29T12:01:00Z\","
        "IN_PROGRESS" -> "\"arrivedAt\":\"2026-10-29T12:01:00Z\",\"startedAt\":\"2026-10-29T12:02:00Z\","
        "COMPLETED" -> "\"arrivedAt\":\"2026-10-29T12:01:00Z\",\"startedAt\":\"2026-10-29T12:02:00Z\",\"completedAt\":\"2026-10-29T12:03:00Z\"," +
            """"payment":{"bookingId":"$bookingId","amount":2.46,"currency":"EUR","mode":"GOPAY","environment":"SANDBOX","status":"CAPTURED",
 "authorizedAt":"2026-10-29T12:00:00Z","settledAt":"2026-10-29T12:04:00Z"},"""
        "ABORTED" -> "\"abortedAt\":\"2026-10-29T12:03:00Z\","
        else -> ""
    }
    return bookingBody(status).replace("\"contact\":", times + "\"contact\":")
}
internal fun assignmentBody() = """{"bookingId":"$bookingId","status":"ASSIGNED","driverId":"${UUID.randomUUID()}","vehicle":{"vehicleId":"${UUID.randomUUID()}","registrationNumber":"TEST123","brand":"Test","model":"Sedan","category":"ECONOMY"}}"""

@OptIn(ExperimentalCoroutinesApi::class)
class RideLifecycleTest {
    @Test fun overviewLoadsActiveAndHistoryAndKeepsTheirPaginationSeparate() = runTest { fixture { api, _, _, model ->
        val historyId = UUID.randomUUID()
        api.reply = { request ->
            request as BookingRequest.List
            val page = if (request.scope == BookingScope.ACTIVE) bookingPage() else bookingPage().replace(bookingId.toString(), historyId.toString()).replace("SEARCHING", "COMPLETED")
            if (request.cursor == null) page.replace("\"nextCursor\":null", "\"nextCursor\":\"${request.scope}-next\"") else page
        }
        model.show(BookingScope.ACTIVE, null, true, overview = true); runCurrent()
        assertEquals(listOf(BookingScope.ACTIVE, BookingScope.HISTORY), api.calls.map { (it as BookingRequest.List).scope })
        assertEquals(bookingId, model.state.value.activeItems.single().id)
        assertEquals(historyId, model.state.value.items.single().id)
        model.more(); runCurrent(); assertNull(model.state.value.activeCursor); assertNotNull(model.state.value.cursor)
        model.more(); runCurrent(); assertNull(model.state.value.cursor)
        assertEquals(4, api.calls.size)
        // A late Home disposal must not stop the overview, even though scope/id match.
        model.show(BookingScope.ACTIVE, null, false)
        model.refresh(); runCurrent(); assertEquals(6, api.calls.size)
    } }

    @Test fun refreshKeepsBothSectionsUntilTheReplacementArrivesAndAfterAnError() = runTest { fixture { api, _, _, model ->
        val historyId = UUID.randomUUID()
        val history = bookingPage().replace(bookingId.toString(), historyId.toString()).replace("SEARCHING", "COMPLETED")
        api.reply = { request -> if (request == activePage) bookingPage() else history }
        model.show(BookingScope.HISTORY, null, true, overview = true)
        assertTrue(model.state.value.loading); assertFalse(model.state.value.refreshing)
        runCurrent()
        val before = model.state.value
        assertFalse(before.refreshing)

        // The active read succeeds and the history read fails: neither section may change.
        val release = CompletableDeferred<Unit>()
        api.reply = { request -> if (request == activePage) bookingPage(false) else { release.await(); throw AuthException(Failure.NETWORK) } }
        model.refresh(); runCurrent()
        with(model.state.value) {
            assertTrue(refreshing && loaded); assertFalse(fresh)
            assertEquals(before.items, items); assertEquals(before.activeItems, activeItems)
        }
        release.complete(Unit); runCurrent()
        with(model.state.value) {
            assertFalse(refreshing || loading || fresh); assertTrue(loaded); assertEquals(Failure.NETWORK, failure)
            assertEquals(before.items, items); assertEquals(before.activeItems, activeItems)
        }

        api.reply = { request -> if (request == activePage) bookingPage(false) else history.replace(historyId.toString(), bookingId.toString()) }
        model.refresh(); runCurrent()
        with(model.state.value) {
            assertTrue(fresh && activeItems.isEmpty()); assertNull(failure)
            assertEquals(bookingId, items.single().id)
        }
    } }

    @Test fun concurrentRefreshSharesTheReadInFlight() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.HISTORY, null, true); model.refresh(); runCurrent()
        assertEquals(listOf(historyPage), api.calls)
        val release = CompletableDeferred<Unit>()
        api.reply = { release.await(); bookingPage() }
        model.refresh(); runCurrent(); model.refresh(); model.refresh(); runCurrent()
        assertEquals(listOf(historyPage, historyPage), api.calls)
        release.complete(Unit); runCurrent()
        assertEquals(1, model.state.value.items.size); assertFalse(model.state.value.refreshing)
        model.refresh(); runCurrent(); assertEquals(3, api.calls.size)
    } }

    @Test fun nextPageIsNotReportedAsRefreshingAndYieldsToARefresh() = runTest { fixture { api, _, _, model ->
        api.reply = { bookingPage().replace("\"nextCursor\":null", "\"nextCursor\":\"next\"") }
        model.show(BookingScope.HISTORY, null, true); runCurrent()
        val release = CompletableDeferred<Unit>()
        api.reply = { request -> if ((request as BookingRequest.List).cursor != null) release.await(); bookingPage() }
        model.more(); runCurrent()
        assertTrue(model.state.value.loadingMore && model.state.value.loading); assertFalse(model.state.value.refreshing)
        model.refresh(); runCurrent()
        assertFalse(model.state.value.loading); assertNull(model.state.value.cursor)
        release.complete(Unit); runCurrent(); assertEquals(1, model.state.value.items.size)
    } }

    @Test fun lostAccessClearsTheListButTransientErrorsKeepIt() = runTest { fixture { api, _, _, model ->
        for ((reason, kept) in listOf(Failure.NETWORK to true, Failure.UNAVAILABLE to true, Failure.RATE_LIMITED to true,
            Failure.FORBIDDEN to false, Failure.STALE to false)) {
            api.reply = { bookingPage() }
            model.show(BookingScope.HISTORY, null, true); model.refresh(); runCurrent()
            assertEquals(1, model.state.value.items.size)
            api.reply = { throw AuthException(reason) }
            model.refresh(); runCurrent()
            assertEquals(reason, model.state.value.failure)
            assertEquals(kept, model.state.value.items.isNotEmpty()); assertEquals(kept, model.state.value.loaded)
        }
    } }

    @Test fun revalidationOfTheSameEpochKeepsTheListAndReadsItAgain() = runTest { fixture { api, auth, _, model ->
        api.reply = { bookingPage() }
        model.show(BookingScope.HISTORY, null, true); runCurrent()
        val release = CompletableDeferred<Unit>()
        api.reply = { release.await(); bookingPage(false) }
        auth.revalidate(); runCurrent()
        assertEquals(1, model.state.value.items.size); assertTrue(model.state.value.refreshing)
        // A second revalidation supersedes the read of the older authorization instead of waiting for it.
        auth.revalidate(); runCurrent(); assertEquals(3, api.calls.size)
        release.complete(Unit); runCurrent()
        assertTrue(model.state.value.items.isEmpty()); assertTrue(model.state.value.fresh)
    } }

    @Test fun logoutClearsBothOverviewSections() = runTest { fixture { api, auth, _, model ->
        api.reply = { request -> bookingPage((request as BookingRequest.List).scope == BookingScope.ACTIVE) }
        model.show(BookingScope.ACTIVE, null, true, overview = true); runCurrent()
        assertTrue(model.state.value.activeItems.isNotEmpty())
        auth.logout(); runCurrent()
        assertTrue(model.state.value.activeItems.isEmpty()); assertTrue(model.state.value.items.isEmpty())
        model.refresh(); runCurrent(); assertEquals(2, api.calls.size)
    } }

    @Test fun rideMovingToHistoryBetweenOverviewReadsAppearsOnlyOnce() = runTest { fixture { api, _, _, model ->
        api.reply = { request -> if ((request as BookingRequest.List).scope == BookingScope.ACTIVE) bookingPage() else bookingPage().replace("SEARCHING", "COMPLETED") }
        model.show(BookingScope.ACTIVE, null, true, overview = true); runCurrent()
        assertTrue(model.state.value.activeItems.isEmpty())
        assertEquals(BookingStatus.COMPLETED, model.state.value.items.single().status)
    } }

    @Test fun listAndDetailReadServerPlaceLabelsAndRejectMalformedPlaceData() {
        val labels = """"stops":[{"position":0,"kind":"PICKUP","name":"Stanica","formattedAddress":"Testovacia 1"},{"position":1,"kind":"DROPOFF","name":"Centrum","formattedAddress":"Testovacia 2"}],"""
        val body = bookingPage().replace("\"grossTotal\":", labels + "\"grossTotal\":")
        val item = BookingJson.page(body).items.single()
        assertEquals("Stanica", item.stops.first().name); assertEquals("Testovacia 2", item.stops.last().formattedAddress)
        assertFalse(item.toString().contains("Stanica"))
        assertTrue(BookingJson.page(bookingPage()).items.single().stops.isEmpty())
        assertEquals("Centrum", BookingJson.view(bookingBody().replace("\"longitude\":", "\"name\":\"Centrum\",\"longitude\":")).stops.last().name)
        for (bad in listOf(body.replace("\"position\":1", "\"position\":4"), body.replace("\"position\":1", "\"position\":\"1\""), body.replace("\"Stanica\"", "42"), body.replace("Stanica", "Stanica\\n"))) {
            try { BookingJson.page(bad); fail("Malformed place data accepted") } catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
    }
    private suspend fun TestScope.fixture(block: suspend TestScope.(BookingApi, AuthRepository, BookingCommands, RideViewModel) -> Unit) {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        val commands = BookingCommands(auth, BookingMemoryStore()); val model = RideViewModel(auth, commands, dispatcher)
        try { runCurrent(); block(api, auth, commands, model) }
        finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun everyServerStatusAndUnknownHasTruthfulPresentation() {
        for (status in BookingStatus.entries) {
            val value = BookingJson.view(lifecycleBody(if (status == BookingStatus.UNKNOWN) "FUTURE_STATUS" else status.name))
            assertEquals(status, value.status); assertTrue(value.status.label().isNotBlank())
        }
        assertFalse(BookingStatus.UNKNOWN.active()); assertFalse(BookingStatus.UNKNOWN.assigned())
    }
    @Test fun ratingDoubleTapAndLostReceiptRecoverWithGetWithoutAnotherPost() = runTest { fixture { api, _, _, model ->
        val unblock = CompletableDeferred<Unit>()
        var stored: Int? = null
        api.reply = { request ->
            if (request is BookingRequest.Rate) {
                unblock.await()
                stored = request.stars
                throw AuthException(Failure.NETWORK)
            }
            customerDetailBody(rating = stored)
        }
        model.show(BookingScope.HISTORY, bookingId, true); runCurrent()
        model.rate(4); model.rate(5); runCurrent()
        assertTrue(model.state.value.ratingBusy)
        assertEquals(1, api.calls.count { it is BookingRequest.Rate })
        unblock.complete(Unit); runCurrent()
        assertEquals(4, model.state.value.detail?.rating)
        assertFalse(model.state.value.ratingBusy)
        assertTrue(api.calls.last() is BookingRequest.Detail)
        model.rate(3); runCurrent()
        assertEquals(1, api.calls.count { it is BookingRequest.Rate })
    } }
    @Test fun oldRatingReceiptCannotReachTheNextSession() = runTest { fixture { api, auth, _, model ->
        val entered = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        api.reply = {
            if (it is BookingRequest.Rate) {
                entered.complete(Unit)
                withContext(NonCancellable) { unblock.await() }
                customerDetailBody(rating = 4)
            } else customerDetailBody()
        }
        model.show(BookingScope.HISTORY, bookingId, true); runCurrent()
        model.rate(4); runCurrent(); entered.await()
        auth.logout(); runCurrent()
        unblock.complete(Unit); runCurrent()
        assertNull(model.state.value.detail)
        assertFalse(model.state.value.ratingBusy)
    } }
    @Test fun malformedLifecycleTimestampsCannotBecomeConfirmed() {
        try { BookingJson.view(bookingBody("COMPLETED")); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
        try { BookingJson.view(lifecycleBody("IN_PROGRESS").replace("12:02:00", "11:02:00")); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
    }
    @Test fun assignmentIsStrictAndContainsOnlyActualVehicleFields() {
        assertEquals("TEST123", BookingJson.assignment(assignmentBody()).registration)
        for (body in listOf(assignmentBody().replace("ASSIGNED", "SEARCHING"), assignmentBody().replace("vehicleId", "unknown"), assignmentBody().replace("ECONOMY", "FAKE"))) {
            try { BookingJson.assignment(body); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
        }
    }
    @Test fun assignmentReadIsNeverAllowedForSearchingOrTerminal() = runTest { fixture { api, auth, commands, _ ->
        for (status in listOf("SEARCHING", "COMPLETED", "FUTURE")) {
            try { commands.assignment(BookingJson.view(lifecycleBody(status)), auth.state.value.epoch); fail() } catch (e: AuthException) { assertEquals(Failure.BAD_REQUEST, e.failure) }
        }
        assertTrue(api.calls.isEmpty())
    } }
    @Test fun assignmentDifferentBookingOrStatusIsRejected() = runTest { fixture { api, auth, commands, _ ->
        api.reply = { assignmentBody().replace(bookingId.toString(), UUID.randomUUID().toString()) }
        try { commands.assignment(BookingJson.view(bookingBody("ASSIGNED")), auth.state.value.epoch); fail() }
        catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
    } }
    @Test fun activeCanContainMultipleDistinctBookingsAndSelectionUsesId() = runTest { fixture { api, _, _, model ->
        val other = UUID.randomUUID()
        api.reply = { request -> if (request is BookingRequest.List) {
            val item = bookingPage().substringAfter("\"items\":[").substringBefore("],\"nextCursor")
            """{"items":[$item,${item.replace(bookingId.toString(), other.toString())}],"nextCursor":null}"""
        } else bookingBody().replace(bookingId.toString(), other.toString()) }
        model.show(BookingScope.ACTIVE, null, true); runCurrent(); assertEquals(2, model.state.value.items.size)
        model.show(BookingScope.ACTIVE, other, true); runCurrent(); assertEquals(other, model.state.value.detail!!.id)
    } }
    @Test fun opaqueHistoryPagesDeduplicateAndRefreshStartsNewGeneration() = runTest { fixture { api, _, _, model ->
        api.reply = { request -> assertTrue(request is BookingRequest.List); bookingPage().replace("\"nextCursor\":null", "\"nextCursor\":\"opaque+/%?=\"") }
        model.show(BookingScope.HISTORY, null, true); runCurrent(); assertEquals("opaque+/%?=", model.state.value.cursor)
        api.reply = { request -> assertEquals("opaque+/%?=", (request as BookingRequest.List).cursor); bookingPage() }
        model.more(); runCurrent(); assertEquals(1, model.state.value.items.size); assertNull(model.state.value.cursor)
        api.reply = { request -> assertNull((request as BookingRequest.List).cursor); bookingPage(false) }
        model.refresh(); runCurrent(); assertTrue(model.state.value.items.isEmpty()); assertTrue(model.state.value.loaded)
    } }
    @Test fun repeatedCursorIsProtocolErrorWithoutAppendingOrLooping() = runTest { fixture { api, _, _, model ->
        api.reply = { bookingPage().replace("\"nextCursor\":null", "\"nextCursor\":\"opaque\"") }
        model.show(BookingScope.HISTORY, null, true); runCurrent(); model.more(); runCurrent()
        assertEquals(Failure.PROTOCOL, model.state.value.failure); assertEquals(2, api.calls.size)
    } }
    @Test fun malformedCursorCannotReachTransportAndBadServerCursorIsRejected() {
        try { BookingRequest.List(BookingScope.HISTORY, "unsafe\n"); fail() } catch (_: IllegalArgumentException) { }
        try { BookingJson.page(bookingPage().replace("\"nextCursor\":null", "\"nextCursor\":5")); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) }
    }
    @Test fun staleDetailFromPreviousSelectionCannotOverwriteCurrent() = runTest { fixture { api, _, _, model ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val other = UUID.randomUUID()
        api.reply = { request -> if ((request as BookingRequest.Detail).id == bookingId) {
            entered.complete(Unit); withContext(NonCancellable) { release.await() }; bookingBody()
        } else bookingBody().replace(bookingId.toString(), other.toString()) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); entered.await()
        model.show(BookingScope.ACTIVE, other, true); runCurrent(); release.complete(Unit); runCurrent()
        assertEquals(other, model.state.value.detail!!.id)
    } }
    @Test fun disposedHomeCannotStopNewlySelectedRide() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertEquals(1, api.calls.size)
        model.show(BookingScope.ACTIVE, null, false)
        advanceTimeBy(5_000); runCurrent(); assertEquals(2, api.calls.size)
        assertEquals(bookingId, model.state.value.id)
        model.show(BookingScope.ACTIVE, bookingId, false)
        advanceTimeBy(60_000); runCurrent(); assertEquals(2, api.calls.size)
    } }
    @Test fun foregroundPollingStopsWhenHiddenAndRefreshesOnResume() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertEquals(1, api.calls.size)
        advanceTimeBy(5_000); runCurrent(); assertEquals(2, api.calls.size)
        model.show(BookingScope.ACTIVE, bookingId, false); advanceTimeBy(60_000); runCurrent(); assertEquals(2, api.calls.size)
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertEquals(3, api.calls.size)
    } }
    @Test fun terminalAndUnknownStatusStopPollingAndNeverReadAssignment() = runTest { fixture { api, _, _, model ->
        for (status in listOf("COMPLETED", "CANCELLED", "EXPIRED", "ABORTED", "FUTURE")) {
            model.show(BookingScope.ACTIVE, bookingId, false); api.calls.clear(); api.reply = { lifecycleBody(status) }
            model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); advanceTimeBy(60_000); runCurrent(); assertEquals(1, api.calls.size)
        }
    } }
    @Test fun failedReadBacksOffAndDisablesBusinessActions() = runTest { fixture { api, _, _, model ->
        api.reply = { throw AuthException(Failure.NETWORK) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertFalse(model.state.value.fresh)
        advanceTimeBy(9_999); runCurrent(); assertEquals(1, api.calls.size)
        advanceTimeBy(1); runCurrent(); assertEquals(2, api.calls.size)
        model.cancel(); runCurrent(); assertTrue(api.calls.none { it is BookingRequest.Cancel })
    } }
    @Test fun searchingCancelIsOneExplicitPostFollowedByAuthoritativeGet() = runTest { fixture { api, auth, _, model ->
        val epoch = auth.state.value.epoch
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        api.reply = { bookingBody("CANCELLED") }
        model.cancel(); runCurrent()
        assertEquals(cancelReconciled, api.calls)
        assertEquals(cancelReconciled.map { BookingApi.Call(it, customer.accountId, epoch) }, api.admissions)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
        assertFalse(model.state.value.cancelling || model.state.value.cancelUnknown)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun deferredCancelRefreshesTheOtherDetailAfterReconcilingTheOriginalRide() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        model.show(BookingScope.ACTIVE, otherRide, true); runCurrent()
        assertEquals(cancelStart, api.calls)
        assertEquals(otherRide, model.state.value.id)
        assertNull(model.state.value.detail)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + BookingRequest.Detail(otherRide), api.calls)
        assertEquals(otherRide, model.state.value.detail?.id)
        assertEquals(BookingStatus.EXPIRED, model.state.value.detail?.status)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun backDuringCancelRefreshesTheRideOverview() = runTest { fixture { api, auth, _, model ->
        val shell = CustomerShellViewModel()
        shell.session(auth.state.value)
        shell.detail(bookingId)
        val receipt = startDeferredCancel(api, model)
        assertTrue(shell.back())
        val back = shell.navigation.value
        assertNull(back.bookingId)
        model.show(back.bookingScope, back.bookingId, true, overview = true); runCurrent()
        assertEquals(cancelStart, api.calls)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + listOf(activePage, historyPage), api.calls)
        with(model.state.value) {
            assertTrue(overview)
            assertNull(detail)
            assertTrue(activeItems.isEmpty())
            assertEquals(BookingStatus.CANCELLED, items.single().status)
            assertTrue(fresh)
        }
    } }
    @Test fun navigatingFromCancelToHomeRefreshesItsActiveList() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        model.show(BookingScope.ACTIVE, null, true); runCurrent()
        assertEquals(cancelStart, api.calls)
        assertFalse(model.state.value.loaded)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + activePage, api.calls)
        with(model.state.value) {
            assertFalse(overview)
            assertNull(id)
            assertTrue(items.isEmpty())
            assertTrue(loaded && fresh)
        }
    } }
    @Test fun selectingHistoryListDuringCancelRefreshesItsOverview() = runTest { fixture { api, auth, _, model ->
        val shell = CustomerShellViewModel()
        shell.session(auth.state.value)
        shell.detail(bookingId)
        val receipt = startDeferredCancel(api, model)
        shell.rides(BookingScope.HISTORY)
        val list = shell.navigation.value
        model.show(list.bookingScope, list.bookingId, true, overview = true); runCurrent()
        assertEquals(cancelStart, api.calls)
        assertFalse(model.state.value.loaded)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + listOf(activePage, historyPage), api.calls)
        with(model.state.value) {
            assertEquals(BookingScope.HISTORY, scope)
            assertEquals(bookingId, items.single().id)
            assertEquals(BookingStatus.CANCELLED, items.single().status)
            assertTrue(overview && fresh)
        }
    } }
    @Test fun lostCancelResponseRefreshesCurrentListWithoutReplayingOrGuessing() = runTest { fixture { api, _, _, model ->
        // The server still reports A as searching after the lost response.
        val receipt = startDeferredCancel(api, model, originalStatus = "SEARCHING")
        model.show(BookingScope.ACTIVE, null, true); runCurrent()
        assertEquals(cancelStart, api.calls)

        receipt.completeExceptionally(AuthException(Failure.NETWORK)); runCurrent()

        assertEquals(cancelReconciled + activePage, api.calls)
        with(model.state.value) {
            assertNull(detail)
            assertEquals(bookingId, items.single().id)
            assertEquals(BookingStatus.SEARCHING, items.single().status)
            assertTrue(fresh)
            assertNull(failure)
        }
    } }
    @Test fun cancelBusinessDenialRefreshesTheCurrentDetail() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model, originalStatus = "ASSIGNED")
        model.show(BookingScope.HISTORY, otherRide, true); runCurrent()
        assertEquals(cancelStart, api.calls)

        receipt.completeExceptionally(AuthException(Failure.CONFLICT, "BOOKING_STATE_CONFLICT")); runCurrent()

        assertEquals(cancelReconciled + BookingRequest.Detail(otherRide), api.calls)
        with(model.state.value) {
            assertEquals(otherRide, detail?.id)
            assertEquals(BookingStatus.EXPIRED, detail?.status)
            assertFalse(cancelUnknown)
            assertNull(failure)
            assertTrue(fresh)
        }
    } }
    @Test fun cancelDeadlineBeforeReconciliationUsesGetForTheStillSelectedRide() = runTest { fixture { api, _, _, model ->
        startDeferredCancel(api, model)

        advanceTimeBy(60_000); runCurrent()

        assertEquals(cancelReconciled, api.calls)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
        assertFalse(model.state.value.cancelling || model.state.value.cancelUnknown)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun returningToTheOriginalIdResolvesTheNewSelectionWithItsOwnGet() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        model.show(BookingScope.ACTIVE, otherRide, true); runCurrent()
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        assertEquals(cancelStart, api.calls)
        assertNull(model.state.value.detail)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + originalDetail, api.calls)
        assertEquals(bookingId, model.state.value.detail?.id)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun accountSwitchRejectsLateCancelAndKeepsTheNewAccountsSnapshot() = runTest { fixture { api, auth, _, model ->
        val receipt = startDeferredCancel(api, model, ignoreCancellation = true)
        model.show(BookingScope.HISTORY, otherRide, true)
        model.show(BookingScope.HISTORY, otherRide, false); runCurrent()
        val oldEpoch = auth.state.value.epoch
        api.identity = customer.copy(accountId = UUID.randomUUID(), email = "other@example.test")
        auth.login(api.identity.email, "synthetic-password"); runCurrent()
        assertTrue(auth.state.value.epoch > oldEpoch)
        assertEquals(api.identity.accountId, auth.state.value.identity?.accountId)
        assertEquals(cancelStart, api.calls)
        model.show(BookingScope.HISTORY, otherRide, true); runCurrent()
        val newState = model.state.value
        assertEquals(otherRide, newState.detail?.id)
        assertEquals(auth.state.value.epoch, newState.epoch)
        assertTrue(newState.fresh)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelStart + BookingRequest.Detail(otherRide), api.calls)
        assertEquals(cancelStart.map { BookingApi.Call(it, customer.accountId, oldEpoch) } +
            BookingApi.Call(BookingRequest.Detail(otherRide), api.identity.accountId, newState.epoch), api.admissions)
        assertEquals(newState, model.state.value)
    } }
    @Test fun logoutInvalidatesDeferredCancelAndLeavesProtectedStateEmpty() = runTest { fixture { api, auth, _, model ->
        val receipt = startDeferredCancel(api, model, ignoreCancellation = true)
        model.show(BookingScope.ACTIVE, null, true, overview = true); runCurrent()
        val oldEpoch = auth.state.value.epoch
        auth.logout(); runCurrent()
        assertTrue(auth.state.value.epoch > oldEpoch)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelStart, api.calls)
        assertEquals(cancelStart.map { BookingApi.Call(it, customer.accountId, oldEpoch) }, api.admissions)
        assertEquals(RideState(epoch = auth.state.value.epoch), model.state.value)
    } }
    @Test fun clearingViewModelWhileCancelIsInFlightDiscardsItsCompletion() = runTest { fixture { api, _, _, model ->
        val owner = ViewModelStore()
        owner.put("rides", model)
        val receipt = startDeferredCancel(api, model, ignoreCancellation = true)
        model.show(BookingScope.HISTORY, otherRide, true); runCurrent()
        owner.clear()
        val clearedState = model.state.value
        assertEquals(otherRide, clearedState.id)
        assertNull(clearedState.detail)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelStart, api.calls)
        assertEquals(clearedState, model.state.value)
    } }
    @Test fun multipleSelectionsDuringCancelOnlyRefreshTheLastOne() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        val last = UUID.randomUUID()
        model.show(BookingScope.ACTIVE, otherRide, true); runCurrent()
        model.show(BookingScope.HISTORY, last, true); runCurrent()
        assertEquals(cancelStart, api.calls)
        assertEquals(last, model.state.value.id)
        assertNull(model.state.value.detail)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + BookingRequest.Detail(last), api.calls)
        assertEquals(last, model.state.value.detail?.id)
        assertEquals(BookingStatus.EXPIRED, model.state.value.detail?.status)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun lateCurrentSelectionGetCannotOverwriteASelectionMadeAfterCancel() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        val last = UUID.randomUUID()
        val releaseRead = CompletableDeferred<Unit>()
        val previousReply = api.reply
        val detailB = BookingRequest.Detail(otherRide)
        api.reply = { request ->
            if (request == detailB) withContext(NonCancellable) { releaseRead.await() }
            previousReply(request)
        }
        model.show(BookingScope.HISTORY, otherRide, true); runCurrent()
        receipt.complete(bookingBody("CANCELLED")); runCurrent()
        assertEquals(cancelReconciled + detailB, api.calls)
        assertTrue(model.state.value.loading)
        model.show(BookingScope.HISTORY, last, true); runCurrent()
        val lastState = model.state.value
        assertEquals(last, lastState.detail?.id)
        assertTrue(lastState.fresh)

        releaseRead.complete(Unit); runCurrent()

        assertEquals(cancelReconciled + listOf(detailB, BookingRequest.Detail(last)), api.calls)
        assertEquals(lastState, model.state.value)
    } }
    @Test fun repeatedCancelWhileDeferredStillSendsExactlyOnePost() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        model.cancel(); runCurrent()
        assertEquals(cancelStart, api.calls)
        assertTrue(model.state.value.cancelling)
        assertFalse(model.state.value.fresh)

        receipt.complete(bookingBody("CANCELLED")); runCurrent()
        model.cancel(); runCurrent()

        assertEquals(cancelReconciled, api.calls)
        assertFalse(model.state.value.cancelling)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun hiddenSelectionWaitsForForegroundAdmissionAfterCancel() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        model.show(BookingScope.HISTORY, otherRide, true)
        model.show(BookingScope.HISTORY, otherRide, false); runCurrent()

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled, api.calls)
        assertEquals(otherRide, model.state.value.id)
        assertNull(model.state.value.detail)
        assertFalse(model.state.value.fresh)
        model.show(BookingScope.HISTORY, otherRide, true); runCurrent()
        assertEquals(cancelReconciled + BookingRequest.Detail(otherRide), api.calls)
        assertEquals(otherRide, model.state.value.detail?.id)
        assertTrue(model.state.value.fresh)
    } }
    @Test fun failedCurrentSelectionRefreshRecoversWithGetWithoutReplayingCancel() = runTest { fixture { api, _, _, model ->
        val receipt = startDeferredCancel(api, model)
        val reply = api.reply
        api.reply = { request -> if (request == activePage) throw AuthException(Failure.RATE_LIMITED) else reply(request) }
        model.show(BookingScope.ACTIVE, null, true); runCurrent()

        receipt.complete(bookingBody("CANCELLED")); runCurrent()

        assertEquals(cancelReconciled + activePage, api.calls)
        assertEquals(Failure.RATE_LIMITED, model.state.value.failure)
        assertFalse(model.state.value.fresh || model.state.value.loading || model.state.value.cancelUnknown)
        // The failed list repeats by itself after the backoff, as a GET only.
        advanceTimeBy(9_999); runCurrent()
        assertEquals(cancelReconciled + activePage, api.calls)
        api.reply = reply
        advanceTimeBy(1); runCurrent()
        assertEquals(cancelReconciled + listOf(activePage, activePage), api.calls)
        assertTrue(model.state.value.loaded && model.state.value.fresh)
        assertNull(model.state.value.failure)
    } }
    @Test fun cancelAcceptRaceCannotOptimisticallyOverwriteAssigned() = runTest { fixture { api, auth, commands, _ ->
        api.reply = { if (it is BookingRequest.Cancel) throw AuthException(Failure.CONFLICT, "BOOKING_STATE_CONFLICT") else bookingBody("ASSIGNED") }
        val result = commands.cancel(bookingId, auth.state.value.epoch)
        assertEquals(BookingStatus.ASSIGNED, result.booking!!.status); assertEquals(Failure.CONFLICT, result.failure)
        assertEquals(listOf(BookingRequest.Cancel::class, BookingRequest.Detail::class), api.calls.map { it::class })
    } }
    @Test fun committedCancelResponseLossIsResolvedByGetWithoutMutationRetry() = runTest { fixture { api, auth, commands, _ ->
        api.reply = { if (it is BookingRequest.Cancel) throw AuthException(Failure.NETWORK) else bookingBody("CANCELLED") }
        assertEquals(BookingStatus.CANCELLED, commands.cancel(bookingId, auth.state.value.epoch).booking!!.status)
        assertEquals(1, api.calls.count { it is BookingRequest.Cancel })
    } }
    @Test fun confirmedCancellationClearsTheLostReceiptErrorOnTheOriginalDetail() = runTest { fixture { api, _, _, model ->
        val post = startDeferredCancel(api, model)
        post.completeExceptionally(AuthException(Failure.NETWORK))
        runCurrent()
        assertEquals(cancelReconciled, api.calls)
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
        assertTrue(model.state.value.fresh)
        assertFalse(model.state.value.cancelUnknown)
        assertNull(model.state.value.failure)
    } }
    @Test fun unknownCancelRemainsUnknownAndNeverRetriesAutomatically() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); api.reply = { throw AuthException(Failure.NETWORK) }
        model.cancel(); runCurrent(); advanceTimeBy(60_000); runCurrent()
        assertTrue(model.state.value.cancelUnknown); assertFalse(model.state.value.fresh)
        assertEquals(cancelReconciled, api.calls)
        assertEquals(BookingStatus.SEARCHING, model.state.value.detail?.status)
        assertEquals(Failure.NETWORK, model.state.value.failure)
    } }
    @Test fun forbiddenDetailNeverBecomesOtherAccountsData() = runTest { fixture { api, _, _, model ->
        api.reply = { throw AuthException(Failure.NOT_FOUND) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        assertNull(model.state.value.detail); assertEquals(Failure.NOT_FOUND, model.state.value.failure)
    } }
    @Test fun logoutDropsAllServerStateAndStopsReads() = runTest { fixture { api, auth, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); auth.logout(); runCurrent()
        model.show(BookingScope.ACTIVE, bookingId, false)
        assertNull(model.state.value.id); assertNull(model.state.value.detail); assertTrue(model.state.value.items.isEmpty())
        val count = api.calls.size; advanceTimeBy(60_000); runCurrent(); assertEquals(count, api.calls.size)
    } }
    @Test fun cancel401MayRefreshButCannotReplayTheMutation() = runTest { fixture { api, auth, commands, _ ->
        api.reply = { if (it is BookingRequest.Cancel) throw AuthException(Failure.UNAUTHORIZED) else bookingBody("SEARCHING") }
        val result = commands.cancel(bookingId, auth.state.value.epoch)
        assertEquals(BookingStatus.SEARCHING, result.booking!!.status)
        assertEquals(1, api.calls.count { it is BookingRequest.Cancel })
    } }
    @Test fun pauseDuringCancelDoesNotDiscardTheServerReceipt() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.reply = { request -> if (request is BookingRequest.Cancel) { entered.complete(Unit); release.await() }; bookingBody("CANCELLED") }
        model.cancel(); runCurrent(); entered.await(); model.show(BookingScope.ACTIVE, bookingId, false)
        release.complete(Unit); runCurrent(); assertEquals(BookingStatus.CANCELLED, model.state.value.detail!!.status)
        assertFalse(model.state.value.fresh); assertFalse(model.state.value.cancelUnknown)
    } }
    @Test fun cancelTransportHasEmptyBodyNoKeyAndNo503Replay() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build()); server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            try { api.booking(BookingRequest.Cancel(bookingId), "synthetic-access", 1); fail() } catch (e: AuthException) { assertEquals(Failure.UNAVAILABLE, e.failure) }
            val request = server.takeRequest(); assertEquals("POST", request.method); assertEquals("/api/v1/bookings/$bookingId/cancel", request.target)
            assertEquals(0, request.body!!.size); assertNull(request.headers["Idempotency-Key"]); assertEquals(1, server.requestCount)
        }
    }

    private val otherRide = UUID.fromString("63e4567e-e89b-12d3-a456-426614174001")
    private val activePage = BookingRequest.List(BookingScope.ACTIVE)
    private val historyPage = BookingRequest.List(BookingScope.HISTORY)
    private val cancelRequest = BookingRequest.Cancel(bookingId)
    private val originalDetail = BookingRequest.Detail(bookingId)
    private val cancelStart = listOf(originalDetail, cancelRequest)
    private val cancelReconciled = cancelStart + originalDetail

    private fun TestScope.startDeferredCancel(api: BookingApi, model: RideViewModel, originalStatus: String = "CANCELLED",
        ignoreCancellation: Boolean = false): CompletableDeferred<String> {
        val receipt = CompletableDeferred<String>()
        api.reply = { request -> when (request) {
            cancelRequest -> if (ignoreCancellation) withContext(NonCancellable) { receipt.await() } else receipt.await()
            originalDetail -> if (cancelRequest in api.calls) bookingBody(originalStatus) else bookingBody()
            activePage -> bookingPage(originalStatus == "SEARCHING")
            historyPage -> bookingPage().replace("SEARCHING", originalStatus)
            is BookingRequest.Detail -> bookingBody("EXPIRED").replace(bookingId.toString(), request.id.toString())
            else -> error("Unexpected booking request")
        } }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        assertEquals(BookingStatus.SEARCHING, model.state.value.detail?.status)
        assertTrue(model.state.value.fresh)
        model.cancel(); runCurrent()
        assertEquals(cancelStart, api.calls)
        return receipt
    }
}
