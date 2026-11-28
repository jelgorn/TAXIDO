package eu.taxido.customer.feature.places

import eu.taxido.customer.feature.route.RoutePoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

interface PlaceSession
data class PlaceSuggestion(val id: String, val label: String) {
    override fun toString() = "PlaceSuggestion[redacted]"
}
interface PlaceSearchProvider {
    val configured: Boolean
    val googleAttribution: Boolean get() = false
    fun session(): PlaceSession
    suspend fun predictions(query: String, session: PlaceSession): List<PlaceSuggestion>
    suspend fun details(suggestion: PlaceSuggestion, session: PlaceSession): RoutePoint
}
enum class PlaceFailure { NOT_CONFIGURED, NETWORK, TIMEOUT, QUOTA, INVALID_DETAILS, UNAVAILABLE }
class PlaceException(val reason: PlaceFailure) : Exception(reason.name)
data class PlaceSearchState(val query: String = "", val suggestions: List<PlaceSuggestion> = emptyList(),
    val busy: Boolean = false, val message: String? = null, val noResults: Boolean = false) {
    override fun toString() = "PlaceSearchState[redacted]"
}

/** Requests originate from input events, never from composition. Each edit cancels and fences old work. */
class PlaceSearchController(private val provider: PlaceSearchProvider, private val scope: CoroutineScope,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val mutable = MutableStateFlow(PlaceSearchState())
    val state = mutable.asStateFlow()
    val googleAttribution get() = provider.googleAttribution
    private var generation = 0L
    private var pending: Job? = null
    private var token: PlaceSession? = null
    private var started = 0L
    fun close() {
        generation++; pending?.cancel(); pending = null; token = null
        mutable.value = PlaceSearchState()
    }
    fun query(value: String) {
        val ticket = ++generation; pending?.cancel()
        mutable.value = PlaceSearchState(query = value.take(160))
        if (!provider.configured) { mutable.value = mutable.value.copy(message = "Vyhľadávanie adries teraz nie je dostupné. Skúste to neskôr alebo vyberte bod na dostupnej mape."); return }
        if (value.trim().length < 3) return
        if (token == null || nowMillis() - started >= 180_000) { token = provider.session(); started = nowMillis() }
        val session = requireNotNull(token)
        pending = scope.launch {
            delay(350)
            mutable.value = mutable.value.copy(busy = true)
            try {
                val values = withTimeout(10_000) { provider.predictions(value.trim().take(160), session) }
                if (ticket == generation) mutable.value = mutable.value.copy(busy = false, suggestions = values.take(5), noResults = values.isEmpty(),
                    message = if (values.isEmpty()) "Nenašli sa žiadne miesta. Skúste inú adresu." else null)
            } catch (_: TimeoutCancellationException) { fail(ticket, PlaceFailure.TIMEOUT) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: PlaceException) { fail(ticket, error.reason) }
        }
    }
    fun select(suggestion: PlaceSuggestion, selected: (RoutePoint) -> Unit) {
        if (mutable.value.busy || suggestion !in mutable.value.suggestions) return
        if (nowMillis() - started >= 180_000) {
            close(); mutable.value = mutable.value.copy(message = "Vyhľadávanie vypršalo. Zadajte adresu znova."); return
        }
        val session = token ?: return
        val ticket = ++generation; pending?.cancel(); token = null // Never reuse a details/completed session.
        mutable.value = mutable.value.copy(busy = true, suggestions = emptyList())
        pending = scope.launch {
            try {
                val point = withTimeout(10_000) { provider.details(suggestion, session) }
                if (ticket == generation) { mutable.value = PlaceSearchState(); selected(point) }
            } catch (_: TimeoutCancellationException) { fail(ticket, PlaceFailure.TIMEOUT) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: PlaceException) { fail(ticket, error.reason) }
        }
    }
    private fun fail(ticket: Long, reason: PlaceFailure) {
        if (ticket != generation) return
        mutable.value = mutable.value.copy(busy = false, suggestions = emptyList(), message = when (reason) {
            PlaceFailure.NOT_CONFIGURED -> "Vyhľadávanie adries teraz nie je dostupné. Skúste to neskôr alebo vyberte bod na dostupnej mape."
            PlaceFailure.TIMEOUT -> "Vyhľadávanie trvalo príliš dlho. Skúste znovu."
            PlaceFailure.QUOTA -> "Vyhľadávanie dosiahlo limit. Skúste neskôr."
            PlaceFailure.INVALID_DETAILS -> "Miesto nemá platné súradnice. Vyberte iný výsledok."
            PlaceFailure.NETWORK -> "Skontrolujte internetové pripojenie."
            PlaceFailure.UNAVAILABLE -> "Google vyhľadávanie teraz nie je dostupné. Použite dostupnú mapu."
        })
    }
}
