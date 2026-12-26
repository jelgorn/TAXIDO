package eu.taxido.customer

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.location.*
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.feature.places.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

internal fun syntheticPoint(lat: String = "48.1", lon: String = "17.1") = RoutePoint(requireNotNull(Coordinates.parse(lat, lon)), "Syntetický testovací bod")
internal class RouteTestStore : SessionStore {
    private var stored: StoredRefresh? = null
    override fun load() = stored
    override fun save(value: StoredRefresh) { stored = value }
    override fun clear() { stored = null }
}
internal class FakeMapProvider : CustomerMapAdapter {
    override val configured = true
    @Volatile var quoteRoad: List<Coordinates>? = null
    @Composable override fun HomeViewport(modifier: Modifier) { Box(modifier) { Text("TEST ADAPTER · mapa nie je Google") } }
    @Composable override fun QuoteViewport(draft: RouteDraft, road: List<Coordinates>?, modifier: Modifier) {
        androidx.compose.runtime.SideEffect { quoteRoad = road }
        Box(modifier) { Text("TEST ADAPTER · mapa nie je Google") }
    }
    @Composable override fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit) {
        Text("TEST ADAPTER · mapa nie je Google")
        TextButton({ point(syntheticPoint(if (target == "pickup") "48.1" else "48.2", if (target == "pickup") "17.1" else "17.2")) }) { Text("Test mapa: potvrdiť bod") }
    }
}
internal class DeviceFakePlacesProvider : PlaceSearchProvider {
    override val configured = true
    private class Session : PlaceSession
    override fun session(): PlaceSession = Session()
    override suspend fun predictions(query: String, session: PlaceSession) = listOf(PlaceSuggestion("test-only", "Syntetická adresa · test adapter"))
    override suspend fun details(suggestion: PlaceSuggestion, session: PlaceSession) = syntheticPoint()
}
internal class DeviceFakeLocationProvider : CustomerLocationProvider {
    override suspend fun current() = LocationFix(syntheticPoint().coordinates, true, 500f, 0)
}
internal class RouteDeviceApi : AuthApi {
    var identity = Identity(UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "synthetic@example.test", setOf(Role.CUSTOMER))
    var posts = 0
    var loss = false
    var failure: Failure? = null
    var ttl = 300L
    var road: String? = null
    var delayMillis = 0L
    var sessionRejected = false
    override suspend fun login(email: String, password: String, epoch: Long) = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(3600))
    override suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens {
        if (sessionRejected) throw AuthException(Failure.UNAUTHORIZED)
        return login("", "", epoch)
    }
    override suspend fun me(access: String, epoch: Long): Identity {
        if (sessionRejected) throw AuthException(Failure.UNAUTHORIZED)
        return identity
    }
    override suspend fun logout(refresh: String, epoch: Long) { }
    override fun cancelBefore(epoch: Long) { }
    override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String {
        check(path == "/api/v1/quotes" && method == "POST")
        posts++; kotlinx.coroutines.delay(delayMillis)
        if (loss) throw AuthException(Failure.NETWORK)
        failure?.let { throw AuthException(it) }
        val input = Json.parseToJsonElement(requireNotNull(body)).jsonObject
        val route = buildJsonObject { for (name in listOf("pickup", "dropoff")) put(name, input.getValue(name)); put("stops", kotlinx.serialization.json.JsonArray(emptyList())) }
        val now = Instant.now()
        return """{"quoteId":"43e4567e-e89b-12d3-a456-426614174000","ownerAccountId":"${identity.accountId}",
        "route":{"request":$route,"distanceMeters":2000,"durationSeconds":120,"pickupRegionCode":"TEST","pickupMunicipalityCode":"TEST_CITY","dropoffMunicipalityCode":"TEST_CITY","provider":"test_only","encodedPolyline":${road?.let(::JsonPrimitive) ?: JsonNull}},
        "tariff":{"id":"53e4567e-e89b-12d3-a456-426614174000","serviceType":"TAXI","vehicleCategory":${input.getValue("vehicleCategory")},"currency":"EUR","algorithm":"LEGACY_KM_MIN_V1","vatPercent":23},"currency":"EUR",
        "breakdown":{"entryFeeNet":0,"fixedFeeNet":0,"timeChargeNet":0,"surchargeNet":0,"perKmNetUsed":1,"outsideRateApplied":false,"distanceChargeNet":2,"minimumAdjustmentNet":0,"vatPercent":23,"netTotal":2.00,"vatTotal":0.46,"grossTotal":2.46},
        "createdAt":"$now","expiresAt":"${now.plusSeconds(ttl)}"}"""
    }
}

/** Header/footer are pinned when room permits; short windows use a scrollable full panel. */
internal fun SemanticsNodeInteraction.scrollToVisible(): SemanticsNodeInteraction {
    if (!isDisplayed()) performScrollTo()
    return this
}

/** Opening a search shows the keyboard, which resizes the form: a tap sent before that lands on the old position. */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.awaitKeyboard(view: android.view.View) {
    waitUntil(10_000) {
        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
        insets != null && insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom >
            insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
    }
    waitForIdle()
}

/** The arrow in the top bar is the only way out of an address search; the draft stays. */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.closeSearch(view: android.view.View) {
    awaitKeyboard(view)
    onNode(hasContentDescription("Späť") and hasClickAction()).assertIsDisplayed().performClick()
    waitForIdle()
}

/** The ride list is lazy: walks the whole loaded list, so presence, count and absence never depend on the viewport. */
internal fun SemanticsNodeInteractionsProvider.listedRides(): Set<String> {
    val list = onNodeWithTag(eu.taxido.customer.feature.booking.RIDE_LIST_TAG)
    val found = mutableSetOf<String>()
    // The refresh action exists only for a loaded list; an unloaded one must not pass as empty.
    onNodeWithContentDescription("Obnoviť zoznam").assertExists()
    var index = 0
    while (true) {
        try { list.performScrollToIndex(index) } catch (end: Throwable) {
            // Only the list's own "out of bounds" ends the walk; anything else is a real failure.
            if (index == 0 || generateSequence(end) { it.cause }.none { it.message?.contains("out of bounds") == true }) throw end
            break
        }
        index++
        onAllNodes(hasContentDescription("Detail jazdy") and hasClickAction()).fetchSemanticsNodes()
            .mapNotNullTo(found) { it.config.getOrNull(SemanticsProperties.TestTag)?.removePrefix("booking-") }
    }
    return found
}
internal fun SemanticsNodeInteractionsProvider.listedRide(matcher: SemanticsMatcher): SemanticsNodeInteraction {
    onNodeWithTag(eu.taxido.customer.feature.booking.RIDE_LIST_TAG).performScrollToNode(matcher)
    return onNode(matcher)
}
