package eu.taxido.backend;

import java.nio.file.*;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import tools.jackson.databind.ObjectMapper;

/** Test-only second JVM. Configuration containing generated fixture secrets stays in ignored target files. */
public final class Ad03PeerProcess {
    public static void main(String[] args) throws Exception {
        LoopbackTestNetwork.install();
        if(!"yes".equals(System.getenv("TAXIDO_AD03_PEER"))) throw new IllegalStateException("Explicit isolated peer opt-in required");
        var mapper=new ObjectMapper();String[] config=mapper.readValue(Files.readString(Path.of(args[0])),String[].class);
        String profiles=System.getenv().getOrDefault("TAXIDO_AD03_PROFILES","local,test");
        var builder=new SpringApplicationBuilder(TaxidoApplication.class,FaultConfiguration.class).profiles(profiles.split(","));
        if(java.util.Arrays.stream(config).anyMatch(arg->arg.startsWith("--taxido.test.gopay.admission-file="))) {
            builder.sources(GoPayLifecycleIntegrationTest.Configuration.class);
        }
        try(var app=builder.run(config)) {
            PeerMessages.publish(Path.of(args[1]),Integer.toString(((WebServerApplicationContext)app).getWebServer().getPort()));
            var stop=new CountDownLatch(1);Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
            Path command=Path.of(args[1]+".command"),result=Path.of(args[1]+".result");
            while(!stop.await(20,java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if(!Files.exists(command)) continue;
                var input=mapper.readTree(Files.readString(command));Files.delete(command);
                var output=new java.util.LinkedHashMap<String,Object>();
                var coordination=app.getBean(eu.taxido.backend.dispatch.application.AutomaticDispatchCoordination.class);
                switch(input.get("operation").asString()) {
                    case "ROUTES_DEMO" -> output.put("status",demoRoute(app.getBean(eu.taxido.backend.pricing.domain.RoutingProvider.class)));
                    case "METRICS" -> output.put("results",app.getBean(io.micrometer.core.instrument.MeterRegistry.class).find("taxido.dispatch.eta.results").counters().stream()
                            .map(counter->java.util.Map.of("outcome",counter.getId().getTag("outcome"),"count",counter.count())).toList());
                    case "CLAIM" -> output.put("claim",coordination.claim(java.util.UUID.fromString(input.get("bookingId").asString())).orElse(null));
                    case "RESERVE" -> {
                        var node=input.get("claim");var claim=new eu.taxido.backend.dispatch.application.AutomaticDispatchClaim(java.util.UUID.fromString(node.get("bookingId").asString()),
                                java.util.UUID.fromString(node.get("owner").asString()),node.get("generation").asLong(),java.time.Instant.parse(node.get("leaseUntil").asString()));
                        output.put("allowed",coordination.reserveEta(claim,input.get("elements").asInt(),input.get("round").asBoolean()).allowed());
                    }
                    case "PROCESS","CRASH_AFTER_COMMIT" -> {
                        app.getBean(eu.taxido.backend.dispatch.application.AutomaticDispatchOrchestrator.class).process(java.util.UUID.fromString(input.get("bookingId").asString()));
                        if(input.get("operation").asString().equals("CRASH_AFTER_COMMIT")) Runtime.getRuntime().halt(71);
                        output.put("done",true);
                    }
                    default -> throw new IllegalArgumentException("Unknown isolated peer operation");
                }
                PeerMessages.publish(result,mapper.writeValueAsString(output));
            }
        } finally {Files.deleteIfExists(Path.of(args[1]));}
    }
    static int demoRoute(eu.taxido.backend.pricing.domain.RoutingProvider routing) {
        var pickup=new eu.taxido.backend.pricing.domain.RouteRequest.Point(new java.math.BigDecimal("48.1"),new java.math.BigDecimal("17.1"));
        var dropoff=new eu.taxido.backend.pricing.domain.RouteRequest.Point(new java.math.BigDecimal("48.4"),new java.math.BigDecimal("17.4"));
        try {
            routing.route(new eu.taxido.backend.pricing.domain.RouteRequest(pickup,dropoff));
            return 200;
        } catch(eu.taxido.backend.pricing.application.PricingException rejected) {
            return rejected.status().value();
        }
    }
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class FaultConfiguration {
        @org.springframework.context.annotation.Bean static org.springframework.beans.factory.config.BeanPostProcessor pauseBeforeCreate() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                public Object postProcessBeforeInitialization(Object bean,String name) {
                    String path=System.getenv("TAXIDO_AD03_PAUSE_BEFORE_CREATE");
                    if(path==null || !(bean instanceof eu.taxido.backend.dispatch.application.DispatchService)) return bean;
                    var spy=org.mockito.Mockito.spy((eu.taxido.backend.dispatch.application.DispatchService)bean);
                    org.mockito.Mockito.doAnswer(invocation->{
                        Files.writeString(Path.of(path+".entered"),"entered");long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
                        while(!Files.exists(Path.of(path+".release")) && System.nanoTime()<deadline) Thread.sleep(20);
                        return invocation.callRealMethod();
                    }).when(spy).createAutomaticOffer(org.mockito.ArgumentMatchers.any());return spy;
                }
            };
        }
    }
}
