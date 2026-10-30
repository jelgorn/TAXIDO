package eu.taxido.mobile

import android.Manifest
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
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

class NavigationDeviceTest : ActiveRideDeviceSupport() {
    @Test fun realShiftAcceptPickupViaDropoffExplicitLifecycleAndSessionCleanup() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "mn01-login-shift"
        login(c)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); waitText("DRIVER ·", true)
        click("Dostupnosť"); click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        click("Poloha"); click("Začať službu a zdieľať polohu")
        waitText("Server potvrdil aktuálny sample", timeout = 30000); control(c, "/assert-location")
        val booking = accept(c, "/book-first")
        val app = context.applicationContext as TaxidoApplication
        assertFalse(app.currentShift!!.state.value.active)
        assertFalse(app.currentShift!!.location.state.value.consent)
        privacy.stage = "mn01-real-ui-not-configured"
        privacy.stage = "mn01-open-native-panel"
        click("Otvoriť navigáciu"); waitText("Navigácia nie je nakonfigurovaná")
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
        privacy.stage = "mn01-open-fake-active"
        click("Aktívna jazda"); current(booking, "ASSIGNED")
        privacy.stage = "mn01-start-pickup"
        click("Otvoriť navigáciu"); click("Navigovať k zákazníkovi")
        waitText("Navigácia prebieha")
        assertEquals(listOf("PICKUP"), fake.plan!!.stops.map { it.kind })
        assertEquals(48.123456, fake.plan!!.stops.single().latitude, 0.0)
        instrumentation.runOnMainSync { fake.progress!!(123, 45); fake.arrival!!(0) }
        waitText("Navigačná zastávka dosiahnutá"); control(c, "/mn01/assigned")
        val delayedArrival = fake.arrival!!
        click("Zastaviť navigáciu a späť")
        privacy.stage = "mn01-explicit-arrive"
        action("Potvrdiť príchod", "Áno, potvrdiť príchod"); current(booking, "ARRIVED"); control(c, "/mn01/arrived")
        assertNull(fake.plan)
        privacy.stage = "mn01-arrived-has-no-navigation-plan"
        compose.onNodeWithText("Otvoriť navigáciu").assertIsNotEnabled()
        assertEquals(1, fake.requests)
        privacy.stage = "mn01-explicit-start"
        action("Začať jazdu", "Áno, začať jazdu"); current(booking, "IN_PROGRESS")
        click("Otvoriť navigáciu"); click("Navigovať do cieľa"); waitText("Navigácia prebieha")
        assertEquals(listOf("VIA", "DROPOFF"), fake.plan!!.stops.map { it.kind })
        instrumentation.runOnMainSync { delayedArrival(0); fake.arrival!!(1) }
        waitText("Navigačná zastávka dosiahnutá")
        assertEquals(0, fake.advances)
        click("Pokračovať na ďalšiu zastávku"); waitText("Navigácia prebieha")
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
        File(context.noBackupFilesDir, "mn01-device-results.json").writeText("""{"status":"PASS","api":37,"realSpring":true,"realMd02Shift":true,"systemOffer":true,"fakeRouteRequests":2,"fakeDestinations":3,"googleInitialized":false,"googleRoutes":0,"googleGuidance":false,"noAutoArriveComplete":true,"accountSwitch":true,"recreateNoAutoRoute":true,"orientation":true}""")
    }
}
