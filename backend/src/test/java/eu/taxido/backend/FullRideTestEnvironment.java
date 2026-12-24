package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Shared isolated I19/AD01 infrastructure; a fresh instance per gate, no business SQL fixtures. */
final class FullRideTestEnvironment implements AutoCloseable {
    final String stage;
    final String suffix=UUID.randomUUID().toString().substring(0,8);
    final String password=UUID.randomUUID()+"-I19";
    final String adminEmail;
    final UUID adminId=UUID.randomUUID();
    final PostgreSQLContainer postgres;
    final GenericContainer<?> mailpit=new GenericContainer<>("axllent/mailpit:v1.32.0").withExposedPorts(1025,8025);
    final GoogleRoutesMock routing=new GoogleRoutesMock();
    final ObjectMapper mapper=new ObjectMapper();
    final HttpClient http=HttpClient.newHttpClient();
    final Path coverage;
    ConfigurableApplicationContext app;
    JdbcTemplate sql;
    String origin;
    String[] runtimeArguments;

    boolean hasMatchableLocation(UUID driver) {
        var rows=sql.queryForList("SELECT latitude,longitude FROM taxido.driver_current_location WHERE driver_id=?",driver);
        if(rows.isEmpty()) return false;
        var point=rows.getFirst();
        var pickup=new eu.taxido.backend.bookings.application.DispatchPickup(UUID.randomUUID(),"ECONOMY",0,
                java.math.BigDecimal.valueOf(((Number)point.get("latitude")).doubleValue()),
                java.math.BigDecimal.valueOf(((Number)point.get("longitude")).doubleValue()),Instant.now().plusSeconds(60));
        return app.getBean(eu.taxido.backend.dispatch.application.GeographicDriverDiscovery.class)
                .nearest(pickup,5000,java.util.List.of()).stream().anyMatch(candidate->candidate.driverId().equals(driver));
    }

