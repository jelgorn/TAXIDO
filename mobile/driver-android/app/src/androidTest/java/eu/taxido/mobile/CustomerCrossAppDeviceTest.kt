package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.push.EncryptedPushStore
import eu.taxido.mobile.core.push.PushRegistration
import eu.taxido.mobile.core.security.*
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Two APKs, real AD03 and MD02; no navigation fake or business shortcuts. */
class CustomerCrossAppDeviceTest : ActiveRideDeviceSupport() {
    private suspend fun awaitState(c: JSONObject, predicate: (JSONObject) -> Boolean) {
        withTimeout(180000) { while (!predicate(control(c, "/c/state"))) delay(200) }
    }
    private suspend fun observed(c: JSONObject, status: String) = awaitState(c) {
        val states = it.getJSONArray("observed"); (0 until states.length()).any { index -> states.getString(index) == status }
    }
    private suspend fun offer(c: JSONObject, notification: Boolean = true): String {
        val info = control(c, "/c/push"); val data = info.getJSONObject("payload").let { json -> json.keys().asSequence().associateWith { json.getString(it) } }
        if (!notification) {
            val offerId = data.getValue("offerId")
            click("Ponuky jázd"); waitText("Ponuka $offerId", true)
            click("Ponuka $offerId\nOFFERED • ECONOMY"); click("Prijať túto ponuku")
            return info.getString("bookingId")
        }
        val app = context.applicationContext as TaxidoApplication
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        app.push!!.receive(data)
        val manager = context.getSystemService(NotificationManager::class.java)
        withTimeout(10000) { while (manager.activeNotifications.none { it.tag == data.getValue("eventId") }) delay(20) }
        val notification = manager.activeNotifications.single { it.tag == data.getValue("eventId") }
        notification.notification.contentIntent.send(); waitText("Prijať túto ponuku")
        click("Prijať túto ponuku")
        return info.getString("bookingId")
    }
    @Test fun realCustomerAndroidToDriverAndroidLifecycleAndCancelRace() = runBlocking<Unit> {
        check(InstrumentationRegistry.getArguments().getString("i25C") == "yes")
        val c = fixture(); privacy.stage = "i25-c-wait-customer-booking"
        awaitState(c) { it.getBoolean("booked") }
        privacy.stage = "i25-c-driver-login"
        waitText("Prihlásenie vodiča")
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performTextInput(c.getString("email"))
        compose.onNode(hasSetTextAction() and hasText("Heslo")).performTextInput(c.getString("password"))
        click("Prihlásiť sa"); waitText("DRIVER ·", true)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); waitText("DRIVER ·", true)
        // Register before GPS makes the driver eligible: the worker snapshots push targets at offer creation.
        val registry = PushRegistration(auth, EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")),
            AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, "test")
        registry.synchronize("c" + "d".repeat(21), true)
        click("Dostupnosť"); click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        click("Poloha"); click("Začať službu a zdieľať polohu"); waitText("Server potvrdil aktuálny sample", timeout = 30000)
        control(c, "/assert-location"); control(c, "/c/ready")
        awaitState(c) { it.getBoolean("booked") }; observed(c, "SEARCHING")
        privacy.stage = "i25-c-driver-accept"
        val booking = offer(c); click("Potvrdiť ACCEPT", false); waitText("Server potvrdil ASSIGNED")
        click("Zobraziť aktívnu jazdu"); current(booking, "ASSIGNED")
        // Presentation callbacks must remain usable after command busy -> idle and across new Home/ride hops.
        repeat(2) { click("Dostupnosť"); click("Aktívna jazda"); current(booking, "ASSIGNED") }
        observed(c, "ASSIGNED")
        val app = context.applicationContext as TaxidoApplication
        assertFalse(app.currentShift!!.state.value.active)
        privacy.stage = "i25-c-driver-arrive"
        action("Potvrdiť príchod", "Potvrdiť ARRIVE"); current(booking, "ARRIVED"); observed(c, "ARRIVED")
        privacy.stage = "i25-c-driver-start"
        action("Začať jazdu", "Potvrdiť START"); current(booking, "IN_PROGRESS"); observed(c, "IN_PROGRESS")
        privacy.stage = "i25-c-driver-complete"
        action("Dokončiť jazdu", "Potvrdiť COMPLETE"); waitText("Server potvrdil COMPLETED"); observed(c, "COMPLETED")
        control(c, "/c/assert-main")
        awaitState(c) { it.getBoolean("history") }
        privacy.stage = "i25-c-driver-race-shift"
        click("Poloha"); click("Začať službu a zdieľať polohu"); waitText("Server potvrdil aktuálny sample", timeout = 30000)
        control(c, "/c/race-shift-ready"); awaitState(c) { it.getBoolean("raceBooked") }
        privacy.stage = "i25-c-driver-race-accept"
        val raceBooking = offer(c, notification = false); control(c, "/c/race-driver-ready")
        awaitState(c) { it.getBoolean("raceCustomerReady") }; click("Potvrdiť ACCEPT", false)
        var outcome: JSONObject
        withTimeout(45000) { do { delay(200); outcome = control(c, "/c/race-result") } while (!outcome.getBoolean("done")) }
        control(c, "/c/assert-race")
        val result = control(c, "/c/race-result")
        if (result.getString("status") == "ASSIGNED") {
            waitText("Server potvrdil ASSIGNED"); click("Zobraziť aktívnu jazdu"); current(raceBooking, "ASSIGNED")
            // Let Customer verify the race result before releasing its real reservation through Driver UI.
            awaitState(c) { it.optBoolean("raceCustomerObserved", false) }
            action("Potvrdiť príchod", "Potvrdiť ARRIVE"); current(raceBooking, "ARRIVED")
            action("Začať jazdu", "Potvrdiť START"); current(raceBooking, "IN_PROGRESS")
            action("Dokončiť jazdu", "Potvrdiť COMPLETE"); waitText("Server potvrdil COMPLETED")
        }
        File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText("{\"status\":\"PASS\",\"realDriverUiAcceptArriveStartComplete\":true,\"realMd02Gps\":true,\"localPushContract\":true,\"realAndroidCancelAcceptRace\":true,\"googleInitialized\":false}")
    }
}
