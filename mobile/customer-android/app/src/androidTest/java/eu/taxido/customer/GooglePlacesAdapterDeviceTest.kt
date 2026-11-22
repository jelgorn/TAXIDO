package eu.taxido.customer

import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.libraries.places.api.Places
import eu.taxido.customer.feature.places.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Actual SDK-backed production adapter, no key/client/network. Complements controller fake tests. */
class GooglePlacesAdapterDeviceTest {
    @Test fun disabledProductionAdapterReportsNotConfiguredWithoutInitializingGoogle() = runBlocking {
        val provider = GooglePlacesProvider(InstrumentationRegistry.getInstrumentation().targetContext, "")
        assertFalse(provider.configured); assertTrue(provider.googleAttribution)
        assertFalse(Places.isInitialized())
        val session = provider.session()
        try { provider.predictions("synthetic", session); fail("Disabled adapter issued predictions") }
        catch (error: PlaceException) { assertEquals(PlaceFailure.NOT_CONFIGURED, error.reason) }
        try { provider.details(PlaceSuggestion("synthetic-id", "Syntetická testovacia adresa"), session); fail("Disabled adapter issued details") }
        catch (error: PlaceException) { assertEquals(PlaceFailure.NOT_CONFIGURED, error.reason) }
        assertFalse(Places.isInitialized())
    }
}
