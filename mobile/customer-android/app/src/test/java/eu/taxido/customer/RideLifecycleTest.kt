package eu.taxido.customer

import androidx.lifecycle.viewModelScope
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
        "COMPLETED" -> "\"arrivedAt\":\"2026-10-29T12:01:00Z\",\"startedAt\":\"2026-10-29T12:02:00Z\",\"completedAt\":\"2026-10-29T12:03:00Z\","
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
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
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
    @Test fun searchingCancelIsOneExplicitPostFollowedByAuthoritativeGet() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        api.reply = { bookingBody("CANCELLED") }
        model.cancel(); model.cancel(); runCurrent(); assertEquals(1, api.calls.count { it is BookingRequest.Cancel })
        assertEquals(BookingStatus.CANCELLED, model.state.value.detail!!.status); assertTrue(model.state.value.fresh)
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
    @Test fun unknownCancelRemainsUnknownAndNeverRetriesAutomatically() = runTest { fixture { api, _, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); api.reply = { throw AuthException(Failure.NETWORK) }
        model.cancel(); runCurrent(); advanceTimeBy(60_000); runCurrent()
        assertTrue(model.state.value.cancelUnknown); assertFalse(model.state.value.fresh)
        assertEquals(1, api.calls.count { it is BookingRequest.Cancel })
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
}
