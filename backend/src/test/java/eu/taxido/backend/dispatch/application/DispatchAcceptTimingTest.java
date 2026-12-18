package eu.taxido.backend.dispatch.application;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.bookings.application.*;
import eu.taxido.backend.dispatch.domain.DispatchOffer;
import eu.taxido.backend.dispatch.repository.*;
import eu.taxido.backend.drivers.application.*;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import eu.taxido.backend.fleet.application.FleetPolicy;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.vehicles.application.VehicleService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Service ordering with real GPS policy; database atomicity is covered by DispatchAcceptanceIntegrationTest. */
class DispatchAcceptTimingTest {
    final Instant now=Instant.parse("2026-11-08T00:00:00Z");
    final UUID booking=UUID.randomUUID(),driver=UUID.randomUUID(),vehicle=UUID.randomUUID(),assignment=UUID.randomUUID(),actor=UUID.randomUUID(),owner=UUID.randomUUID(),offerId=UUID.randomUUID();
    final MutableClock clock=new MutableClock();
    final DispatchRepository repository=mock(DispatchRepository.class);
    final BookingService bookings=mock(BookingService.class);
    final DriverService drivers=mock(DriverService.class);
    final IdentityAccountAccess accounts=mock(IdentityAccountAccess.class);
    final FleetPolicy fleets=mock(FleetPolicy.class);
    final DriverLocationRepository samples=mock(DriverLocationRepository.class);
    final DriverLocationPolicy policy=new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5));
    final DriverLocationService locations=new DriverLocationService(drivers,samples,policy,clock);
    final DispatchOffer offer=new DispatchOffer(offerId,booking,driver,vehicle,assignment,"OFFERED",now,now.plusSeconds(15),null,null,null,"ECONOMY",true);
    final BookingService.DispatchContext ready=new BookingService.DispatchContext(booking,owner,"SEARCHING","ECONOMY",List.of(new BookingView.Stop(0,"PICKUP",BigDecimal.valueOf(48),BigDecimal.valueOf(17))),now.plusSeconds(600),true);
    DispatchService command;
    @BeforeEach void setup() {
        var sample=new DriverLocationRepository.Sample(driver,48,17,10,now.minusSeconds(29),now.minusSeconds(29));
        when(samples.lockCurrent(driver)).thenReturn(Optional.of(sample));when(samples.current(driver)).thenReturn(Optional.of(sample));
        when(accounts.requireAuthenticatedAccount()).thenReturn(actor);
        when(drivers.me(actor)).thenReturn(new DriverView(driver,actor,"APPROVED",true,now,now,now));
        var candidate=new DriverService.DispatchCandidate(driver,actor,vehicle,assignment,"ECONOMY",true);
        when(drivers.dispatchCandidate(driver)).thenReturn(candidate);when(drivers.lockForDispatch(driver,"ECONOMY")).thenReturn(candidate);
        when(repository.own(offerId,driver)).thenReturn(Optional.of(offer));when(repository.lockBookingOffers(booking)).thenReturn(List.of(offer));
        when(repository.close(eq(offerId),eq("ACCEPTED"),eq("DRIVER_ACCEPTED"),any())).thenReturn(true);
        when(repository.finishResponseWrites()).thenAnswer(i->clock.instant());
        when(bookings.dispatchContext(booking)).thenReturn(Optional.of(ready));when(bookings.lockForDispatch(booking)).thenReturn(Optional.of(ready));
        var coordination=mock(AutomaticDispatchRepository.class);when(coordination.now()).thenAnswer(i->clock.instant());
        var geography=mock(GeographicDriverDiscovery.class);when(geography.zonesAllow(any(),anyDouble(),anyDouble(),org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(true);
        command=new DispatchService(repository,bookings,drivers,mock(VehicleService.class),fleets,accounts,new DispatchPolicy(true,100),clock,locations,policy,
                null,new SimpleMeterRegistry(),coordination,null,null,mock(eu.taxido.backend.notifications.application.PushEvents.class),mock(eu.taxido.backend.earnings.application.EarningsService.class),geography);
    }
    @ParameterizedTest @ValueSource(longs={1000,1001})
    void gpsExpiringDuringOfferLockRejectsAtAndAfterExactDeadline(long elapsedMillis) throws Exception {
        assertDenied(waitOnOffers(now.plusMillis(elapsedMillis),()->List.of(offer)),"CANDIDATE_NOT_ELIGIBLE");
        assertThat(clock.instant()).isBefore(offer.expiresAt());
        assertNoAssignment();
    }
    @Test void gpsRemainingFreshAfterOfferLockAssignsOnceWithAuditsAndExistingLockOrder() throws Exception {
        var result=waitOnOffers(now.plusMillis(999),()->List.of(offer));
        assertThat(result).isInstanceOf(AcceptanceView.class);
        assertThat(((AcceptanceView)result).confirmedAt()).isEqualTo(clock.instant());
        var order=inOrder(fleets,accounts,bookings,drivers,samples,repository);
        order.verify(fleets).lockDispatchContext();
        for(UUID id:java.util.stream.Stream.of(owner,actor).sorted().toList()) order.verify(accounts).lockExistingAccountForDispatch(id);
        order.verify(bookings).lockForDispatch(booking);order.verify(drivers).lockForDispatch(driver,"ECONOMY");
        order.verify(samples).lockCurrent(driver);order.verify(repository).lockBookingOffers(booking);
        order.verify(samples).current(driver);order.verify(repository).reserve(any(),eq(offer),eq(clock.instant()));
        order.verify(repository).close(offerId,"ACCEPTED","DRIVER_ACCEPTED",clock.instant());
        order.verify(repository).audit(offer,"ACCEPTED","DRIVER_ACCEPTED",clock.instant());
        order.verify(bookings).assignDriver(eq(booking),eq(actor),eq(driver),any(),eq(clock.instant()));
        order.verify(repository).finishResponseWrites();
        order.verify(samples).current(driver);
        verify(repository,times(1)).reserve(any(),any(),any());verify(bookings,times(1)).assignDriver(any(),any(),any(),any(),any());
        verify(samples,times(1)).lockCurrent(driver);
    }
    @Test void gpsAlreadyAtDeadlineIsRejectedBeforeOfferLocks() {
        clock.time=now.plusSeconds(1);assertDenied(acceptOutcome(),"CANDIDATE_NOT_ELIGIBLE");
        verify(repository,never()).lockBookingOffers(any());assertNoAssignment();
    }
    @Test void offerAtExactFifteenSecondDeadlineIsRejectedAfterWait() throws Exception {
        assertDenied(waitOnOffers(offer.expiresAt(),()->List.of(offer)),"OFFER_NOT_ACTIONABLE");assertNoAssignment();
    }
    @Test void bookingReadinessIsRevalidatedAfterOfferLocks() throws Exception {
        assertDenied(waitOnOffers(now.plusMillis(500),()->{
            when(bookings.dispatchContext(booking)).thenReturn(Optional.of(new BookingService.DispatchContext(booking,owner,"CANCELLED","ECONOMY",List.of(),ready.searchDeadline(),false)));
            return List.of(offer);
        }),"OFFER_NOT_ACTIONABLE");assertNoAssignment();
    }
    @Test void offerStateIsRevalidatedAfterLock() throws Exception {
        assertDenied(waitOnOffers(now.plusMillis(500),()->List.of(new DispatchOffer(offerId,booking,driver,vehicle,assignment,"REVOKED",now,offer.expiresAt(),null,clock.instant(),"BOOKING_NOT_READY","ECONOMY",true))),"OFFER_NOT_ACTIONABLE");
        assertNoAssignment();
    }
    @Test void occupiedCapacityStillRejectsWithoutAssignment() {
        when(repository.occupied(driver,vehicle)).thenReturn(true);assertDenied(acceptOutcome(),"CAPACITY_UNAVAILABLE");assertNoAssignment();
    }
    @Test void committedAcceptanceReplaySurvivesStaleGpsWithoutAnotherReservation() {
        var receipt=new AcceptanceView(booking,offerId,"ASSIGNED",driver,vehicle,now);
        when(repository.own(offerId,driver)).thenReturn(Optional.of(new DispatchOffer(offerId,booking,driver,vehicle,assignment,"ACCEPTED",now,offer.expiresAt(),now,now,"DRIVER_ACCEPTED","ECONOMY",true)));
        when(repository.accepted(offerId,driver)).thenReturn(Optional.of(receipt));clock.time=now.plusSeconds(60);
        assertThat(command.accept(offerId)).isEqualTo(receipt);assertNoAssignment();verifyNoInteractions(samples);
    }
    private void assertNoAssignment() {
        verify(repository,never()).reserve(any(),any(),any());verify(repository,never()).close(any(),anyString(),anyString(),any());
        verify(repository,never()).audit(any(),anyString(),anyString(),any());verify(bookings,never()).assignDriver(any(),any(),any(),any(),any());
    }
    private void assertDenied(Object result,String code) {
        assertThat(result).isInstanceOf(DispatchException.class);assertThat(((DispatchException)result).code()).isEqualTo(code);
    }
    private Object acceptOutcome() {try{return command.accept(offerId);}catch(DispatchException denial){return denial;}}
    private Object waitOnOffers(Instant resume,java.util.function.Supplier<List<DispatchOffer>> lockedOffers) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(repository.lockBookingOffers(booking)).thenAnswer(i->{entered.countDown();assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();return lockedOffers.get();});
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var result=pool.submit(this::acceptOutcome);
            try {
                assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(clock.instant()).isBefore(now.plusSeconds(1));verify(samples).lockCurrent(driver);clock.time=resume;
            } finally {release.countDown();}
            return result.get(5,TimeUnit.SECONDS);
        } finally {release.countDown();}
    }
    final class MutableClock extends Clock {
        volatile Instant time=now;
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone){return Clock.fixed(time,zone);}
        public Instant instant(){return time;}
    }
}
