package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.DriverLocationService
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.security.SessionStore
import eu.taxido.mobile.core.security.StoredRefresh
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.DriverWorkspace
import eu.taxido.mobile.core.network.OfferQuery
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Real Activity, Workspace, DriverShift and FGS with a controlled HTTP boundary. */
class AutomaticRideTrackingUiDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun goOnlineThenAcceptCompleteAndAcceptNeverNeedsARideSharingPrompt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(BuildConfig.DEBUG && BuildConfig.RIDE_TRACKING_ENABLED && BuildConfig.TRACKING_GRANT_ENABLED &&
            InstrumentationRegistry.getArguments().getString("automaticRideTracking") == "true")
        val app = compose.activity.application as TaxidoApplication
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS)) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, permission)
        }
        val api = TrackingApi()
        val auth = AuthRepository(api, object : SessionStore {
            private var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val epoch = auth.state.value.epoch
        compose.activityRule.scenario.onActivity {
            it.setContent { TaxidoTheme { DriverWorkspace(auth, api.identity, epoch, app.driverCommands) } }
        }
        try {
            press("Prejsť online")
            compose.onNodeWithText("Po potvrdení jazdy sa vaša poloha sprístupní", substring = true).assertExists()
            compose.onNodeWithText("Zdieľať polohu aj so zákazníkom", substring = true).assertDoesNotExist()
            press("Rozumiem, pokračovať ONLINE")
            compose.waitUntil(20_000) { api.online && app.currentShift?.state?.value?.active == true }
            assertTrue(api.confirmed.isEmpty())

            val first = api.booking
            api.offerVisible = true
            accept()
            compose.waitUntil(20_000) { api.confirmed.any { it.first == first } }
            noRideSharingPrompt()
            assertAvailabilityHidden()
            confirm("Som na mieste", "Som na mieste?")
            assertAvailabilityHidden()
            confirm("Začať jazdu", "Začať jazdu?")
            assertAvailabilityHidden()
            confirm("Dokončiť jazdu", "Dokončiť jazdu?", "Potvrdiť dokončenie")
            compose.waitUntil(20_000) { first in api.revoked }
            press("Späť na mapu")

            val second = UUID.randomUUID()
            api.offerVisible = false
            api.booking = second
            api.offer = UUID.randomUUID()
            api.phase = ""
            api.offerVisible = true
            accept()
            compose.waitUntil(20_000) { api.confirmed.any { it.first == second } }
            noRideSharingPrompt()
            assertEquals(listOf(first, second), api.confirmed.map { it.first })
            assertEquals(2, api.confirmed.map { it.second }.distinct().size)
            assertEquals(2, api.calls.count { it == "POST accept" })

            assertAvailabilityHidden()

            // Adapted from the independent R02 notification regression.
            val notification = app.getSystemService(NotificationManager::class.java).activeNotifications
                .single { it.id == DriverLocationService.NOTIFICATION }.notification
            notification.actions.single { it.title.toString() == "Zastaviť zdieľanie" }.actionIntent.send()
            compose.waitUntil(20_000) { second in api.revoked }
            compose.runOnIdle {
                val shift = requireNotNull(app.currentShift)
                assertFalse(shift.location.rideState.value.active)
                assertTrue("Stopping customer tracking must preserve the already running DriverShift", shift.state.value.active)
            }

            val third = UUID.randomUUID()
            api.booking = third
            api.phase = "ARRIVED"
            compose.waitUntil(20_000) {
                app.currentShift?.coordinator?.state?.value?.verified?.snapshot?.ride?.bookingId == third &&
                    compose.onAllNodesWithText("Ste na mieste").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf(first, second), api.prepared.toList())
            assertFalse(requireNotNull(app.currentShift).location.rideState.value.active)

            notification.actions.single { it.title.toString() == "Zastaviť GPS službu" }.actionIntent.send()
            compose.waitUntil(20_000) { app.currentShift?.state?.value?.active == false }
            assertEquals("ARRIVED", api.phase)
            confirm("Začať jazdu", "Začať jazdu?")
            confirm("Dokončiť jazdu", "Dokončiť jazdu?", "Potvrdiť dokončenie")
            press("Späť na mapu")
            api.offerVisible = false
            press("Prejsť offline")
            compose.waitUntil(20_000) { !api.online }
            press("Prejsť online")
            compose.waitUntil(20_000) { api.online }
            assertEquals(listOf(first, second), api.prepared.toList())
        } finally {
            runBlocking { auth.logout() }
        }
    }

    private fun assertAvailabilityHidden() {
        compose.onNodeWithText("Prejsť offline", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Prejsť online", ignoreCase = true).assertDoesNotExist()
    }

    private fun noRideSharingPrompt() {
        compose.onNodeWithText("Zdieľať polohu so zákazníkom").assertDoesNotExist()
        compose.onNodeWithText("Poloha počas vašej služby").assertDoesNotExist()
    }

    private fun accept() = confirm("Prijať jazdu", "Prijať jazdu?")

    private fun confirm(action: String, prompt: String, submit: String = "Potvrdiť") {
        press(action)
        compose.onNodeWithText(prompt).assertExists()
        press(submit)
    }

    private fun press(label: String) {
        val button = hasText(label) and hasClickAction() and isEnabled()
        compose.waitUntil(30_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(button).performClick()
    }

    private class TrackingApi : DriverWorkspaceDeviceTest.ScriptedApi() {
        val prepared = CopyOnWriteArrayList<UUID>()
        val confirmed = CopyOnWriteArrayList<Pair<UUID, String>>()
        val revoked = CopyOnWriteArrayList<UUID>()

        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
            if (method == "GET" && path.contains("/earnings/sandbox/")) throw AuthException(Failure.NOT_FOUND)
            if (path.endsWith("/readiness")) {
                val active = if (phase in setOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) ride() else "null"
                return """{"profile":${profile()},"activeVehicle":${car()},"activeBooking":$active}"""
            }
            if (path.contains("/tracking-grant")) {
                val bookingId = UUID.fromString(path.substringBefore("/tracking-grant").substringAfterLast('/'))
                val now = Instant.now()
                return when (path.substringAfter("/tracking-grant")) {
                    "" -> { prepared += bookingId; """{"ticket":"${UUID.randomUUID()}"}""" }
                    "/revoke" -> { revoked += bookingId; "" }
                    "/confirm", "/renew" -> {
                        if (path.endsWith("/confirm")) {
                            val ticket = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(body))
                                .jsonObject.getValue("ticket").jsonPrimitive.content
                            confirmed += bookingId to ticket
                        }
                        """{"serverNow":"$now","expiresAt":"${now.plusSeconds(45)}","renewAfter":"${now.plusSeconds(15)}"}"""
                    }
                    else -> error("Unexpected tracking operation")
                }
            }
            if (method == "PUT" && path.endsWith("/location")) {
                val request = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(body)).jsonObject
                val at = request.getValue("observedAt").jsonPrimitive.content
                val expiry = Instant.parse(at).plusSeconds(30)
                val attribution = if (path.contains("/bookings/")) "" else """"driverId":"$driver","""
                return """{$attribution"observedAt":"$at","receivedAt":"$at","expiresAt":"$expiry"}"""
            }
            return super.request(method, path, body, access, epoch, query)
        }
    }
}
