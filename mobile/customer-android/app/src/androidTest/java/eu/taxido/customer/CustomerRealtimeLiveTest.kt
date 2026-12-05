package eu.taxido.customer

import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileRepository
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.json.JSONObject

class CustomerRealtimeLiveTest {
    @Test fun protectedDriverPutAndRevokeReachTheCustomer() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rt04") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "rt04-fixture")
        val config = file.readLines()
        assumeTrue(config.size == 6)
        file.delete()
        val (url, email, password, booking, intent) = config
        val id = UUID.fromString(booking)
        val transport = MobileHttpApi(url, true)
        val admitted = Channel<Pair<UUID?, String>>(Channel.UNLIMITED)
        val snapshots = AtomicInteger()
        val activeStreams = AtomicInteger()
        val attempts = AtomicInteger()
        val opens = AtomicInteger()
        val bookingReads = AtomicInteger()
        val api = object : AuthApi by transport {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long): String {
                snapshots.incrementAndGet()
                return transport.activeCustomerSnapshot(access, epoch).also { assertTrue(it.contains(intent)) }
            }
            override suspend fun booking(request: BookingRequest, access: String, epoch: Long): String {
                bookingReads.incrementAndGet()
                return transport.booking(request, access, epoch)
            }
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?,
                opened: () -> Unit, acceptFrame: (CustomerFrame) -> Unit) {
                try {
                    assertEquals(1, activeStreams.incrementAndGet())
                    attempts.incrementAndGet()
                    transport.customerStream(cursor, access, epoch, trackingBooking, {
                        opens.incrementAndGet()
                        admitted.trySend(trackingBooking to cursor).getOrThrow()
                        opened()
                    }, acceptFrame)
                } finally { activeStreams.decrementAndGet() }
            }
        }
        val auth = AuthRepository(api, memoryStore())
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        suspend fun driver(path: String, body: JSONObject, method: String = "POST", status: Int = 200): String = withContext(Dispatchers.IO) {
            val connection = java.net.URI.create(url + "/api/v1/drivers/me/bookings/" + booking + path).toURL()
                .openConnection() as java.net.HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.setRequestProperty("Authorization", "Bearer " + config[5])
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                assertEquals(status, connection.responseCode)
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally { connection.disconnect() }
        }
        try {
            auth.login(email, password)
            val realtime = CustomerRealtime(auth, ProfileRepository(auth), parent, trackingEnabled = true)
            withContext(Dispatchers.Main) { realtime.foreground(this@runBlocking, true) }
            val (account, cursor) = withTimeout(15_000) { admitted.receive() }
            assertNull(account)
            val ticket = JSONObject(driver("/tracking-grant", JSONObject().put("attemptId", UUID.randomUUID())))
                .getString("ticket")
            val grant = JSONObject().put("ticket", ticket)
            driver("/tracking-grant/confirm", grant)
            withContext(Dispatchers.Main) { realtime.track(this@runBlocking, id) }
            assertEquals(id to cursor, withTimeout(15_000) { admitted.receive() })
            assertNull(realtime.location.value.point)
            driver("/location", JSONObject().put("latitude", 48.21).put("longitude", 17.12).put("accuracyMeters", 5)
                .put("observedAt", Instant.now()).put("trackingGrant", ticket), method = "PUT")
            val reading = withTimeout(15_000) { realtime.location.first { it.point != null } }
            assertEquals(id, reading.bookingId)
            assertEquals(48.21, requireNotNull(reading.point).latitude, 0.00001)
            delay(5500)
            assertEquals(0, bookingReads.get())
            assertEquals(1, snapshots.get())
            assertTrue(admitted.tryReceive().isFailure)
            driver("/tracking-grant/revoke", grant, status = 204)
            val replacement = JSONObject(driver("/tracking-grant", JSONObject().put("attemptId", UUID.randomUUID())))
                .getString("ticket")
            assertNotEquals(ticket, replacement)
            driver("/tracking-grant/confirm", JSONObject().put("ticket", replacement))
            withTimeout(15_000) { realtime.location.first { it.point == null } }
            val (accountRecovery, recoveredCursor) = withTimeout(15_000) { admitted.receive() }
            assertNull(accountRecovery)
            assertEquals(2, snapshots.get())
            var recoveryCursor = recoveredCursor
            withTimeout(45_000) {
                do {
                    val (scope, resumedCursor) = admitted.receive()
                    if (scope == null) recoveryCursor = resumedCursor
                    else {
                        assertEquals(id, scope)
                        assertEquals(recoveryCursor, resumedCursor)
                    }
                } while (scope == null)
            }
            assertNull(realtime.location.value.point)
            driver("/location", JSONObject().put("latitude", 48.22).put("longitude", 17.12).put("accuracyMeters", 5)
                .put("observedAt", Instant.now()).put("trackingGrant", replacement), method = "PUT")
            val renewed = withTimeout(15_000) { realtime.location.first { it.point != null } }
            assertEquals(48.22, requireNotNull(renewed.point).latitude, 0.00001)
            delay(5500)
            assertTrue(snapshots.get() in 2..3)
            assertTrue(attempts.get() in 4..6)
            assertEquals(0, bookingReads.get())
            assertTrue(admitted.tryReceive().isFailure)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("rt04-metrics", "attempts=${attempts.get()} opens=${opens.get()} snapshots=${snapshots.get()} booking=0 peak=1")
            })
        } finally { parent.cancel() }
        Unit
    }

    @Test fun activeSnapshotStreamAndCancelWithPaginatedHistoryAndOpenCheckout() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rt04") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "rt04-fixture")
        val (url, email, password, booking, intent) = file.readLines()
        file.delete()
        val auth = AuthRepository(MobileHttpApi(url, true), memoryStore())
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

    private fun memoryStore() = object : SessionStore {
        private var saved: StoredRefresh? = null
        override fun load() = saved
        override fun save(value: StoredRefresh) { saved = value }
        override fun clear() { saved = null }
    }
}
