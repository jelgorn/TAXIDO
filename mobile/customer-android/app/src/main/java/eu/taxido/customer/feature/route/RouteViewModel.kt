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
    val homeLocation: HomeLocation = HomeLocation(), val pendingMapPoint: RoutePoint? = null,
    val picking: Boolean = false, val cameraRequest: Long = 0, val checkoutRequested: Boolean = false,
    /** The draft came back from storage and was not edited since. */
    val restored: Boolean = false,
    /** The price shown before the last renewal, when the server now asks for a different one. */
    val priceBefore: java.math.BigDecimal? = null) {
    val editingDraft get() = draft
}

data class LocationPermissionRequest(val epoch: Long, val target: String, val generation: Long, val home: Boolean = false)
data class HomeLocation(val fix: LocationFix? = null, val request: Long = 0, val loading: Boolean = false,
    val failure: LocationFailure? = null)

/** A quote this close to its end could lapse while the order is being created. */
private const val RENEWAL_MARGIN_SECONDS = 5L
private const val FOUND_PLACE = "Vyhľadané miesto"

class RouteViewModel(private val auth: AuthRepository, private val quotes: QuoteRepository,
    places: PlaceSearchProvider, private val location: CustomerLocationProvider,
    rideOptions: eu.taxido.customer.feature.rideoptions.RideOptionsClient? = null,
    private val addresses: AddressResolver? = null,
    private val drafts: RouteDraftStore? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Instant = Instant::now) : ViewModel() {
    /** Draft reads and writes run one at a time, in the order they were asked for. */
    private val storage = io.limitedParallelism(1)
    private val mutable = MutableStateFlow(RouteState())
    val state = mutable.asStateFlow()
    val session = auth.state
    val search = PlaceSearchController(places, viewModelScope)
    /** Public estimates for the four categories (one request per confirmed route) and the price-change lifecycle of the binding quote. */
    private val coordinator = rideOptions?.let {
        eu.taxido.customer.feature.rideoptions.RideOptionsCoordinator(viewModelScope, it, now = now)
    }
    val offers = coordinator?.state ?: MutableStateFlow(eu.taxido.customer.feature.rideoptions.RideOfferModel()).asStateFlow()
    private var owner: UUID? = null
    private var generation = 0L
    private var quoteJob: Job? = null
    private var locationJob: Job? = null
    private var addressJob: Job? = null
    private var expiryJob: Job? = null
    private var homeExpiry: Job? = null
    private var locationGeneration = 0L
    init {
        coordinator?.let { c ->
            viewModelScope.launch {
                // Estimates arrive for the whole route; the category already chosen in the draft is preselected when priced.
                c.state.collect { model -> if (model.snapshot != null && model.selected == null) c.select(mutable.value.draft.vehicleCategory) }
            }
        }
        viewModelScope.launch {
            auth.state.collect { session ->
                // Same-identity refresh may temporarily hide UI but does not restore another owner's draft.
                // Signing out removes the stored route of the account that was signed in here.
                if (session.status == SessionStatus.LOGGING_OUT || session.logoutResult != null) signedIn?.let { signedIn = null; forget(it) }
                if (session.epoch != mutable.value.epoch || session.identity?.accountId?.let { it != owner } == true) {
                    cancelAll(); owner = session.identity?.accountId
                    mutable.value = RouteState(epoch = session.epoch)
                }
                if (session.status == SessionStatus.AUTHENTICATED) {
                    owner = session.identity?.accountId
                    signedIn = owner
                    restoreDraft()
                } else if (!session.status.keepsOwner) {
                    cancelAll(); owner = null; mutable.value = RouteState(epoch = session.epoch)
                }
            }
        }
    }
    private var restoredFor: Long? = null
    private var signedIn: UUID? = null
    private fun restoreDraft() {
        val store = drafts ?: return
        val account = owner ?: return
        val epoch = mutable.value.epoch
        if (restoredFor == epoch) return
        restoredFor = epoch
        viewModelScope.launch {
            val saved = withContext(storage) { store.load(account) } ?: return@launch
            val current = mutable.value
            if (current.epoch != epoch || owner != account || current.draft != RouteDraft()) return@launch
            // Names are not stored; they are read again from the coordinates.
            fun named(point: RoutePoint?) = point?.copy(label = FOUND_PLACE)
            mutable.value = current.copy(restored = true, draft = current.draft.copy(pickup = named(saved.pickup),
                dropoff = named(saved.dropoff), vehicleCategory = saved.vehicleCategory, revision = current.draft.revision + 1))
            listOfNotNull(saved.pickup, saved.dropoff).forEach { nameFoundPlace(it.coordinates) }
        }
    }
    private fun remember(draft: RouteDraft) {
        val store = drafts ?: return
        val account = owner ?: return
        viewModelScope.launch(storage) { store.save(account, draft) }
    }
    private fun forget(account: UUID) {
        val store = drafts ?: return
        viewModelScope.launch(storage) { store.clear(account) }
    }
    private fun cancelAll() { generation++; quoteJob?.cancel(); expiryJob?.cancel(); homeExpiry?.cancel(); cancelInput(); coordinator?.routeChanged(null) }
    fun cancelInput() {
        search.close(); locationGeneration++; locationJob?.cancel()
        // An open map picker keeps its candidate (activity recreation, search inside the picker); only cancelPicker drops it.
        val candidate = mutable.value.pendingMapPoint.takeIf { mutable.value.picking }
        mutable.value = mutable.value.copy(searching = false, locating = false, pendingMapPoint = candidate,
            homeLocation = mutable.value.homeLocation.copy(loading = false))
    }
    fun cancelEdit() { cancelInput() }
    private fun change(draft: RouteDraft, keepSearch: Boolean = false) {
        if (draft == mutable.value.draft) return
        generation++; quoteJob?.cancel(); expiryJob?.cancel()
        val routeMoved = draft.pickup != mutable.value.draft.pickup || draft.dropoff != mutable.value.draft.dropoff
        if (routeMoved) coordinator?.routeChanged(null) else coordinator?.dropOffer()
        if (!keepSearch) cancelInput()
        val target = mutable.value.target.takeIf { candidate -> draft.entries().any { it.id == candidate } } ?: "pickup"
        mutable.value = mutable.value.copy(draft = draft, target = target, quote = null, knownQuoteId = null, expired = false,
            busy = false, message = null, quoteFailure = null, quoteFailureCode = null, restored = false, priceBefore = null)
        remember(draft)
    }
    fun target(id: String) {
        val current = mutable.value
        if (current.editingDraft.entries().none { it.id == id }) return
        cancelEdit()
        mutable.value = mutable.value.copy(target = id, step = 1, message = null, picking = false, pendingMapPoint = null)
    }
    fun point(value: RoutePoint) {
        val current = mutable.value
        val draft = current.editingDraft.point(current.target, value)
        if (draft == mutable.value.draft) cancelInput() else change(draft)
    }
    /** Clears one confirmed point; any earlier quote is invalidated by the shared change() path. */
    fun clear(id: String) {
        val current = mutable.value
        if (current.editingDraft.entries().none { it.id == id }) return
        change(current.draft.point(id, null))
        mutable.value = mutable.value.copy(target = id, step = 1)
    }
    fun swap() {
        val current = mutable.value
        change(current.draft.swap())
    }
    /** Opens the map picker for one end of the ride; the confirmed draft (and its quote) stays untouched until confirmation. */
    fun openPicker(id: String = mutable.value.target) {
        if (mutable.value.draft.entries().none { it.id == id }) return
        target(id)
        val current = mutable.value
        val existing = current.draft.entries().first { it.id == id }.point
        val fix = current.homeLocation.fix?.takeIf { id == "pickup" && it.valid() && !it.approximate }
        mutable.value = current.copy(picking = true, cameraRequest = current.cameraRequest + 1,
            pendingMapPoint = existing ?: fix?.let { RoutePoint(it.coordinates, "Aktuálna poloha", source = "GPS") })
    }
    fun cancelPicker() {
        addressJob?.cancel()
        mutable.value = mutable.value.copy(picking = false)
        cancelInput()
    }
    /** A point the user moved the map to. A correction of a Places result keeps its provenance but never its Place ID. */
    fun previewMapPoint(value: RoutePoint) {
        val current = mutable.value
        if (current.step != 1 || current.searching || current.locating) return
        val previous = current.pendingMapPoint ?: current.editingDraft.entries().firstOrNull { it.id == current.target }?.point
        val source = if (previous?.googlePlace == true || previous?.source == "PLACES") "PLACES" else "MAP"
        mutable.value = current.copy(pendingMapPoint = RoutePoint(value.coordinates, "Vybrané miesto na mape", source = source), message = null)
        resolveAddress(value.coordinates)
    }
    private fun resolveAddress(coordinates: Coordinates) {
        val resolver = addresses ?: return
        addressJob?.cancel()
        addressJob = viewModelScope.launch {
            delay(500)
            val text = lookup(resolver, coordinates)
            val candidate = mutable.value.pendingMapPoint
            if (text != null && candidate?.coordinates == coordinates) mutable.value = mutable.value.copy(pendingMapPoint = candidate.copy(label = text))
        }
    }
    /** Names a searched point from its coordinates. A label change is not a route edit, so no quote is invalidated. */
    private fun nameFoundPlace(coordinates: Coordinates) {
        val resolver = addresses ?: return
        viewModelScope.launch {
            val text = lookup(resolver, coordinates) ?: return@launch
            fun named(point: RoutePoint?) = point?.takeIf { it.coordinates == coordinates && it.label == FOUND_PLACE }?.copy(label = text) ?: point
            val current = mutable.value
            mutable.value = current.copy(pendingMapPoint = named(current.pendingMapPoint),
                draft = current.draft.copy(pickup = named(current.draft.pickup), dropoff = named(current.draft.dropoff)))
        }
    }
    private suspend fun lookup(resolver: AddressResolver, coordinates: Coordinates): String? =
        try { withTimeoutOrNull(5_000) { resolver.address(coordinates) } }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    /** A searched or located point inside the picker becomes the candidate and the camera moves to it. */
    private fun candidate(value: RoutePoint) {
        addressJob?.cancel()
        cancelInput()
        mutable.value = mutable.value.copy(pendingMapPoint = value, cameraRequest = mutable.value.cameraRequest + 1, message = null)
    }
    fun cancelMapPoint() {
        addressJob?.cancel()
        mutable.value = mutable.value.copy(pendingMapPoint = null)
    }
    fun confirmMapPoint() {
        val value = mutable.value.pendingMapPoint ?: return
        addressJob?.cancel()
        mutable.value = mutable.value.copy(picking = false, pendingMapPoint = null)
        point(value)
    }
    /** Home "Kam cestujete?": a fresh precise fix is offered as the pickup; it never replaces a chosen one. */
    fun suggestPickup() {
        val current = mutable.value
        val fix = current.homeLocation.fix ?: return
        if (current.draft.pickup != null || !fix.valid() || fix.approximate) return
        change(current.draft.point("pickup", RoutePoint(fix.coordinates, "Aktuálna poloha", source = "GPS")))
    }
    fun category(value: VehicleCategory) { change(mutable.value.draft.category(value)) }
    fun bookingCreated(quoteId: UUID) {
        // The order exists now, also when it was confirmed after a restart that no longer holds its quote.
        owner?.let(::forget)
        if (mutable.value.quote?.quoteId != quoteId) return
        expiryJob?.cancel()
        coordinator?.dropOffer() // the used quote must not stay bookable on the vehicle panel
        mutable.value = mutable.value.copy(quote = null, knownQuoteId = null, expired = false,
            draft = mutable.value.draft.copy(quoteReference = null), message = "Objednávka už vznikla. Ďalšia jazda vyžaduje novú cenovú ponuku.")
    }
    fun step(value: Int) {
        cancelEdit()
        mutable.value = mutable.value.copy(picking = false, pendingMapPoint = null, checkoutRequested = false)
        val error = if (value > 1) mutable.value.draft.error() else null
        mutable.value = mutable.value.copy(step = if (error == null) value.coerceIn(1, 3) else 1, message = error)
        // One public request for the four estimates per confirmed route; an unchanged route reuses what is held.
        if (error == null && value > 1) coordinator?.routeChanged(mutable.value.draft.rideOptionsRequest())
    }
    /** Chooses a category: the draft category (authoritative quote input) and the estimate selection move together. */
    fun selectVehicle(value: VehicleCategory) { category(value); coordinator?.select(value) }
    /** Retry after the public estimates failed to load. */
    fun refreshEstimates() { coordinator?.refresh() }
    /** Binding quote for the single selected category only. */
    fun requestOffer() { mutable.value = mutable.value.copy(checkoutRequested = true); price() }
    fun checkoutOpened() { mutable.value = mutable.value.copy(checkoutRequested = false) }
    fun confirmPriceChange() { coordinator?.confirmPriceChange() }
    /** The customer rejects the changed binding price: the quote is dropped and they return to the category choice. */
    /** Back from the quote review to the category choice: the held offer is released so the rows are selectable again. */
    fun changeCategory() { coordinator?.dropOffer(); step(2) }
    fun declinePriceChange() {
        generation++; quoteJob?.cancel(); expiryJob?.cancel()
        coordinator?.declinePriceChange()
        mutable.value = mutable.value.copy(quote = null, knownQuoteId = null, expired = false, busy = false, step = 2,
            draft = mutable.value.draft.copy(quoteReference = null))
    }
    fun openSearch() {
        cancelInput()
        mutable.value = mutable.value.copy(searching = true)
        search.query("")
    }
    fun queryAddress(value: String) {
        val current = mutable.value
        if (!current.searching) return
        // Searching inside the picker must not drop the confirmed point before the user confirms a new one.
        if (!current.picking && search.state.value.query != value) change(current.draft.point(current.target, null), keepSearch = true)
        search.query(value)
    }
    fun suggestion(value: PlaceSuggestion) {
        val target = mutable.value.target; val epoch = mutable.value.epoch
        search.select(value) { found ->
            if (mutable.value.target != target || mutable.value.epoch != epoch) return@select
            // Only coordinates and Place ID may accompany a map (Google EEA Service Specific Terms 15.1), never Places text.
            val chosen = found.copy(label = FOUND_PLACE, formattedAddress = null)
            if (mutable.value.picking) candidate(chosen) else point(chosen)
            nameFoundPlace(chosen.coordinates)
        }
    }
    fun permissionDenied() { mutable.value = mutable.value.copy(message = "Prístup k polohe ste nepovolili. Vyhľadajte adresu.") }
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
                } else if (mutable.value.picking) {
                    candidate(RoutePoint(fix.coordinates, if (fix.approximate) "Približná aktuálna poloha" else "Aktuálna poloha", source = "GPS"))
                } else {
                    point(RoutePoint(fix.coordinates, if (fix.approximate) "Približná aktuálna poloha" else "Aktuálna poloha", source = "GPS"))
                    mutable.value = mutable.value.copy(message = if (fix.approximate) "Približná poloha · presnosť približne ${fix.accuracyMeters.toInt()} m. Skontrolujte miesto nástupu." else "Poloha je nastavená. Skontrolujte miesto vyzdvihnutia.")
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
            LocationFailure.DENIED -> "Prístup k polohe ste nepovolili. Vyhľadajte adresu."
            LocationFailure.DISABLED -> "Poloha zariadenia je vypnutá. Zapnite ju v nastaveniach alebo vyberte adresu."
            LocationFailure.TIMEOUT -> "Poloha neprišla včas. Vyhľadajte adresu alebo skúste znova."
            LocationFailure.STALE -> "Poloha je stará alebo nepresná. Vyhľadajte adresu."
            LocationFailure.UNAVAILABLE -> "Poloha teraz nie je dostupná. Vyhľadajte adresu."
        })
    }
    /**
     * The customer orders for the price on screen. A quote the server no longer honours is renewed first, from the held route.
     * [ready] runs only for an unchanged price; a different one is shown and needs another tap.
     */
    fun order(ready: (RouteState) -> Unit) {
        val shown = mutable.value.quote
        if (shown != null && !mutable.value.expired && !shown.expired(now().plusSeconds(RENEWAL_MARGIN_SECONDS))) {
            coordinator?.confirmPriceChange()
            ready(mutable.value)
        } else price(shown = shown) { renewed ->
            if (shown == null) return@price
            if (renewed.grossTotal.compareTo(shown.grossTotal) == 0) { coordinator?.confirmPriceChange(); ready(mutable.value) }
            else mutable.value = mutable.value.copy(priceBefore = shown.grossTotal)
        }
    }
    fun price(existing: UUID? = null, shown: QuoteView? = null, renewed: (QuoteView) -> Unit = {}) {
        val current = mutable.value; val session = auth.state.value
        if (current.busy || current.pendingMapPoint != null || current.draft.error() != null ||
            session.status != SessionStatus.AUTHENTICATED || session.epoch != current.epoch) return
        if (existing != null && current.knownQuoteId != existing) return
        val ticket = ++generation; val revision = current.draft.revision; val account = session.identity?.accountId
        expiryJob?.cancel()
        mutable.value = current.copy(busy = true, quote = shown, knownQuoteId = existing, expired = shown != null, priceBefore = null, message = null, quoteFailure = null, quoteFailureCode = null, draft = current.draft.copy(quoteReference = null))
        val held = offers.value.snapshot?.estimate.takeIf { existing == null }
        quoteJob = viewModelScope.launch {
            fun current() = generation == ticket && mutable.value.draft.revision == revision &&
                auth.state.value.epoch == current.epoch && owner == account
            try {
                val quote = quotes.obtain(current.draft, current.epoch, existing, held?.offerToken)
                    .let { if (held != null) it.withRoute(held.route) else it }
                if (!current()) return@launch
                val expired = quote.expired(now())
                mutable.value = mutable.value.copy(busy = false, quote = quote, knownQuoteId = quote.quoteId, expired = expired,
                    draft = mutable.value.draft.copy(quoteReference = if (expired) null else quote.quoteId))
                if (!expired) { coordinator?.recordOffer(quote); renewed(quote) }
                expiryJob = viewModelScope.launch {
                    while (current() && !quote.expired(now())) delay(1000)
                    if (current()) mutable.value = mutable.value.copy(expired = true, draft = mutable.value.draft.copy(quoteReference = null))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: AuthException) { if (current()) mutable.value = mutable.value.copy(busy = false, message = error.quoteMessage(), quoteFailure = error.failure, quoteFailureCode = error.code) }
        }
    }
}
