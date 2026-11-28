package eu.taxido.backend.notifications.application;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.notifications.infrastructure.RoutingCipher;
import eu.taxido.backend.notifications.repository.PushRepository;
import eu.taxido.backend.notifications.repository.PushRepository.Claim;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PushDelivery {
    private final PushRepository repository;
    private final PushSettings settings;
    private final PushProvider provider;
    private final PushOfferAccess offers;
    private final PushBookingAccess bookings;
    private final PushPaymentAccess payments;
    private final IdentityAccountAccess accounts;
    private final RoutingCipher cipher;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate tx;
    private final UUID owner=UUID.randomUUID();
    public PushDelivery(PushRepository repository,PushSettings settings,PushProvider provider,PushOfferAccess offers,PushBookingAccess bookings,PushPaymentAccess payments,IdentityAccountAccess accounts,
            RoutingCipher cipher,Clock clock,MeterRegistry metrics,PlatformTransactionManager transactions) {
        this.repository=repository;this.settings=settings;this.provider=provider;this.offers=offers;this.bookings=bookings;this.payments=payments;this.accounts=accounts;
        this.cipher=cipher;this.clock=clock;this.metrics=metrics;tx=new TransactionTemplate(transactions);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(3);
        for(String kind:new String[]{"registered","revoked","pending","claimed"})
            metrics.gauge("taxido.notifications."+kind,repository,r->{try {return r.count(kind);} catch(RuntimeException unavailable) {return Double.NaN;}});
    }
    /** Sequential per JVM (concurrency=1); claims are acquired only when a send slot is available. */
    public boolean processOne() {
        if(!settings.enabled()) return false;
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Push delivery must run outside business transactions");
        var claim=tx.execute(status->repository.claim(owner,settings.lease()));
        if(claim.isEmpty()) return false;
        var c=claim.get();
        if(!clock.instant().isBefore(c.expiresAt())) {finish(c,"EXPIRED","EXPIRED");return true;}
        if(c.attempts()>=settings.maxAttempts()) {finish(c,"EXHAUSTED","EXHAUSTED");return true;}
        var device=repository.device(c.registration()).orElse(null);
        if(!eligible(c,device)) {finish(c,"STALE","STALE");return true;}
        if(!Boolean.TRUE.equals(tx.execute(status->repository.reserve(c,settings.sendInterval())))) {
            tx.executeWithoutResult(status->repository.finish(c,"PENDING","THROTTLED",Duration.ofSeconds(1)));return false;
        }
        // Both transactions above have committed. Never hold DB locks across provider I/O.
        if(!repository.owned(c)) return true;
        var latest=repository.device(device.id()).orElse(null);
        if(!eligible(c,latest)) {finish(c,"STALE","STALE");return true;}
        long seconds=Duration.between(clock.instant(),c.expiresAt()).toSeconds();
        if(seconds<1) {finish(c,"EXPIRED","EXPIRED");return true;}
        if(!repository.owned(c)) return true;
        var data=Map.of("eventType",c.type().name(),"version","1","eventId",c.event().toString(),
                c.offer()!=null?"offerId":"bookingId",(c.offer()!=null?c.offer():c.booking()).toString(),
                "expiresAt",c.expiresAt().toString(),"contextId",latest.context().toString(),"applicationId",latest.applicationId(),"environment",latest.environment());
        count("send_attempts");
        PushProvider.Result result;
        try {result=provider.send(cipher.decrypt(latest.ciphertext(),latest.id()+":"+latest.generation()),data,Duration.ofSeconds(seconds));}
        catch(RuntimeException unknown) {result=new PushProvider.Result(PushProvider.Outcome.UNKNOWN,Duration.ZERO);}
        var outcome=result.outcome();count("provider","outcome",outcome.name());
        if(outcome==PushProvider.Outcome.ACCEPTED) {
            finish(c,"ACCEPTED","ACCEPTED");
            metrics.timer("taxido.notifications.provider_acceptance_latency").record(Duration.between(c.createdAt(),clock.instant()).abs());
        } else if(outcome==PushProvider.Outcome.UNREGISTERED) {
            tx.executeWithoutResult(status->{repository.revoke(latest.id(),latest.generation());repository.finish(c,"TERMINAL","UNREGISTERED",Duration.ZERO);});count("invalid_registrations");
        } else if(outcome==PushProvider.Outcome.CREDENTIAL_FAILURE) {
            tx.executeWithoutResult(status->{repository.cooldown(Duration.ofMinutes(5));repository.finish(c,"TERMINAL",outcome.name(),Duration.ZERO);});
        } else if(outcome==PushProvider.Outcome.INVALID_PAYLOAD) {
            // A client-supplied bad FID must not trip a deployment-wide credential circuit.
            finish(c,"TERMINAL",outcome.name());
        } else {
            long min=outcome==PushProvider.Outcome.QUOTA?60000:10000;
            long backoff=Math.min(300000,min*(1L<<Math.min(c.attempts(),5)));
            var delay=Duration.ofMillis(backoff+java.util.concurrent.ThreadLocalRandom.current().nextLong(1000));
            if(result.retryAfter().compareTo(delay)>0) delay=result.retryAfter();
            // Provider Retry-After can exceed offer TTL: terminalize instead of shortening it.
            String status=c.attempts()+1>=settings.maxAttempts()?"EXHAUSTED":!clock.instant().plus(delay).isBefore(c.expiresAt())?"EXPIRED":"PENDING";
            Duration wait=delay;
            tx.executeWithoutResult(transaction->{repository.cooldown(wait);repository.finish(c,status,outcome.name(),wait);});
            count(status.equals("PENDING")?"retries":status.toLowerCase(java.util.Locale.ROOT));
            metrics.summary("taxido.notifications.retry_delay_seconds").record(delay.toMillis()/1000.0);
        }
        return true;
    }
    private boolean eligible(Claim claim,PushRepository.Device device) {
        boolean customer=claim.type().customer();
        if(device==null || device.revoked() || !device.notificationsEnabled() || device.generation()!=claim.registrationGeneration()
                || !java.util.Objects.equals(claim.driver(),device.driver()) || !settings.applicationId(customer).equals(device.applicationId())
                || !settings.environment().equals(device.environment()) || device.lastSeen().isBefore(clock.instant().minus(Duration.ofDays(30)))) return false;
        if(customer) {
            if(settings.customerProjectId().isEmpty() || !device.account().equals(claim.account())
                    || !accounts.activeMobileCustomer(device.account(),device.family())) return false;
            return switch(claim.type()) {
                case CAPTURED -> bookings.hasStatus(claim.booking(),claim.account(),"COMPLETED") && payments.hasVerifiedStatus(claim.booking(),"CAPTURED");
                case VOIDED -> payments.hasVerifiedStatus(claim.booking(),"VOIDED");
                default -> bookings.hasStatus(claim.booking(),claim.account(),claim.type().name());
            };
        }
        if(!accounts.activeMobileDriver(device.account(),device.family())) return false;
        if(claim.type()!=PushEventType.OFFER_AVAILABLE && !settings.driverUpdatesEnabled()) return false;
        return switch(claim.type()) {
            case OFFER_AVAILABLE -> offers.actionable(claim.offer(),claim.driver(),device.account());
            case OFFER_UNAVAILABLE -> offers.unavailable(claim.offer(),claim.driver(),device.account());
            case DRIVER_RIDE_COMPLETED -> offers.released(claim.booking(),claim.driver(),device.account(),"COMPLETED");
            case DRIVER_RIDE_ABORTED -> offers.released(claim.booking(),claim.driver(),device.account(),"ABORTED");
            default -> false;
        };
    }
    private void finish(Claim c,String status,String reason) {tx.executeWithoutResult(transaction->repository.finish(c,status,reason,Duration.ZERO));count(status.toLowerCase(java.util.Locale.ROOT));}
    private void count(String name,String... tags) {metrics.counter("taxido.notifications."+name,tags).increment();}
    public void cleanup() {tx.executeWithoutResult(status->repository.cleanup());}
}
