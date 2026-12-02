package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import java.util.UUID

class ActiveRideUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    private val id=UUID(0,1);private val other=UUID(0,2);private val time=Instant.parse("2026-10-30T12:00:00Z")
    private val identity=Identity(id,"test@example.test",setOf(Role.DRIVER))
    @Test fun allCommandsRequireNamedConfirmationAndBackNeverSubmits() {
        var s by mutableStateOf(state())
        var dialog by mutableStateOf<String?>(null)
        var writes = 0
        compose.setContent { TaxidoTheme { DriverScreen(
            s.toDriverUiState(DriverDestination.ACTIVE_RIDE, identity, time, id).copy(confirmation = dialog),
            DriverActions(arrive = { dialog = "Som na mieste?" }, start = { dialog = "Začať jazdu?" },
                complete = { dialog = "Dokončiť jazdu?" }, confirm = { writes++; dialog = null; s = s.copy(busy = true) }, cancel = { dialog = null })) } }
        for ((index, phase) in RideStatus.entries.withIndex()) {
            compose.runOnIdle { s = state(phase) }
            val action = when (phase) { RideStatus.ASSIGNED -> "Som na mieste"; RideStatus.ARRIVED -> "Začať jazdu"; else -> "Dokončiť jazdu" }
            compose.onNodeWithText(action).performClick()
            compose.onNodeWithText("$action?").assertIsDisplayed()
            androidx.test.espresso.Espresso.pressBack()
            assertEquals(index, writes)
            compose.onNodeWithText(action).performClick()
            compose.onNodeWithText("Späť").performClick(); assertEquals(index, writes)
            compose.onNodeWithText(action).performClick()
            compose.onNodeWithText(if (phase == RideStatus.IN_PROGRESS) "Potvrdiť dokončenie" else "Potvrdiť").performTouchInput { doubleClick() }
            assertEquals(index + 1, writes)
            compose.onNodeWithText("Overujeme stav jazdy…").assertIsNotEnabled()
            compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        }
    }
    private fun state(status:RideStatus=RideStatus.ASSIGNED)=DriverState(section=DriverSection.ACTIVE,fresh=true,rideFresh=true,
        profile=DriverView(id,id,Approval.APPROVED,false,time,time,time),
        active=ActiveBooking(id,status.name,time.takeIf{status!=RideStatus.ASSIGNED},time.takeIf{status==RideStatus.IN_PROGRESS},id,id),
        ride=ActiveRide(id,status,time.takeIf{status!=RideStatus.ASSIGNED},time.takeIf{status==RideStatus.IN_PROGRESS},id,id,listOf(RideStop(0,"PICKUP",48.1,17.1),RideStop(1,"DROPOFF",48.2,17.2))),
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
        compose.setContent {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions(arrive={calls++},call={calls++}))}}
        compose.onNodeWithText("Test customer").assertIsDisplayed()
        val clean=state()
        for(blocked in listOf(clean.copy(rideFresh=false),clean.copy(fresh=false),clean.copy(busy=true),
            clean.copy(profile=clean.profile!!.copy(approvalStatus=Approval.SUSPENDED)),clean.copy(contact=CustomerContact(other,"Test customer","+421900000000")),
            clean.copy(contactFailure=Failure.NOT_FOUND),clean.copy(section=DriverSection.OFFERS),clean.copy(pending=PendingCommand(id,id,DriverOperation.COMPLETE,time,bookingId=id,vehicleId=id)))) {
            compose.runOnIdle {s=blocked};compose.onNodeWithText("Test customer").assertDoesNotExist()
            compose.onNodeWithContentDescription("Zavolať zákazníkovi").assertIsNotEnabled()
        }
        compose.runOnIdle { s = clean.copy(contactFailure = Failure.NOT_FOUND) }
        compose.onNodeWithText("Kontakt je nedostupný.").assertIsDisplayed()
        compose.onNodeWithText("Som na mieste").assertIsEnabled()
        assertEquals(0,calls)
    }
    @Test fun completionAIsNotTheCurrentRideB() {
        val next=state().let{it.copy(active=it.active!!.copy(bookingId=other),ride=it.ride!!.copy(bookingId=other),contact=CustomerContact(other,"Test customer","+421900000000"),
            completion=CompletionView(id,"COMPLETED",time,time,time,id,id,true))}
        compose.setContent {TaxidoTheme {DriverScreen(next.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,other),DriverActions())}}
        compose.onNodeWithText("Na ceste k zákazníkovi").assertIsDisplayed();compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        compose.onNodeWithText("Som na mieste").assertIsEnabled()
    }
    @Test fun expandedRoutePreservesAllViaStopsAndAuthorizedCallWithoutAdvancingRide() {
        val stops=(0..9).map{RideStop(it,when(it){0->"PICKUP";9->"DROPOFF";else->"VIA"},48.0+it*.01,17.0+it*.01)}
        val s=state(RideStatus.IN_PROGRESS).let{it.copy(ride=it.ride!!.copy(stops=stops),contact=CustomerContact(id,"Dlhé testovacie meno ".repeat(9),"+421900000000"))};var calls=0;var writes=0
        compose.setContent {CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,2f)) {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions(call={calls++},complete={writes++}))}}}
        compose.onNodeWithText("Podrobnosti").performClick();compose.onNodeWithText("Medzizastávka 8").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(s.contact!!.name, substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Zavolať zákazníkovi").performScrollTo().performClick()
        compose.onNodeWithText("Rozumiem").performScrollTo().performClick();assertEquals(1,calls);assertEquals(0,writes)
    }
    @Test fun refreshKeepsThePrimaryActionInPlaceAndNeverWrites() {
        var s by mutableStateOf(state());var writes=0;var reads=0
        compose.setContent {TaxidoTheme {DriverScreen(s.toDriverUiState(DriverDestination.ACTIVE_RIDE,identity,time,id),DriverActions(arrive={writes++},retry={reads++}))}}
        val bounds=compose.onNodeWithText("Som na mieste").fetchSemanticsNode().boundsInRoot
        val pickup = state().ride!!.stops.first().address()
        repeat(6) { index->
            compose.runOnIdle {s=state().copy(refreshing=index%2==0,rideFresh=index%2!=0)}
            assertEquals(bounds,compose.onNodeWithText("Som na mieste").fetchSemanticsNode().boundsInRoot);assertEquals(0,writes)
            compose.onNodeWithText(pickup).assertIsDisplayed()
            if (index % 2 == 0) compose.onNodeWithText("Posledné overené údaje jazdy").assertIsDisplayed()
        }
        compose.runOnIdle {s=state().copy(pending=PendingCommand(id,id,DriverOperation.COMPLETE,time,bookingId=id,vehicleId=id))}
        compose.onNodeWithText("Overiť pôvodný príkaz").performClick();assertEquals(1,reads);assertEquals(0,writes)
    }
}
