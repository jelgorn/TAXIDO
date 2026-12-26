package eu.taxido.backend.dispatch.application;

import java.time.Duration;
import java.time.Instant;
import eu.taxido.backend.bookings.application.BookingService.RideRoute;
import eu.taxido.backend.dispatch.repository.RideEvidenceRepository.Evidence;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class RideIntegrityPolicyTest {
    private static final Instant START=Instant.parse("2026-01-01T12:00:00Z");
    private final RideIntegrityPolicy policy=new RideIntegrityPolicy(new ArrivalSettings(100,30,50),
            new RideLocationPolicy(new DriverLocationPolicy(Duration.ofSeconds(45),Duration.ofSeconds(2),100,Duration.ofSeconds(10),Duration.ofMinutes(5))),500,55);
    private final RideRoute manual=new RideRoute(48.0,17.0,48.3,17.0,false,START);

    private static RideIntegrityPolicy.Fix fix(double latitude,double accuracy,Instant at) {
        return new RideIntegrityPolicy.Fix(latitude,17.0,accuracy,at,at);
    }

    @Test void accuracyAndAgeAreCreditedToTheDriverBeforeManualArrivalIsRefused() {
        // 0.005 degrees of latitude is about 556 m.
        assertThat(policy.tooFarToArrive(fix(48.005,100,START),48.0,17.0,START)).isFalse();
        assertThat(policy.tooFarToArrive(fix(48.005,10,START),48.0,17.0,START)).isTrue();
        // 11 km away: impossible 30 seconds ago, possible for a fix that is five minutes old.
        assertThat(policy.tooFarToArrive(fix(48.1,10,START),48.0,17.0,START.plusSeconds(30))).isTrue();
        assertThat(policy.tooFarToArrive(fix(48.1,10,START),48.0,17.0,START.plusSeconds(300))).isFalse();
    }

    @Test void aJumpNoVehicleCouldMakeIsRecognised() {
        assertThat(policy.impossibleJump(fix(48.0,10,START),fix(49.0,10,START.plusSeconds(10)))).isTrue();
        assertThat(policy.impossibleJump(fix(48.0,10,START),fix(48.003,10,START.plusSeconds(10)))).isFalse();
    }

    @Test void anUnreachableUploadedPointIsNeverRecorded() {
        var bookings=org.mockito.Mockito.mock(eu.taxido.backend.bookings.application.BookingService.class);
        var store=org.mockito.Mockito.mock(eu.taxido.backend.dispatch.repository.RideEvidenceRepository.class);
        org.mockito.Mockito.when(bookings.rideRoute(org.mockito.ArgumentMatchers.any())).thenReturn(manual);
        Instant next=START.plusSeconds(10);
        var integrity=new RideIntegrity(bookings,store,policy,java.time.Clock.fixed(next,java.time.ZoneOffset.UTC));
        var booking=java.util.UUID.randomUUID();
        integrity.observeUpload(booking,java.util.Optional.of(fix(49.0,10,START)),fix(48.0,10,next));
        org.mockito.Mockito.verifyNoInteractions(store);
        integrity.observeUpload(booking,java.util.Optional.of(fix(48.001,10,START)),fix(48.0,10,next));
        org.mockito.Mockito.verify(store).add(org.mockito.ArgumentMatchers.eq(booking),org.mockito.ArgumentMatchers.any());
    }

    @Test void staleFixesAreNotEvidence() {
        assertThat(policy.evidence(fix(48.0,10,START),manual,null,START.plusSeconds(46))).isEqualTo(Evidence.NONE);
    }

    @Test void holdsOnlyWhenNothingSupportsTheRide() {
        Instant soon=START.plusSeconds(5);
        assertThat(policy.holdReason(manual,Evidence.NONE,soon)).contains("PICKUP_NOT_CONFIRMED");
        assertThat(policy.holdReason(manual,new Evidence(600.0,null,null,null),soon)).contains("PICKUP_NOT_CONFIRMED");
        assertThat(policy.holdReason(manual,new Evidence(0.0,null,0.0,soon),soon)).contains("NO_MOVEMENT");
        // Standing at the pickup with a live signal stays suspicious however long it lasts.
        Instant later=START.plusSeconds(3600);
        assertThat(policy.holdReason(manual,new Evidence(0.0,null,0.0,later),later)).contains("NO_MOVEMENT");
        assertThat(policy.holdReason(manual,new Evidence(0.0,null,150.0,later),later)).isEmpty();
        assertThat(policy.holdReason(manual,new Evidence(0.0,200.0,0.0,later),later)).isEmpty();
        // Signal lost: 33 km cannot be driven in five seconds, but can in an hour.
        assertThat(policy.holdReason(manual,new Evidence(0.0,null,0.0,soon),later)).isEmpty();
        assertThat(policy.holdReason(manual,new Evidence(0.0,null,null,null),soon)).contains("NO_MOVEMENT");
        // A legitimately short order, and a legacy booking without coordinates.
        assertThat(policy.holdReason(new RideRoute(48.0,17.0,48.001,17.0,true,START),Evidence.NONE,soon)).isEmpty();
        assertThat(policy.holdReason(new RideRoute(null,null,null,null,false,START),Evidence.NONE,soon)).isEmpty();
    }
}
