package eu.taxido.backend;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Opt-in packaged production-class smoke: a fresh test database, real adapter disabled, no provider traffic. */
class GoPayBProductionRuntimeIT {
    @Test void packagedWorkersBootClosedWithoutTestProviders(@org.junit.jupiter.api.io.TempDir Path directory) throws Exception {
        Path jar=Path.of(Objects.requireNonNull(System.getProperty("taxido.test.production-jar"),"Explicit built production JAR required"));
        try(var archive=new ZipFile(jar.toFile())) {
            assertThat(archive.getEntry("BOOT-INF/classes/eu/taxido/backend/payments/infrastructure/GoPayPaymentGateway.class")).isNotNull();
            assertThat(archive.getEntry("BOOT-INF/classes/eu/taxido/backend/dispatch/infrastructure/OsrmTableEtaProvider.class")).isNotNull();
            assertThat(archive.stream().noneMatch(e->e.getName().startsWith("BOOT-INF/classes/") && (e.getName().contains("GoPayTestConfiguration") || e.getName().contains("GoPayBReadinessIT")))).isTrue();
        }
        try(var env=new FullRideTestEnvironment("ad03")) {
            assertThat(env.postgres.getContainerName()).doesNotContain("f6b9cea152014bf6b0eb63ec8a131b11");
            String email="b-packaged-"+env.suffix+"@example.test";env.client().register(email);
            env.app.close();
            var properties=new LinkedHashMap<String,Object>();
            for(var argument:env.runtimeArguments){int equals=argument.indexOf('=');properties.put(argument.substring(2,equals),argument.substring(equals+1));}
            int port;try(var reserved=new java.net.ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){port=reserved.getLocalPort();}
            properties.putAll(Map.ofEntries(Map.entry("server.port",port),Map.entry("spring.profiles.active","local"),Map.entry("debug",true),
                    Map.entry("taxido.payments.gopay.enabled",false),Map.entry("taxido.payments.gopay.checkout-enabled",false),Map.entry("taxido.payments.gopay.worker-enabled",true),
                    Map.entry("taxido.dispatch.automatic.enabled",true),Map.entry("taxido.dispatch.automatic.worker-enabled",true),Map.entry("taxido.dispatch.automatic.provider","OSRM"),
                    Map.entry("taxido.dispatch.automatic.isolated-test",false),Map.entry("taxido.dispatch.automatic.api-key",""),
                    Map.entry("taxido.dispatch.automatic.osrm.base-url","http://127.0.0.1:15000"),Map.entry("taxido.dispatch.automatic.osrm.allowed-addresses","127.0.0.1"),Map.entry("taxido.dispatch.automatic.osrm.allow-loopback",true),
                    Map.entry("taxido.bookings.search.worker-enabled",true),Map.entry("taxido.dispatch.offers.worker-enabled",true),
                    Map.entry("taxido.pricing.routing.provider","OSRM"),Map.entry("taxido.pricing.osrm.enabled",true),Map.entry("taxido.pricing.osrm.base-url","http://127.0.0.1:15000"),
                    Map.entry("taxido.pricing.osrm.allowed-addresses","127.0.0.1"),Map.entry("taxido.pricing.osrm.allow-loopback",true),Map.entry("taxido.pricing.osrm.coverage-file",env.coverage.toAbsolutePath().toString()),
                    Map.entry("taxido.pricing.google-routes.api-key",""),Map.entry("taxido.pricing.google-routes.isolated-test",false)));
            Path log=directory.resolve("packaged-backend.log");
            var launch=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java.exe").toString(),"-jar",jar.toAbsolutePath().toString());
            launch.environment().keySet().removeIf(k->k.startsWith("TAXIDO_") || k.startsWith("SPRING_"));
            launch.environment().put("SPRING_APPLICATION_JSON",env.mapper.writeValueAsString(properties));
            Process child=launch.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try(var http=HttpClient.newHttpClient()) {
                Instant deadline=Instant.now().plusSeconds(45);HttpResponse<String> response=null;
                while(Instant.now().isBefore(deadline)) {
                    assertThat(child.isAlive()).as("Packaged backend exited; inspect isolated log without publishing configuration").isTrue();
                    try {response=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/web/auth/csrf")).timeout(Duration.ofSeconds(2)).GET().build(),HttpResponse.BodyHandlers.ofString());if(response.statusCode()==200)break;}
                    catch(java.io.IOException starting){Thread.sleep(100);}
                }
                assertThat(response).isNotNull();assertThat(response.statusCode()).isEqualTo(200);
                String base="http://127.0.0.1:"+port+"/api/v1";
                assertThat(http.send(HttpRequest.newBuilder(URI.create(base+"/payments/methods")).GET().build(),HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
                var login=http.send(HttpRequest.newBuilder(URI.create(base+"/auth/login")).header("Content-Type","application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(Map.of("email",email,"password",env.password)))).build(),HttpResponse.BodyHandlers.ofString());
                assertThat(login.statusCode()).isEqualTo(200);
                String token=env.mapper.readTree(login.body()).get("accessToken").asString();
                response=http.send(HttpRequest.newBuilder(URI.create(base+"/payments/methods")).header("Authorization","Bearer "+token).GET().build(),HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                var methods=env.mapper.readTree(response.body());assertThat(methods.get("card").asBoolean()).isFalse();assertThat(methods.get("cash").asBoolean()).isFalse();
                Thread.sleep(2200);
                String text=Files.readString(log);
                for(String worker:List.of("AutomaticDispatchWorker","BookingExpirationWorker","DispatchReconciliationWorker","GoPayWorker"))assertThat(text).contains(worker+" matched:");
                assertThat(text).doesNotContain("GoPay worker failed");
                assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isZero();
                assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation",Integer.class)).isZero();
            } finally {child.destroy();if(!child.waitFor(15,TimeUnit.SECONDS)){child.destroyForcibly();assertThat(child.waitFor(5,TimeUnit.SECONDS)).isTrue();}}
        }
    }
}