    FullRideTestEnvironment() {this("i19");}
    FullRideTestEnvironment(String stage) {this(stage,new String[0]);}
    FullRideTestEnvironment(String stage,String... extra) {
        this(stage,TaxidoApplication.class,extra);
    }
    FullRideTestEnvironment(String stage,Class<?> testConfiguration,String... extra) {
        this(stage,testConfiguration,null,extra);
    }
    FullRideTestEnvironment(String stage,Class<?> testConfiguration,java.util.function.Consumer<JdbcTemplate> historicalSeed,String... extra) {
        this(stage,testConfiguration,historicalSeed,postgres->{},extra);
    }
    FullRideTestEnvironment(String stage,Class<?> testConfiguration,java.util.function.Consumer<JdbcTemplate> historicalSeed,
            java.util.function.Consumer<PostgreSQLContainer> configurePostgres,String... extra) {
        if(!java.util.Set.of("i19","ad01","ad02","ad03","d1","earn01").contains(stage)) throw new IllegalArgumentException("Unknown isolated fixture stage");
        this.stage=stage;
        adminEmail=stage+"-admin-"+suffix+"@example.test";
        String appPassword=UUID.randomUUID().toString(),migrationPassword=UUID.randomUUID().toString();
        postgres=new PostgisTestContainer().withDatabaseName("taxido_"+stage+"_"+suffix+(stage.equals("d1")?"_local":""))
                .withCreateContainerCmdModifier(command->command.withName("taxido-"+stage+"-postgres-"+suffix))
                .withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
                .withEnv("TAXIDO_DB_APP_PASSWORD",appPassword).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",migrationPassword)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
        configurePostgres.accept(postgres);
        coverage=Path.of("target/"+stage+"-coverage-"+suffix+".json");
        try {
            if(stage.equals("d1")) {
                postgres.withCreateContainerCmdModifier(command->command.getHostConfig().withPortBindings(loopback(5432)));
                mailpit.withCreateContainerCmdModifier(command->command.getHostConfig().withPortBindings(loopback(1025),loopback(8025)));
            }
            postgres.start();mailpit.start();
            if(historicalSeed!=null) {
                Flyway.configure().dataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword).defaultSchema("taxido").createSchemas(false).target("35").load().migrate();
                var history=new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword));
                historicalSeed.accept(history);
                Flyway.configure().dataSource(history.getDataSource()).defaultSchema("taxido").createSchemas(false).target("61").load().migrate();
                V2SyntheticHistory.prepare(history);
            }
            Flyway.configure().dataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword).defaultSchema("taxido").createSchemas(false).load().migrate();
            Files.writeString(coverage,"""
                    {"approvalReference":"ISOLATED_BROWSER_STUB_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                    "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                    """);
            if(java.util.Arrays.stream(extra).noneMatch(value->value.startsWith("--taxido.dispatch.automatic.enabled=")))
                extra=java.util.stream.Stream.concat(java.util.Arrays.stream(extra),java.util.stream.Stream.of("--taxido.dispatch.automatic.enabled=true","--taxido.dispatch.automatic.provider=DISABLED")).toArray(String[]::new);
            runtimeArguments=java.util.stream.Stream.concat(java.util.stream.Stream.of(
                    "--spring.datasource.url="+postgres.getJdbcUrl(),"--spring.datasource.password="+appPassword,
                    "--server.address=127.0.0.1","--server.port=0","--taxido.identity.web.development-http=true",
                    "--taxido.identity.verification.hmac-secret="+java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.SecureRandom.getSeed(32)),
                    "--taxido.identity.delivery-enabled=true","--spring.mail.host="+mailpit.getHost(),"--spring.mail.port="+mailpit.getMappedPort(1025),
                    "--spring.mail.username=","--spring.mail.password=","--spring.mail.properties.mail.smtp.auth=false",
                    "--spring.mail.properties.mail.smtp.starttls.enable=false","--spring.mail.properties.mail.smtp.starttls.required=false",
                    "--spring.mail.properties.mail.smtp.ssl.enable=false","--taxido.identity.google.enabled=false",
                    "--taxido.dispatch.offers.enabled=true",
                    // Suites that do not opt into grants exercise the plain location protocol.
                    "--taxido.tracking.grant.enabled=false",
                    "--taxido.bookings.search.enabled=true","--taxido.bookings.search.timeout=PT30M",
                    "--taxido.pricing.routing.provider=GOOGLE","--taxido.pricing.google-routes.api-key=isolated-test-no-access",
                    "--taxido.pricing.google-routes.endpoint="+routing.endpoint(),"--taxido.pricing.google-routes.isolated-test=true",
                    "--taxido.pricing.google-routes.coverage-file="+coverage.toAbsolutePath()),java.util.Arrays.stream(extra)).toArray(String[]::new);
            var uniqueArguments=new LinkedHashMap<String,String>();
            for(String argument:runtimeArguments) {int split=argument.indexOf('=');uniqueArguments.put(argument.substring(0,split),argument.substring(split+1));}
            runtimeArguments=uniqueArguments.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).toArray(String[]::new);
            app=new SpringApplicationBuilder(TaxidoApplication.class).sources(testConfiguration,GoPayTestConfiguration.class).profiles(stage.equals("earn01")?new String[]{"demo","test"}:new String[]{"local","test"}).run(runtimeArguments);
            origin="http://127.0.0.1:"+((WebServerApplicationContext)app).getWebServer().getPort();
            sql=new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword));
            sql.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
            // The sole offline privileged exception: first ADMIN identity and password, no session or business records.
            if(stage.equals("d1")) bootstrapAdmin();
            else {
                sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",adminId,adminEmail);
                sql.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",adminId,app.getBean(PasswordEncoder.class).encode(password));
                sql.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",adminId);
            }
            var admin=client();admin.login(adminEmail);
            var now=Instant.now();
            var tariff=TariffFixtures.drafts(Map.ofEntries(Map.entry("versionNumber",1),Map.entry("serviceType","TAXI"),
                    Map.entry("vehicleCategory","ECONOMY"),Map.entry("currency","EUR"),Map.entry("perKmNet",1),Map.entry("outsidePerKmNet",1),
                    Map.entry("minimumNet",0),Map.entry("vatPercent",23),Map.entry("validFrom",now.minusSeconds(60)),Map.entry("validUntil",now.plusSeconds(7200))),
                    body->admin.call("POST","/admin/pricing/tariffs",body,201).get("id").asString());
            admin.call("POST","/admin/pricing/tariffs/"+tariff+"/activate",null,200);
            admin.call("POST","/web/auth/logout",null,204);
        } catch(Exception failure) {close();throw new IllegalStateException("I19 isolated infrastructure failed",failure);}
    }

    private static com.github.dockerjava.api.model.PortBinding loopback(int port) {
        return new com.github.dockerjava.api.model.PortBinding(com.github.dockerjava.api.model.Ports.Binding.bindIpAndPort("127.0.0.1",0),new com.github.dockerjava.api.model.ExposedPort(port));
    }
    private void bootstrapAdmin() throws Exception {
        UUID account=client().register(adminEmail);
        String provisionPassword=UUID.randomUUID().toString();
        try(var connection=java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());var statement=connection.createStatement()) {
            statement.execute("CREATE ROLE taxido_d1_provisioner LOGIN PASSWORD '"+provisionPassword+"' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS IN ROLE taxido_admin_provisioner");
        }
        try(var hop=new LoopbackTestDatabase(postgres.getHost(),postgres.getMappedPort(5432))) {
            var configuration=Map.of("TAXIDO_LOCAL_ADMIN_BOOTSTRAP","confirm-local-initial-admin","TAXIDO_LOCAL_ADMIN_EMAIL",adminEmail,
                "TAXIDO_DB_NAME",postgres.getDatabaseName(),"TAXIDO_DB_PORT",Integer.toString(hop.port()),
                "TAXIDO_ADMIN_PROVISIONING_USERNAME","taxido_d1_provisioner","TAXIDO_ADMIN_PROVISIONING_PASSWORD",provisionPassword);
            if(!eu.taxido.backend.identity.infrastructure.LocalAdminBootstrap.bootstrap(configuration).equals(account)) throw new AssertionError("D1 bootstrap owner mismatch");
        } finally {
            try(var connection=java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());var statement=connection.createStatement()) {
                statement.execute("ALTER ROLE taxido_d1_provisioner NOLOGIN");
            }
        }
    }

    Client client() {return new Client();}
    String code(String email) throws Exception {
        long deadline=System.nanoTime()+java.time.Duration.ofSeconds(20).toNanos();
        while(System.nanoTime()<deadline) {
            var messages=mailGet("/api/v1/messages").get("messages");
            for(var message:messages) for(var recipient:message.get("To")) if(recipient.get("Address").asString().equals(email)) {
                var text=mailGet("/api/v1/message/"+message.get("ID").asString()).get("Text").asString();
                var match=java.util.regex.Pattern.compile("(?m)^([0-9]{6})\\r?$").matcher(text);
                if(match.find()) return match.group(1);
            }
            Thread.sleep(100); // Bounded mailbox polling, never a lifecycle timing assumption.
        }
        throw new AssertionError("I19 SMTP delivery deadline exceeded (proof redacted)");
    }
    private JsonNode mailGet(String path) throws Exception {
        var response=http.send(HttpRequest.newBuilder(URI.create("http://"+mailpit.getHost()+":"+mailpit.getMappedPort(8025)+path)).GET().build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200) throw new AssertionError("I19 Mailpit API unavailable");
        return mapper.readTree(response.body());
    }
    final class Client {
        final Map<String,String> cookies=new LinkedHashMap<>();
        final String peerOrigin;
        Client() {this(null);}
        Client(String peerOrigin) {this.peerOrigin=peerOrigin;}
        void login(String email) throws Exception {call("POST","/web/auth/login",Map.of("email",email,"password",password),204);}
        JsonNode call(String method,String path,Object body,int expected) throws Exception {return call(method,path,body,expected,null);}
        JsonNode call(String method,String path,Object body,int expected,String key) throws Exception {
            var response=send(method,path,body,key,false);
            if(response.statusCode()!=expected) throw new AssertionError(method+" "+path+": expected "+expected+", got "+response.statusCode());
            return response.body().isEmpty()?null:mapper.readTree(response.body());
        }
        HttpResponse<String> send(String method,String path,Object body,String key,boolean wrongCsrf) throws Exception {
            if(!method.equals("GET") && !path.startsWith("/auth/")) send("GET","/web/auth/csrf",null,null,false);
            var builder=HttpRequest.newBuilder(URI.create((peerOrigin==null?origin:peerOrigin)+"/api/v1"+path)).timeout(java.time.Duration.ofSeconds(20));
            if(!cookies.isEmpty()) builder.header("Cookie",cookies.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
            if(!method.equals("GET") && !path.startsWith("/auth/")) builder.header("X-XSRF-TOKEN",wrongCsrf?"invalid":cookies.get(app.getBean(WebCookiePolicy.class).csrfCookieName()));
            if(key!=null) builder.header("Idempotency-Key",key);
            if(body!=null) builder.header("Content-Type","application/json");
            var response=http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
            response.headers().allValues("set-cookie").forEach(header->HttpCookie.parse(header).forEach(cookie->{if(cookie.getMaxAge()==0) cookies.remove(cookie.getName());else cookies.put(cookie.getName(),cookie.getValue());}));
            return response;
        }
        JsonNode cardBooking(String quote,String key) throws Exception {
            UUID owner=UUID.fromString(call("GET","/web/auth/me",null,200).get("accountId").asString());
            var receipt=GoPayCardFixture.create(quote,key,owner,(path,body,requestKey)->send("POST",path.substring("/api/v1".length()),body,requestKey,false),app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class),mapper);
            if(receipt.statusCode()!=201)throw new AssertionError("Verified CARD fixture receipt: expected 201, got "+receipt.statusCode());
            return mapper.readTree(receipt.body());
        }
        UUID register(String email) throws Exception {
            call("POST","/auth/register",Map.of("email",email,"password",password),202);
            call("POST","/auth/verify-email",Map.of("email",email,"code",code(email)),204);
            login(email);return UUID.fromString(call("GET","/web/auth/me",null,200).get("accountId").asString());
        }
    }
    @Override public void close() {
        if(app!=null) app.close();http.close();routing.close();mailpit.close();postgres.close();
        try {Files.deleteIfExists(coverage);} catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
    }

    /** Same test-only TCP hop pattern as I16–I18; Docker publishes it on host loopback only. */
    static final class Hop implements AutoCloseable {
        final ServerSocket listener;
        final java.util.concurrent.ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
        final java.util.Set<Socket> sockets=ConcurrentHashMap.newKeySet();
        Hop(int port,String host,int target) throws java.io.IOException {
            listener=new ServerSocket(port);
            workers.submit(()->{while(!listener.isClosed()) try {
                Socket inbound=listener.accept();sockets.add(inbound);Socket outbound=new Socket(host,target);sockets.add(outbound);
                workers.submit(()->copy(inbound,outbound));workers.submit(()->copy(outbound,inbound));
            } catch(java.io.IOException closed) {if(listener.isClosed()) return;}});
        }
        void copy(Socket from,Socket to) {try {from.getInputStream().transferTo(to.getOutputStream());} catch(java.io.IOException closed) { /* Test peer closed. */ } finally {close(from);close(to);}}
        void close(Socket socket) {sockets.remove(socket);try {socket.close();} catch(java.io.IOException closed) { /* Test peer closed. */ }}
        public void close() throws java.io.IOException {listener.close();for(var socket:sockets) close(socket);workers.shutdownNow();}
    }
}
