package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.dispatch.application.*;

/**
 * Dispatch backlog benchmark: two scheduler JVMs drain a queue of waiting bookings; reports claim latency, lock waits,
 * deadlocks and duplicate offers. The 100 and 1000 sizes have no online driver on purpose (queue work only).
 * Not a production entry point or an SLA assertion.
 */
public final class AutomaticDispatchLoadBenchmark {
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_AD03_BENCHMARK"))) throw new IllegalStateException("Isolated benchmark opt-in required");
        var results=new ArrayList<Map<String,Object>>();
        for(int size:List.of(10,100,1000)) try(var f=new Ad03TestEnvironment(false,
                "--taxido.dispatch.automatic.max-booking-attempts=2")) {
            var drivers=new ArrayList<>(List.of(f.a,f.b));
            if(size==10) for(int i=2;i<size;i++) drivers.add(f.driver("LOAD"+i));
            else for(var driver:drivers) driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
            var ids=new ArrayList<UUID>();for(int i=0;i<size;i++) {
                if(i>0 && i%500==0) Thread.sleep(60_000); // Respect the existing 600/minute localhost Pricing guard.
                ids.add(f.booking());
            }
            var coordination=f.env.app.getBean(AutomaticDispatchCoordination.class);var claimMillis=new ArrayList<Double>();
            for(UUID id:ids) {long start=System.nanoTime();var claim=coordination.claim(id).orElseThrow();claimMillis.add((System.nanoTime()-start)/1e6);coordination.finish(claim,"BENCHMARK_READY");}
            long start=System.nanoTime();var sampler=Executors.newSingleThreadScheduledExecutor();var waits=new java.util.concurrent.atomic.AtomicInteger();
            var samples=new java.util.concurrent.atomic.AtomicInteger();var maxActive=new java.util.concurrent.atomic.AtomicInteger();
            sampler.scheduleWithFixedDelay(()->{try {
                var n=f.env.sql.queryForMap("SELECT count(*) FILTER (WHERE wait_event_type='Lock') AS locks,count(*) FILTER (WHERE state='active') AS active FROM pg_stat_activity WHERE datname=current_database()");
                samples.incrementAndGet();waits.addAndGet(((Number)n.get("locks")).intValue());maxActive.accumulateAndGet(((Number)n.get("active")).intValue(),Math::max);
            } catch(RuntimeException ignored) { /* Shutdown can race a final diagnostic sample. */ }},0,100,TimeUnit.MILLISECONDS);
            // Both schedulers must be ready before either can claim a booking; SKIP LOCKED avoids blocking their startup.
            try(var barrier=f.env.sql.getDataSource().getConnection()) {
                barrier.setAutoCommit(false);try(var statement=barrier.createStatement()) {statement.executeQuery("SELECT id FROM taxido.booking FOR UPDATE").close();}
                try(var one=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true");var two=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true")) {
                if(size==10) for(var driver:drivers) f.gps(driver,48.13,17.13);
                barrier.commit();long nextGps=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
                while(System.nanoTime()<end) {
                    if(size==10 && System.nanoTime()>=nextGps) {
                        for(var driver:drivers) f.gps(driver,48.13,17.13);
                        nextGps=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                    }
                    int done=f.env.sql.queryForObject(size==10?"SELECT count(*) FROM taxido.automatic_dispatch_state WHERE active_offer_id IS NOT NULL":"SELECT count(*) FROM taxido.automatic_dispatch_state WHERE evaluations>=2",Integer.class);
                    if(done==size) break;Thread.sleep(200);
                }
                var result=new LinkedHashMap<String,Object>();result.put("bookings",size);result.put("schedulerJvms",2);result.put("approvedDrivers",drivers.size());result.put("driversOnline",size==10);
                result.put("elapsedMsIncludingTwoJvmStartup",(System.nanoTime()-start)/1e6);Collections.sort(claimMillis);
                result.put("claimMsP50",claimMillis.get(size/2));result.put("claimMsP95",claimMillis.get((int)(size*.95)-1));
                result.put("observedLockWaitSamples",waits.get());result.put("dbActivitySamples",samples.get());result.put("maxActiveDbSessions",maxActive.get());
                result.put("schedulerCpuMsIncludingStartup",one.process.info().totalCpuDuration().orElseThrow().plus(two.process.info().totalCpuDuration().orElseThrow()).toMillis());
                result.put("deadlocks",f.env.sql.queryForObject("SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()",Long.class));
                result.put("stats",f.env.sql.queryForMap("SELECT count(*) AS enrolled,count(*) FILTER(WHERE evaluations>0) AS evaluated,min(evaluations) AS min_evaluations,max(evaluations) AS max_evaluations,sum(eta_requests) AS eta_requests,sum(eta_elements) AS eta_elements,count(*) FILTER(WHERE mode='AUTO') AS automatic_backlog FROM taxido.automatic_dispatch_state"));
                result.put("bookingsStillSearching",f.env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE status='SEARCHING'",Integer.class));
                result.put("offers",f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer",Integer.class));
                result.put("duplicateActiveSystemOffers",f.env.sql.queryForObject("SELECT count(*) FROM (SELECT booking_id FROM taxido.dispatch_offer WHERE status='OFFERED' GROUP BY booking_id HAVING count(*)>1) d",Integer.class));
                result.put("firstOfferWaitMs",f.env.sql.queryForMap("SELECT count(*) AS observations,avg(extract(epoch FROM(o.created_at-b.created_at))*1000) AS mean,percentile_cont(.95) WITHIN GROUP(ORDER BY extract(epoch FROM(o.created_at-b.created_at))*1000) AS p95 FROM taxido.dispatch_offer o JOIN taxido.booking b ON b.id=o.booking_id"));
                var providerResults=new TreeMap<String,Double>();
                for(var peer:List.of(one,two)) for(var item:peer.invoke(Map.of("operation","METRICS")).get("results")) providerResults.merge(item.get("outcome").asString(),item.get("count").asDouble(),Double::sum);
                result.put("providerResults",providerResults);result.put("matrixHttpAttempts",f.matrix.calls.get());
                result.put("providerFailureResults",providerResults.entrySet().stream().filter(e->List.of("PROVIDER_FAILURE","TIMEOUT","TRANSPORT_FAILURE").contains(e.getKey())).mapToDouble(Map.Entry::getValue).sum());
                result.put("networkProvider","localhost contract stub only");
                if(size==100) {
                    // Exactly 1,000 logical rows for the due ordering shape; not 1,000 business bookings.
                    String query="EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) SELECT b.id FROM taxido.booking b CROSS JOIN generate_series(1,10) n LEFT JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id WHERE b.status='SEARCHING' ORDER BY coalesce(s.next_attempt_at,b.created_at),b.search_deadline NULLS LAST,b.created_at,b.id LIMIT 100";
                    result.put("synthetic1000RowOrderingPlan",f.env.mapper.readTree(f.env.sql.queryForObject(query,String.class)));
                    result.put("synthetic1000Limitations","100 persisted bookings x 10 logical repetitions; query/ordering only, no claim/ETA/offer throughput or mobile SLA claim");
                }
                if(!((Number)((Map<?,?>)result.get("stats")).get("evaluated")).equals((long)size)) throw new AssertionError("Benchmark did not evaluate every booking");
                if(size==10 && !result.get("offers").equals(10)) throw new AssertionError("Offer workload incomplete");
                results.add(result);
                }
            } finally {sampler.shutdownNow();}
        }
        Files.writeString(Path.of(System.getenv().getOrDefault("TAXIDO_BENCHMARK_OUTPUT","target"),"ad03-benchmark.json"),new tools.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(results));
        System.out.println("AD03_BENCHMARK_COMPLETE");
    }
}
