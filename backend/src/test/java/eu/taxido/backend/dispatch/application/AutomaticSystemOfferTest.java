package eu.taxido.backend.dispatch.application;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import eu.taxido.backend.Ad02Settings;
import eu.taxido.backend.bookings.application.*;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.*;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.drivers.application.*;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.vehicles.application.VehicleService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Targeted command tests for owning-module denials that have no public Identity mutation endpoint. */
class AutomaticSystemOfferTest {
    final DispatchRepository repository=mock(DispatchRepository.class);final BookingService bookings=mock(BookingService.class);
    final DriverService drivers=mock(DriverService.class);final VehicleService vehicles=mock(VehicleService.class);
    final IdentityAccountAccess accounts=mock(IdentityAccountAccess.class);
    final DriverLocationService locations=mock(DriverLocationService.class);
    final GeographicDriverDiscovery geography=mock(GeographicDriverDiscovery.class);
    final eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository coordination=mock(eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository.class);
    final Instant now=Instant.parse("2026-10-26T12:00:00Z");final UUID booking=UUID.randomUUID(),driver=UUID.randomUUID(),vehicle=UUID.randomUUID(),assignment=UUID.randomUUID(),owner=UUID.randomUUID(),account=UUID.randomUUID();
    final DispatchPickup pickup=new DispatchPickup(booking,"ECONOMY",0,BigDecimal.valueOf(48),BigDecimal.valueOf(17),now.plusSeconds(600));
    final LocationSnapshot origin=new LocationSnapshot(driver,vehicle,assignment,48.001,17.001,10,now,now,now.plusSeconds(30));
    final AutomaticOfferDecision decision=AutomaticOfferDecision.ranked(new Eta(pickup,origin,"GOOGLE_MATRIX_TRAFFIC_AWARE",Outcome.SUCCESS,BigDecimal.TEN,100,now,now.plusSeconds(5)));
    DispatchService command;
    @BeforeEach void setup() {
        var context=new BookingService.DispatchContext(booking,owner,"SEARCHING","ECONOMY",List.of(new BookingView.Stop(0,"PICKUP",pickup.latitude(),pickup.longitude())),pickup.searchDeadline(),true);
        when(bookings.dispatchContext(booking)).thenReturn(Optional.of(context));when(bookings.lockForDispatch(booking)).thenReturn(Optional.of(context));when(bookings.pickupSnapshot(booking)).thenReturn(Optional.of(pickup));
        var candidate=new DriverService.DispatchCandidate(driver,account,vehicle,assignment,"ECONOMY",true);
        when(drivers.dispatchCandidate(driver)).thenReturn(candidate);when(drivers.lockForDispatch(driver,"ECONOMY")).thenReturn(candidate);
        when(repository.pair(booking,driver)).thenReturn(Optional.empty());
        when(coordination.now()).thenReturn(now);
        when(geography.zonesAllow(any(),anyDouble(),anyDouble(),org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(true);
        when(locations.lockForDispatch(driver)).thenReturn(Optional.of(new DriverLocationRepository.Sample(driver,origin.latitude(),origin.longitude(),10,now,now)));
        command=service(new DispatchPolicy(true,100));
    }
    DispatchService service(DispatchPolicy policy) {return new DispatchService(repository,bookings,drivers,vehicles,accounts,policy,Clock.fixed(now,ZoneOffset.UTC),locations,
            new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5)),Ad02Settings.settings(Map.of()),new SimpleMeterRegistry(),coordination,mock(AutomaticDispatchCoordination.class),null,mock(eu.taxido.backend.earnings.application.EarningsService.class),geography,mock(RideIntegrity.class));}
    @ParameterizedTest @ValueSource(strings={"DRIVER_ROLE_REVOKED","DRIVER_ACCOUNT_INACTIVE","OFFLINE","SUSPENDED","VEHICLE_INVALID","CATEGORY_INVALID"})
    void owningDriverBoundaryDenialNeverWrites(String reason) {
        when(drivers.lockForDispatch(driver,"ECONOMY")).thenThrow(new DriverException(HttpStatus.CONFLICT,"DRIVER_NOT_ELIGIBLE",reason));
        assertThatThrownBy(()->command.createAutomaticOffer(decision)).isInstanceOf(DriverException.class);
        verify(repository,never()).insert(any());verify(repository,never()).audit(any(),anyString(),anyString(),any());verify(repository,never()).reserve(any(),any(),any());
    }
    @ParameterizedTest @ValueSource(doubles={0.0008,0.0010})
    void newerSampleKeepsTheEtaOnlyNearItsOrigin(double north) {
        when(locations.lockForDispatch(driver)).thenReturn(Optional.of(new DriverLocationRepository.Sample(driver,origin.latitude()+north,origin.longitude(),10,now,now)));
        if(north<0.0009) assertThat(command.createAutomaticOffer(decision).created()).isTrue();
        else {
            assertThatThrownBy(()->command.createAutomaticOffer(decision)).isInstanceOf(DispatchException.class).extracting(e->((DispatchException)e).code()).isEqualTo("STALE_SNAPSHOT");
            verify(repository,never()).insert(any());
        }
    }
    @Test void inactiveCustomerIsDeniedByBookingsReadinessUnderLock() {
        var inactive=new BookingService.DispatchContext(booking,owner,"SEARCHING","ECONOMY",List.of(),pickup.searchDeadline(),false);
        when(bookings.lockForDispatch(booking)).thenReturn(Optional.of(inactive));
        assertThatThrownBy(()->command.createAutomaticOffer(decision)).isInstanceOf(DispatchException.class).extracting(e->((DispatchException)e).code()).isEqualTo("BOOKING_NOT_READY");
        verify(repository,never()).insert(any());
    }
    @Test void disabledOfferPolicyAndOccupiedCapacityBothDenyCreation() {
        assertThatThrownBy(()->service(new DispatchPolicy(false,100)).createAutomaticOffer(decision)).isInstanceOf(DispatchException.class);
        when(repository.occupied(driver,vehicle)).thenReturn(true);
        assertThatThrownBy(()->command.createAutomaticOffer(decision)).isInstanceOf(DispatchException.class).extracting(e->((DispatchException)e).code()).isEqualTo("CAPACITY_UNAVAILABLE");
        verify(repository,never()).insert(any());verify(repository,never()).reserve(any(),any(),any());
    }
    @Test void validSystemCreateUsesSystemAuditAndNeverReservesOrAssigns() {
        var receipt=command.createAutomaticOffer(decision);assertThat(receipt.created()).isTrue();
        assertThat(receipt.expiresAt()).isEqualTo(receipt.createdAt().plusSeconds(15));
        verify(repository).audit(any(),eq("OFFERED"),eq("OFFER_CREATED"),eq(now));
        verify(repository,never()).reserve(any(),any(),any());verify(bookings,never()).assignDriver(any(),any(),any(),any(),any());
        var order=inOrder(drivers,accounts,bookings,locations,repository);order.verify(drivers).lockDispatchContext();
        for(UUID id:java.util.stream.Stream.of(owner,account).sorted().toList()) order.verify(accounts).lockExistingAccountForDispatch(id);
        order.verify(bookings).lockForDispatch(booking);order.verify(drivers).lockForDispatch(driver,"ECONOMY");order.verify(locations).lockForDispatch(driver);order.verify(repository).insert(any());
    }
}
