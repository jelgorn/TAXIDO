package eu.taxido.customer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.espresso.Espresso
import eu.taxido.customer.app.CustomerAppShell
import eu.taxido.customer.app.CustomerShellViewModel
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.AuthApi
import eu.taxido.customer.core.network.BookingRequest
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.booking.*
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RideCancelNavigationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val base = RouteDeviceApi()
    private val models = ViewModelStore()
    private val shell = CustomerShellViewModel()
    private val a = UUID.fromString("63e4567e-e89b-12d3-a456-426614174000")
    private val b = UUID.fromString("63e4567e-e89b-12d3-a456-426614174001")
    private val detailA = BookingRequest.Detail(a)
    private val detailB = BookingRequest.Detail(b)
    private val cancelA = BookingRequest.Cancel(a)
    private val active = BookingRequest.List(BookingScope.ACTIVE)
    private val history = BookingRequest.List(BookingScope.HISTORY)
    private val calls = CopyOnWriteArrayList<BookingRequest>()
    private val receipt = CompletableDeferred<Unit>()
    private val quoteId = "43e4567e-e89b-12d3-a456-426614174000"
    private val created = "2026-10-29T12:00:00Z"

    private fun detail(id: UUID, status: String) = """{"bookingId":"$id","customerId":"33e4567e-e89b-12d3-a456-426614174000",
        "quoteId":"$quoteId","status":"$status","paymentMethod":"CASH","createdAt":"$created",
        "contact":{"name":"Test","phoneNumber":"+421900000001"},
        "price":{"tariffVersionId":"53e4567e-e89b-12d3-a456-426614174000","vehicleCategory":"ECONOMY","currency":"EUR","netTotal":2.00,"vatTotal":0.46,"grossTotal":2.46},
        "stops":[{"position":0,"kind":"PICKUP","latitude":48.1,"longitude":17.1},{"position":1,"kind":"DROPOFF","latitude":48.2,"longitude":17.2}]}"""

    private fun openAndConfirmCancel() {
        val api = object : AuthApi by base {
            override suspend fun booking(request: BookingRequest, access: String, epoch: Long): String {
                calls += request
                return when (request) {
                    cancelA -> { receipt.await(); detail(a, "CANCELLED") }
                    detailA -> detail(a, if (receipt.isCompleted) "CANCELLED" else "SEARCHING")
                    detailB -> detail(b, "EXPIRED")
                    active -> """{"items":[],"nextCursor":null}"""
                    history -> """{"items":[{"bookingId":"$a","quoteId":"$quoteId","status":"CANCELLED","createdAt":"$created",
                        "paymentMethod":"CASH","vehicleCategory":"ECONOMY","currency":"EUR","grossTotal":2.46}],"nextCursor":null}"""
                    else -> error("Unexpected booking request")
                }
            }
        }
        val auth = AuthRepository(api, RouteTestStore())
        val store = object : PendingBookingStore {
            override fun load(account: UUID): PendingBooking? = null
            override fun save(value: PendingBooking) = error("Unexpected booking creation")
            override fun clear(account: UUID) = error("Unexpected booking recovery")
        }
        runBlocking { auth.login(base.identity.email, "synthetic-password") }
        val model = RideViewModel(auth, BookingCommands(auth, store))
        val map = FakeMapProvider()
        compose.runOnIdle {
            models.put("rides", model)
            shell.session(auth.state.value)
            shell.detail(a)
        }
        compose.setContent {
            val nav by shell.navigation.collectAsState()
            val state by model.state.collectAsState()
            val session by auth.state.collectAsState()
            TaxidoDesignTheme {
                CustomerAppShell(session, nav, shell, {}, {}, {}, {}, {}, {}, {}, rides = {
                    RideScreen(state, nav.bookingScope, nav.bookingId, model, map, shell::detail, shell::rides, {}, {})
                })
            }
        }
        compose.waitUntil(5_000) { model.state.value.fresh }
        compose.onNodeWithText("Zrušiť jazdu").scrollToVisible().performClick()
        compose.onNodeWithText("Potvrdiť zrušenie").performClick()
        compose.waitUntil(5_000) { cancelA in calls }
    }

    @After fun clearModels() { compose.runOnIdle { models.clear() } }

    @Test fun systemBackDuringCancelRefreshesTheOverviewWithTheServerState() {
        openAndConfirmCancel()
        Espresso.pressBack()
        compose.onNodeWithTag("booking-$a").assertDoesNotExist()
        assertNull(shell.navigation.value.bookingId)
        assertEquals(listOf(detailA, cancelA), calls)

        receipt.complete(Unit)

        compose.waitUntil(5_000) { compose.onAllNodesWithTag("booking-$a").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("booking-$a").assertExists()
        compose.onNodeWithText("Zrušená", substring = true).assertExists()
        assertEquals(listOf(detailA, cancelA, detailA, active, history), calls)
    }

    @Test fun selectingAnotherDetailDuringCancelRendersOnlyItsSnapshot() {
        openAndConfirmCancel()
        compose.runOnIdle { shell.detail(b) }
        compose.onNodeWithText("Jazda zrušená").assertDoesNotExist()
        assertEquals(listOf(detailA, cancelA), calls)

        receipt.complete(Unit)

        compose.waitUntil(5_000) { compose.onAllNodesWithText("Momentálne nie sú dostupní vodiči").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Momentálne nie sú dostupní vodiči").assertExists()
        compose.onNodeWithText("Jazda zrušená").assertDoesNotExist()
        assertEquals(listOf(detailA, cancelA, detailA, detailB), calls)
    }
}
