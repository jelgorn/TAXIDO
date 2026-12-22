package eu.taxido.customer

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.maps.GoogleCustomerMapAdapter
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.places.PlaceSearchState
import eu.taxido.customer.feature.profile.*
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Opt-in owner review (taxido.capture=true): the production components, synthetic content, no assertions of its own. */
class Quality02CaptureTest {
    @get:Rule val compose = createComposeRule()
    @Before fun optIn() = assumeTrue("Opt-in capture", InstrumentationRegistry.getArguments().getString("taxido.capture") == "true")

    private fun save(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir, "q2-$name.png").outputStream().use {
            compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun routeStopVariantsInTheSameContext() {
        val dark = mutableStateOf(false)
        val variants = listOf(
            "A · kruh s bodom + špendlík (použitý)" to RouteStopMarks(),
            "B · kruh + štvorec" to RouteStopMarks(pickup = R.drawable.ph_circle_bold, destination = R.drawable.ph_square_fill),
            "C · kruh + vlajka" to RouteStopMarks(pickup = R.drawable.ph_circle_bold, destination = R.drawable.ph_flag_fill))
        compose.setContent {
            TaxidoDesignTheme(dark.value) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1.7f)) {
                Surface(Modifier.width(380.dp).testTag("shot"), color = LocalTaxidoColors.current.background) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        variants.forEach { (name, marks) ->
                            Text(name, style = TaxidoType.supporting)
                            TaxidoSurface(Modifier.fillMaxWidth()) {
                                TaxidoRouteStops(listOf(
                                    RouteStopLine(RouteStop.PICKUP, "Hlavná stanica, Bratislava", label = "Miesto nástupu"),
                                    RouteStopLine(RouteStop.VIA, "Mlynské nivy 5", label = "Zastávka"),
                                    RouteStopLine(RouteStop.DESTINATION, "Letisko M. R. Štefánika", label = "Cieľ jazdy")), marks = marks)
                            }
                        }
                    }
                }
                }
            }
        }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark.value = night }; compose.waitForIdle()
            save("route-variants-${if (night) "dark" else "light"}")
        }
    }

    /** Every production place of the approved artwork, in the real state that shows it. */
    @Test fun illustrationsInTheirRealStates() {
        val dark = mutableStateOf(false); val page = mutableStateOf("history")
        val api = RouteDeviceApi(); val auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        val store = object : PendingBookingStore { override fun load(account: UUID): PendingBooking? = null; override fun save(value: PendingBooking) {}; override fun clear(account: UUID) {} }
        val model = BookingViewModel(auth, BookingCommands(auth, store))
        val now = Instant.now(); val id = UUID.randomUUID()
        val draft = RouteDraft(syntheticPoint(), syntheticPoint("48.2", "17.2"), quoteReference = id)
        val route = RouteState(draft = draft, quote = QuoteView(id, id, draft.vehicleCategory, 2000.toBigDecimal(), 120.toBigDecimal(),
            "2.46".toBigDecimal(), "2.00".toBigDecimal(), "0.46".toBigDecimal(), 23.toBigDecimal(), now, now.plusSeconds(300)), epoch = auth.state.value.epoch)
        val customer = CustomerProfile(id, id, "Žofia", "Testová", "+421900000025", "sk", now, now)
        val profile = ProfileState(customer, customer.form(), loaded = true, epoch = auth.state.value.epoch)
        fun checkout(status: PaymentIntentStatus) = BookingState(
            pending = PendingBooking(id, id, id.toString(), now).takeIf { status == PaymentIntentStatus.UNKNOWN }, ready = true, cardAvailable = true, payment = PaymentIntent(id, id, "2.46".toBigDecimal(), status,
            now, now.plusSeconds(600), null, null, 1, null, "SANDBOX", checkoutResolved = status == PaymentIntentStatus.REJECTED))
        fun ride(status: BookingStatus) = RideState(id = id, fresh = true, detail = BookingView(id, id, id, status, now, BookingContact("Žofia Testová", "+421900000025"),
            BookingPrice(id, VehicleCategory.ECONOMY, "2.00".toBigDecimal(), "0.46".toBigDecimal(), "2.46".toBigDecimal()),
            listOf(BookingStop(0, "PICKUP", syntheticPoint().coordinates), BookingStop(1, "DROPOFF", syntheticPoint("48.2", "17.2").coordinates)),
            paymentMethod = "CARD", payment = BookingPayment("GOPAY", "CAPTURED", "SANDBOX", null).takeIf { status == BookingStatus.COMPLETED }))
        val options = RideOfferModel().routeChanged(1).estimateRequested(1).estimateLoaded(1, RideEstimateSnapshot(RideOptionsEstimate(now, now.plusSeconds(90),
            RideRouteSummary("12000".toBigDecimal(), "900".toBigDecimal(), "google_routes", null, null),
            VehicleCategory.entries.map { RideOptionEstimate(it, (8 + it.ordinal * 2).toBigDecimal(), "EUR", RideAvailability.NO_NEARBY_DRIVER) }), now)).select(VehicleCategory.ECONOMY, now)
        compose.setContent {
            TaxidoDesignTheme(dark.value) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding().testTag("shot"), color = LocalTaxidoColors.current.background) {
                    androidx.compose.runtime.key(page.value) { when (page.value) {
                        "history" -> RideListScreen(RideState(loaded = true, overview = true), BookingScope.ACTIVE, {}, {}, {}, {}, {})
                        "payment-pending" -> BookingScreen(checkout(PaymentIntentStatus.UNKNOWN), route, profile, model, {}, {})
                        "payment-failed" -> BookingScreen(checkout(PaymentIntentStatus.REJECTED), route, profile, model, {}, {})
                        "payment-success" -> ActiveBookingScreen(ride(BookingStatus.COMPLETED), GoogleCustomerMapAdapter(false), {}, {}, {}, {})
                        "no-drivers-ride" -> ActiveBookingScreen(ride(BookingStatus.EXPIRED), GoogleCustomerMapAdapter(false), {}, {}, {}, {})
                        "no-drivers-vehicles" -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { VehicleSelectionPanel(options.presentation(now), {}, {}, {}) }
                        else -> Column(Modifier.padding(16.dp)) { AddressPicker(PlaceSearchState("Neexistujúca 999", noResults = true), {}, {}, false) }
                    } }
                }
            }
        }
        for (name in listOf("history", "payment-pending", "payment-failed", "payment-success", "no-drivers-ride", "no-drivers-vehicles", "address-not-found"))
            for (night in listOf(false, true)) {
                compose.runOnIdle { page.value = name; dark.value = night }; compose.waitForIdle()
                if (name == "payment-success") compose.onNodeWithText("Zaplatené kartou").performScrollTo()
                compose.waitForIdle(); save("illustration-$name-${if (night) "dark" else "light"}")
            }
    }

    /** The two route markers as the map draws them, on a plain light and dark ground (no Google map involved). */
    @Test fun mapMarkersMatchTheAddressList() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { androidx.compose.foundation.layout.Row(Modifier.testTag("shot")) {
            for (night in listOf(false, true)) {
                val context = base.createConfigurationContext(android.content.res.Configuration(base.resources.configuration).apply {
                    uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
                })
                Surface(color = androidx.compose.ui.graphics.Color(if (night) 0xFF242F3E else 0xFFE8EAED)) {
                    androidx.compose.foundation.layout.Row(Modifier.padding(24.dp)) {
                        for (id in listOf(R.drawable.pickup_marker, R.drawable.destination_marker)) androidx.compose.foundation.Image(
                            eu.taxido.customer.core.maps.pinBitmap(context, id).asImageBitmap(), null, Modifier.padding(12.dp))
                    }
                }
            }
        } }
        compose.waitForIdle(); save("map-markers")
    }
}
