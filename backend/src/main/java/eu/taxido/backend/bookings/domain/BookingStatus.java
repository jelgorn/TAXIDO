package eu.taxido.backend.bookings.domain;

/** Bookings owns the lifecycle; this stage only creates SEARCHING. */
public enum BookingStatus {WAITING_PAYMENT,SEARCHING,ASSIGNED,ARRIVED,IN_PROGRESS,COMPLETED,CANCELLED,EXPIRED,ABORTED}
