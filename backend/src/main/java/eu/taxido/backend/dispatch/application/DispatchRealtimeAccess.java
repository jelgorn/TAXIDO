package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.Optional;
import java.util.UUID;

import eu.taxido.backend.drivers.application.DriverCustomerProfile;
import eu.taxido.backend.drivers.application.DriverView;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.realtime.application.RealtimeDispatchAccess;
import eu.taxido.backend.realtime.application.RealtimeProjections;
import org.springframework.stereotype.Service;

@Service
class DispatchRealtimeAccess implements RealtimeDispatchAccess {
    private final DispatchService dispatch;
    private final BookingFulfillmentReads fulfillment;
    private final RideLocationService tracking;
    private final DriverCustomerProfile profiles;
    private final DriverCustomerProfile.RatingReader ratings;
    private final IdentityAccountAccess identity;

    DispatchRealtimeAccess(DispatchService dispatch,BookingFulfillmentReads fulfillment,RideLocationService tracking,
                           DriverCustomerProfile profiles,DriverCustomerProfile.RatingReader ratings,IdentityAccountAccess identity) {
        this.dispatch=dispatch;
        this.fulfillment=fulfillment;
        this.tracking=tracking;
        this.profiles=profiles;
        this.ratings=ratings;
        this.identity=identity;
    }

    @Override public boolean ownsOffer(UUID id) {return dispatch.ownsOffer(id);}
    @Override public boolean ownsRide(UUID id,boolean terminalOnly) {return fulfillment.ownsRide(id,terminalOnly);}
    @Override public boolean ownsReadiness(UUID id) {return dispatch.ownsReadiness(id);}
    @Override public Object offer(UUID id) {return dispatch.own(id);}
    @Override public Object readiness() {return new ReadinessProjection(dispatch.readiness(),profile());}
    @Override public Object assignment(UUID booking) {return fulfillment.assignment(booking);}
    @Override public Object historicalPayment(UUID booking) {return fulfillment.historyDetail(booking).payment();}
    @Override public Tracking requireTracking(UUID booking) {
        try {
            var result=tracking.admit(booking,false);
            if (!result.allowed()) throw new DispatchException(org.springframework.http.HttpStatus.CONFLICT,
                    "RIDE_TRACKING_INACTIVE","Ride tracking is unavailable for this booking.");
            return new Tracking(result.generation(),result.expiresAt(),null);
        } catch (DispatchException unavailable) {
            throw new IdentityException(unavailable.status(),unavailable.code(),unavailable.getMessage());
        }
    }

    @Override public Optional<Instant> ownedOfferExpiry(UUID offer) {
        return dispatch.ownedOfferExpiry(offer);
    }

    @Override public Object ride(UUID booking) {
        var active=dispatch.readiness().activeBooking();
        return active!=null && active.bookingId().equals(booking)?active:fulfillment.historyDetail(booking);
    }

    @Override public Tracking tracking(UUID booking) {
        try {
            var result=tracking.admit(booking,true);
            var point=result.sample().map(value->new Location(value.latitude(),value.longitude(),
                    value.accuracyMeters(),value.observedAt(),value.expiresAt())).orElse(null);
            return new Tracking(result.generation(),result.expiresAt(),point);
        } catch (DispatchException unavailable) {
            if (unavailable.status().value()==404 || unavailable.status().value()==409) return Tracking.DENIED;
            throw unavailable;
        }
    }

    @Override public Location latestTracking(UUID booking) {return tracking(booking).location();}

    @Override public Map<UUID,TrackingState> trackingStates(List<UUID> bookings) {
        return tracking.observe(bookings).entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,entry->{
            var value=entry.getValue();
            return new TrackingState(value.generation(),value.sampleAt(),value.expiresAt());
        }));
    }

    @Override public Object activeSnapshot(int limit) {
        var readiness=dispatch.readiness();
        var offers=dispatch.activeOffers(readiness,limit+1);
        var recovery=fulfillment.recoveryRides(limit+1);
        if (offers.size()>limit || recovery.size()>limit) throw RealtimeProjections.snapshotLimit();
        var active=readiness.activeBooking();
        return new ActiveSnapshot(readiness,profiles.realtimeProfile(readiness.profile()),offers,recovery.stream().map(fulfillment::historyDetail).toList(),
                active==null?null:fulfillment.activeRidePayment(active.bookingId()));
    }
    public record ActiveSnapshot(DispatchService.DriverReadiness readiness,DriverCustomerProfile.RealtimeProfile profile,List<OfferView> offers,
            List<BookingFulfillmentReads.HistoryDetail> paymentRecovery,PaymentService.HistoryReceipt activePayment) { }

    @Override public Object snapshot(int limit) {
        var readiness=dispatch.readiness();
        var offers=new ArrayList<OfferView>();
        var rides=new ArrayList<BookingFulfillmentReads.HistoryDetail>();
        int page=0;
        DispatchService.OfferPage offerPage;
        do {
            offerPage=dispatch.ownPage(page++,Math.min(25,limit+1));
            if (offers.size()+offerPage.items().size()>limit) throw RealtimeProjections.snapshotLimit();
            offers.addAll(offerPage.items());
        } while (offerPage.hasNext());
        boolean historyAvailable=fulfillment.driverHistoryAvailable();
        if (historyAvailable) {
            page=0;
            int size=Math.min(10,limit+1);
            BookingFulfillmentReads.History history;
            do {
                history=fulfillment.history(page++,size);
                if (page*size>limit && history.hasMore() || rides.size()+history.items().size()>limit) {
                    throw RealtimeProjections.snapshotLimit();
                }
                for (var item:history.items()) rides.add(fulfillment.historyDetail(item.bookingId()));
            } while (history.hasMore());
        }
        var active=readiness.activeBooking();
        return new DriverSnapshot(readiness,profile(),List.copyOf(offers),List.copyOf(rides),
                active!=null?fulfillment.activeRidePayment(active.bookingId()):null);
    }

    private DriverView profile() {return profiles.own(identity.requireAuthenticatedAccount(),ratings);}

    public record ReadinessProjection(DispatchService.DriverReadiness readiness,DriverView profile) { }
    public record DriverSnapshot(DispatchService.DriverReadiness readiness,DriverView profile,List<OfferView> offers,
                                List<BookingFulfillmentReads.HistoryDetail> rides,PaymentService.HistoryReceipt activePayment) { }
}
