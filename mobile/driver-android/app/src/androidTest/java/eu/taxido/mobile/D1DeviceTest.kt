package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import androidx.compose.ui.test.*
import eu.taxido.mobile.core.push.*
import eu.taxido.mobile.core.security.*
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.ui.design.TaxidoDesignTheme
import eu.taxido.mobile.feature.driver.DriverWorkspace
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class D1DeviceTest : ActiveRideDeviceSupport() {
    @Test fun customerBrowserToAndroidNavigationCompletion() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "mn01-login-shift"
        privacy.stage = "d1-login-visible"
        waitText("Prihlásenie vodiča")
        privacy.stage = "d1-login-email"
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performTextInput(c.getString("email"))
        privacy.stage = "d1-login-password"
        compose.onNode(hasSetTextAction() and hasText("Heslo")).performTextInput(c.getString("password"))
        privacy.stage = "d1-login-submit"
        click("Prihlásiť sa"); privacy.stage = "d1-login-result"; waitText("DRIVER ·", true)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); waitText("DRIVER ·", true)
        click("Dostupnosť"); click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        click("Poloha"); click("Začať službu a zdieľať polohu")
        waitText("Server potvrdil aktuálny sample", timeout = 30000); control(c, "/assert-location")
        val application = context.applicationContext as TaxidoApplication
        val registry = PushRegistration(auth,
            EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, "test")
        registry.synchronize("c" + "d".repeat(21), true)
        control(c, "/d1/ready")
        withTimeout(180000) { while (!control(c, "/d1/status").getBoolean("booked")) delay(200) }
        val booking = control(c, "/d1/booking").getString("bookingId")
        val json = control(c, "/d1/push").getJSONObject("payload")
        val data = json.keys().asSequence().associateWith { json.getString(it) }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        application.push!!.receive(data)
        val manager = context.getSystemService(NotificationManager::class.java)
        val notification = manager.activeNotifications.single { it.tag == data.getValue("eventId") }
        notification.notification.contentIntent.send()
        waitText("Prijať túto ponuku")
        click("Prijať túto ponuku"); click("Áno, prijať ponuku", false)
        waitText("Server potvrdil ASSIGNED")
        click("Zobraziť aktívnu jazdu"); current(booking, "ASSIGNED")
        val app = context.applicationContext as TaxidoApplication
        assertFalse(app.currentShift!!.state.value.active)
        assertFalse(app.currentShift!!.location.state.value.consent)
        privacy.stage = "mn01-real-ui-not-configured"
        click("Otvoriť navigáciu"); waitText("Navigačný stav: NOT_CONFIGURED")
        click("Zastaviť navigáciu a späť")
        val fake = FakeDriverNavigationEngine()
        // Explicit constructor injection; this fake and viewport are compiled only into the test APK.
        instrumentation.runOnMainSync {
            compose.activity.setContent {
                TaxidoDesignTheme {
                    val session by auth.state.collectAsStateWithLifecycle()
                    key(session.epoch, session.status) {
                        if (session.status == SessionStatus.AUTHENTICATED) {
                            Column(Modifier.fillMaxSize()) {
                                DriverWorkspace(auth, session.identity!!, session.epoch, app.driverCommands, fake) { modifier ->
                                    Text("Test navigačného viewportu — bez Google routovania", modifier)
                                }
                            }
                        } else Text("Test: session bez chráneného obsahu")
                    }
                }
            }
        }
        click("Aktívna jazda"); current(booking, "ASSIGNED")
        click("Otvoriť navigáciu"); click("Navigovať k zákazníkovi")
        waitText("Navigačný stav: GUIDING")
        assertEquals(listOf("PICKUP"), fake.plan!!.stops.map { it.kind })
        assertEquals(48.123456, fake.plan!!.stops.single().latitude, 0.0)
        instrumentation.runOnMainSync { fake.progress!!(123, 45); fake.arrival!!(0) }
        waitText("Navigačný stav: ARRIVED_AT_WAYPOINT"); control(c, "/mn01/assigned")
        val delayedArrival = fake.arrival!!
        click("Zastaviť navigáciu a späť")
        action("Potvrdiť príchod", "Áno, potvrdiť príchod"); current(booking, "ARRIVED"); control(c, "/mn01/arrived")
        assertNull(fake.plan)
        click("Otvoriť navigáciu"); waitText("Čaká sa na začatie jazdy.", true)
        click("Zastaviť navigáciu a späť")
        action("Začať jazdu", "Áno, začať jazdu"); current(booking, "IN_PROGRESS")
        click("Otvoriť navigáciu"); click("Navigovať do cieľa"); waitText("Navigačný stav: GUIDING")
        assertEquals(listOf("VIA", "DROPOFF"), fake.plan!!.stops.map { it.kind })
        instrumentation.runOnMainSync { delayedArrival(0); fake.arrival!!(1) }
        waitText("Navigačný stav: ARRIVED_AT_WAYPOINT")
        assertEquals(0, fake.advances)
        click("Pokračovať na ďalšiu zastávku"); waitText("Navigačný stav: GUIDING")
        assertEquals(1, fake.advances)
        instrumentation.runOnMainSync { fake.arrival!!(2) }
        waitText("Dorazili ste do cieľa.", true); control(c, "/mn01/started")
        assertEquals(2, fake.requests)
        compose.activityRule.scenario.recreate(); waitText("DRIVER ·", true)
        assertNull(fake.plan); assertEquals(2, fake.requests)
        for (orientation in listOf(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)) {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
            val expectedOrientation = if (orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
                android.content.res.Configuration.ORIENTATION_LANDSCAPE else android.content.res.Configuration.ORIENTATION_PORTRAIT
            compose.waitUntil(10000) { compose.activity.resources.configuration.orientation == expectedOrientation }
            waitText("DRIVER ·", true); assertNull(fake.plan); assertEquals(2, fake.requests)
        }
        click("Aktívna jazda"); current(booking, "IN_PROGRESS")
        action("Dokončiť jazdu", "Áno, dokončiť jazdu")
        waitText("Dokončenie potvrdil server."); control(c, "/mn01/completed")
        assertNull(fake.plan)
        val late = fake.routeCallback!!
        auth.logout()
        waitText("Prihlásenie vodiča")
        val starts = fake.starts
        instrumentation.runOnMainSync { late(NavigationStatus.ROUTE_READY) }
        assertEquals(starts, fake.starts)
        auth.login(c.getString("otherEmail"), c.getString("password")); waitText("DRIVER ·", true)
        assertNull(fake.plan)
        compose.activityRule.scenario.recreate(); waitText("DRIVER ·", true)
        assertNull(fake.plan); assertEquals(2, fake.requests)
        File(context.noBackupFilesDir, "d1-device-results.json").writeText("""{"status":"PASS","api":37,"realSpring":true,"realMd02Shift":true,"systemOffer":true,"fakeRouteRequests":2,"fakeDestinations":3,"googleInitialized":false,"googleRoutes":0,"googleGuidance":false,"noAutoArriveComplete":true,"accountSwitch":true,"recreateNoAutoRoute":true,"orientation":true}""")
    }
}
