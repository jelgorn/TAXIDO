package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.LocalAdminBootstrap;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Explicit local operator harness. Business writes use authenticated HTTP; SQL only reads and role bootstrap DDL. */
public final class PersistentLocalDemo {
    private static final String JDBC="jdbc:postgresql://127.0.0.1:55433/taxido_demo_local";
    private static final String LOCAL_API="http://127.0.0.1:18160/api/v1";
    private final ObjectMapper mapper=new ObjectMapper();
    private final HttpClient http=HttpClient.newHttpClient();
    private final Map<String,String> secrets=new LinkedHashMap<>();
    private final JdbcTemplate reads;
    private final String api;
    private ConfigurableApplicationContext app;
    private String adminToken;
    private UUID admin;

    PersistentLocalDemo(JdbcTemplate reads,String api,String password) {
        this.reads=reads;
        this.api=api;
        secrets.put("password",password);
    }

    private PersistentLocalDemo(Path directory) throws Exception {
        api=LOCAL_API;
        for(String line:Files.readAllLines(directory.resolve("database.env"))) {
            int split=line.indexOf('='); if(split>0) secrets.put(line.substring(0,split),line.substring(split+1));
        }
        @SuppressWarnings("unchecked") var saved=(Map<String,String>)(Map<?,?>)mapper.readValue(directory.resolve("accounts.json").toFile(),Map.class);
        secrets.putAll(saved);
        var migrations=Flyway.configure().dataSource(JDBC,"taxido_migration",secrets.get("TAXIDO_DEMO_MIGRATION_PASSWORD"))
                .defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load();
        require(migrations.info().current()!=null && migrations.info().current().getVersion().toString().equals("35"),"PostGIS V35 required: separately approve backup/restore and migration first; this harness never upgrades a persistent DB");
        migrations.validate();
        reads=new JdbcTemplate(new DriverManagerDataSource(JDBC,"taxido_app",secrets.get("TAXIDO_DEMO_APP_PASSWORD")));
    }

