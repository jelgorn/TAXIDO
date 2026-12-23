package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.feature.ride.AbortReason
import eu.taxido.mobile.feature.ride.ArrivalMode
import eu.taxido.mobile.feature.ride.ArrivalOutcome
import java.util.UUID

enum class DriverPage { OFFLINE, ONLINE, OFFER, PICKUP, ARRIVED, ACTIVE, COMPLETED, PROFILE, VEHICLE, EARNINGS, HISTORY, HELP, CANCELLED, SESSION, ABORTED }
data class DriverVehicleUi(val name: String = "—", val plate: String = "—", val category: String = "Economy",
    val approved: Boolean = false, val passengerCapacity: Int? = null, val approvalStatus: Approval? = null) {
    val approvalLabel: String get() = when (approvalStatus ?: Approval.APPROVED.takeIf { approved }) {
        Approval.APPROVED -> "Vozidlo schválené"
        Approval.PENDING -> "Vozidlo čaká na schválenie"
        Approval.REJECTED -> "Vozidlo nie je schválené"
        Approval.SUSPENDED -> "Schválenie vozidla pozastavené"
        null -> if (name == "—") "Vozidlo nepriradené" else "Stav schválenia nie je dostupný"
    }
}
enum class ReadinessAction(val label: String) {
    PROFILE("Môj profil"), VEHICLE("Moje vozidlo"), PERMISSION("Povoliť presnú polohu"),
    GPS("Zapnúť polohu"), RESUME_LOCATION("Obnoviť polohu"), RETRY("Obnoviť stav"),
    RECOVERY("Overiť poslednú zmenu")
}
data class HomeReadinessIssue(val message: String, val action: ReadinessAction)

data class DriverUiState(val page: DriverPage, val name: String = "—", val email: String = "", val approval: String = "Čaká na schválenie",
    val vehicle: DriverVehicleUi = DriverVehicleUi(), val alternatives: List<DriverVehicleUi> = emptyList(), val pickup: String = "—", val destination: String = "—",
    val customer: String? = null, val category: String = "Economy", val pickupMetric: String? = null, val tripMetric: String? = null,
    val offerPrice: String? = null,
    val pickupPoint: eu.taxido.mobile.core.location.UnnamedPoint? = null,
    val destinationPoint: eu.taxido.mobile.core.location.UnnamedPoint? = null,
    val offerPickupArea: eu.taxido.mobile.core.location.UnnamedPoint? = null,
    val offerDestinationArea: eu.taxido.mobile.core.location.UnnamedPoint? = null,
    val eta: String? = null, val instruction: String? = null, val instructionDetail: String? = null,
    val seconds: Long = 15, val lifetime: Long = 15, val busy: String = "", val enabled: Boolean = false,
    val feedback: String = "", val snackbar: String = "", val completedAt: String = "—",
    val vehicleLocked: Boolean = true, val feedbackMessage: String? = null,
    val locationWarning: String = "", val locationRecovery: Boolean = false,
    /** Why the driver is offline again without asking for it. */
    val availabilityNotice: String? = null,
    val routePreview: Boolean = false, val profilePhoto: android.graphics.Bitmap? = null,
    val driverRating: String? = null, val tripEstimate: String? = null,
    val canAbort: Boolean = false, val abortBookingId: UUID? = null,
    val rideStale: Boolean = false, val contactStatus: String? = null, val rideBookingId: UUID? = null,
    val offerLocationReady: Boolean = true, val offerLocationMessage: String? = null,
    val offerLocationAction: String? = null, val arrivalOutcome: ArrivalOutcome = ArrivalOutcome.GPS_UNAVAILABLE,
    val homeReadinessIssue: HomeReadinessIssue? = null, val confirmedEarningsToday: String? = null,
    val arrivedAtLabel: String? = null, val completedTripTime: String? = null,
    val arrivalLocationChecking: Boolean = false, val arrivalLocationResult: String? = null,
    val locationRecoveryLabel: String = "Obnoviť polohu", val availabilityVerified: Boolean = true)
data class DriverActions(val navigate: (DriverPage) -> Unit = {}, val back: () -> Unit = {}, val logout: () -> Unit = {},
    val presence: () -> Unit = {}, val accept: () -> Unit = {}, val decline: () -> Unit = {}, val arrive: (UUID, ArrivalMode) -> Unit = { _, _ -> },
    val start: () -> Unit = {}, val complete: () -> Unit = {}, val cancel: () -> Unit = {},
    val call: () -> Unit = {}, val gps: () -> Unit = {}, val navigation: () -> Unit = {}, val recenter: (() -> Unit)? = null,
    val retry: () -> Unit = {}, val settings: (() -> Unit)? = null,
    val offers: (() -> Unit)? = null, val abort: () -> Unit = {}, val confirmAbort: (AbortReason) -> Unit = {},
    val recheckArrivalLocation: (() -> Unit)? = null, val permissions: (() -> Unit)? = null,
    val canLogout: Boolean = true)
