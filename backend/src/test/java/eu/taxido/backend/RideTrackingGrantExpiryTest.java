package eu.taxido.backend;

import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.application.DispatchException;
import eu.taxido.backend.dispatch.application.RideLocationPolicy;
import eu.taxido.backend.dispatch.application.RideLocationService;
import eu.taxido.backend.dispatch.application.TrackingGrantPolicy;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.dispatch.repository.RideLocationRepository;
import eu.taxido.backend.dispatch.repository.TrackingAuthorityRepository;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

class RideTrackingGrantExpiryTest {
    private final UUID account=UUID.randomUUID(),session=UUID.randomUUID(),driver=UUID.randomUUID();
    private final UUID booking=UUID.randomUUID(),reservationId=UUID.randomUUID(),ticket=UUID.randomUUID();
    private final Instant deadline=Instant.parse("2026-01-01T12:00:15Z");
    private final BookingService bookings=mock(BookingService.class);
    private final DriverService drivers=mock(DriverService.class);
    private final IdentityAccountAccess accounts=mock(IdentityAccountAccess.class);
    private final DispatchRepository dispatch=mock(DispatchRepository.class);
    private final RideLocationRepository locations=mock(RideLocationRepository.class);
    private final TrackingAuthorityRepository authority=mock(TrackingAuthorityRepository.class);
    private final RideLocationService service=new RideLocationService(bookings,drivers,accounts,dispatch,locations,
            mock(RideLocationPolicy.class),authority,new TrackingGrantPolicy(true,Duration.ofSeconds(45),Duration.ofSeconds(15)),mock(eu.taxido.backend.dispatch.application.RideIntegrity.class));

    @BeforeEach
    void authorizedPendingTicket() {
        var reservation=new DispatchRepository.Reservation(reservationId,booking,driver,UUID.randomUUID(),
                UUID.randomUUID(),"ACTIVE",deadline.minusSeconds(30),null,null);
        when(accounts.requireAuthenticatedAccount()).thenReturn(account);
        when(accounts.currentSessionId()).thenReturn(session);
        when(accounts.lockDriverSessionExpiry(account,session)).thenReturn(deadline.plusSeconds(60));
        when(drivers.currentApprovedDriver()).thenReturn(Optional.of(driver));
        when(drivers.lockForBookingAction(driver)).thenReturn(true);
        when(dispatch.ownReservation(booking,driver)).thenReturn(Optional.of(reservation));
        when(dispatch.activeReservation(booking,driver)).thenReturn(Optional.of(reservation));
        when(dispatch.acceptedReceipt(reservation)).thenReturn(true);
        when(bookings.lockRideTrackingStatus(booking)).thenReturn(Optional.of("ASSIGNED"));
        when(bookings.confirmedAssignment(booking,driver,reservationId,reservation.createdAt())).thenReturn(true);
        when(authority.find(booking,true)).thenReturn(Optional.of(new TrackingAuthorityRepository.Authority(
                0,ticket,UUID.randomUUID(),reservationId,driver,account,session,deadline,null)));
    }

    @Test
    void pendingExpiryIsInclusiveAndOnlyTheCurrentBindingQualifies() {
        var before=deadline.minusNanos(1_000);
        when(locations.now()).thenReturn(before,deadline,deadline.plusNanos(1_000));
        when(authority.confirm(booking,before,deadline.plusSeconds(30))).thenReturn(true);
        assertThat(service.confirmGrant(booking,ticket).expiresAt()).isEqualTo(deadline.plusSeconds(30));
        rejects("RIDE_TRACKING_GRANT_EXPIRED",ticket);
        rejects("RIDE_TRACKING_GRANT_EXPIRED",ticket);
        rejects("RIDE_TRACKING_INACTIVE",UUID.randomUUID());
        when(accounts.lockDriverSessionExpiry(account,session)).thenReturn(deadline);
        rejects("RIDE_TRACKING_INACTIVE",ticket);
        verify(authority,times(1)).confirm(any(),any(),any());
    }

    @Test
    void expiryAtTheSqlWriteGuardIsStillClassified() {
        when(locations.now()).thenReturn(deadline.minusNanos(1_000),deadline);
        rejects("RIDE_TRACKING_GRANT_EXPIRED",ticket);
        verify(authority).confirm(booking,deadline.minusNanos(1_000),deadline.plusSeconds(30));
    }

    @Test
    void expirationCannotMaskALostBookingOrForeignReservation() {
        when(locations.now()).thenReturn(deadline);
        when(authority.find(booking,true)).thenReturn(Optional.of(new TrackingAuthorityRepository.Authority(
                0,ticket,UUID.randomUUID(),UUID.randomUUID(),driver,account,session,deadline,null)));
        rejects("RIDE_TRACKING_INACTIVE",ticket);
        when(bookings.lockRideTrackingStatus(booking)).thenReturn(Optional.of("COMPLETED"));
        rejects("RIDE_TRACKING_INACTIVE",ticket);
        verify(authority,never()).confirm(any(),any(),any());
    }

    private void rejects(String code,UUID requestedTicket) {
        assertThatExceptionOfType(DispatchException.class).isThrownBy(()->service.confirmGrant(booking,requestedTicket))
                .satisfies(error->{
                    assertThat(error.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(error.code()).isEqualTo(code);
                });
    }
}
