package eu.taxido.backend;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import eu.taxido.backend.RealtimeDeliveryIntegrationTest.Stream;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static eu.taxido.backend.RealtimeDeliveryIntegrationTest.cookie;
import static eu.taxido.backend.RealtimeDeliveryIntegrationTest.snapshot;
import static eu.taxido.backend.RealtimeDeliveryIntegrationTest.stream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Explicit workload with real booking, GPS, dispatch and SSE against isolated provider fixtures. */
@EnabledIfSystemProperty(named="taxido.pilot.load",matches="true")
class PilotDispatchLoadTest {
    private static final String CUSTOMER="/realtime/customer";
    private static final Map<String,Object> ROUTE=Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
            "pickup",Map.of("latitude",48.123456,"longitude",17.123456),
            "dropoff",Map.of("latitude",48.4,"longitude",17.4));

    @Test void concurrentBookingsWithOnlineDrivers() throws Exception {
        int population=Integer.getInteger("taxido.pilot.load.population",200);
        assertThat(population).isBetween(8,200);
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try(var fixture=new Ad03TestEnvironment(true,"--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--taxido.realtime.delivery.reconnect-millis=100",
                "--spring.datasource.hikari.maximum-pool-size=16","--taxido.google.calls-per-minute=600",
                "--taxido.pricing.google-routes.requests-per-minute=600",
                "--taxido.pricing.quote-ttl=PT10M")) {
            var env=fixture.env;
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var drivers=new ArrayList<>(List.of(fixture.a,fixture.b));
            var customers=new ArrayList<FullRideTestEnvironment.Client>();
            for(int i=0;i<population;i++) {
                env.sql.update("DELETE FROM taxido.identity_rate_limit");
                if(i>=2) drivers.add(fixture.driver(Integer.toString(36+i,36)));
                var customer=env.client();
                customer.register("pilot-load-"+i+"-"+env.suffix+"@example.test");
                customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Rider",
                        "phoneNumber","+421900000000"),201);
                customers.add(customer);
            }
            var quoteIds=new ArrayList<String>();
            for(var customer:customers) quoteIds.add(customer.call("POST","/quotes",ROUTE,201).path("quoteId").asString());

            var streams=new ArrayList<Stream>();
            try(var background=Executors.newSingleThreadScheduledExecutor();var requests=Executors.newFixedThreadPool(8)) {
                for(var customer:customers) {
                    var credentials=cookie(customer);
                    streams.add(stream(env,CUSTOMER,credentials,snapshot(env,CUSTOMER,credentials).path("watermark").asString()));
                }
                var meters=env.app.getBean(MeterRegistry.class);
                assertThat(meters.get("taxido.realtime.connections").gauge().value()).isEqualTo(population);
                var gpsUpdates=new AtomicInteger();
                var gpsErrors=new AtomicInteger();
                var refresh=background.scheduleWithFixedDelay(()->{
                    try(var gps=Executors.newVirtualThreadPerTaskExecutor()) {
                        for(int i=0;i<population;i++) {
                            int index=i;
                            gps.submit(()->{
                                try {
                                    fixture.gps(drivers.get(index),48.124+index*.00001,17.124);
                                    gpsUpdates.incrementAndGet();
                                } catch(Exception | AssertionError failure) {gpsErrors.incrementAndGet();}
                            });
                        }
                    }
                },3,5,TimeUnit.SECONDS);
                await().atMost(Duration.ofSeconds(30)).until(()->gpsUpdates.get()+gpsErrors.get()>=population);
                var start=new CountDownLatch(1);
                var active=new AtomicInteger();
                var peak=new AtomicInteger();
                var pending=new ArrayList<Future<BookingSample>>();
                for(int i=0;i<population;i++) {
                    int index=i;
                    pending.add(requests.submit(()->{
                        start.await();
                        peak.accumulateAndGet(active.incrementAndGet(),Math::max);
                        long began=System.nanoTime();
                        try {
                            var receipt=customers.get(index).cardBooking(quoteIds.get(index),UUID.randomUUID().toString());
                            return new BookingSample(UUID.fromString(receipt.path("bookingId").asString()),System.nanoTime()-began);
                        } finally {active.decrementAndGet();}
                    }));
                }
                start.countDown();
                var samples=new ArrayList<BookingSample>();
                for(var task:pending) samples.add(task.get(60,TimeUnit.SECONDS));
                await().atMost(Duration.ofSeconds(30)).until(()->fixture.matrix.calls.get()>0);
                for(int i=0;i<population;i++)
                    assertThat(streams.get(i).event("booking.changed").path("aggregateId").asString())
                            .isEqualTo(samples.get(i).booking().toString());
                refresh.cancel(false);
                var latencies=samples.stream().map(BookingSample::nanos).sorted().toList();
                var batches=List.copyOf(fixture.matrix.requests);
                var offers=env.sql.queryForMap("""
                        SELECT count(*) AS created,count(*) FILTER (WHERE status='OFFERED') AS active
                        FROM taxido.dispatch_offer WHERE automatic
                        """);
                long duplicateOffers=env.sql.queryForObject("""
                        SELECT count(*) FROM (SELECT booking_id FROM taxido.dispatch_offer WHERE status='OFFERED'
                        GROUP BY booking_id HAVING count(*)>1) duplicate_booking
                        """,Long.class);
                long deadlocks=env.sql.queryForObject("SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()",Long.class);
                var discovery=meters.get("taxido.dispatch.discovery").timer();
                System.out.printf(java.util.Locale.ROOT,
                        "PILOT_LOAD customers=%d drivers=%d bookingConcurrency=%d sseDelivered=%d gps=%d gpsErrors=%d "
                        +"routes=%d spatialQueries=%d spatialMeanMs=%.2f matrixRequests=%d matrixElements=%d maxOrigins=%d "
                        +"offers=%s duplicateOffers=%d deadlocks=%d bookingP50Ms=%.2f bookingP95Ms=%.2f bookingP99Ms=%.2f%n",
                        population,population,peak.get(),samples.size(),gpsUpdates.get(),gpsErrors.get(),env.routing.calls.get(),
                        discovery.count(),discovery.mean(TimeUnit.MILLISECONDS),batches.size(),
                        batches.stream().mapToInt(b->b.path("origins").size()).sum(),
                        batches.stream().mapToInt(b->b.path("origins").size()).max().orElse(0),
                        offers,duplicateOffers,deadlocks,percentile(latencies,.50),percentile(latencies,.95),percentile(latencies,.99));
                assertThat(peak.get()).isGreaterThan(1);
                assertThat(gpsErrors.get()).isZero();
                assertThat(batches).isNotEmpty().allSatisfy(batch->{
                    assertThat(batch.path("origins").size()).isBetween(1,5);
                    assertThat(batch.path("destinations").size()).isOne();
                });
                assertThat(duplicateOffers).isZero();
                assertThat(deadlocks).isZero();
                assertThat(samples).extracting(BookingSample::booking).doesNotHaveDuplicates();
            } finally {
                for(var connection:streams) connection.close();
            }
        }
    }

    private static double percentile(List<Long> nanos,double percentile) {
        return nanos.get((int)Math.ceil(nanos.size()*percentile)-1)/1_000_000.0;
    }
    private record BookingSample(UUID booking,long nanos) { }
}
