package eu.taxido.mobile

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.tracking.TrackingHarness
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue

/** Test APK constructor injection; no production switch, Activity button or persisted consent. */
class RideTrackingDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun sharedForegroundServiceExplicitRideHandoffBackgroundStopAndNoRestore() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS).filter {
            // Android 10 has no notification permission to grant.
            android.os.Build.VERSION.SDK_INT >= 33 || it != Manifest.permission.POST_NOTIFICATIONS })
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate()
        val h = TrackingHarness(); val repo = h.repository()
        val app = context.applicationContext as TaxidoApplication
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load(): PendingCommand? = null
            override fun save(value: PendingCommand) = error("Tracking must not create business commands")
            override fun clear() {}
        })
        val default = DriverShift(repo, h.source, h.clock, commands, scope)
        val shift = DriverShift(repo, h.source, h.clock, commands, scope, { DriverLocationService.problem(context) }, rideTrackingEnabled = true)
        suspend fun main(block: suspend () -> Unit) = withContext(Dispatchers.Main.immediate) { block() }
        suspend fun waitFor(predicate: () -> Boolean) = withTimeout(10_000) { while (!withContext(Dispatchers.Main.immediate) { predicate() }) delay(25) }
        try {
            main {
                default.configureUi(DriverState(), true, true, false)
                assertFalse(default.requestRideStart(true, true, h.booking)); assertFalse(default.activate()); default.close()
                val vehicle = VehicleView(h.vehicle, "TEST26", "Synthetic", "I26", 4, VehicleCategory.ECONOMY,
                    Approval.APPROVED, true, h.clock.now(), h.clock.now())
                shift.configureUi(DriverState(profile = repo.profile(), vehicle = vehicle, fresh = true,
                    assignments = listOf(AssignedVehicleView(h.vehicle, vehicle, h.clock.now(), null))), true, true, false)
                // Reflection is confined to this test APK, preserving the production Application's private setter.
                app.currentShift?.close()
                TaxidoApplication::class.java.getDeclaredField("currentShift").apply { isAccessible = true }.set(app, shift)
                assertFalse(shift.requestRideStart(false, true, h.booking)); assertFalse(shift.requestRideStart(true, false, h.booking))
                assertEquals(0, h.puts); assertEquals(0, h.starts)
                h.active = false
                val now = h.clock.now()
                h.readinessVehicle = """{"vehicleId":"${h.vehicle}","registrationNumber":"TEST26","brand":"Synthetic","model":"I26","passengerCapacity":4,"category":"ECONOMY","approvalStatus":"APPROVED","active":true,"createdAt":"$now","updatedAt":"$now"}"""
                shift.coordinator.foreground(this@RideTrackingDeviceTest, true, null)
                shift.coordinator.refresh()
                shift.consentUi(true)
            }
            waitFor { h.listeners == 1 }
            main { h.emit() }; waitFor { h.puts == 1 }
            main {
                h.active = true
                assertTrue(shift.requestRideStart(true, true, h.booking))
                assertFalse(shift.location.state.value.consent)
                compose.activity.startForegroundService(Intent(compose.activity, DriverLocationService::class.java).setAction("eu.taxido.mobile.SHIFT_START"))
            }
            waitFor { shift.location.rideState.value.active && h.starts == 2 }
            main { h.advance(1); h.emit() }; waitFor { shift.location.rideState.value.receipt != null }
            val notifications = context.getSystemService(NotificationManager::class.java)
            waitFor { notifications.activeNotifications.any { it.id == DriverLocationService.NOTIFICATION } }
            val notification = notifications.activeNotifications.single { it.id == DriverLocationService.NOTIFICATION }.notification
            assertEquals("Poloha počas vašej služby. Zdieľanie môžete kedykoľvek zastaviť.", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            main {
                shift.coordinator.foreground(this@RideTrackingDeviceTest, false, null)
                shift.configureUi(DriverState(), false, true, false)
                h.advance(30)
                shift.coordinator.refresh()
            }
            waitFor { shift.state.value.status == ShiftStatus.RUNNING && h.listeners == 1 }
            main { h.emit() }
            waitFor { h.puts == 3 }
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(1, h.maximumListeners); assertEquals(1, h.maximumFlights)
            // The real immutable notification STOP action reaches the same service.
            notification.actions.single().actionIntent.send()
            waitFor { !shift.state.value.active && h.listeners == 0 }
            main { h.advance(30); h.emit() }; assertEquals(3, h.puts)
            assertNull(shift.location.rideState.value.receipt)
            main {
                val restored = DriverShift(repo, h.source, h.clock, commands, scope, rideTrackingEnabled = true)
                restored.configureUi(DriverState(), true, true, false)
                assertFalse(restored.activate()); assertFalse(restored.location.rideState.value.active); restored.close()
            }
            println("I26 device: callbacks=3 PUT=3 (dispatch=1 ride=2) maxListeners=1 maxFlights=1 background=PASS notificationStop=PASS restoreWithoutTicket=PASS")
        } finally {
            main { default.close(); shift.close(); scope.cancel() }
        }
    }

    @Test fun httpErrorsAccountBookingPhasesAndPermissionAreFailClosedOnAndroid() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load(): PendingCommand? = null
            override fun save(value: PendingCommand) = error("No tracking business command")
            override fun clear() {}
        })
        suspend fun waitFor(predicate: () -> Boolean) = withTimeout(5000) { while (!withContext(Dispatchers.Main.immediate) { predicate() }) delay(10) }
        try {
            for (failure in listOf(eu.taxido.mobile.core.network.Failure.RATE_LIMITED, eu.taxido.mobile.core.network.Failure.CONFLICT,
                eu.taxido.mobile.core.network.Failure.NOT_FOUND, eu.taxido.mobile.core.network.Failure.UNAUTHORIZED,
                eu.taxido.mobile.core.network.Failure.FORBIDDEN, eu.taxido.mobile.core.network.Failure.UNAVAILABLE, eu.taxido.mobile.core.network.Failure.NETWORK)) {
                val h = TrackingHarness(); val repo = h.repository()
                val shift = DriverShift(repo, h.source, h.clock, commands, scope, rideTrackingEnabled = true)
                withContext(Dispatchers.Main.immediate) {
                    shift.configureUi(DriverState(), true, true, false); assertTrue(shift.requestRideStart(true, true, h.booking)); assertTrue(shift.activate())
                }
                waitFor { h.listeners == 1 }
                withContext(Dispatchers.Main.immediate) { h.failure = failure; h.emit() }
                waitFor { h.puts == 1 && h.flights == 0 }
                if (failure == eu.taxido.mobile.core.network.Failure.FORBIDDEN) {
                    waitFor { !shift.state.value.active && h.listeners == 0 }
                } else {
                    withContext(Dispatchers.Main.immediate) {
                        h.failure = null
                        h.advance(60)
                        shift.coordinator.requestRefresh()
                    }
                    waitFor { shift.state.value.status == ShiftStatus.RUNNING && shift.coordinator.authority() != null && h.listeners == 1 }
                    withContext(Dispatchers.Main.immediate) { h.advance(1); h.emit() }
                    waitFor { h.puts == 2 }
                    withContext(Dispatchers.Main.immediate) {
                        for (phase in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
                            h.status = phase; shift.observeActive(repo.profile(), repo.trackingActive(h.driver)); assertTrue(shift.state.value.active)
                        }
                        if (failure == eu.taxido.mobile.core.network.Failure.CONFLICT) {
                            h.booking = java.util.UUID.randomUUID(); shift.observeActive(repo.profile(), repo.trackingActive(h.driver))
                        } else if (failure == eu.taxido.mobile.core.network.Failure.NOT_FOUND) {
                            h.active = false; shift.observeActive(repo.profile(), repo.trackingActive(h.driver))
                        } else if (failure == eu.taxido.mobile.core.network.Failure.NETWORK) {
                            h.identity = eu.taxido.mobile.core.model.Identity(java.util.UUID.randomUUID(), "other@example.test", setOf(eu.taxido.mobile.core.model.Role.DRIVER))
                            h.auth.login("other@example.test", "synthetic")
                        } else shift.configureUi(DriverState(), true, false, false)
                    }
                    waitFor { !shift.state.value.active && h.listeners == 0 }
                }
                assertNull(shift.location.rideState.value.receipt); assertEquals(1, h.maximumListeners); assertEquals(1, h.maximumFlights)
                withContext(Dispatchers.Main.immediate) { shift.close() }
            }
        } finally { scope.cancel() }
    }

    /** Host deliberately SIGKILLs a live test-owned FGS; this opt-in phase never completes normally. */
    @Test fun holdActiveTrackingForHostKill() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("i26ProcessKill") == "yes")
        val i = InstrumentationRegistry.getInstrumentation(); val context = i.targetContext
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS).filter {
            // Android 10 has no notification permission to grant.
            android.os.Build.VERSION.SDK_INT >= 33 || it != Manifest.permission.POST_NOTIFICATIONS })
            i.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate()
        val h = TrackingHarness(); val repo = h.repository()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(object : PendingCommandStore {
            override fun load(): PendingCommand? = null
            override fun save(value: PendingCommand) = error("No business commands")
            override fun clear() {}
        }), scope, { DriverLocationService.problem(context) }, rideTrackingEnabled = true)
        withContext(Dispatchers.Main.immediate) {
            val app = context.applicationContext as TaxidoApplication
            app.currentShift?.close()
            TaxidoApplication::class.java.getDeclaredField("currentShift").apply { isAccessible = true }.set(app, shift)
            shift.configureUi(DriverState(), true, true, false); assertTrue(shift.requestRideStart(true, true, h.booking))
            compose.activity.startForegroundService(Intent(compose.activity, DriverLocationService::class.java).setAction("eu.taxido.mobile.SHIFT_START"))
        }
        withTimeout(10_000) { while (!withContext(Dispatchers.Main.immediate) { h.listeners == 1 }) delay(20) }
        withContext(Dispatchers.Main.immediate) { h.emit() }
        withTimeout(5000) { while (!withContext(Dispatchers.Main.immediate) { shift.location.rideState.value.receipt != null }) delay(20) }
        java.io.File(context.noBackupFilesDir, "i26-kill-ready").writeText("READY")
        delay(120_000)
        error("Host did not kill the active tracking process")
    }

    @Test fun afterActualProcessDeathNoTrackingTicketOrService() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as TaxidoApplication
        assertFalse(app.currentShift?.state?.value?.active == true)
        assertFalse(app.currentShift?.location?.rideState?.value?.active == true)
        assertTrue(context.getSystemService(NotificationManager::class.java).activeNotifications.none { it.id == DriverLocationService.NOTIFICATION })
    }
}
