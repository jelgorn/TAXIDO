package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.repository.PricingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PublicRideOptionsService {
    public enum Category { ECONOMY, BUSINESS, FIRST_CLASS, XX7 }
    public record Option(Category category,BigDecimal grossTotal,String currency,PublicAvailability.State availability) { }
    public record Metrics(BigDecimal distanceMeters,BigDecimal durationSeconds,String provider,String encodedPolyline) { }
    public record Result(Instant calculatedAt,Instant expiresAt,Metrics route,List<Option> categories,boolean acceptanceGuaranteed) { }
    private final PricingRepository repository;
    private final RoutingProvider routing;
    private final PublicAvailability availability;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final Duration ttl;
    private final PriceCalculator calculator=new PriceCalculator();
    public PublicRideOptionsService(PricingRepository repository,RoutingProvider routing,PublicAvailability availability,
            Clock clock,PlatformTransactionManager manager,@Value("${taxido.pricing.public.ttl:PT90S}") Duration ttl) {
        if(ttl==null || ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofSeconds(120))>0 || ttl.toNanosPart()%1000!=0)
            throw new IllegalArgumentException("Public estimate TTL must be positive, at most 120 seconds and use microsecond precision");
        this.ttl=ttl;
        this.repository=repository;this.routing=routing;this.availability=availability;this.clock=clock;
        transactions=new TransactionTemplate(manager);transactions.setTimeout(2);
        transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }
    @Transactional(propagation=Propagation.NEVER)
    public Result estimate(RouteRequest request) {
        RoutingProvider.VerifiedRoute route;
        try {route=routing.publicRoute(request);}
        catch(PricingException expected) {throw expected;}
        catch(RuntimeException failure) {throw unavailable();}
        if(route==null || !route.validFor(request)) throw unavailable();
        var priced=transactions.execute(status->{
            repository.boundPublicReads();
            var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
            var expires=now.plus(ttl);var options=new ArrayList<Option>();
            var tariffs=repository.activeTariffs(route.pickupRegionCode(),now);
            for(var category:Category.values()) {
                var tariff=tariffs.stream().filter(t->t.vehicleCategory().equals(category.name())).findFirst();
                BigDecimal gross=null;
                if(tariff.isPresent()) {
                    var t=tariff.orElseThrow();
                    try {gross=calculator.calculate(t,route.distanceMeters(),route.outsideMunicipality()).grossTotal();}
                    catch(IllegalArgumentException unsupported) {gross=null;}
                    if(gross!=null && gross.signum()<=0) gross=null;
                    if(t.validUntil().isBefore(expires)) expires=t.validUntil();
                }
                options.add(new Option(category,gross,gross==null?null:"EUR",PublicAvailability.State.UNPRICED));
            }
            return new Result(now,expires,new Metrics(route.distanceMeters(),route.durationSeconds(),route.provider(),route.encodedPolyline()),List.copyOf(options),false);
        });
        var options=new ArrayList<Option>();
        for(var option:priced.categories()) {
            var state=PublicAvailability.State.UNPRICED;
            if(option.grossTotal()!=null) {
                try {state=availability.inspect(request.pickup().latitude(),request.pickup().longitude(),option.category().name());}
                catch(RuntimeException failure) {state=PublicAvailability.State.AVAILABILITY_UNKNOWN;}
            }
            options.add(new Option(option.category(),option.grossTotal(),option.currency(),state));
        }
        if(!clock.instant().isBefore(priced.expiresAt())) throw unavailable();
        return new Result(priced.calculatedAt(),priced.expiresAt(),priced.route(),List.copyOf(options),false);
    }
    private PricingException unavailable() {return new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ESTIMATE_UNAVAILABLE","A verified estimate is unavailable.");}
}
