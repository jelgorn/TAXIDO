package eu.taxido.customer.app

import androidx.lifecycle.ViewModel
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.model.Role
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CustomerDestination { HOME, ROUTE, PROFILE, BOOKING_CONFIRMATION, ACTIVE_BOOKINGS, BOOKING_DETAIL, BOOKING_HISTORY, ACCOUNT, NOTIFICATIONS, SETTINGS, SUPPORT }
enum class HomeSheet { COLLAPSED, EXPANDED }
data class CustomerNavigation(val destination: CustomerDestination = CustomerDestination.HOME, val sheet: HomeSheet = HomeSheet.COLLAPSED, val bookingId: java.util.UUID? = null, val notificationReturn: CustomerDestination = CustomerDestination.HOME,
    val bookingScope: eu.taxido.customer.core.network.BookingScope = eu.taxido.customer.core.network.BookingScope.ACTIVE,
    val supportFromRide: Boolean = false)

fun SessionState.customerAccess() = status == SessionStatus.AUTHENTICATED && identity?.roles?.contains(Role.CUSTOMER) == true

/** Presentation only. No SavedStateHandle: rotation retains it, process death starts at HOME. */
class CustomerShellViewModel : ViewModel() {
    private val mutable = MutableStateFlow(CustomerNavigation())
    val navigation = mutable.asStateFlow()
    private var epoch: Long? = null
    private var owner: java.util.UUID? = null
    private var allowed = false
    private var customer = false

    fun session(state: SessionState) {
        val nextOwner = state.identity?.accountId
        val sameRefresh = state.status.keepsOwner && epoch == state.epoch
        if (epoch != state.epoch || (!sameRefresh && (!state.customerAccess() || owner != nextOwner))) mutable.value = CustomerNavigation()
        epoch = state.epoch
        if (!sameRefresh) { owner = nextOwner; customer = state.customerAccess() }
        allowed = state.customerAccess()
    }
    fun matches(state: SessionState) = epoch == state.epoch && owner == state.identity?.accountId
    /** The same confirmed customer is only being re-verified. Allows the inert pill, never customer content. */
    fun retains(state: SessionState) = customer && state.status.keepsOwner && epoch == state.epoch
    fun open(destination: CustomerDestination) {
        if (!allowed) return
        val current = mutable.value
        mutable.value = current.copy(destination = destination,
            supportFromRide = destination == CustomerDestination.SUPPORT && current.destination == CustomerDestination.BOOKING_DETAIL && current.bookingId != null,
            notificationReturn = if (destination == CustomerDestination.NOTIFICATIONS)
            (if (current.destination == CustomerDestination.HOME) CustomerDestination.HOME else CustomerDestination.ACCOUNT) else current.notificationReturn)
    }
    fun rides(scope: eu.taxido.customer.core.network.BookingScope) {
        if (allowed) mutable.value = mutable.value.copy(destination = if (scope == eu.taxido.customer.core.network.BookingScope.ACTIVE) CustomerDestination.ACTIVE_BOOKINGS else CustomerDestination.BOOKING_HISTORY, bookingScope = scope, bookingId = null)
    }
    fun detail(id: java.util.UUID) { if (allowed) mutable.value = mutable.value.copy(destination = CustomerDestination.BOOKING_DETAIL, bookingId = id) }
    fun sheet(value: HomeSheet) { if (allowed) mutable.value = mutable.value.copy(sheet = value) }
    fun back(): Boolean {
        if (!allowed) return false
        val current = mutable.value
        return when {
            current.destination == CustomerDestination.BOOKING_DETAIL && current.bookingId != null -> { rides(current.bookingScope); true }
            current.destination == CustomerDestination.NOTIFICATIONS -> { mutable.value = current.copy(destination = current.notificationReturn); true }
            current.destination == CustomerDestination.SUPPORT && current.supportFromRide -> {
                mutable.value = current.copy(destination = CustomerDestination.BOOKING_DETAIL, supportFromRide = false); true
            }
            current.destination in setOf(CustomerDestination.PROFILE, CustomerDestination.SETTINGS, CustomerDestination.SUPPORT) -> { mutable.value = current.copy(destination = CustomerDestination.ACCOUNT); true }
            current.destination != CustomerDestination.HOME -> { mutable.value = current.copy(destination = CustomerDestination.HOME); true }
            current.sheet == HomeSheet.EXPANDED -> { mutable.value = current.copy(sheet = HomeSheet.COLLAPSED); true }
            else -> false
        }
    }
}

/** Single glass pill policy: the main section to highlight, or null where the pill is hidden. */
fun CustomerNavigation.section(): CustomerDestination? = when (destination) {
    CustomerDestination.HOME -> CustomerDestination.HOME
    CustomerDestination.ACTIVE_BOOKINGS, CustomerDestination.BOOKING_HISTORY -> CustomerDestination.ACTIVE_BOOKINGS
    // A ride followed live keeps the ACTIVE scope through completion and rating; HISTORY is a receipt opened from the list.
    CustomerDestination.BOOKING_DETAIL -> if (bookingScope == eu.taxido.customer.core.network.BookingScope.HISTORY) CustomerDestination.ACTIVE_BOOKINGS else null
    CustomerDestination.ACCOUNT, CustomerDestination.PROFILE, CustomerDestination.SETTINGS -> CustomerDestination.ACCOUNT
    CustomerDestination.NOTIFICATIONS -> notificationReturn
    CustomerDestination.SUPPORT -> if (supportFromRide) copy(destination = CustomerDestination.BOOKING_DETAIL).section() else CustomerDestination.ACCOUNT
    CustomerDestination.ROUTE, CustomerDestination.BOOKING_CONFIRMATION -> null
}

fun CustomerDestination.isMainSection() = this in setOf(CustomerDestination.HOME, CustomerDestination.ACTIVE_BOOKINGS,
    CustomerDestination.BOOKING_HISTORY, CustomerDestination.ACCOUNT)
