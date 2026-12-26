package eu.taxido.backend.bookings.domain;

/** Only implemented business transitions; no inferred enum-to-enum permissions. */
public final class BookingStateMachine {
    private BookingStateMachine() { }
    public static boolean permits(BookingStatus from,BookingStatus to) {
        return from==BookingStatus.SEARCHING && (to==BookingStatus.CANCELLED || to==BookingStatus.EXPIRED || to==BookingStatus.ASSIGNED)
                || from==BookingStatus.ASSIGNED && to==BookingStatus.ARRIVED
                || (from==BookingStatus.ASSIGNED || from==BookingStatus.ARRIVED) && (to==BookingStatus.SEARCHING || to==BookingStatus.CANCELLED)
                || from==BookingStatus.ARRIVED && to==BookingStatus.IN_PROGRESS
                || from==BookingStatus.IN_PROGRESS && to==BookingStatus.COMPLETED
                || (from==BookingStatus.ASSIGNED || from==BookingStatus.ARRIVED || from==BookingStatus.IN_PROGRESS) && to==BookingStatus.ABORTED;
    }
}
