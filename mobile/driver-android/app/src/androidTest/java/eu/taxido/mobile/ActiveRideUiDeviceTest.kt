package eu.taxido.mobile

import android.graphics.Bitmap
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.io.File
import java.util.UUID

class ActiveRideUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    private val id=UUID(0,1);private val other=UUID(0,2);private val time=Instant.parse("2026-10-30T12:00:00Z")
    private val identity=Identity(id,"test@example.test",setOf(Role.DRIVER))
    @Test fun startAndCompleteUseOneProtectedActionAndNeverSubmitOnTouchTapOrBack() {
        var s by mutableStateOf(state())
        var writes = 0
        fun submit() { writes++; s = s.copy(busy = true) }
        compose.setContent { TaxidoTheme { DriverScreen(
            s.toDriverUiState(DriverDestination.ACTIVE_RIDE, identity, time, id),
            DriverActions(start = ::submit, complete = ::submit)) } }
        for ((index, phase) in listOf(RideStatus.ARRIVED, RideStatus.IN_PROGRESS).withIndex()) {
            compose.runOnIdle { s = state(phase) }
            val action = if (phase == RideStatus.ARRIVED) "Začať jazdu" else "Dokončiť jazdu"
            val slider = compose.onNodeWithTag(if (phase == RideStatus.ARRIVED) "start-confirmation" else "complete-confirmation")
            slider.performTouchInput { click(); swipe(Offset(10f, centerY), center) }
            androidx.test.espresso.Espresso.pressBack()
            assertEquals(index, writes)
            if (phase == RideStatus.ARRIVED) compose.confirmStart()
            else slider.performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            assertEquals(index + 1, writes)
            compose.onNodeWithText("$action?").assertDoesNotExist()
            compose.onNodeWithText("Overujeme stav jazdy…").assertIsNotEnabled()
            compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        }
    }
    private fun state(status:RideStatus=RideStatus.ASSIGNED)=DriverState(section=DriverSection.ACTIVE,fresh=true,rideFresh=true,
        profile=DriverView(id,id,Approval.APPROVED,false,time,time,time),
        active=ActiveBooking(id,status.name,time.takeIf{status!=RideStatus.ASSIGNED},time.takeIf{status==RideStatus.IN_PROGRESS},id,id),
        ride=ActiveRide(id,status,time.takeIf{status!=RideStatus.ASSIGNED},time.takeIf{status==RideStatus.IN_PROGRESS},id,id,listOf(RideStop(0,"PICKUP",48.1,17.1),RideStop(1,"DROPOFF",48.2,17.2)),
            arrival = ArrivalCheck(ArrivalOutcome.INSIDE_ZONE,100).takeIf { status == RideStatus.ASSIGNED }),
        contact=CustomerContact(id,"Test customer","+421900000000"))
    @Test fun phasesExposeOnlyTheirCorrespondingServerAction() {
        var s by mutableStateOf(state())
        compose.setContent {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions())}}
        val phases=listOf(RideStatus.ASSIGNED to "Som na mieste",RideStatus.ARRIVED to "Začať jazdu",RideStatus.IN_PROGRESS to "Dokončiť jazdu")
        for((status,label) in phases) {
            compose.runOnIdle {s=state(status)};compose.onNodeWithText(label).assertIsDisplayed().assertIsEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            for(other in phases.map{it.second}-label) compose.onNodeWithText(other).assertDoesNotExist()
        }
    }
    @Test fun staleSuspendedWrongBookingAndPendingNeverExposeContactOrLifecycle() {
        var s by mutableStateOf(state());var calls=0
        compose.setContent {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions(arrive={ _, _ -> calls++},call={calls++}))}}
        compose.onNodeWithText("Test customer").assertIsDisplayed()
        val clean=state()
        // An outage or a pending command keeps the confirmed contact of this ride and the call button.
        for(kept in listOf(clean.copy(rideFresh=false),clean.copy(fresh=false),clean.copy(busy=true),
            clean.copy(pending=PendingCommand(id,id,DriverOperation.COMPLETE,time,bookingId=id,vehicleId=id)))) {
            compose.runOnIdle {s=kept};compose.onNodeWithText("Test customer").assertIsDisplayed()
            compose.onNodeWithContentDescription("Zavolať zákazníkovi").assertIsEnabled()
        }
        for(blocked in listOf(clean.copy(profile=clean.profile!!.copy(approvalStatus=Approval.SUSPENDED)),
            clean.copy(contact=CustomerContact(other,"Test customer","+421900000000")),
            clean.copy(contactFailure=Failure.NOT_FOUND),clean.copy(section=DriverSection.OFFERS))) {
            compose.runOnIdle {s=blocked};compose.onNodeWithText("Test customer").assertDoesNotExist()
            compose.onNodeWithContentDescription("Zavolať zákazníkovi").assertIsNotEnabled()
        }
        compose.runOnIdle { s = clean.copy(contactFailure = Failure.NOT_FOUND) }
        compose.onNodeWithText("Kontakt je nedostupný.").assertIsDisplayed()
        compose.onNodeWithTag("arrival-confirmation").assertIsEnabled()
        assertEquals(0,calls)
    }
    @Test fun completionAIsNotTheCurrentRideB() {
        val next=state().let{it.copy(active=it.active!!.copy(bookingId=other),ride=it.ride!!.copy(bookingId=other),contact=CustomerContact(other,"Test customer","+421900000000"),
            completion=CompletionView(id,"COMPLETED",time,time,time,id,id,true))}
        compose.setContent {TaxidoTheme {DriverScreen(next.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,other),DriverActions())}}
        compose.onNodeWithText("Na ceste k zákazníkovi").assertIsDisplayed();compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        compose.onNodeWithTag("arrival-confirmation").assertIsEnabled()
    }

    @Test fun phaseSummaryAndCompletionShortcutUseOnlyCorrelatedServerFacts() {
        val finished = state(RideStatus.IN_PROGRESS).copy(active = null, ride = null, contact = null,
            completion = CompletionView(id, "COMPLETED", time, time, time.plusSeconds(600), id, id, true))
        var s by mutableStateOf(state())
        var opens = 0
        val fixtures = listOf(
            Triple("pickup", state(), "Som na mieste"),
            Triple("arrived", state(RideStatus.ARRIVED), "Potvrdený príchod o 13:00"),
            Triple("active", state(RideStatus.IN_PROGRESS), "Dokončiť jazdu"),
            Triple("completed", finished, "10 min jazdy")
        )
        compose.setContent {
            TaxidoTheme {
                DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE, identity, time, id),
                    DriverActions(back = { opens++ }), Modifier.safeDrawingPadding())
            }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for ((name, value, label) in fixtures) {
            compose.runOnIdle { s = value }
            compose.onNodeWithText(label, substring = name == "completed").reveal().assertIsDisplayed()
            if (InstrumentationRegistry.getArguments().getString("captureRide06") == "true") {
                File(instrumentation.targetContext.noBackupFilesDir, "driver-ride-06-$name.png").outputStream().use {
                    check(compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                        .compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
        // The sections stay behind the map; the receipt offers one way back.
        compose.onNodeWithText("História jázd").assertDoesNotExist()
        compose.onNodeWithText("Späť na mapu").assertIsDisplayed().performClick()
        assertEquals(1, opens)
    }
    @Test fun expandedRouteShowsAToBAndAuthorizedCallWithoutAdvancingRide() {
        val s=state(RideStatus.IN_PROGRESS).let{it.copy(contact=CustomerContact(id,"Dlhé testovacie meno ".repeat(9),"+421900000000"))};var calls=0;var writes=0
        compose.setContent {CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,2f)) {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions(call={calls++},complete={writes++}))}}}
        compose.onNodeWithText("Podrobnosti").performClick();compose.onNodeWithText("Medzizastávka 1").assertDoesNotExist()
        compose.onNodeWithText(s.contact!!.name, substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Zavolať zákazníkovi").performScrollTo().performClick()
        compose.onNodeWithText("Rozumiem").performScrollTo().performClick();assertEquals(1,calls);assertEquals(0,writes)
    }
    @Test fun refreshKeepsThePrimaryActionInPlaceAndNeverWrites() {
        var s by mutableStateOf(state());var writes=0;var reads=0
        compose.setContent {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions(arrive={ _, _ -> writes++},retry={reads++}))}}
        val bounds=compose.onNodeWithTag("arrival-confirmation").fetchSemanticsNode().boundsInRoot
        val pickup = state().ride!!.stops.first().address()
        repeat(6) { index->
            compose.runOnIdle {s=state().copy(refreshing=index%2==0,rideFresh=index%2!=0)}
            assertEquals(bounds,compose.onNodeWithTag("arrival-confirmation").fetchSemanticsNode().boundsInRoot);assertEquals(0,writes)
            compose.onNodeWithText(pickup).assertIsDisplayed()
            if (index % 2 == 0) compose.onNodeWithText("Posledné overené údaje jazdy").assertIsDisplayed()
        }
        compose.runOnIdle {s=state().copy(pending=PendingCommand(id,id,DriverOperation.COMPLETE,time,bookingId=id,vehicleId=id))}
        compose.onNodeWithText("Overiť poslednú zmenu").performClick();assertEquals(1,reads);assertEquals(0,writes)
    }

    @Test fun arrivalUsesOneSliderAndAlwaysRequiresAnExplicitAction() {
        var s by mutableStateOf(state())
        val writes = mutableListOf<Pair<UUID, ArrivalMode>>()
        compose.setContent { TaxidoTheme { DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE, identity, time, s.ride!!.bookingId),
            DriverActions(arrive = { booking, mode -> writes += booking to mode; s = s.copy(busy = true, arrivalSubmitting = true) })) } }
        val slider = compose.onNodeWithTag("arrival-confirmation")
        fun show(outcome: ArrivalOutcome, booking: UUID = id, radius: Int = 100) {
            compose.runOnIdle {
                val next = state()
                s = next.copy(active = next.active!!.copy(bookingId = booking),
                    ride = next.ride!!.copy(bookingId = booking, arrival = ArrivalCheck(outcome, radius)))
            }
        }
        compose.checkUnfinishedArrival()
        slider.performTouchInput { click() }
        assertTrue(writes.isEmpty())
        for (outcome in listOf(ArrivalOutcome.OUTSIDE_ZONE, ArrivalOutcome.INSIDE_ZONE, ArrivalOutcome.OUTSIDE_ZONE,
            ArrivalOutcome.GPS_STALE, ArrivalOutcome.GPS_INACCURATE, ArrivalOutcome.GPS_UNAVAILABLE,
            ArrivalOutcome.PICKUP_UNAVAILABLE, ArrivalOutcome.INSIDE_ZONE)) {
            show(outcome, radius = 150)
            compose.onAllNodesWithTag("arrival-confirmation").assertCountEquals(1)
            outcome.warning?.let { compose.onNodeWithText(it).reveal().assertIsDisplayed() }
            slider.assertIsEnabled()
            assertTrue(writes.isEmpty())
        }
        compose.confirmArrival()
        slider.assertIsNotEnabled().assert(hasText("Potvrdzujeme príchod…"))
        slider.performTouchInput { swipeRight() }
        assertEquals(listOf(id to ArrivalMode.STANDARD), writes)
        show(ArrivalOutcome.OUTSIDE_ZONE, other, 50)
        slider.performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        slider.assertIsNotEnabled()
        assertEquals(listOf(id to ArrivalMode.STANDARD, other to ArrivalMode.MANUAL), writes)
    }
}
