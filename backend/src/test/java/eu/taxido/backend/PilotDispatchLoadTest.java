package eu.taxido.backend;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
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
        int reserve=Integer.getInteger("taxido.pilot.load.gps-reserve",-1);
        assertThat(population).isBetween(8,200);
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try(var fixture=new Ad03TestEnvironment(true,"--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--taxido.realtime.delivery.reconnect-millis=100",
                "--spring.datasource.hikari.maximum-pool-size=16","--taxido.google.calls-per-minute=600",
                "--taxido.pricing.google-routes.requests-per-minute=600",
                "--taxido.dispatch.automatic.gps-freshness-reserve-seconds="+reserve,
                "--taxido.pricing.quote-ttl=PT10M")) {
            var env=fixture.env;
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var drivers=new ArrayList<>(List.of(fixture.a,fixture.b));
            var customers=new ArrayList<FullRideTestEnvironment.Client>();
            String passwordHash=env.app.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(env.password);
            for(int i=0;i<population;i++) {
                env.sql.update("DELETE FROM taxido.identity_rate_limit");
                if(i>=2) {
                    var driver=env.client();
                    String email="pilot-driver-"+i+"-"+env.suffix+"@example.test";
                    UUID account=seedActiveAccount(env,email,passwordHash);
                    driver.login(email);
                    drivers.add(fixture.driver(Integer.toString(36+i,36),driver,email,account));
                }
                var customer=env.client();
                String email="pilot-load-"+i+"-"+env.suffix+"@example.test";
                seedActiveAccount(env,email,passwordHash);
                customer.login(email);
                customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Rider",
                        "phoneNumber","+421900000000"),201);
                customers.add(customer);
            }
            var quoteIds=new ArrayList<String>();
            for(var customer:customers) quoteIds.add(customer.call("POST","/quotes",ROUTE,201).path("quoteId").asString());

            var streams=new ArrayList<Stream>();
            try(var background=Executors.newScheduledThreadPool(3);var requests=Executors.newFixedThreadPool(8)) {
                for(var customer:customers) {
                    var credentials=cookie(customer);
                    streams.add(stream(env,CUSTOMER,credentials,snapshot(env,CUSTOMER,credentials).path("watermark").asString()));
                }
                var meters=env.app.getBean(MeterRegistry.class);
                assertThat(meters.get("taxido.realtime.connections").gauge().value()).isEqualTo(population);
                var gpsUpdates=new AtomicInteger();
                var gpsErrors=new AtomicInteger();
                var reads=new AtomicInteger();
                var attempts=new AtomicInteger();
                var accepted=new AtomicInteger();
                var gpsDenied=new AtomicInteger();
                var lockWaits=new AtomicInteger();
                var maxPoolActive=new AtomicInteger();
                var deliveryAges=new java.util.concurrent.ConcurrentLinkedQueue<Long>();
                var acceptAges=new java.util.concurrent.ConcurrentLinkedQueue<Long>();
                var observedOffers=ConcurrentHashMap.<UUID>newKeySet();
                var knownDrivers=new java.util.HashMap<UUID,Ad03TestEnvironment.Driver>();
                for(var driver:drivers) knownDrivers.put(driver.id(),driver);
                var pool=env.app.getBean(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
                var sampling=background.scheduleWithFixedDelay(()->{
                    lockWaits.addAndGet(env.sql.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock'",Integer.class));
                    maxPoolActive.accumulateAndGet(pool.getActiveConnections(),Math::max);
                },0,100,TimeUnit.MILLISECONDS);
                long loadStart=System.nanoTime();
                var cpuStart=ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO);
                var pulse=new AtomicInteger();
                var refresh=background.scheduleWithFixedDelay(()->{
                    int round=pulse.getAndIncrement();
                    try(var gps=Executors.newVirtualThreadPerTaskExecutor()) {
                        for(int i=0;i<population;i++) {
                            int index=i;
                            gps.submit(()->{
                                try {
                                    var driver=drivers.get(index);
                                    if(index%10!=0 || round==0) {
                                        var observed=Instant.now().minusSeconds(switch(index%10) {
                                            case 0 -> 26;
                                            case 1,2 -> 16;
                                            case 3,4 -> 10;
                                            default -> 0;
                                        });
                                        double movement=index%2==0?0:round*.000005;
                                        driver.client().call("PUT","/drivers/me/location",Map.of("latitude",48.124+index*.00001+movement,
                                                "longitude",17.124,"accuracyMeters",10,"observedAt",observed),200);
                                        gpsUpdates.incrementAndGet();
                                        driver.client().call("GET","/drivers/me/readiness",null,200);
                                        reads.incrementAndGet();
                                    }
                                } catch(Exception | AssertionError failure) {gpsErrors.incrementAndGet();}
                            });
                        }
                    }
                },3,5,TimeUnit.SECONDS);
                await().atMost(Duration.ofSeconds(30)).until(()->gpsUpdates.get()+gpsErrors.get()>=population);
                var responses=background.scheduleWithFixedDelay(()->{
                    try {
                        for(var row:env.sql.queryForList("""
                                SELECT o.id,o.driver_id,l.observed_at,clock_timestamp() AS measured_at
                                FROM taxido.dispatch_offer o JOIN taxido.driver_current_location l ON l.driver_id=o.driver_id
                                WHERE o.status='OFFERED' AND o.created_at<=clock_timestamp()-interval '10 seconds'
                                AND o.expires_at>clock_timestamp() ORDER BY o.created_at
                                """)) {
                            UUID id=(UUID)row.get("id");
                            if(!observedOffers.add(id)) continue;
                            var driver=knownDrivers.get((UUID)row.get("driver_id"));
                            String path="/drivers/me/offers/"+id;
                            driver.client().call("GET",path,null,200);
                            reads.incrementAndGet();
                            long age=Duration.between(((java.sql.Timestamp)row.get("observed_at")).toInstant(),
                                    ((java.sql.Timestamp)row.get("measured_at")).toInstant()).toNanos();
                            deliveryAges.add(age);
                            attempts.incrementAndGet();
                            long began=System.nanoTime();
                            var response=driver.client().send("POST",path+"/accept",null,null,false);
                            acceptAges.add(age+System.nanoTime()-began);
                            if(response.statusCode()==200) accepted.incrementAndGet();
                            else if(response.statusCode()==409 && "CANDIDATE_NOT_ELIGIBLE".equals(env.mapper.readTree(response.body()).path("code").asString()))
                                gpsDenied.incrementAndGet();
                        }
                    } catch(Exception failure) {throw new IllegalStateException("Pilot driver response workload failed",failure);}
                },0,200,TimeUnit.MILLISECONDS);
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
                await().atMost(Duration.ofSeconds(45)).until(()->System.nanoTime()-loadStart>=TimeUnit.SECONDS.toNanos(35) || responses.isDone());
                if(responses.isDone()) responses.get();
                responses.cancel(false);
                refresh.cancel(false);
                sampling.cancel(false);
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
                var offerWaits=env.sql.queryForList("""
                        SELECT (extract(epoch FROM(min(o.created_at)-b.created_at))*1000000000)::bigint
                        FROM taxido.dispatch_offer o JOIN taxido.booking b ON b.id=o.booking_id GROUP BY b.id
                        """,Long.class).stream().sorted().toList();
                double seconds=(System.nanoTime()-loadStart)/1e9;
                var eta=meters.find("taxido.dispatch.eta").timer();
                var issue=meters.find("taxido.dispatch.offer.transaction").timer();
                var gpsAtDiscovery=meters.find("taxido.dispatch.gps.age").tag("stage","discovery").timer();
                var gpsAtIssue=meters.find("taxido.dispatch.gps.age").tag("stage","issue").timer();
                var remaining=meters.find("taxido.dispatch.gps.remaining_at_issue").timer();
                System.out.printf(java.util.Locale.ROOT,
                        "GPS_PILOT reserve=%d seconds=%.2f gpsPutPerSec=%.2f restGetPerSec=%.2f sse=%d reconnects=%.0f "
                        +"attempts=%d accepted=%d candidateDenied=%d lockWaitSamples=%d poolPeakActive=%d "
                        +"processCpuMs=%d heapUsedMiB=%d firstOfferCount=%d firstOfferP50Ms=%.2f firstOfferP95Ms=%.2f firstOfferP99Ms=%.2f "
                        +"candidateMean=%.2f discoveryGpsMeanMs=%.2f issueGpsMeanMs=%.2f issueGpsRemainingMeanMs=%.2f "
                        +"pollGpsAgeP50Ms=%.2f acceptGpsAgeEstimateP50Ms=%.2f etaMeanMs=%.2f issueTxMeanMs=%.2f%n",
                        reserve,seconds,gpsUpdates.get()/seconds,reads.get()/seconds,population,
                        meters.find("taxido.realtime.reconnect").counters().stream().mapToDouble(io.micrometer.core.instrument.Counter::count).sum(),
                        attempts.get(),accepted.get(),gpsDenied.get(),lockWaits.get(),maxPoolActive.get(),
                        ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO).minus(cpuStart).toMillis(),
                        java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()/1048576,
                        offerWaits.size(),percentile(offerWaits,.50),percentile(offerWaits,.95),percentile(offerWaits,.99),
                        meters.get("taxido.dispatch.discovery.candidates").summary().mean(),meanMs(gpsAtDiscovery),meanMs(gpsAtIssue),meanMs(remaining),
                        percentile(deliveryAges.stream().sorted().toList(),.50),percentile(acceptAges.stream().sorted().toList(),.50),
                        meanMs(eta),meanMs(issue));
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

    private static UUID seedActiveAccount(FullRideTestEnvironment env,String email,String passwordHash) {
        UUID account=UUID.randomUUID();
        // Email verification is outside the workload. Login and all business setup use the real endpoints.
        env.sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",account,email);
        env.sql.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",account,passwordHash);
        env.sql.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",account);
        return account;
    }

    private static double percentile(List<Long> nanos,double percentile) {
        return nanos.isEmpty()?Double.NaN:nanos.get((int)Math.ceil(nanos.size()*percentile)-1)/1_000_000.0;
    }
    private static double meanMs(io.micrometer.core.instrument.Timer timer) {
        return timer==null?Double.NaN:timer.mean(TimeUnit.MILLISECONDS);
    }
    private record BookingSample(UUID booking,long nanos) { }
}