    private JsonNode request(String method,String path,Object body,String token,int expected) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(api+path)).timeout(java.time.Duration.ofSeconds(30));
        if(token!=null) builder.header("Authorization","Bearer "+token);
        if(body!=null) builder.header("Content-Type","application/json");
        var response=http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        require(response.statusCode()==expected,"Local demo API failed: "+method+" "+path+" ("+response.statusCode()+")");
        return response.body().isEmpty()?null:mapper.readTree(response.body());
    }
    private String login(String email) throws Exception {
        return request("POST","/auth/login",Map.of("email",email,"password",secrets.get("password")),null,200).get("accessToken").asString();
    }
    private JsonNode adminRequest(String path,Object body,int expected) throws Exception {
        if(adminToken==null) adminToken=login("pricing-admin@next-auth.example.test");
        return request("POST",path,body,adminToken,expected);
    }
    UUID account(String email,String mailpit,Runnable deliver) throws Exception {
        var states=reads.queryForList("SELECT state FROM taxido.identity_account WHERE email_normalized=?",String.class,email);
        if(states.isEmpty()) request("POST","/auth/register",Map.of("email",email,"password",secrets.get("password")),null,202);
        if(states.isEmpty() || states.getFirst().equals("PENDING_VERIFICATION")) {
            Set<String> staleMessages=new HashSet<>();
            if(!states.isEmpty() && !exists("""
                    SELECT EXISTS(SELECT 1 FROM taxido.identity_email_verification v
                      JOIN taxido.identity_account a ON a.id=v.account_id
                      WHERE a.email_normalized=? AND v.expires_at>now() AND v.window_expires_at>now()
                        AND v.consumed_at IS NULL)
                    """,email)) {
                for(var message:mailMessages(mailpit)) staleMessages.add(message.get("ID").asString());
                request("POST","/auth/verification/resend",Map.of("email",email),null,202);
            }
            String code=null;
            for(int attempt=0;attempt<100 && code==null;attempt++) {
                deliver.run();
                for(var message:mailMessages(mailpit)) {
                    if(code!=null) break;
                    if(staleMessages.contains(message.get("ID").asString())) continue;
                    for(var to:message.get("To")) {
                        if(!to.get("Address").asString().equals(email)) continue;
                        var mail=http.send(HttpRequest.newBuilder(URI.create(mailpit+"/api/v1/message/"+message.get("ID").asString())).GET().build(),HttpResponse.BodyHandlers.ofString());
                        var match=java.util.regex.Pattern.compile("(?m)^([0-9]{6})\\r?$").matcher(mapper.readTree(mail.body()).get("Text").asString());
                        if(match.find()) {code=match.group(1);break;}
                    }
                }
                if(code==null) Thread.sleep(100);
            }
            require(code!=null,"Verification message not delivered to local Mailpit");
            request("POST","/auth/verify-email",Map.of("email",email,"code",code),null,204);
        }
        var verified=reads.queryForList("SELECT id FROM taxido.identity_account WHERE email_normalized=? AND state='ACTIVE' AND email_verified_at IS NOT NULL",UUID.class,email);
        require(verified.size()==1,"Existing demo account is not active and verified");
        return verified.getFirst();
    }
    private JsonNode mailMessages(String mailpit) throws Exception {
        var response=http.send(HttpRequest.newBuilder(URI.create(mailpit+"/api/v1/messages")).GET().build(),HttpResponse.BodyHandlers.ofString());
        require(response.statusCode()==200,"Local Mailpit unavailable");
        return mapper.readTree(response.body()).get("messages");
    }

    private UUID account(String email) throws Exception {
        return account(email,"http://127.0.0.1:18026",app.getBean(IdentityEmailDispatcher.class)::deliverNext);
    }

    static boolean disableExistingProvisioner(JdbcTemplate reads,UUID admin,java.util.function.Supplier<JdbcTemplate> bootstrap) {
        if(!Boolean.TRUE.equals(reads.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.identity_account_role WHERE account_id=? AND role='ADMIN')",Boolean.class,admin))) return false;
        if(Boolean.TRUE.equals(reads.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='taxido_demo_provisioner' AND rolcanlogin)",Boolean.class))) {
            bootstrap.get().execute("ALTER ROLE taxido_demo_provisioner NOLOGIN");
        }
        return true;
    }

    private void bootstrap(UUID admin) throws Exception {
        if(disableExistingProvisioner(reads,admin,()->new JdbcTemplate(new DriverManagerDataSource(
                JDBC,"taxido_bootstrap",secrets.get("TAXIDO_DEMO_ADMIN_PASSWORD"))))) return;
        String password=secrets.get("provisionPassword");
        require(password.matches("[a-f0-9]{32}"),"Invalid local provisioning secret");
        try(var connection=DriverManager.getConnection(JDBC,"taxido_bootstrap",secrets.get("TAXIDO_DEMO_ADMIN_PASSWORD"));var sql=connection.createStatement()) {
            if(!Boolean.TRUE.equals(reads.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='taxido_demo_provisioner')",Boolean.class))) {
                sql.execute("CREATE ROLE taxido_demo_provisioner NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS IN ROLE taxido_admin_provisioner");
            }
            sql.execute("ALTER ROLE taxido_demo_provisioner LOGIN PASSWORD '"+password+"'");
            try {
                require(LocalAdminBootstrap.bootstrap(Map.of("TAXIDO_LOCAL_ADMIN_BOOTSTRAP","confirm-local-initial-admin",
                    "TAXIDO_LOCAL_ADMIN_EMAIL","pricing-admin@next-auth.example.test","TAXIDO_DB_NAME","taxido_demo_local","TAXIDO_DB_PORT","55433",
                    "TAXIDO_ADMIN_PROVISIONING_USERNAME","taxido_demo_provisioner","TAXIDO_ADMIN_PROVISIONING_PASSWORD",password)).equals(admin),"ADMIN bootstrap mismatch");
            } finally {sql.execute("ALTER ROLE taxido_demo_provisioner NOLOGIN");}
        }
    }
    private UUID driver(UUID account,String registration) throws Exception {
        var ids=reads.queryForList("SELECT id FROM taxido.driver_profile WHERE account_id=?",UUID.class,account);
        UUID id=ids.isEmpty()?UUID.fromString(adminRequest("/admin/drivers",Map.of("accountId",account),201).get("driverId").asString()):ids.getFirst();
        require(exists("SELECT EXISTS(SELECT 1 FROM taxido.driver_administration_audit WHERE driver_id=? AND operation='CREATE' AND actor_account_id=?)",id,admin),
            "Conflicting demo driver");
        String approval=reads.queryForObject("SELECT approval_status FROM taxido.driver_profile WHERE id=?",String.class,id);
        if(approval.equals("PENDING")) adminRequest("/admin/drivers/"+id+"/approve",null,200);
        else require(approval.equals("APPROVED"),"Existing demo driver is not approved; restore through ADMIN API explicitly");
        if(registration==null) return id;
        var cars=reads.queryForList("SELECT id FROM taxido.vehicle WHERE registration_number=?",UUID.class,registration);
        UUID car;
        if(cars.isEmpty()) {
            car=UUID.fromString(adminRequest("/admin/vehicles",Map.of("registrationNumber",registration,"brand","Synthetic","model","Persistent Demo","passengerCapacity",6,"category","ECONOMY"),201).get("vehicleId").asString());
        } else car=cars.getFirst();
        require(Boolean.TRUE.equals(reads.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM taxido.vehicle v JOIN taxido.vehicle_administration_audit a ON a.vehicle_id=v.id
              WHERE v.id=? AND a.operation='CREATE' AND a.actor_account_id=?
                AND v.brand='Synthetic' AND v.model='Persistent Demo' AND v.passenger_capacity=6 AND v.category='ECONOMY')
            """,Boolean.class,car,admin)),"Conflicting demo vehicle");
        String state=reads.queryForObject("SELECT approval_status FROM taxido.vehicle WHERE id=?",String.class,car);
        if(state.equals("PENDING")) adminRequest("/admin/vehicles/"+car+"/approve",null,200);
        else require(state.equals("APPROVED"),"Demo vehicle requires explicit ADMIN recovery");
        if(!Boolean.TRUE.equals(reads.queryForObject("SELECT active FROM taxido.vehicle WHERE id=?",Boolean.class,car))) {
            require(!exists("SELECT EXISTS(SELECT 1 FROM taxido.vehicle_administration_audit WHERE vehicle_id=? AND operation='ACTIVITY_CHANGED' AND new_active)",car),
                "Demo vehicle was explicitly deactivated");
            adminRequest("/admin/vehicles/"+car+"/activity",Map.of("active",true),200);
        }
        var fleets=reads.queryForList("SELECT id FROM taxido.fleet WHERE name='SYNTHETIC PERSISTENT DEMO'",UUID.class);
        require(fleets.size()<=1,"Ambiguous demo fleet");
        UUID fleet=fleets.isEmpty()?UUID.fromString(adminRequest("/admin/fleets",Map.of("name","SYNTHETIC PERSISTENT DEMO"),201).get("fleetId").asString()):fleets.getFirst();
        require(exists("SELECT EXISTS(SELECT 1 FROM taxido.fleet_audit WHERE fleet_id=? AND operation='CREATE' AND actor_account_id=?)",fleet,admin),
            "Conflicting demo fleet");
        if(!exists("SELECT EXISTS(SELECT 1 FROM taxido.fleet WHERE id=? AND active)",fleet)) {
            require(!exists("SELECT EXISTS(SELECT 1 FROM taxido.fleet_audit WHERE fleet_id=? AND operation='DEACTIVATE')",fleet),
                "Demo fleet was explicitly deactivated");
            adminRequest("/admin/fleets/"+fleet+"/activity",Map.of("active",true),200);
        }
        ensureLink("SELECT CASE WHEN ended_at IS NULL THEN fleet_id END FROM taxido.fleet_driver_affiliation WHERE driver_id=?",id,fleet,
            "/admin/fleets/"+fleet+"/drivers",Map.of("driverId",id));
        ensureLink("SELECT CASE WHEN ended_at IS NULL THEN fleet_id END FROM taxido.fleet_vehicle_affiliation WHERE vehicle_id=?",car,fleet,
            "/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",car));
        ensureLink("SELECT CASE WHEN ended_at IS NULL THEN vehicle_id END FROM taxido.driver_vehicle_assignment WHERE driver_id=?",id,car,
            "/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",car));
        return id;
    }
    UUID provisionResources(UUID operator,UUID primary,UUID secondary) throws Exception {
        admin=operator;
        UUID driver=driver(primary,"AUTO05C");
        driver(secondary,null);
        tariffs();
        return driver;
    }
    private boolean exists(String query,Object... args) {
        return Boolean.TRUE.equals(reads.queryForObject(query,Boolean.class,args));
    }
    private void ensureLink(String query,UUID subject,UUID target,String path,Object body) throws Exception {
        var current=reads.queryForList(query,UUID.class,subject);
        if(current.isEmpty()) adminRequest(path,body,201);
        else require(current.stream().filter(Objects::nonNull).toList().equals(List.of(target)),
            "Conflicting or previously ended demo assignment: "+path);
    }
    private void tariffs() throws Exception {
        var dates=reads.queryForList("""
                SELECT DISTINCT valid_from FROM taxido.pricing_tariff_version WHERE region_code IS NULL AND version_number=1
                """,java.sql.Timestamp.class);
        require(dates.size()<=1,"Demo tariff set has inconsistent validity");
        var validFrom=dates.isEmpty()?Instant.now().minusSeconds(60):dates.getFirst().toInstant();
        UUID draft=null;
        for(String category:TariffFixtures.CATEGORIES) {
            var existing=reads.queryForList("SELECT id FROM taxido.pricing_tariff_version WHERE region_code IS NULL AND vehicle_category=?",UUID.class,category);
            require(existing.size()<=1,"Ambiguous demo tariff: "+category);
            if(!existing.isEmpty()) {
                UUID id=existing.getFirst();
                require(exists("""
                    SELECT EXISTS(SELECT 1 FROM taxido.pricing_tariff_version WHERE id=? AND created_by=? AND version_number=1
                      AND per_km_net=1.5 AND outside_per_km_net=1.5 AND minimum_net=6 AND vat_percent=23
                      AND valid_until=TIMESTAMPTZ '2100-01-01 00:00:00+00' AND valid_from<=now())
                    """,id,admin),"Conflicting demo tariff: "+category);
                String state=reads.queryForObject("SELECT status FROM taxido.pricing_tariff_version WHERE id=?",String.class,id);
                if(state.equals("DRAFT")) draft=id;
                else require(state.equals("ACTIVE"),"Demo tariff was retired: "+category);
                continue;
            }
            var body=new LinkedHashMap<String,Object>(Map.of("versionNumber",1,"serviceType","TAXI","vehicleCategory",category,"currency","EUR",
                    "perKmNet",1.5,"outsidePerKmNet",1.5,"minimumNet",6,"vatPercent",23));
            body.put("validFrom",validFrom);body.put("validUntil",Instant.parse("2100-01-01T00:00:00Z"));
            draft=UUID.fromString(adminRequest("/admin/pricing/tariffs",body,201).get("id").asString());
        }
        if(draft!=null) adminRequest("/admin/pricing/tariffs/"+draft+"/activate",null,200);
    }
    private static void require(boolean condition,String message) {if(!condition) throw new IllegalStateException(message);}

    public static void main(String[] args) throws Exception {
        require("confirm-persistent-local-demo".equals(System.getenv("TAXIDO_PERSISTENT_DEMO")),"Explicit persistent local demo opt-in required");
        Path directory=Path.of(System.getenv("TAXIDO_LOCAL_DEMO_PRIVATE"));
        Path ready=Path.of(System.getenv("TAXIDO_NEXT_AUTH_READY"));
        var demo=new PersistentLocalDemo(directory);var stop=new CountDownLatch(1);
        boolean verify="yes".equals(System.getenv("TAXIDO_NEXT_FULL_DEMO"));
        if(verify) require(demo.reads.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)==0,"Full journey verification requires an unused persistent demo database");
        Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
        var control=HttpServer.create(new InetSocketAddress("127.0.0.1",18161),0);
        try(var matrix=new MatrixHttpStub()) {
            boolean google="confirm-local-google-demo".equals(System.getenv("TAXIDO_LOCAL_GOOGLE_DEMO"));
            require(!google || !verify,"Live Google is forbidden in synthetic journey verification");
            var builder=new SpringApplicationBuilder(TaxidoApplication.class);
            if(!google) builder.sources(PublicRideOptionsBrowserFixture.Configuration.class);
            if(verify) builder.sources(NextAuthBrowserFixture.Faults.class);
            demo.app=builder
                .profiles("demo","test").run("--spring.datasource.url="+JDBC,"--spring.datasource.password="+demo.secrets.get("TAXIDO_DEMO_APP_PASSWORD"),
                    "--server.address=127.0.0.1","--server.port=18160","--taxido.identity.web.development-http=false",
                    "--taxido.identity.google.enabled=false","--taxido.notifications.push.enabled=false","--taxido.notifications.push.registration-enabled=false",
                    "--taxido.identity.delivery-enabled=false","--spring.mail.host=127.0.0.1","--spring.mail.port=11026",
                    "--spring.mail.username=","--spring.mail.password=","--spring.mail.properties.mail.smtp.auth=false",
                    "--spring.mail.properties.mail.smtp.ssl.enable=false","--spring.mail.properties.mail.smtp.starttls.enable=false",
                    "--taxido.identity.verification.hmac-secret="+demo.secrets.get("hmacSecret"),
                    "--taxido.pricing.public.enabled=true","--taxido.pricing.public.verified-instance-count=1","--taxido.pricing.public.client-requests-per-minute=10",
                    "--taxido.earnings.demo.enabled=false",
                    "--taxido.earnings.demo.policy-version=DEMO01_SYNTHETIC","--taxido.earnings.demo.commission-rate="+demo.secrets.get("commissionRate"),
                    "--taxido.dispatch.offers.enabled=true","--taxido.dispatch.offers.worker-enabled=true",
                    "--taxido.bookings.search.enabled=true","--taxido.bookings.search.worker-enabled=true","--taxido.bookings.search.timeout=PT10M",
                    "--taxido.dispatch.automatic.enabled=true","--taxido.dispatch.automatic.worker-enabled=true",
                    "--taxido.dispatch.automatic.isolated-test=true","--taxido.dispatch.automatic.api-key=isolated-no-google-access",
                    "--taxido.dispatch.automatic.endpoint="+matrix.endpoint(),"--taxido.dispatch.automatic.poll-delay=PT0.2S",
                    "--taxido.dispatch.automatic.retry-backoff-min=PT0.2S","--taxido.dispatch.automatic.retry-backoff-max=PT2S",
                    "--taxido.bookings.search.poll-delay=PT0.2S","--taxido.dispatch.offers.poll-delay=PT0.2S");
            var accounts=new LinkedHashMap<String,UUID>();
            demo.admin=demo.account("pricing-admin@next-auth.example.test");demo.bootstrap(demo.admin);
            for(String name:verify?List.of("one","two","driver","driver-two"):List.of("one","driver","driver-two")) accounts.put(name,demo.account(name+"@next-auth.example.test"));
            UUID driver=demo.provisionResources(demo.admin,accounts.get("driver"),accounts.get("driver-two"));
            var evidence=new Demo01Fixture(new JdbcTemplate(new DriverManagerDataSource(JDBC,"taxido_migration",
                    demo.secrets.get("TAXIDO_DEMO_MIGRATION_PASSWORD"))),"taxido-persistent-demo-postgres-1");
            control.createContext("/",exchange->{
                try {
                    if(!exchange.getRequestMethod().equals("POST") || !demo.secrets.get("controlKey").equals(exchange.getRequestHeaders().getFirst("X-Fixture-Key"))) {exchange.sendResponseHeaders(403,-1);return;}
                    String action=exchange.getRequestURI().getPath();Object result;
                    if(action.equals("/stop")) {stop.countDown();result=Map.of("stopping",true);}
                    else if(action.equals("/demo01/identity")) result=evidence.control(action);
                    else if(verify && action.startsWith("/demo01/")) result=evidence.control(action);
                    else if(verify && action.equals("/pricing-reset-time")) result=Map.of("fixtureTime",Instant.now().toString());
                    else if(verify && action.equals("/booking-reset")) result=Map.of();
                    else {exchange.sendResponseHeaders(404,-1);return;}
                    byte[] bytes=demo.mapper.writeValueAsBytes(result);exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
                } catch(Exception failure) {exchange.sendResponseHeaders(500,-1);} finally {exchange.close();}
            });control.start();
            var databaseIdentity=(Map<?,?>)evidence.control("/demo01/identity");
            Files.writeString(ready,demo.mapper.writeValueAsString(Map.of("password",demo.secrets.get("password"),
                "controlKey",demo.secrets.get("controlKey"),"accounts",accounts,"backend","http://127.0.0.1:18160","control","http://127.0.0.1:18161",
                "migration",databaseIdentity.get("migration"),"publicRides",true,"email","driver@next-auth.example.test","otherEmail","driver-two@next-auth.example.test","driverId",driver)));
            System.out.println("PERSISTENT_LOCAL_DEMO_READY");stop.await();
        } finally {control.stop(1);if(demo.app!=null)demo.app.close();demo.http.close();Files.deleteIfExists(ready);}
    }
}
