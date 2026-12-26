package eu.taxido.backend.payments.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import eu.taxido.backend.payments.repository.PaymentHoldRepository;
import eu.taxido.backend.payments.repository.PaymentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Ride completion and capture are separate decisions. A held reservation is captured only by an
 * administrator and is otherwise released when its review window ends. Callers hold the Booking lock. */
@Service
public class PaymentHolds {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(PaymentHolds.class);
    /** The backend captures for four days after the intent; a longer review could never end in a capture. */
    private static final Duration LONGEST_REVIEW=Duration.ofHours(96);
    private final PaymentHoldRepository holds;
    private final PaymentRepository payments;
    private final GoPayOperationRepository operations;
    private final Clock clock;
    private final Duration window;
    public PaymentHolds(PaymentHoldRepository holds,PaymentRepository payments,GoPayOperationRepository operations,Clock clock,
            @Value("${taxido.payments.ride-review-window:PT72H}") Duration window) {
        if(window.compareTo(Duration.ofMinutes(1))<0 || window.compareTo(LONGEST_REVIEW)>0)
            throw new IllegalArgumentException("Ride review window must be between one minute and 96 hours");
        this.holds=holds;this.payments=payments;this.operations=operations;this.clock=clock;this.window=window;
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void hold(UUID booking,String reason) {
        Instant now=now();
        holds.open(booking,reason,now,now.plus(window));
        payments.boundIntent(booking).ifPresent(intent->{operations.provider(intent,true);operations.disposition(intent,"REVIEW");});
        LOG.warn("RIDE_PAYMENT_HELD booking={} reason={}",booking,reason);
    }
    public Optional<PaymentHoldRepository.Hold> find(UUID booking) {return holds.find(booking);}
    public List<UUID> expired(int limit) {return holds.expired(now(),limit);}
    /** Returns false when the same decision was already recorded. */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean decide(UUID booking,boolean capture,UUID actor,String note) {
        String decision=capture?"CAPTURE":"RELEASE";
        var held=holds.find(booking).orElseThrow(()->conflict("PAYMENT_NOT_HELD","This ride's payment is not held."));
        if(held.decision()!=null) {
            if(held.decision().equals(decision))return false;
            throw conflict("PAYMENT_HOLD_DECIDED","This ride's payment was already decided.");
        }
        if(capture && !now().isBefore(held.deadline()))throw conflict("PAYMENT_HOLD_EXPIRED","The review window has ended.");
        var intent=payments.boundIntent(booking).orElseThrow(()->conflict("PAYMENT_NOT_HELD","This ride has no card reservation."));
        var provider=operations.provider(intent,true);
        var lost=operations.lostObservation(intent);
        // A reservation the provider already dropped cannot be charged; only releasing the hold is left.
        if(capture && (provider.voided()!=null || "CANCELED".equals(provider.state()) || "TIMEOUTED".equals(provider.state())))
            throw conflict("PAYMENT_AUTHORIZATION_INVALID","The card reservation is no longer valid.");
        if(!holds.decide(booking,decision,actor,note,now()))throw conflict("PAYMENT_HOLD_DECIDED","This ride's payment was already decided.");
        if(lost.isPresent()) {
            // Nothing is left to void at the provider; a release closes the receipt here.
            if(!capture && provider.voided()==null) {
                var at=now();operations.releaseLost(intent,at);
                payments.financial(payments.find(booking,true).orElseThrow(),"VOIDED",operations.owner(intent),lost.get(),at);
            }
            return true;
        }
        if(provider.authorized()==null || provider.captured()!=null || provider.voided()!=null)return true;
        String kind=capture?"CAPTURE":"VOID";
        operations.disposition(intent,kind+"_REQUIRED");
        operations.enqueue(intent,kind,provider.cents(),null,GoPayLifecycle.hash(kind+":"+intent),null);
        return true;
    }
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private static PaymentException conflict(String code,String message) {
        return new PaymentException(org.springframework.http.HttpStatus.CONFLICT,code,message);
    }
}
