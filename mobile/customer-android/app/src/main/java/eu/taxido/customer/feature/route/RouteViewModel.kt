package eu.taxido.customer.feature.route

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.location.*
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.places.*
import eu.taxido.customer.feature.quote.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RouteState(val draft: RouteDraft = RouteDraft(), val target: String = "pickup", val step: Int = 1,
    val searching: Boolean = false, val locating: Boolean = false, val busy: Boolean = false,
    val quote: QuoteView? = null, val knownQuoteId: UUID? = null, val expired: Boolean = false, val message: String? = null, val epoch: Long = -1,
    val quoteFailure: Failure? = null, val quoteFailureCode: String? = null,
    val homeLocation: HomeLocation = HomeLocation(), val pendingVia: Via? = null, val pendingMapPoint: RoutePoint? = null) {
    val editingDraft get() = pendingVia?.let { draft.copy(stops = draft.stops + it) } ?: draft
}

data class LocationPermissionRequest(val epoch: Long, val target: String, val generation: Long, val home: Boolean = false)
data class HomeLocation(val fix: LocationFix? = null, val request: Long = 0, val loading: Boolean = false,
    val failure: LocationFailure? = null)

class RouteViewModel(private val auth: AuthRepository, private val quotes: QuoteRepository,
    places: PlaceSearchProvider, private val location: CustomerLocationProvider,
    private val now: () -> Instant = Instant::now) : ViewModel() {
    private val mutable = MutableStateFlow(RouteState())
    val state = mutable.asStateFlow()
    val session = auth.state
    val search = PlaceSearchController(places, viewModelScope)
    private var owner: UUID? = null
    private var generation = 0L
    private var quoteJob: Job? = null
    private var locationJob: Job? = null
    private var expiryJob: Job? = null
    private var homeExpiry: Job? = null
    private var locationGeneration = 0L
    init {
        viewModelScope.launch {
            auth.state.collect { session ->
                // Same-identity refresh may temporarily hide UI but does not restore another owner's draft.
                if (session.epoch != mutable.value.epoch || session.identity?.accountId?.let { it != owner } == true) {
                    cancelAll(); owner = session.identity?.accountId
                    mutable.value = RouteState(epoch = session.epoch)
                }
                if (session.status == SessionStatus.AUTHENTICATED) owner = session.identity?.accountId
                else if (!session.status.keepsOwner) {
                    cancelAll(); owner = null; mutable.value = RouteState(epoch = session.epoch)
                }
            }
        }
    }
    private fun cancelAll() { generation++; quoteJob?.cancel(); expiryJob?.cancel(); homeExpiry?.cancel(); cancelInput() }
    fun cancelInput() {
        search.close(); locationGeneration++; locationJob?.cancel()
        mutable.value = mutable.value.copy(searching = false, locating = false, pendingMapPoint = null,
            homeLocation = mutable.value.homeLocation.copy(loading = false))
    }
    fun cancelEdit() {
        cancelInput()
        if (mutable.value.pendingVia != null) {
            mutable.value = mutable.value.copy(pendingVia = null, target = "pickup")
        }
    }
    private fun change(draft: RouteDraft, keepSearch: Boolean = false) {
        if (draft == mutable.value.draft) return
        generation++; quoteJob?.cancel(); expiryJob?.cancel()
        if (!keepSearch) cancelInput()
        val target = mutable.value.target.takeIf { candidate -> draft.entries().any { it.id == candidate } } ?: "pickup"
        mutable.value = mutable.value.copy(draft = draft, target = target, quote = null, knownQuoteId = null, expired = false,
            busy = false, message = null, quoteFailure = null, quoteFailureCode = null, pendingVia = if (keepSearch) mutable.value.pendingVia else null)
    }
    fun target(id: String) {
        val current = mutable.value
        if (current.editingDraft.entries().none { it.id == id }) return
        if (current.pendingVia?.id == id) cancelInput() else cancelEdit()
        mutable.value = mutable.value.copy(target = id, step = 1, message = null)
    }
    fun point(value: RoutePoint) {
        val current = mutable.value
        val draft = current.editingDraft.point(current.target, value)
        if (draft == mutable.value.draft) cancelInput() else change(draft)
    }
    fun previewMapPoint(value: RoutePoint) {
        val current = mutable.value
        if (current.step != 1 || current.searching || current.locating) return
        val previous = current.editingDraft.entries().firstOrNull { it.id == current.target }?.point
        val source = if (previous?.googlePlace == true || previous?.source == "PLACES") "PLACES" else "MAP"
        mutable.value = current.copy(pendingMapPoint = RoutePoint(value.coordinates, "Bod vybraný na mape", source = source))
    }
    fun cancelMapPoint() {
        mutable.value = mutable.value.copy(pendingMapPoint = null)
    }
    fun confirmMapPoint() {
        mutable.value.pendingMapPoint?.let(::point)
    }
    fun add() {
        val current = mutable.value
        if (current.quote != null) {
            if (current.pendingVia != null || current.draft.stops.size >= 8) return
            cancelInput()
            val pending = Via()
            mutable.value = mutable.value.copy(pendingVia = pending, target = pending.id, step = 1)
            return
        }
        val draft = mutable.value.draft.add(); change(draft)
        draft.stops.lastOrNull()?.let { target(it.id) }
    }
    fun remove(id: String) {
        if (mutable.value.pendingVia?.id == id) { cancelEdit(); return }
        change(mutable.value.draft.remove(id))
        if (mutable.value.target == id) target("pickup")
    }
    fun move(id: String, offset: Int) { change(mutable.value.draft.move(id, offset)) }
    fun category(value: VehicleCategory) { change(mutable.value.draft.category(value)) }
    fun bookingCreated(quoteId: UUID) {
        if (mutable.value.quote?.quoteId != quoteId) return
        expiryJob?.cancel()
        mutable.value = mutable.value.copy(quote = null, knownQuoteId = null, expired = false,
            draft = mutable.value.draft.copy(quoteReference = null), message = "Objednávka už vznikla. Ďalšia jazda vyžaduje novú cenovú ponuku.")
    }
    fun step(value: Int) {
        cancelEdit()
        val error = if (value > 1) mutable.value.draft.error() else null
        mutable.value = mutable.value.copy(step = if (error == null) value.coerceIn(1, 3) else 1, message = error)
    }
    fun openSearch() {
        cancelInput()
        mutable.value = mutable.value.copy(searching = true)
        search.query("")
    }
    fun queryAddress(value: String) {
        val current = mutable.value
        if (!current.searching) return
        if (search.state.value.query != value) change(current.draft.point(current.target, null), keepSearch = true)
        search.query(value)
    }
    fun suggestion(value: PlaceSuggestion) {
        val target = mutable.value.target; val epoch = mutable.value.epoch
        search.select(value) { if (mutable.value.target == target && mutable.value.epoch == epoch) point(it) }
    }
    fun permissionDenied() { mutable.value = mutable.value.copy(message = "Prístup k polohe ste nepovolili. Vyhľadajte adresu alebo použite mapu.") }
    fun locationPermissionRequest(home: Boolean = false): LocationPermissionRequest {
        cancelInput()
        return LocationPermissionRequest(mutable.value.epoch, mutable.value.target, locationGeneration, home)
    }
    fun locationPermissionResult(request: LocationPermissionRequest, granted: Boolean) {
        val current = mutable.value
        if (request.epoch != current.epoch || request.target != current.target || request.generation != locationGeneration ||
            auth.state.value.epoch != request.epoch || auth.state.value.status != SessionStatus.AUTHENTICATED) return
        if (granted) locate(request.home)
        else if (request.home) homeLocationFailed(LocationFailure.DENIED)
        else permissionDenied()
    }
    fun locate(home: Boolean = false) {
        cancelInput()
        val ticket = ++locationGeneration; val epoch = mutable.value.epoch; val target = mutable.value.target
        if (home) {
            homeExpiry?.cancel()
            mutable.value = mutable.value.copy(homeLocation = HomeLocation(loading = true))
        } else mutable.value = mutable.value.copy(locating = true, message = null)
        locationJob = viewModelScope.launch {
            try {
                val fix = withTimeout(12_000) { location.current() }
                if (ticket != locationGeneration || epoch != mutable.value.epoch || target != mutable.value.target) return@launch
                if (!fix.valid()) throw LocationException(LocationFailure.STALE)
                if (home) {
                    mutable.value = mutable.value.copy(homeLocation = HomeLocation(fix, ticket))
                    homeExpiry = viewModelScope.launch {
                        delay(60_001 - fix.ageMillis)
                        if (mutable.value.homeLocation.request == ticket) homeLocationFailed(LocationFailure.STALE)
                    }
                } else {
                    point(RoutePoint(fix.coordinates, if (fix.approximate) "Približná aktuálna poloha" else "Aktuálna poloha", source = "GPS"))
                    mutable.value = mutable.value.copy(message = if (fix.approximate) "Približná poloha · presnosť približne ${fix.accuracyMeters.toInt()} m. Skontrolujte bod na mape." else "Poloha je nastavená. Skontrolujte miesto vyzdvihnutia.")
                }
            } catch (_: TimeoutCancellationException) { locationFailure(ticket, LocationFailure.TIMEOUT, home) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: LocationException) { locationFailure(ticket, error.reason, home) }
        }
    }
    private fun homeLocationFailed(reason: LocationFailure) {
        mutable.value = mutable.value.copy(homeLocation = HomeLocation(failure = reason))
    }
    fun cancelHomeLocation() {
        if (!mutable.value.homeLocation.loading) return
        locationGeneration++
        locationJob?.cancel()
        mutable.value = mutable.value.copy(homeLocation = HomeLocation())
    }
    private fun locationFailure(ticket: Long, reason: LocationFailure, home: Boolean) {
        if (ticket != locationGeneration) return
        if (home) { homeLocationFailed(reason); return }
        mutable.value = mutable.value.copy(locating = false, message = when (reason) {
            LocationFailure.DENIED -> "Prístup k polohe ste nepovolili. Použite adresu alebo mapu."
            LocationFailure.DISABLED -> "Poloha zariadenia je vypnutá. Zapnite ju v nastaveniach alebo vyberte adresu."
            LocationFailure.TIMEOUT -> "Poloha neprišla včas. Vyhľadajte adresu alebo skúste znova."
            LocationFailure.STALE -> "Poloha je stará alebo nepresná. Vyberte adresu alebo bod na mape."
            LocationFailure.UNAVAILABLE -> "Poskytovateľ polohy nie je dostupný. Použite adresu alebo mapu."
        })
    }
    fun price(existing: UUID? = null) {
        val current = mutable.value; val session = auth.state.value
        if (current.busy || current.pendingVia != null || current.pendingMapPoint != null || current.draft.error() != null ||
            session.status != SessionStatus.AUTHENTICATED || session.epoch != current.epoch) return
        if (existing != null && current.knownQuoteId != existing) return
        val ticket = ++generation; val revision = current.draft.revision; val account = session.identity?.accountId
        expiryJob?.cancel()
        mutable.value = current.copy(busy = true, quote = null, knownQuoteId = existing, expired = false, message = null, quoteFailure = null, quoteFailureCode = null, draft = current.draft.copy(quoteReference = null))
        quoteJob = viewModelScope.launch {
            fun current() = generation == ticket && mutable.value.draft.revision == revision &&
                auth.state.value.epoch == current.epoch && owner == account
            try {
                val quote = quotes.obtain(current.draft, current.epoch, existing)
                if (!current()) return@launch
                val expired = quote.expired(now())
                mutable.value = mutable.value.copy(busy = false, quote = quote, knownQuoteId = quote.quoteId, expired = expired,
                    draft = mutable.value.draft.copy(quoteReference = if (expired) null else quote.quoteId))
                expiryJob = viewModelScope.launch {
                    while (current() && !quote.expired(now())) delay(1000)
                    if (current()) mutable.value = mutable.value.copy(expired = true, draft = mutable.value.draft.copy(quoteReference = null))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: AuthException) { if (current()) mutable.value = mutable.value.copy(busy = false, message = error.quoteMessage(), quoteFailure = error.failure, quoteFailureCode = error.code) }
        }
    }
}
