package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.UUID;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.pricing.domain.PriceBreakdown;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.domain.TariffVersion;
import eu.taxido.backend.pricing.repository.PricingRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class QuoteService {
    private final PricingRepository repository;
    private final IdentityAccountAccess accounts;
    private final RoutingProvider routing;
    private final PublicAvailability availability;
    private final PricedOffers offers;
    private final GoogleUsageTelemetry telemetry;
    private final Clock clock;
    private final Duration ttl;
    private final TransactionTemplate transactions;
    private final PriceCalculator calculator=new PriceCalculator();
    public QuoteService(PricingRepository repository,IdentityAccountAccess accounts,RoutingProvider routing,PublicAvailability availability,
                        PricedOffers offers,GoogleUsageTelemetry telemetry,Clock clock,
                        TransactionTemplate transactions,@Value("${taxido.pricing.quote-ttl:PT5M}") Duration ttl) {
        if(ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofDays(1))>0 || ttl.toNanosPart()%1000!=0) {
            throw new IllegalArgumentException("Quote TTL must be positive, at most one day and use microsecond precision");
        }
        this.repository=repository;this.accounts=accounts;this.routing=routing;this.availability=availability;this.offers=offers;this.telemetry=telemetry;this.clock=clock;this.ttl=ttl;this.transactions=transactions;
    }
    // Prevent routing from holding a caller's DB transaction open.
    @Transactional(propagation=Propagation.NEVER)
    public PriceQuote create(RouteRequest request,String service,String category) {
        return create(request,service,category,java.util.List.of());
    }
    @Transactional(propagation=Propagation.NEVER)
    public PriceQuote create(RouteRequest request,String service,String category,java.util.List<PlaceLabel> labels) {
        return create(request,service,category,labels,null);
    }
    @Transactional(propagation=Propagation.NEVER)
    public PriceQuote create(RouteRequest request,String service,String category,java.util.List<PlaceLabel> labels,String offerToken) {
        UUID owner=customer();
        if(request==null || labels==null || !labels.isEmpty() && labels.size()!=request.orderedPoints().size())throw invalid();
        if(!"TAXI".equals(service) || !TariffService.category(category)) throw invalid();
        var placeIds=PlaceLabel.routingIds(labels,request.orderedPoints().size(),routing.supportsPlaces());
        var storedLabels=labels.isEmpty()
                ? java.util.Collections.nCopies(request.orderedPoints().size(),new PlaceLabel(null,null,null,"UNKNOWN"))
                : labels.stream().map(PlaceLabel::withoutPlaceId).toList();
        var held=offers.find(offerToken,owner,request,placeIds,category).orElse(null);
        if(held!=null) {
            // The price stands only while the tariff it was calculated with is the active one.
            var quote=store(owner,held.route(),category,storedLabels,
                    tariff->tariff.id().equals(held.price().tariffId())?held.price().breakdown():null);
            if(quote!=null) {telemetry.quoteRoute("reused","held_offer");return quote;}
            telemetry.quoteRoute("routed","tariff_changed");
        }
        RoutingProvider.VerifiedRoute verified;
        try {verified=placeIds.isEmpty()?routing.ownedQuoteRoute(request,owner):routing.ownedQuoteRoute(request,owner,placeIds);}
        catch(PricingException unavailable) {throw unavailable;}
        catch(RuntimeException unavailable) {throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is unavailable.");}
        if(verified==null || !verified.validFor(request)) throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_INVALID","Trusted routing returned invalid data.");
        var route=verified;
        String provider=route.provider();
        if(provider.regionMatches(true,0,"google",0,"google".length())
                && (!provider.startsWith("google_") || provider.length()=="google_".length())) {
            throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is unavailable.");
        }
        return store(owner,route,category,storedLabels,tariff->calculator.calculate(tariff,route));
    }
    /** Writes the quote in its own transaction. Returns null when the active tariff has no price for this route. */
    private PriceQuote store(UUID owner,RoutingProvider.VerifiedRoute route,String category,java.util.List<PlaceLabel> storedLabels,
                             java.util.function.Function<TariffVersion,PriceBreakdown> price) {
        var routeAcquiredAt=now();
        var sampledAvailability=sampleAvailability(route.operationalPoints(),category);
        return transactions.execute(status->{
            if(!customer().equals(owner)) throw invalid();accounts.lockActiveCustomerForQuote(owner);
            var tariff=repository.activeTariff(route.nationwide()?null:route.pickupRegionCode(),category,this::now)
                    .orElseThrow(this::tariffUnavailable);
            // Account or tariff lock waits must not preserve stale session, role or validity checks.
            if(!customer().equals(owner)) throw invalid();
            var now=now();
            if(tariff.validFrom().isAfter(now) || !tariff.validUntil().isAfter(now)) throw tariffUnavailable();
            var breakdown=price.apply(tariff);
            if(breakdown==null) return null;
            if(breakdown.grossTotal().signum()<=0) throw new PricingException(HttpStatus.CONFLICT,"PRICE_UNAVAILABLE","Tariff does not produce a payable quote.");
            var quote=new PriceQuote(UUID.randomUUID(),owner,route,tariff,tariff.currency(),breakdown,now,now.plus(ttl),sampledAvailability.name())
                    .withPlaces(PricingRepository.placesPositions(storedLabels));
            repository.insertQuote(quote,storedLabels,routeAcquiredAt);
            return quote;
        });
    }
    @Scheduled(fixedDelay=60_000,initialDelay=60_000,scheduler="taskScheduler")
    public void expireTemporaryPlaces() {repository.expireTemporaryPlaces();}
    private PublicAvailability.State sampleAvailability(RouteRequest request,String category) {
        var pickup=request.pickup();
        try {return availability.inspect(pickup.latitude(),pickup.longitude(),category);}
        catch(RuntimeException unavailable) {return PublicAvailability.State.AVAILABILITY_UNKNOWN;}
    }
    @Transactional(readOnly=true)
    public PriceQuote get(UUID id) {
        UUID owner=customer();
        return repository.ownQuote(id,owner).orElseThrow(()->new PricingException(HttpStatus.NOT_FOUND,"QUOTE_NOT_FOUND","Price quote was not found."));
    }
    @Transactional(readOnly=true)
    public PriceQuote validateForBooking(UUID id,Expectation expected) {return validate(get(id),expected);}
    /** Joins the future Booking transaction; does not persist a reservation or consumption. */
    @Transactional(propagation=Propagation.MANDATORY)
    public PriceQuote lockAndValidateForBooking(UUID id,Expectation expected) {
        repository.lockQuote(id);return validate(get(id),expected);
    }
    /** Authoritative creation input: Bookings supplies no client price/route expectation. */
    @Transactional(propagation=Propagation.MANDATORY)
    public BookingQuoteSnapshot lockForBookingCreation(UUID id) {return lockForBookingCreation(id,customer());}
    /** Trusted application use after durable customer consent; no impersonated browser session. */
    @Transactional(propagation=Propagation.MANDATORY)
    public BookingQuoteSnapshot lockForBookingCreation(UUID id,UUID owner) {
        accounts.requireActiveCustomer(owner);repository.lockQuote(id);
        var stored=repository.ownStoredQuote(id,owner).orElseThrow(()->new PricingException(HttpStatus.NOT_FOUND,"QUOTE_NOT_FOUND","Price quote was not found."));
        var quote=stored.quote();
        if(!clock.instant().isBefore(quote.expiresAt()))throw expired();
        var points=quote.route().operationalPoints().orderedPoints();
        var stops=new ArrayList<BookingQuoteSnapshot.Stop>(points.size());
        for(int i=0;i<points.size();i++) {
            var point=points.get(i);
            stops.add(new BookingQuoteSnapshot.Stop(point.latitude(),point.longitude(),stored.labels().get(i)));
        }
        return new BookingQuoteSnapshot(quote.quoteId(),quote.ownerAccountId(),quote.tariff().id(),quote.tariff().serviceType(),quote.tariff().vehicleCategory(),
                quote.currency(),quote.breakdown().netTotal(),quote.breakdown().vatTotal(),quote.breakdown().grossTotal(),
                stops,stored.json(),quote.expiresAt());
    }
    private PriceQuote validate(PriceQuote quote,Expectation expected) {
        if(!clock.instant().isBefore(quote.expiresAt())) throw expired();
        if(expected==null || !quote.route().request().equals(expected.route()) || !quote.tariff().serviceType().equals(expected.serviceType())
                || !quote.tariff().vehicleCategory().equals(expected.vehicleCategory()) || !quote.currency().equals(expected.currency())
                || expected.grossTotal()==null || expected.grossTotal().compareTo(quote.breakdown().grossTotal())!=0) {
            throw new PricingException(HttpStatus.CONFLICT,"QUOTE_MISMATCH","Price quote does not match the requested booking inputs.");
        }
        customer();return quote;
    }
    private UUID customer() {var owner=accounts.requireAuthenticatedAccount();accounts.requireActiveCustomer(owner);return owner;}
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private PricingException tariffUnavailable() {return new PricingException(HttpStatus.CONFLICT,"TARIFF_UNAVAILABLE","No active approved tariff is available for this route and category.");}
    private PricingException expired() {return new PricingException(HttpStatus.CONFLICT,"QUOTE_EXPIRED","Price quote has expired.");}
    private PricingException invalid() {return new PricingException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Quote request is invalid or unsupported.");}
    public record Expectation(RouteRequest route,String serviceType,String vehicleCategory,String currency,BigDecimal grossTotal) { }
}
