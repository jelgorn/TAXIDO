package eu.taxido.customer

import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.feature.booking.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in real Customer Android -> Spring -> PostgreSQL V27, no screenshots. */
class LiveCustomerTrackingDeviceTest {
    private class Store : SessionStore {
        var value: StoredRefresh? = null
        override fun load() = value
        override fun save(value: StoredRefresh) { this.value = value }
        override fun clear() { value = null }
    }
    @Test fun realAuthorized204Then200AndTerminalForeignDenial() = runBlocking<Unit>(Dispatchers.Main) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("i26CustomerLive") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = JSONObject(File(context.noBackupFilesDir, "i26-cust01-fixture.json").readText())
        suspend fun control(path: String) = withContext(Dispatchers.IO) {
            val call = URI("http://127.0.0.1:18151/customer/$path").toURL().openConnection() as HttpURLConnection
            try {
                call.requestMethod = "POST"; call.setRequestProperty("Authorization", "Bearer " + config.getString("controlKey"))
                call.connectTimeout = 3000; call.readTimeout = 15000; check(call.responseCode == 200)
                JSONObject(call.inputStream.bufferedReader().use { it.readText() })
            } finally { call.disconnect() }
        }
        val id = UUID.fromString(control("prepare").getString("bookingId"))
        val api = MobileHttpApi("http://127.0.0.1:18150", true); val auth = AuthRepository(api, Store())
        auth.login(config.getString("email"), config.getString("password")); assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        val epoch = auth.state.value.epoch; val core = CustomerTrackingCore(auth, this, true)
        core.sessionChanged(auth.state.value); core.show(id, true, true)
        suspend fun detail() = BookingJson.view(auth.booking(BookingRequest.Detail(id), epoch))
        core.read(id, detail().status, epoch); assertNull(core.state.value.point)
        control("point"); delay(15_000)
        core.read(id, detail().status, epoch); val point = requireNotNull(core.state.value.point)
        assertEquals(0.0, point.latitude, 0.0); assertEquals(0.0, point.longitude, 0.0)
        control("arrive"); assertEquals(BookingStatus.ARRIVED, detail().status)
        control("start"); assertEquals(BookingStatus.IN_PROGRESS, detail().status)
        core.show(id, true, false); assertNull(core.state.value.point)
        control("complete"); core.read(id, detail().status, epoch); assertNull(core.state.value.point)
        try { auth.booking(BookingRequest.DriverLocation(id), epoch); fail() } catch (error: AuthException) { assertEquals(Failure.CONFLICT, error.failure) }
        val foreign = AuthRepository(api, Store()); foreign.login(config.getString("otherEmail"), config.getString("password"))
        try { foreign.booking(BookingRequest.DriverLocation(id), foreign.state.value.epoch); fail() }
        catch (error: AuthException) { assertEquals(Failure.NOT_FOUND, error.failure) }
        control("results")
    }
}
