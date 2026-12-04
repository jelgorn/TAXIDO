package eu.taxido.customer

import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class CustomerRealtimeLiveTest {
    @Test fun activeSnapshotStreamAndCancelWithPaginatedHistoryAndOpenCheckout() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rt04") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "rt04-fixture")
        val (url, email, password, booking, intent) = file.readLines()
        file.delete()
        val store = object : SessionStore {
            private var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        }
        val auth = AuthRepository(MobileHttpApi(url, true), store)
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            auth.login(email, password)
            val session = auth.state.value
            assertEquals(SessionStatus.AUTHENTICATED, session.status)
            val epoch = session.epoch
            val profiles = ProfileRepository(auth)
            val projection = CustomerProjection(requireNotNull(profiles.load(epoch)).customerId)
            projection.bootstrap { auth.activeCustomerSnapshot(epoch) }
            val active = requireNotNull(projection.snapshot()).active
            assertTrue(UUID.fromString(intent) in active.paymentIntents)
            assertEquals(BookingStatus.SEARCHING, active.bookings[UUID.fromString(booking)]?.status)
            var cursor: String? = null
            val history = mutableSetOf<UUID>()
            do {
                val page = BookingJson.page(auth.booking(BookingRequest.List(BookingScope.HISTORY, cursor), epoch))
                page.items.forEach { assertTrue(history.add(it.id)) }
                cursor = page.nextCursor
            } while (cursor != null)
            assertEquals(101, history.size)
            val realtime = CustomerRealtime(auth, profiles, parent)
            realtime.foreground(this, true)
            val first = withTimeout(15000) { realtime.state.first { it.healthy } }
            auth.booking(BookingRequest.Cancel(UUID.fromString(booking)), epoch)
            withTimeout(15000) { realtime.state.first { it.healthy && it.historyGeneration > first.historyGeneration } }
            assertEquals(BookingStatus.CANCELLED, BookingJson.view(auth.booking(BookingRequest.Detail(UUID.fromString(booking)), epoch)).status)
            auth.logout()
            withTimeout(10000) { realtime.state.first { !it.healthy } }
        } finally { parent.cancel() }
        Unit
    }
}
