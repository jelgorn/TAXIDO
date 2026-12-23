package eu.taxido.backend.dispatch.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import org.springframework.context.ApplicationContext;

/** Synthetic correlated ETA for lifecycle fixtures; production validation and 15-second DB guards still run. */
public final class AutomaticOfferFixture {
    private AutomaticOfferFixture() { }
    public static OfferView offer(ApplicationContext app,UUID booking,UUID driver) {
        var pickup=app.getBean(BookingService.class).pickupSnapshot(booking).orElseThrow(()->
                new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        var candidate=app.getBean(DriverService.class).dispatchCandidate(driver);
        var now=app.getBean(Clock.class).instant().truncatedTo(ChronoUnit.MICROS);
        var locations=app.getBean(DriverLocationRepository.class);
        var old=locations.current(driver);
        if(candidate.accountId()!=null && (old.isEmpty() || old.get().observedAt().isBefore(now)))
            locations.upsert(new DriverLocationRepository.Sample(driver,pickup.latitude().doubleValue(),pickup.longitude().doubleValue(),10,now,now));
        var sample=locations.current(driver).orElseGet(()->new DriverLocationRepository.Sample(driver,
                pickup.latitude().doubleValue(),pickup.longitude().doubleValue(),10,now,now));
        var policy=app.getBean(DriverLocationPolicy.class);
        var origin=new DriverPickupEtaProvider.LocationSnapshot(driver,candidate.vehicleId(),candidate.assignmentId(),sample.latitude(),sample.longitude(),
                sample.accuracyMeters(),sample.observedAt(),sample.receivedAt(),policy.expiresAt(sample.observedAt(),sample.receivedAt()));
        var eta=new DriverPickupEtaProvider.Eta(pickup,origin,"SYNTHETIC_FIXTURE",DriverPickupEtaProvider.Outcome.SUCCESS,BigDecimal.ONE,1,now,now.plusSeconds(5));
        app.getBean(DispatchService.class).createAutomaticOffer(AutomaticOfferDecision.ranked(eta));
        var o=app.getBean(DispatchRepository.class).pair(booking,driver).orElseThrow();
        return new OfferView(o.id(),booking,o.vehicleId(),o.status(),o.status(),o.status().equals("OFFERED"),o.createdAt(),o.expiresAt(),o.respondedAt(),o.reasonCode(),
                null,o.vehicleCategory(),"APPROXIMATE_0_01_DEGREE",java.util.List.of(),app.getBean(AutomaticDispatchRepository.class).now(),null,null);
    }
}
