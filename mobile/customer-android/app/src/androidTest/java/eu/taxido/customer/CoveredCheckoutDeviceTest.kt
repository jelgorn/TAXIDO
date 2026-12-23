package eu.taxido.customer

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteState
import java.net.URI
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A covered checkout must not leave the screen. Every browser launch is intercepted; nothing reaches a gateway. */
class CoveredCheckoutDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun coveredCheckoutOpensNoGatewayAndFollowsNoBookingUntilShownAgain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") },
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        val store = object : PendingBookingStore {
            override fun load(account: UUID): PendingBooking? = null
            override fun save(value: PendingBooking) = error("Unexpected booking creation")
            override fun clear(account: UUID) = Unit
        }
        val auth = AuthRepository(RouteDeviceApi(), RouteTestStore())
        val model = BookingViewModel(auth, BookingCommands(auth, store))
        val now = Instant.now()
        val gateway = PaymentIntent(UUID.randomUUID(), UUID.randomUUID(), "2.46".toBigDecimal(), PaymentIntentStatus.PENDING_AUTHORIZATION,
            now, now.plusSeconds(300), null, null, 1, URI("https://gw.sandbox.gopay.com/gw/v3/checkout?token=controlled-not-opened"), "SANDBOX")
        val booking = BookingJson.view("""{"bookingId":"${UUID.randomUUID()}","customerId":"${UUID.randomUUID()}","quoteId":"${gateway.quoteId}",
            "status":"SEARCHING","paymentMethod":"CASH","createdAt":"$now","contact":{"name":"Test","phoneNumber":"+421900000001"},
            "price":{"tariffVersionId":"${UUID.randomUUID()}","vehicleCategory":"ECONOMY","currency":"EUR","netTotal":2.00,"vatTotal":0.46,"grossTotal":2.46},
            "stops":[{"position":0,"kind":"PICKUP","latitude":48.1,"longitude":17.1},{"position":1,"kind":"DROPOFF","latitude":48.2,"longitude":17.2}]}""")
        val state = mutableStateOf(BookingState(ready = true, cardAvailable = true, busy = true, committing = true))
        val shown = mutableStateOf(true)
        val followed = mutableListOf<UUID>()
        try {
            compose.setContent {
                CompositionLocalProvider(LocalContentShown provides shown.value) {
                    TaxidoDesignTheme { Surface {
                        BookingScreen(state.value, RouteState(), ProfileState(), model, {}, {}, { followed += it })
                    } }
                }
            }
            // This screen created the intent; the answer arrives while the session is being checked.
            compose.runOnIdle { shown.value = false }
            compose.runOnIdle { state.value = BookingState(ready = true, cardAvailable = true, payment = gateway) }
            compose.waitForIdle()
            assertEquals("covered checkout opened the gateway", 0, monitor.hits)
            compose.runOnIdle { shown.value = true }
            compose.waitForIdle()
            assertEquals(1, monitor.hits)
            compose.runOnIdle { shown.value = false }
            compose.runOnIdle { shown.value = true }
            compose.waitForIdle()
            assertEquals("a return opens the gateway again", 1, monitor.hits)

            compose.runOnIdle { shown.value = false }
            compose.runOnIdle { state.value = BookingState(ready = true, booking = booking) }
            compose.waitForIdle()
            assertTrue("covered checkout navigated", followed.isEmpty())
            compose.runOnIdle { shown.value = true }
            compose.waitForIdle()
            assertEquals(listOf(booking.id), followed)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
