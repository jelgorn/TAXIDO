package eu.taxido.customer

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.feature.booking.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Test APK only. No Activity, renderer, screenshots, disk GPS or production activation. */
class CustomerTrackingDeviceTest {
    private class Store : SessionStore {
        var saved: StoredRefresh? = null
        var writes = 0
        override fun load() = saved
        override fun save(value: StoredRefresh) { saved = value; writes++ }
        override fun clear() { saved = null }
    }
    private class Api : AuthApi {
        var identity = Identity(UUID.randomUUID(), "synthetic@example.test", setOf(Role.CUSTOMER))
        var calls = 0
        var reply: suspend () -> String = { point() }
        override suspend fun login(email: String, password: String, epoch: Long) =
            Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(86400))
        override suspend fun refresh(token: String, attempt: String, epoch: Long) = login("", "", epoch)
        override suspend fun me(access: String, epoch: Long) = identity
        override suspend fun logout(refresh: String, epoch: Long) { }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String = error("Unexpected API")
        override suspend fun booking(request: BookingRequest, access: String, epoch: Long): String {
            check(request is BookingRequest.DriverLocation); calls++; return reply()
        }
        override fun cancelBefore(epoch: Long) { }
    }
    companion object {
        private fun point(now: Instant = Instant.now()) =
            """{"latitude":0,"longitude":0,"accuracyMeters":10,"observedAt":"$now","expiresAt":"${now.plusSeconds(45)}"}"""
    }
    @Test fun offActiveStatusesRateGateNoPersistenceAndStop() = runBlocking(Dispatchers.Main) {
        val api = Api(); val store = Store(); val auth = AuthRepository(api, store); auth.login("synthetic@example.test", "synthetic")
        val id = UUID.randomUUID(); val off = CustomerTrackingCore(auth, this)
        off.show(id, true, true); off.read(id, BookingStatus.ASSIGNED, auth.state.value.epoch); assertEquals(0, api.calls)
        var time = 0L; val now = Instant.now()
        val core = CustomerTrackingCore(auth, this, true, { time }, { now.plusMillis(time) })
        core.sessionChanged(auth.state.value); core.show(id, true, true)
        for (status in BookingStatus.entries.filterNot { it.assigned() }) core.read(id, status, auth.state.value.epoch)
        assertEquals(0, api.calls)
        val writes = store.writes
        for (status in listOf(BookingStatus.ASSIGNED, BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS)) {
            api.reply = { point(now.plusMillis(time)) }; core.read(id, status, auth.state.value.epoch)
            assertNotNull(core.state.value.point); val count = api.calls
            time += 14_999; core.read(id, status, auth.state.value.epoch); assertEquals(count, api.calls); time++
        }
        assertEquals(3, api.calls); assertEquals(writes, store.writes)
        api.reply = { "" }; core.read(id, BookingStatus.ASSIGNED, auth.state.value.epoch); assertNull(core.state.value.point)
        core.show(id, true, false); time += 60_000; core.read(id, BookingStatus.ASSIGNED, auth.state.value.epoch); assertEquals(4, api.calls)
    }
    @Test fun delayedOldAccountAndBookingCannotPublishOrOverlap() = runBlocking(Dispatchers.Main) {
        val api = Api(); val auth = AuthRepository(api, Store()); auth.login("synthetic@example.test", "synthetic")
        val a = UUID.randomUUID(); val b = UUID.randomUUID(); val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
        var time = 0L; val core = CustomerTrackingCore(auth, this, true, { time })
        core.sessionChanged(auth.state.value); core.show(a, true, true)
        api.reply = { entered.complete(Unit); withContext(NonCancellable) { release.await() }; point() }
        val old = launch { core.read(a, BookingStatus.ASSIGNED, auth.state.value.epoch) }; entered.await()
        core.show(b, true, true); time += 15_000; core.read(b, BookingStatus.ASSIGNED, auth.state.value.epoch)
        assertEquals(1, api.calls)
        api.identity = api.identity.copy(accountId = UUID.randomUUID()); auth.login("synthetic@example.test", "synthetic")
        core.sessionChanged(auth.state.value); release.complete(Unit); old.join(); assertNull(core.state.value.point)
        core.read(b, BookingStatus.ASSIGNED, auth.state.value.epoch); assertEquals(1, api.calls)
    }
    @Test fun realAndroidMonotonicExpiryAndRefreshErasePoint() = runBlocking(Dispatchers.Main) {
        val api = Api(); val auth = AuthRepository(api, Store()); auth.login("synthetic@example.test", "synthetic")
        val core = CustomerTrackingCore(auth, this, true); val id = UUID.randomUUID()
        core.sessionChanged(auth.state.value); core.show(id, true, true)
        val now = Instant.now(); api.reply = { point(now).replace(now.plusSeconds(45).toString(), now.plusMillis(250).toString()) }
        core.read(id, BookingStatus.ASSIGNED, auth.state.value.epoch); assertNotNull(core.state.value.point)
        delay(300); assertNull(core.state.value.point)
        auth.revalidate(); core.sessionChanged(auth.state.value); assertNull(core.state.value.point)
        core.show(id, true, false)
    }
}
