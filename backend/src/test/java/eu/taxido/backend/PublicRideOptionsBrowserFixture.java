package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import eu.taxido.backend.pricing.domain.*;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.repository.PricingRepository;
import eu.taxido.backend.pricing.infrastructure.PilotCoverage;
import java.nio.file.Path;
import tools.jackson.databind.ObjectMapper;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Opt-in support for NextAuthBrowserFixture: real Spring/PG prices, deterministic routing only. */
final class PublicRideOptionsBrowserFixture {
    static final AtomicInteger routes=new AtomicInteger(), requests=new AtomicInteger(), credentials=new AtomicInteger(), held=new AtomicInteger(), transactions=new AtomicInteger();
    static final AtomicBoolean delay=new AtomicBoolean();
    static volatile CountDownLatch release=new CountDownLatch(0);
    static Instant nearExpiry;
    static UUID admin;
    static final AtomicBoolean unavailable=new AtomicBoolean();
    static UUID regional;
    static class FixtureClock extends Clock {
        volatile Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        public ZoneId getZone() {return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}
        public Instant instant() {return "yes".equals(System.getenv("TAXIDO_NEXT_AUTOMATIC_RIDE"))?Instant.now():now;}
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class Configuration {
        @Bean @Primary FixtureClock publicFixtureClock() {return new FixtureClock();}
        @Bean @Primary RoutingProvider publicFixtureRouting() {
            var coverage=new PilotCoverage(Path.of("src/test/resources/pricing/public-ride-coverage-fixture.json"),new ObjectMapper());
            return request->{
            routes.incrementAndGet();
            if(TransactionSynchronizationManager.isActualTransactionActive()) {transactions.incrementAndGet();throw new IllegalStateException("Routing inside transaction");}
            if(unavailable.compareAndSet(true,false)) throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Isolated routing failure");
            request.orderedPoints().forEach(coverage::resolve);
            var pickup=coverage.resolve(request.pickup());var dropoff=coverage.resolve(request.dropoff());
            return new RoutingProvider.VerifiedRoute(request,new BigDecimal("10000"),new BigDecimal("600"),pickup.regionCode(),pickup.municipalityCode(),dropoff.municipalityCode(),"isolated_fixture");
        };}
    }
    static void seed(ConfigurableApplicationContext app,JdbcTemplate sql) {
        admin=UUID.randomUUID();var now=app.getBean(FixtureClock.class).instant();
        sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",admin,"pricing-admin@next-auth.example.test",java.sql.Timestamp.from(now),java.sql.Timestamp.from(now));
        sql.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",admin);
        int rate=1;
        for(var category:List.of("ECONOMY","BUSINESS","FIRST_CLASS","XX7")) tariff(app,null,category,BigDecimal.valueOf(rate++),now.plusSeconds(86400));
        tariff(app,"FIXTURE","ECONOMY",new BigDecimal("1.5"),now.plusSeconds(86400));
    }
    private static void tariff(ConfigurableApplicationContext app,String region,String category,BigDecimal rate,Instant until) {
        var now=app.getBean(FixtureClock.class).instant();var repository=app.getBean(PricingRepository.class);
        var tariff=new TariffVersion(UUID.randomUUID(),1,region,"TAXI",category,"EUR",TariffVersion.ALGORITHM,
                BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,rate,rate,new BigDecimal("6"),new BigDecimal("23"),now.minusSeconds(60),until,"DRAFT");
        repository.insertTariff(tariff,admin,now);repository.activate(tariff.id(),admin,now);
        if("FIXTURE".equals(region) && "ECONOMY".equals(category)) regional=tariff.id();
    }
    static void hold() {
        held.incrementAndGet();
        try {if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("Fixture delay timed out");}
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
    }
    static void control(String action,ConfigurableApplicationContext app) {
        switch(action) {
            case "/pricing-near" -> {nearExpiry=app.getBean(FixtureClock.class).instant().plusSeconds(2);tariff(app,"NEAR","ECONOMY",new BigDecimal("1.5"),nearExpiry);}
            case "/pricing-advance" -> app.getBean(FixtureClock.class).now=nearExpiry.plusSeconds(1);
            case "/pricing-delay" -> {release=new CountDownLatch(1);delay.set(true);}
            case "/pricing-release" -> release.countDown();
            case "/pricing-reprice" -> {
                var repository=app.getBean(PricingRepository.class);var now=app.getBean(FixtureClock.class).instant();
                repository.retire(regional,admin,now);
                var replacement=new TariffVersion(UUID.randomUUID(),2,"FIXTURE","TAXI","ECONOMY","EUR",TariffVersion.ALGORITHM,
                        BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,new BigDecimal("2"),new BigDecimal("2"),new BigDecimal("6"),new BigDecimal("23"),now.minusSeconds(60),now.plusSeconds(86400),"DRAFT");
                repository.insertTariff(replacement,admin,now);repository.activate(replacement.id(),admin,now);regional=replacement.id();
            }
            case "/pricing-expire-quotes" -> app.getBean(FixtureClock.class).now=app.getBean(FixtureClock.class).instant().plusSeconds(301);
            case "/pricing-reset-time" -> app.getBean(FixtureClock.class).now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            case "/pricing-unavailable" -> unavailable.set(true);
            case "/pricing-state" -> { }
            default -> throw new IllegalArgumentException("Unknown pricing fixture control");
        }
    }
    static Map<String,Object> state(ConfigurableApplicationContext app,JdbcTemplate sql) {
        var result=new LinkedHashMap<String,Object>();result.put("fixtureTime",app.getBean(FixtureClock.class).instant().toString());
        result.put("routeCalls",routes.get());result.put("publicRequests",requests.get());result.put("credentialRequests",credentials.get());
        result.put("held",held.get());result.put("routingTransactions",transactions.get());result.put("postgresVersion",sql.queryForObject("SHOW server_version",String.class));
        for(String table:List.of("pricing_quote","booking","dispatch_offer","dispatch_capacity_reservation","customer_profile","identity_account"))
            result.put(table,sql.queryForObject("SELECT count(*) FROM taxido."+table,Long.class));
        if(nearExpiry!=null) result.put("nearExpiry",nearExpiry.toString());
        return result;
    }
}
