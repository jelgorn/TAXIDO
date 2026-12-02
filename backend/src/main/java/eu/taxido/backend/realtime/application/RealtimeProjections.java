package eu.taxido.backend.realtime.application;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import eu.taxido.backend.bookings.application.BookingListQuery;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.payments.application.PaymentIntentService;
import eu.taxido.backend.payments.application.PaymentIntentView;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.payments.application.PaymentView;
import eu.taxido.backend.realtime.application.RealtimeReplay.Role;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@EnableConfigurationProperties(RealtimeSettings.class)
public class RealtimeProjections {
    private final BookingService bookings;
    private final RealtimeDispatchAccess dispatch;
    private final PaymentService payments;
    private final PaymentIntentService intents;
    private final RealtimeReplay replay;
    private final RealtimeSettings settings;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Semaphore snapshots;

    public RealtimeProjections(BookingService bookings,RealtimeDispatchAccess dispatch,
                               PaymentService payments,PaymentIntentService intents,RealtimeReplay replay,
                               RealtimeSettings settings,Clock clock,MeterRegistry meters) {
        this.bookings=bookings;
        this.dispatch=dispatch;
        this.payments=payments;
        this.intents=intents;
        this.replay=replay;
        this.settings=settings;
        this.clock=clock;
        this.meters=meters;
        this.snapshots=new Semaphore(settings.snapshotConcurrency());
    }

    public RealtimeReplay.Snapshot<?> snapshot(Role role) {
        requireEnabled();
        if (!snapshots.tryAcquire()) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS,"REALTIME_SNAPSHOT_BUSY","Retry the snapshot after backoff.");
        }
        try {
            return replay.snapshot(role,()->role==Role.DRIVER?dispatch.snapshot(settings.snapshotLimit()):customer(),true);
        } finally {
            snapshots.release();
        }
    }

    public RealtimeReplay.Reconciliation<Projection> reconcile(Role role,UUID id,String cursor) {
        requireEnabled();
        var event=replay.scopedEvent(role,id,cursor).orElseThrow(RealtimeProjections::resync);
        return replay.reconcile(role,event,()->new Projection(event.aggregateType(),event.aggregateId(),
                owns(role,event),() -> projection(role,event))).orElseThrow(RealtimeProjections::resync);
    }

    public void acknowledge(UUID offer,UUID id,String cursor) {
        requireEnabled();
        var receipt=replay.recordOfferReceipt(offer,id,cursor,()->
                dispatch.ownedOfferExpiry(offer).orElseThrow(RealtimeProjections::resync));
        if (receipt.inserted()) {
            var age=java.time.Duration.between(receipt.occurredAt(),clock.instant());
            if (!age.isNegative()) meters.timer("taxido.realtime.client.ack.latency").record(age);
            meters.counter("taxido.realtime.client.ack").increment();
        }
    }

    boolean owns(Role role,RealtimeEvent event) {
        UUID id=event.aggregateId();
        return switch (event.eventType()) {
            case BOOKING_CHANGED -> role==Role.CUSTOMER && bookings.ownsBooking(id);
            case RIDE_CHANGED -> role==Role.DRIVER && dispatch.ownsRide(id,false);
            case OFFER_CHANGED -> role==Role.DRIVER && dispatch.ownsOffer(id);
            case PAYMENT_CHANGED -> role==Role.CUSTOMER?bookings.ownsBooking(id):dispatch.ownsRide(id,true);
            case PAYMENT_INTENT_CHANGED -> role==Role.CUSTOMER && intents.ownsIntent(id);
            case READINESS_CHANGED -> role==Role.DRIVER && dispatch.ownsReadiness(id);
        };
    }

    private Object projection(Role role,RealtimeEvent event) {
        UUID id=event.aggregateId();
        return switch (event.eventType()) {
            case BOOKING_CHANGED -> customerBooking(id);
            case RIDE_CHANGED -> dispatch.ride(id);
            case OFFER_CHANGED -> dispatch.offer(id);
            case PAYMENT_CHANGED -> role==Role.CUSTOMER?payments.own(id):dispatch.historicalPayment(id);
            case PAYMENT_INTENT_CHANGED -> intents.own(id);
            case READINESS_CHANGED -> dispatch.readiness();
        };
    }

    private CustomerSnapshot customer() {
        int limit=settings.snapshotLimit();
        var items=new ArrayList<CustomerBooking>();
        for (var scope:BookingListQuery.Scope.values()) {
            String next=null;
            do {
                var page=bookings.list(BookingListQuery.parse(scope.name(),"25",next));
                if (page.items().size()>limit-items.size()) throw snapshotLimit();
                for (var item:page.items()) items.add(customerBooking(item.bookingId()));
                next=page.nextCursor();
            } while (next!=null);
        }
        var paymentIntents=intents.realtimeIntents(limit+1);
        if (paymentIntents.size()>limit) throw snapshotLimit();
        return new CustomerSnapshot(List.copyOf(items),paymentIntents);
    }

    private CustomerBooking customerBooking(UUID id) {
        var booking=bookings.get(id);
        var assignment=switch (booking.status()) {
            case "ASSIGNED","ARRIVED","IN_PROGRESS" -> dispatch.assignment(id);
            default -> null;
        };
        return new CustomerBooking(booking,assignment,payments.own(id));
    }

    public void requireEnabled() {
        if (!settings.enabled()) throw disabled();
    }

    static IdentityException disabled() {
        return new IdentityException(HttpStatus.SERVICE_UNAVAILABLE,"REALTIME_DISABLED","Realtime delivery is disabled.");
    }

    static IdentityException resync() {
        return new IdentityException(HttpStatus.CONFLICT,"RESYNC_REQUIRED","A fresh realtime snapshot is required.");
    }

    public static IdentityException snapshotLimit() {
        return new IdentityException(HttpStatus.SERVICE_UNAVAILABLE,"REALTIME_SNAPSHOT_LIMIT","Use the REST fallback.");
    }

    public record CustomerSnapshot(List<CustomerBooking> bookings,List<PaymentIntentView> paymentIntents) { }
    public record CustomerBooking(BookingView booking,Object assignment,PaymentView payment) { }
    public record Projection(RealtimeEvent.Aggregate aggregateType,UUID aggregateId,boolean present,Object value) {
        Projection(RealtimeEvent.Aggregate type,UUID id,boolean present,java.util.function.Supplier<Object> read) {
            this(type,id,present,present?read.get():null);
        }
    }
}
