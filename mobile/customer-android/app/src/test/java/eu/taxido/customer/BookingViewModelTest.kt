package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.feature.booking.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookingViewModelTest {
    @Test fun preparingNextRideCannotRestorePreviousConfirmedBookingFromLateRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val api = BookingApi(); api.reply = { bookingBody().replace("\"CASH\"", "\"CARD\"") }
        val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val store = BookingMemoryStore()
        store.save(PendingBooking(customer.accountId, bookingQuote, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = BookingJson.view(bookingBody()).customerId, amount = "2.46".toBigDecimal()))
        val model = BookingViewModel(auth, BookingCommands(auth, store), dispatcher)
        try {
            runCurrent(); assertEquals(bookingId, model.state.value.booking!!.id)
            val held = CompletableDeferred<String>()
            api.reply = { withContext(NonCancellable) { held.await() } }
            model.restore(); runCurrent(); assertTrue(model.state.value.busy)
            model.prepare(); runCurrent(); assertNull(model.state.value.booking)
            held.complete(bookingBody().replace("\"CASH\"", "\"CARD\"")); runCurrent()
            assertNull(model.state.value.booking)
            model.restore(); runCurrent()
            assertTrue(model.state.value.ready); assertTrue(model.state.value.cardAvailable)
            assertNull(model.state.value.booking); assertNull(model.state.value.pending)
            assertEquals(1, api.paymentCalls.size)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
}
