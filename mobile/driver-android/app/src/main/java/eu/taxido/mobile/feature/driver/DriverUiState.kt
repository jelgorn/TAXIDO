package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.feature.ride.AbortReason
import eu.taxido.mobile.feature.ride.ArrivalMode
import eu.taxido.mobile.feature.ride.ArrivalOutcome
import java.util.UUID

enum class DriverPage { OFFLINE, ONLINE, OFFER, PICKUP, ARRIVED, ACTIVE, COMPLETED, PROFILE, VEHICLE, EARNINGS, HISTORY, CANCELLED, SESSION, ABORTED }
data class DriverVehicleUi(val name: String = "—", val plate: String = "—", val category: String = "Economy",
    val approved: Boolean = false, val passengerCapacity: Int? = null)
data class DriverUiState(val page: DriverPage, val name: String = "—", val email: String = "", val approval: String = "Čaká na schválenie",
    val vehicle: DriverVehicleUi = DriverVehicleUi(), val alternatives: List<DriverVehicleUi> = emptyList(), val pickup: String = "—", val destination: String = "—",
    val customer: String? = null, val category: String = "Economy", val pickupMetric: String? = null, val tripMetric: String? = null,
    val eta: String? = null, val instruction: String? = null, val instructionDetail: String? = null,
    val seconds: Long = 15, val lifetime: Long = 15, val busy: String = "", val enabled: Boolean = false,
    val feedback: String = "", val inlineError: String = "", val snackbar: String = "", val completedAt: String = "—",
    val confirmation: String? = null, val vehicleLocked: Boolean = true, val feedbackMessage: String? = null,
    val viaStops: List<String> = emptyList(), val locationWarning: String = "", val locationRecovery: Boolean = false,
    val routePreview: Boolean = false, val profilePhoto: android.graphics.Bitmap? = null,
    val driverRating: String? = null, val tripEstimate: String? = null,
    val canAbort: Boolean = false, val abortBookingId: UUID? = null,
    val rideStale: Boolean = false, val contactStatus: String? = null, val rideBookingId: UUID? = null,
    val offerLocationReady: Boolean = true, val arrivalOutcome: ArrivalOutcome = ArrivalOutcome.GPS_UNAVAILABLE)
data class DriverActions(val navigate: (DriverPage) -> Unit = {}, val back: () -> Unit = {}, val logout: () -> Unit = {},
    val presence: () -> Unit = {}, val accept: () -> Unit = {}, val decline: () -> Unit = {}, val arrive: (UUID, ArrivalMode) -> Unit = { _, _ -> },
    val start: () -> Unit = {}, val complete: () -> Unit = {}, val confirm: () -> Unit = {}, val cancel: () -> Unit = {},
    val call: () -> Unit = {}, val gps: () -> Unit = {}, val navigation: () -> Unit = {}, val recenter: (() -> Unit)? = null,
    val retry: () -> Unit = {}, val settings: (() -> Unit)? = null,
    val offers: (() -> Unit)? = null, val abort: () -> Unit = {}, val confirmAbort: (AbortReason) -> Unit = {})
