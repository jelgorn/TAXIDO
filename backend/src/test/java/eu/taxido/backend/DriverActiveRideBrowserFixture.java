package eu.taxido.backend;

import java.net.URI;
import java.net.ServerSocket;
import java.net.Socket;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

/** Explicit standalone, disposable browser fixture. Never part of the production artifact. */
public final class DriverActiveRideBrowserFixture {
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_I18_BROWSER_FIXTURE"))) throw new IllegalStateException("Explicit isolated browser fixture mode required.");
        String suffix=UUID.randomUUID().toString().substring(0,8);
        String appPassword=UUID.randomUUID().toString(),migrationPassword=UUID.randomUUID().toString();
        var postgres=new PostgisTestContainer().withDatabaseName("taxido_i18_browser_"+suffix)
                .withCreateContainerCmdModifier(command->command.withName("taxido-i18-postgres-"+suffix))
                .withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
                .withEnv("TAXIDO_DB_APP_PASSWORD",appPassword).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",migrationPassword)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
        try(postgres;var google=new GoogleRoutesMock();var hop=new BrowserHop()) {
            postgres.start();Flyway.configure().dataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword).defaultSchema("taxido").createSchemas(false).load().migrate();
            Path coverage=Path.of("target/i18-browser-coverage.json"),ready=Path.of("/host-results/i18-browser-fixture.json");
            Files.writeString(coverage,"""
                    {"approvalReference":"ISOLATED_BROWSER_STUB_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                    "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                    """);
            try(var app=new SpringApplicationBuilder(TaxidoApplication.class).profiles("local","test").run(
                    "--spring.datasource.url="+postgres.getJdbcUrl(),"--spring.datasource.password="+appPassword,
                    "--server.address=127.0.0.1","--server.port=18117","--taxido.identity.web.development-http=true","--taxido.identity.delivery-enabled=false",
                    "--taxido.dispatch.offers.enabled=true",
                    "--taxido.bookings.search.enabled=true","--taxido.bookings.search.timeout=PT30M",
                    "--taxido.pricing.routing.provider=GOOGLE","--taxido.pricing.google-routes.api-key=isolated-test-server-key-no-access",
                    "--taxido.pricing.google-routes.endpoint="+google.endpoint(),"--taxido.pricing.google-routes.isolated-test=true",
                    "--taxido.pricing.google-routes.coverage-file="+coverage.toAbsolutePath())) {
                var mapper=app.getBean(ObjectMapper.class);var passwords=app.getBean(PasswordEncoder.class);var tokens=app.getBean(TokenSecrets.class);
                var migration=new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword));
                migration.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
                String password=UUID.randomUUID()+"-I18",email="i18-customer@example.test";UUID customer=UUID.randomUUID(),admin=UUID.randomUUID(),driver=UUID.randomUUID(),secondDriver=UUID.randomUUID();
                for(var entry:Map.of(customer,email,admin,"i18-admin@example.test",driver,"i18-driver@example.test",secondDriver,"i18-second-driver@example.test").entrySet()) {
                    migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",entry.getKey(),entry.getValue());
                    migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",entry.getKey(),passwords.encode(password));
                    migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",entry.getKey(),entry.getKey().equals(admin)?"ADMIN":entry.getKey().equals(customer)?"CUSTOMER":"DRIVER");
                }
                String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '45 minutes')",UUID.randomUUID(),admin,tokens.hash(token));
                var now=java.time.Instant.now();var tariff=Map.<String,Object>ofEntries(Map.entry("versionNumber",1),Map.entry("serviceType","TAXI"),Map.entry("vehicleCategory","ECONOMY"),
                        Map.entry("currency","EUR"),Map.entry("perKmNet",1),Map.entry("outsidePerKmNet",1),Map.entry("minimumNet",0),Map.entry("vatPercent",23),
                        Map.entry("validFrom",now.minusSeconds(60)),Map.entry("validUntil",now.plusSeconds(3600)));
                try(var client=HttpClient.newHttpClient()) {
                    var id=TariffFixtures.drafts(tariff,body->{
                        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:18116/api/v1/admin/pricing/tariffs")).header("Authorization","Bearer "+token)
                            .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
                        var response=client.send(request,HttpResponse.BodyHandlers.ofString());
                        if(response.statusCode()!=201) throw new IllegalStateException("Fixture tariff creation failed.");
                        return mapper.readTree(response.body()).get("id").asString();
                    });
                    var activate=HttpRequest.newBuilder(URI.create("http://127.0.0.1:18116/api/v1/admin/pricing/tariffs/"+id+"/activate")).header("Authorization","Bearer "+token).POST(HttpRequest.BodyPublishers.noBody()).build();
                    if(client.send(activate,HttpResponse.BodyHandlers.discarding()).statusCode()!=200) throw new IllegalStateException("Fixture tariff activation failed.");
                }
                Files.writeString(ready,mapper.writeValueAsString(Map.ofEntries(Map.entry("email",email),Map.entry("password",password),Map.entry("accountId",customer),Map.entry("backend","http://127.0.0.1:18116"),
                        Map.entry("postgresContainerId",postgres.getContainerId()),Map.entry("database",postgres.getDatabaseName()),Map.entry("adminEmail","i18-admin@example.test"),Map.entry("driverEmail","i18-driver@example.test"),Map.entry("adminAccountId",admin),Map.entry("driverAccountId",driver),Map.entry("secondDriverEmail","i18-second-driver@example.test"),Map.entry("secondDriverAccountId",secondDriver))));
                var stop=new CountDownLatch(1);Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
                System.out.println("ISOLATED_I18_BROWSER_FIXTURE_READY");stop.await(Duration.ofMinutes(30).toMillis(),TimeUnit.MILLISECONDS);
                Files.deleteIfExists(ready);Files.deleteIfExists(coverage);
            }
        }
    }
    /** Container-only test hop; the application keeps the existing strict loopback cookie bind. */
    private static final class BrowserHop implements AutoCloseable {
        private final ServerSocket listener=new ServerSocket(18116);
        private final java.util.concurrent.ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
        private final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
        BrowserHop() throws IOException {
            workers.submit(()->{
                while(!listener.isClosed()) {
                    try {
                        Socket browser=listener.accept();sockets.add(browser);
                        Socket backend=new Socket("127.0.0.1",18117);sockets.add(backend);
                        workers.submit(()->copy(browser,backend));workers.submit(()->copy(backend,browser));
                    } catch(IOException closed) {if(listener.isClosed()) return;}
                }
            });
        }
        private void copy(Socket from,Socket to) {
            try {from.getInputStream().transferTo(to.getOutputStream());}
            catch(IOException closed) { /* Disposable test peer closed. */ }
            finally {close(from);close(to);}
        }
        private void close(Socket socket) {sockets.remove(socket);try {socket.close();} catch(IOException closed) { }}
        public void close() throws IOException {listener.close();for(var socket:sockets) close(socket);workers.shutdownNow();}
    }
}
