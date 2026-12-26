package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Statistics;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/**
 * Spatial discovery benchmark: PostGIS reads and GPS upserts only. All locations, identities and zones are synthetic.
 * Surefire never picks it up by name; run it with -Dtest=GeographicDatabaseBenchmark and TAXIDO_GEO_BENCHMARK=yes.
 * Populations are rows of current driver locations, not bookings. The defaults are the SMALL to HEADROOM online-driver
 * scenarios; larger ones (20000 and more, to see the plan switch to the spatial index) need -Dtaxido.geo.benchmark.populations.
 */
@EnabledIfEnvironmentVariable(named="TAXIDO_GEO_BENCHMARK",matches="yes")
class GeographicDatabaseBenchmark {
    static final int SAMPLES=60;
    static final Instant NOW=SpatialGeographyIntegrationTest.NOW;
    static final double[][] PICKUPS={{48.1486,17.1077},{48.7164,21.2611},{49.2232,18.7394},{48.4,19.5},{48.149,17.108}};
    static final ObjectMapper JSON=new ObjectMapper();
    JdbcTemplate owner,runtime,bootstrap;
    @BeforeAll static void start() throws Exception {
        SpatialGeographyIntegrationTest.POSTGRES.start();
        SpatialGeographyIntegrationTest.migrate();
    }
    @AfterAll static void stop() {
        SpatialGeographyIntegrationTest.closePool();
        SpatialGeographyIntegrationTest.POSTGRES.stop();
    }
    @Test void compareDiscoveryAndAcceptedGpsWrites() throws Exception {
        owner=SpatialGeographyIntegrationTest.owner;runtime=SpatialGeographyIntegrationTest.runtime;
        var database=SpatialGeographyIntegrationTest.POSTGRES;
        bootstrap=new JdbcTemplate(new DriverManagerDataSource(database.getJdbcUrl(),"bootstrap",database.getPassword()));
        bootstrap.execute("CREATE EXTENSION pgstattuple WITH SCHEMA public");
        var results=new ArrayList<Map<String,Object>>();
        var populations=Arrays.stream(System.getProperty("taxido.geo.benchmark.populations","250,500,1000,2000").split(","))
                .map(String::trim).map(Integer::parseInt).toList();
        for(int population:populations) {
            owner.execute("TRUNCATE taxido.identity_account CASCADE");owner.execute("TRUNCATE taxido.vehicle CASCADE");
            SpatialGeographyIntegrationTest.seed(population);
            owner.update("""
                    UPDATE taxido.driver_current_location SET
                    latitude=CASE mod(('x'||right(driver_id::text,6))::bit(24)::int,5)
                        WHEN 0 THEN 48.1486 WHEN 1 THEN 48.7164 WHEN 2 THEN 49.2232 WHEN 3 THEN 48.4 ELSE 48.149 END
                        +CASE WHEN mod(('x'||right(driver_id::text,6))::bit(24)::int,5)=4 THEN 0.005 ELSE 0.35 END
                        *sin(('x'||right(driver_id::text,6))::bit(24)::int*1.7),
                    longitude=CASE mod(('x'||right(driver_id::text,6))::bit(24)::int,5)
                        WHEN 0 THEN 17.1077 WHEN 1 THEN 21.2611 WHEN 2 THEN 18.7394 WHEN 3 THEN 19.5 ELSE 17.108 END
                        +CASE WHEN mod(('x'||right(driver_id::text,6))::bit(24)::int,5)=4 THEN 0.005 ELSE 0.55 END
                        *cos(('x'||right(driver_id::text,6))::bit(24)::int*2.1),
                    observed_at=observed_at+interval '1 microsecond'
                    """);
            owner.execute("VACUUM ANALYZE taxido.driver_current_location");owner.execute("ANALYZE");
            var entry=new LinkedHashMap<String,Object>();
            entry.put("drivers",population);entry.put("samplesPerStrategy",SAMPLES);
            entry.put("postgresVersion",owner.queryForObject("SHOW server_version",String.class));
            entry.put("postgisVersion",owner.queryForObject("SELECT taxido_geo.postgis_lib_version()",String.class));
            var discovery=new LinkedHashMap<String,Object>();
            entry.put("discovery",discovery);results.add(entry);
            var before=stats();
            entry.put("containerCpuCount",before.getCpuStats().getOnlineCpus());
            entry.put("containerMemoryLimitBytes",before.getMemoryStats().getLimit());
            entry.put("javaVersion",System.getProperty("java.version"));
            discovery.put("POSTGIS",measureReads());
            var after=stats();
            entry.put("discoveryContainerCpuMs",(after.getCpuStats().getCpuUsage().getTotalUsage()-before.getCpuStats().getCpuUsage().getTotalUsage())/1e6);
            entry.put("containerMemoryBytes",after.getMemoryStats().getUsage());
            if(population>=20000) assertThat(plan().toString()).contains("driver_current_location_geo_idx");
            if(population==Collections.max(populations)) {
                entry.put("writes",measureWrites(population));
                entry.put("sameDriverContention",measureContention());
            }
            Files.writeString(Path.of("target/postgis-only-benchmark.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(results));
            System.out.println("Geographic benchmark completed population "+population);
        }
    }
    Map<String,Object> measureReads() {
        for(int i=0;i<5;i++) query(PICKUPS[i],5000,false);
        var elapsed=new ArrayList<Double>();
        int rows=0;
        for(int i=0;i<SAMPLES;i++) {
            double[] pickup=PICKUPS[i%PICKUPS.length];int radius=List.of(5000,10000,20000).get(i%3);
            long start=System.nanoTime();
            var found=query(pickup,radius,false);elapsed.add((System.nanoTime()-start)/1e6);rows+=found.size();
            if(i<15) assertThat(found).isEqualTo(oracle(pickup,radius));
        }
        var result=new LinkedHashMap<String,Object>(percentiles(elapsed));
        result.put("returnedRows",rows);result.put("plan",plan());
        return result;
    }
    JsonNode plan() {
        return JSON.readTree(query(PICKUPS[0],5000,true).getFirst().toString()).get(0);
    }
    List<?> query(double[] point,int radius,boolean explain) {
        double lat=point[0],lng=point[1];
        var args=List.of(lng,lat,Timestamp.from(NOW.minusSeconds(10)),Timestamp.from(NOW.minusSeconds(10)),
                Timestamp.from(NOW.plusSeconds(20)),Timestamp.from(NOW.plusSeconds(22)),100,radius+100,"ECONOMY",new UUID(0,0),radius,20);
        String sql=(explain?"EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) ":"")+DispatchDiscoveryRepository.geographicSql(0,false);
        return runtime.query(connection->{var statement=connection.prepareStatement(sql);statement.setQueryTimeout(30);
            for(int i=0;i<args.size();i++) statement.setObject(i+1,args.get(i));return statement;
        },(rs,row)->explain?rs.getString(1):rs.getObject("driver_id",UUID.class));
    }
    List<?> oracle(double[] point,int radius) {
        return runtime.query("SELECT driver_id FROM taxido.driver_current_location WHERE taxido_geo.ST_Distance(geo_point,taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?,?),4326)::taxido_geo.geography,false)<=?+accuracy_meters ORDER BY geo_point OPERATOR(taxido_geo.<->) taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?,?),4326)::taxido_geo.geography,driver_id LIMIT 20",
                (rs,row)->rs.getObject(1,UUID.class),point[1],point[0],radius,point[1],point[0]);
    }
    List<Map<String,Object>> measureWrites(int population) throws Exception {
        var results=new ArrayList<Map<String,Object>>();
        var originals=owner.query("SELECT driver_id,latitude,longitude FROM taxido.driver_current_location ORDER BY driver_id LIMIT 1000",
                (rs,row)->new Object[]{rs.getObject("driver_id",UUID.class),rs.getDouble("latitude"),rs.getDouble("longitude")});
        int epoch=0;
        for(String indexes:List.of("NONE","GIST")) {
            owner.execute("DROP INDEX IF EXISTS taxido.driver_current_location_geo_idx");
            if(indexes.equals("GIST")) owner.execute("CREATE INDEX driver_current_location_geo_idx ON taxido.driver_current_location USING gist(geo_point)");
            Instant reset=NOW.plusSeconds(++epoch);
            var restored=originals.stream().map(row->new Object[]{row[1],row[2],Timestamp.from(reset),Timestamp.from(reset),row[0]}).toList();
            owner.batchUpdate("UPDATE taxido.driver_current_location SET latitude=?,longitude=?,observed_at=?,received_at=? WHERE driver_id=?",restored);
            owner.execute("VACUUM ANALYZE taxido.driver_current_location");
            var samples=Collections.synchronizedList(new ArrayList<Double>());
            var readLatency=Collections.synchronizedList(new ArrayList<Double>());
            var repository=new DriverLocationRepository(runtime);
            var go=new CountDownLatch(1);
            String lsn=bootstrap.queryForObject("SELECT pg_current_wal_insert_lsn()::text",String.class);
            var cpu=stats();long start=System.nanoTime();
            Instant observed=NOW.plusSeconds(++epoch);
            var writesFinished=new java.util.concurrent.atomic.AtomicLong();
            try(var workers=Executors.newFixedThreadPool(5)) {
                var tasks=new ArrayList<Future<?>>();
                for(int thread=0;thread<4;thread++) {
                    int worker=thread;
                    tasks.add(workers.submit(()->{
                        try {go.await();} catch(InterruptedException failure) {Thread.currentThread().interrupt();throw new IllegalStateException(failure);}
                        for(int i=0;i<250;i++) {
                            int id=1+(worker*250+i)%population;
                            var time=observed.plusNanos((i+1)*1000L);
                            long begin=System.nanoTime();
                            var sample=new DriverLocationRepository.Sample(GeographicDriverDiscoveryIntegrationTest.id(id),
                                    48.1486+(i%20)*0.00001,17.1077+(i%15)*0.00001,10,time,time);
                            assertThat(repository.upsert(sample)).isTrue();
                            samples.add((System.nanoTime()-begin)/1e6);
                        }
                        writesFinished.accumulateAndGet(System.nanoTime(),Math::max);
                    }));
                }
                tasks.add(workers.submit(()->{
                    try {go.await();} catch(InterruptedException failure) {Thread.currentThread().interrupt();throw new IllegalStateException(failure);}
                    for(int i=0;i<60;i++) {
                        long begin=System.nanoTime();query(PICKUPS[i%5],5000,false);readLatency.add((System.nanoTime()-begin)/1e6);
                    }
                }));
                go.countDown();for(var task:tasks) task.get(120,TimeUnit.SECONDS);
            }
            double seconds=(System.nanoTime()-start)/1e9;var endCpu=stats();
            var result=new LinkedHashMap<String,Object>();
            result.put("indexes",indexes);result.put("acceptedGpsUpserts",percentiles(samples));result.put("discoveryDuringWrites",percentiles(readLatency));
            result.put("upsertsPerSecond",samples.size()/((writesFinished.get()-start)/1e9));
            result.put("mixedWorkloadSeconds",seconds);
            result.put("walBytes",bootstrap.queryForObject("SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)",Long.class,lsn));
            result.put("containerCpuMs",(endCpu.getCpuStats().getCpuUsage().getTotalUsage()-cpu.getCpuStats().getCpuUsage().getTotalUsage())/1e6);
            owner.execute("SELECT pg_stat_clear_snapshot()");
            result.put("storage",owner.queryForMap("SELECT n_live_tup,n_dead_tup,autovacuum_count,n_tup_upd,n_tup_hot_upd,"
                    +"pg_relation_size(relid) table_bytes,pg_indexes_size(relid) index_bytes FROM pg_stat_user_tables WHERE schemaname='taxido' AND relname='driver_current_location'"));
            result.put("tableBloat",bootstrap.queryForMap("SELECT dead_tuple_percent,approx_free_percent FROM public.pgstattuple_approx('taxido.driver_current_location')"));
            results.add(result);
        }
        return results;
    }
    static Map<String,Double> percentiles(List<Double> samples) {
        var sorted=new ArrayList<>(samples);Collections.sort(sorted);
        return Map.of("p50Ms",sorted.get((int)Math.ceil(sorted.size()*.50)-1),"p95Ms",sorted.get((int)Math.ceil(sorted.size()*.95)-1),
                "p99Ms",sorted.get((int)Math.ceil(sorted.size()*.99)-1));
    }
    Map<String,Object> measureContention() throws Exception {
        var repository=new DriverLocationRepository(runtime);
        var sequence=new java.util.concurrent.atomic.AtomicInteger();
        var accepted=new java.util.concurrent.atomic.AtomicInteger();
        var waitSamples=new java.util.concurrent.atomic.AtomicInteger();
        var peakWaiting=new java.util.concurrent.atomic.AtomicInteger();
        var samplerFailure=new java.util.concurrent.atomic.AtomicReference<RuntimeException>();
        var latencies=Collections.synchronizedList(new ArrayList<Double>());
        var id=GeographicDriverDiscoveryIntegrationTest.id(1);
        var time=NOW.plusSeconds(12);
        var go=new CountDownLatch(1);
        long deadlocks=bootstrap.queryForObject("SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()",Long.class);
        var sampler=Executors.newSingleThreadScheduledExecutor();
        sampler.scheduleWithFixedDelay(()->{
            try {
                int waiting=runtime.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND usename=current_user AND wait_event_type='Lock'",Integer.class);
                if(waiting>0) waitSamples.incrementAndGet();
                peakWaiting.accumulateAndGet(waiting,Math::max);
            } catch(RuntimeException failure) {samplerFailure.compareAndSet(null,failure);}
        },0,10,TimeUnit.MILLISECONDS);
        long started=System.nanoTime();
        try(var workers=Executors.newFixedThreadPool(4)) {
            var tasks=new ArrayList<Future<?>>();
            for(int worker=0;worker<4;worker++) tasks.add(workers.submit(()->{
                try {go.await();} catch(InterruptedException failure) {Thread.currentThread().interrupt();throw new IllegalStateException(failure);}
                for(int i=0;i<100;i++) {
                    int n=sequence.incrementAndGet();
                    long begin=System.nanoTime();
                    if(repository.upsert(new DriverLocationRepository.Sample(id,48.1486+n*.000001,17.1077,10,time.plusNanos(n*1000L),time)))
                        accepted.incrementAndGet();
                    latencies.add((System.nanoTime()-begin)/1e6);
                }
            }));
            go.countDown();for(var task:tasks) task.get(30,TimeUnit.SECONDS);
        } finally {sampler.shutdown();if(!sampler.awaitTermination(5,TimeUnit.SECONDS)) sampler.shutdownNow();}
        assertThat(samplerFailure.get()).isNull();
        assertThat(repository.current(id).orElseThrow().observedAt()).isEqualTo(time.plusNanos(400000));
        long deadlocksAfter=bootstrap.queryForObject("SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()",Long.class);
        assertThat(deadlocksAfter).isEqualTo(deadlocks);
        return Map.of("indexes","GIST","writers",4,"attempts",400,"accepted",accepted.get(),"orderedOut",400-accepted.get(),
                "latency",percentiles(latencies),"lockWaitSamples",waitSamples.get(),"peakWaitingSessions",peakWaiting.get(),
                "deadlocks",deadlocksAfter-deadlocks,"attemptsPerSecond",400/((System.nanoTime()-started)/1e9));
    }
    static Statistics stats() throws Exception {
        var value=new CompletableFuture<Statistics>();
        var database=SpatialGeographyIntegrationTest.POSTGRES;
        try(var callback=database.getDockerClient().statsCmd(database.getContainerId()).withNoStream(true).exec(new ResultCallback.Adapter<Statistics>() {
            @Override public void onNext(Statistics statistics) {value.complete(statistics);}
            @Override public void onError(Throwable failure) {value.completeExceptionally(failure);}
        })) {return value.get(10,TimeUnit.SECONDS);}
    }
}
