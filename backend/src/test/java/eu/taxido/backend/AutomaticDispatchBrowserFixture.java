package eu.taxido.backend;

import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import io.micrometer.core.instrument.MeterRegistry;

/** Scheduler-driven AD03 browser environment: two real JVMs, one DB; no test call to evaluate/process. */
public final class AutomaticDispatchBrowserFixture {
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_AD03_BROWSER_FIXTURE"))) throw new IllegalStateException("Explicit AD03 browser opt-in required");
        Path ready=Path.of("/host-results/ad03-browser-fixture.json"),mode=Path.of("/host-results/ad03-provider-mode.txt");
        var stop=new CountDownLatch(1);var closed=new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(()->{stop.countDown();try {closed.await(20,TimeUnit.SECONDS);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}}));
        Files.writeString(mode,"200");
        try(var matrix=new MatrixHttpStub();var env=new FullRideTestEnvironment("ad03",
                "--taxido.dispatch.automatic.enabled=true","--taxido.dispatch.automatic.api-key=isolated-ad03-browser-no-access",
                "--taxido.dispatch.automatic.endpoint="+matrix.endpoint(),"--taxido.dispatch.automatic.isolated-test=true",
                "--taxido.dispatch.automatic.worker-enabled=true","--taxido.dispatch.automatic.poll-delay=PT0.1S",
                "--taxido.dispatch.automatic.response-timeout=PT0.5S","--taxido.dispatch.automatic.connect-timeout=PT0.1S","--taxido.dispatch.automatic.round-deadline=PT1S",
                "--taxido.dispatch.automatic.lease-duration=PT5S","--taxido.dispatch.automatic.response-window=PT12S",
                "--taxido.dispatch.automatic.retry-backoff-min=PT0.2S","--taxido.dispatch.automatic.retry-backoff-max=PT2S",
                "--taxido.bookings.search.enabled=true","--taxido.bookings.search.timeout=PT40S","--taxido.bookings.search.worker-enabled=true","--taxido.bookings.search.poll-delay=PT0.1S",
                "--taxido.dispatch.offers.worker-enabled=true","--taxido.dispatch.offers.poll-delay=PT0.1S");
                var peer=new Ad03Peer(env);var backend=new FullRideTestEnvironment.Hop(18146,"127.0.0.1",URI.create(env.origin).getPort());
                var mail=new FullRideTestEnvironment.Hop(18148,env.mailpit.getHost(),env.mailpit.getMappedPort(8025))) {
            var registry=env.app.getBean(MeterRegistry.class);
            var control=Executors.newSingleThreadScheduledExecutor();
            control.scheduleWithFixedDelay(()->{try {matrix.status=Integer.parseInt(Files.readString(mode).strip());} catch(Exception ignored) { /* Local test control only. */ }},0,50,TimeUnit.MILLISECONDS);
            Files.writeString(ready,env.mapper.writeValueAsString(Map.ofEntries(Map.entry("password",env.password),Map.entry("adminEmail",env.adminEmail),Map.entry("adminAccountId",env.adminId),
                    Map.entry("backend","http://127.0.0.1:18146"),Map.entry("mailpit","http://127.0.0.1:18148"),Map.entry("postgresContainerId",env.postgres.getContainerId()),
                    Map.entry("mailpitContainerId",env.mailpit.getContainerId()),Map.entry("database",env.postgres.getDatabaseName()),Map.entry("jvms",2))));
            System.out.println("ISOLATED_AD03_BROWSER_FIXTURE_READY");
            try {stop.await(30,TimeUnit.MINUTES);} finally {
                control.shutdownNow();var counters=new ArrayList<Map<String,Object>>();
                for(var meter:registry.getMeters()) if(meter.getId().getName().startsWith("taxido.dispatch.")) {
                    var values=new TreeMap<String,Double>();meter.measure().forEach(m->values.put(m.getStatistic().name(),m.getValue()));
                    counters.add(Map.of("name",meter.getId().getName(),"outcome",Objects.toString(meter.getId().getTag("outcome"),""),"values",values));
                }
                Files.writeString(Path.of("/host-results/ad03-browser-metrics.json"),env.mapper.writerWithDefaultPrettyPrinter().writeValueAsString(counters));
            }
        } finally {Files.deleteIfExists(ready);Files.deleteIfExists(mode);closed.countDown();}
    }
}
