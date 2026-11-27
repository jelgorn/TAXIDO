package eu.taxido.customer

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteState
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Browser launches are intercepted before Android can perform any external HTTP. */
class PaymentRecoveryDeviceTest {
    @get:Rule val compose = createComposeRule()
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
    @Test fun canceledBrowserReturnOnlyReadsOriginalIntentAndProviderCancelResolvesIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") },
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        val base = RouteDeviceApi(); val reads = AtomicInteger(); val mutations = AtomicInteger()
        var canceled by mutableStateOf(false)
        val id = UUID.randomUUID(); val quote = UUID.randomUUID(); val now = Instant.now()
        val api = object : AuthApi by base {
            override suspend fun payment(request: PaymentIntentRequest, access: String, epoch: Long): String {
                if (request == PaymentIntentRequest.Methods) return """{"cash":false,"card":true,"provider":"GOPAY"}"""
                if (request !is PaymentIntentRequest.Read) { mutations.incrementAndGet(); error("Unexpected financial mutation") }
                assertEquals(id, request.id); reads.incrementAndGet()
                return """{"intentId":"$id","quoteId":"$quote","method":"CARD","mode":"GOPAY","environment":"SANDBOX","amount":7.38,"currency":"EUR","status":"${if(canceled) "REJECTED" else "UNKNOWN"}","createdAt":"$now","expiresAt":"${now.plusSeconds(300)}","authorizedAt":null,"bookingId":null,"revision":1,"gwUrl":"https://gw.sandbox.gopay.com/gw/v3/checkout?token=controlled-not-opened","providerState":"${if(canceled) "CANCELED" else "CREATED"}","checkoutResolved":$canceled}"""
            }
        }
        val auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        var pending: PendingBooking? = PendingBooking(base.identity.accountId, quote, UUID.randomUUID().toString(), now,
            intentId = id, customerId = UUID.randomUUID(), amount = "7.38".toBigDecimal())
        val store = object : PendingBookingStore {
            override fun load(account: UUID) = pending.also { assertEquals(base.identity.accountId, account) }
            override fun save(value: PendingBooking) { pending = value }
            override fun clear(account: UUID) { assertEquals(base.identity.accountId, account); pending = null }
        }
        val model = BookingViewModel(auth, BookingCommands(auth, store))
        lateinit var owner: Owner
        instrumentation.runOnMainSync { owner = Owner(); owner.registry.currentState = Lifecycle.State.RESUMED }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    TaxidoDesignTheme { Surface {
                        val state by model.state.collectAsState()
                        BookingScreen(state, RouteState(), ProfileState(), model, {}, {})
                    } }
                }
            }
            compose.waitUntil(10000) { model.state.value.payment != null && !model.state.value.busy }
            compose.onNodeWithText("Pokračovať na GoPay").performScrollTo().performClick()
            assertEquals(1, monitor.hits)
            instrumentation.removeMonitor(monitor)
            val unavailable = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (intent.action == Intent.ACTION_VIEW) throw android.content.ActivityNotFoundException("Controlled unavailable browser")
                    return null
                }
            }
            instrumentation.addMonitor(unavailable)
            try {
                compose.onNodeWithText("Pokračovať na GoPay").performScrollTo().performClick()
                compose.onNodeWithText("Platobnú bránu sa nepodarilo otvoriť.", substring = true).performScrollTo().assertIsDisplayed()
                assertEquals(id, pending!!.intentId); assertNull(model.state.value.booking); assertEquals(0, mutations.get())
            } finally { instrumentation.removeMonitor(unavailable); instrumentation.addMonitor(monitor) }
            val before = reads.get()
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            compose.waitUntil(10000) { reads.get() > before && !model.state.value.busy }
            assertNull(model.state.value.booking); assertEquals(id, pending!!.intentId)
            assertEquals(PaymentIntentStatus.UNKNOWN, model.state.value.payment!!.status); assertEquals(0, mutations.get())
            compose.onNodeWithText("Objednávka je potvrdená").assertDoesNotExist()
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED; canceled = true }
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            compose.waitUntil(10000) { model.state.value.payment?.checkoutResolved == true && !model.state.value.busy }
            compose.onNodeWithText("Platba bola zrušená. Objednávka nevznikla.").performScrollTo().assertIsDisplayed()
            assertNull(model.state.value.booking); assertNull(pending); assertEquals(0, mutations.get())
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync { owner.registry.currentState = Lifecycle.State.DESTROYED }
            model.viewModelScope.cancel()
        }
    }
}
