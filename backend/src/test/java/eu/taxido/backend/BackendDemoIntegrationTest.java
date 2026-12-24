package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.LocalAdminBootstrap;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Executable synthetic HTTP scenario. Internal actions are explicit; no business SQL seeds or mocks. */
@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(GoPayTestConfiguration.class)
class BackendDemoIntegrationTest {
    private static final String APP_PASSWORD=UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String PROVISION_PASSWORD=UUID.randomUUID().toString();
    private static final GoogleRoutesMock ROUTING=new GoogleRoutesMock();
    private static Path coverage;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_demo_local").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCreateContainerCmdModifier(command->command.getHostConfig().withPortBindings(loopback(5432)))
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @Container static final GenericContainer<?> MAILPIT=new GenericContainer<>("axllent/mailpit:v1.32.0")
            .withExposedPorts(1025,8025)
            .withCreateContainerCmdModifier(command->command.getHostConfig().withPortBindings(loopback(1025),loopback(8025)))
            .waitingFor(Wait.forHttp("/readyz").forPort(8025));

    private static PortBinding loopback(int port) {
        return new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1",0),new ExposedPort(port));
    }

    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        var flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").schemas("taxido").createSchemas(false).cleanDisabled(true).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(71);
        flyway.validate();
        new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)).update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("71");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"demo-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"SYNTHETIC_DEMO_ONLY_NOT_REAL_COVERAGE","cells":[
                {"regionCode":"DEMO","municipalityCode":"DEMO_CITY","minLatitude":48,"maxLatitude":49,
                "minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username",()->"taxido_app");
        registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("server.address",()->"127.0.0.1");
        registry.add("spring.mail.host",MAILPIT::getHost);
        registry.add("spring.mail.port",()->MAILPIT.getMappedPort(1025));
        // A deterministic real delivery tick, not a mocked mail sender or SQL verification shortcut.
        registry.add("taxido.identity.delivery-enabled",()->false);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");

        registry.add("taxido.bookings.search.enabled",()->true);
        registry.add("taxido.bookings.search.timeout",()->"PT10M");
        ROUTING.configure(registry,coverage);
    }

    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate runtime;
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired private DispatchService dispatch;
    @Autowired private DriverService drivers;
    @Autowired private IdentityRepository identities;
    @Autowired private TokenSecrets tokens;
    @Autowired private IdentityEmailDispatcher delivery;
    @LocalServerPort private int port;
    private Actor admin,customer,other,driver,stranger;
    private UUID driverId,vehicleId;

    @AfterAll static void cleanup() throws Exception {
        ROUTING.close();
        if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}
    }

    @Test void cleanDatabaseRegistrationToCompleteCapacityReuseAndSuspendedDriverAbort() throws Exception {
        stage("A: clean V1-V20 DB, real HTTP registration, SMTP verification and isolated ADMIN provisioning");
        assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
        for(var container:List.of(POSTGRES,MAILPIT)) {
            for(int exposed:container.getExposedPorts()) {
                var bindings=container.getContainerInfo().getNetworkSettings().getPorts().getBindings().get(new ExposedPort(exposed));
                assertThat(bindings).isNotEmpty();
                for(var binding:bindings) assertThat(binding.getHostIp()).isEqualTo("127.0.0.1");
            }
        }
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_account",Integer.class)).isZero();
        admin=register("demo-admin");
        provisionAdmin();
        assertThat(get("/api/v1/auth/me",admin,200).get("roles").toString()).contains("ADMIN");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit WHERE source='LOCAL_BOOTSTRAP'",Integer.class)).isEqualTo(1);
        customer=register("demo-customer");other=register("demo-other");driver=register("demo-driver");stranger=register("demo-stranger");
        post("/api/v1/customers/me",Map.of("firstName","Synthetic","lastName","Demo","phoneNumber","+999123456789"),customer,null,201);
        post("/api/v1/customers/me",Map.of("firstName","Synthetic","lastName","Other","phoneNumber","+999123456780"),other,null,201);
        prepareDriverAndFleet();
        createTariff();

        stage("B-C: synthetic Google Routes quote, immutable booking, ownership and idempotency");
        UUID first=createBooking();String snapshot=bookingSnapshot(first);String quote=quoteSnapshot(first);
        assertThat(get("/api/v1/bookings/"+first,other,404).get("status").asInt()).isEqualTo(404);
        String tampered=key();
        post("/api/v1/payment-intents",Map.of("intentId",tampered,"quoteId",quoteId(first),"grossTotal",0),customer,tampered,400);
        post("/api/v1/bookings",Map.of("quoteId",quoteId(first)),customer,key(),403);
        request("PATCH","/api/v1/bookings/"+first,Map.of("grossTotal",0),customer,null,null,403);

        stage("D-E: trusted DispatchService.offer, HTTP acceptance and active reservation");
        var offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,first,driverId);
        assertThat(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,first,driverId).offerId()).isEqualTo(offer.offerId());
        String offerPath="/api/v1/drivers/me/offers/"+offer.offerId();
        get(offerPath,stranger,404);post(offerPath+"/accept",Map.of(),stranger,null,404);
        var accepted=post(offerPath+"/accept",Map.of(),driver,null,200);
        assertThat(post(offerPath+"/accept",Map.of(),driver,null,200)).isEqualTo(accepted);
        assertThat(accepted.get("driverId").asString()).isEqualTo(driverId.toString());
        assertThat(accepted.get("vehicleId").asString()).isEqualTo(vehicleId.toString());
        assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,offer.offerId())).isEqualTo("ACCEPTED");
        assertPhase(first,"ASSIGNED","ACTIVE");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,first)).isEqualTo(1);
        post(lifecycle(first,"complete"),Map.of(),stranger,null,404);
        request("POST","/api/v1/drivers/me/reservations/"+first+"/release",Map.of(),driver,null,null,403);

        stage("F-H: HTTP arrival, start, complete; release receipt and unchanged price");
        advance(first);
        var completed=post(lifecycle(first,"complete"),Map.of(),driver,null,200);
        assertThat(post(lifecycle(first,"complete"),Map.of(),driver,null,200)).isEqualTo(completed);
        assertPhase(first,"COMPLETED","RELEASED");
        assertRelease(first,"RIDE_COMPLETED",driver.id());
        assertSnapshots(first,snapshot,quote);
        assertHistory(first,List.of("CREATE","ASSIGN","ARRIVE","START","COMPLETE"));
        assertThat(completed.get("completedAt").asString()).isNotBlank();
        get("/api/v1/drivers/me/active-booking",driver,404);

        stage("I + recovery: same committed capacity reused; suspend then ADMIN ABORT");
        UUID second=createBooking();String secondSnapshot=bookingSnapshot(second),secondQuote=quoteSnapshot(second);
        var secondOffer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,second,driverId);
        post("/api/v1/drivers/me/offers/"+secondOffer.offerId()+"/accept",Map.of(),driver,null,200);
        assertPhase(second,"ASSIGNED","ACTIVE");
        // A replay of the old completion must never release this new reservation.
        assertThat(post(lifecycle(first,"complete"),Map.of(),driver,null,200)).isEqualTo(completed);
        assertPhase(second,"ASSIGNED","ACTIVE");
        advance(second);
        var receipts=runtime.queryForList("SELECT to_jsonb(a)::text FROM taxido.booking_transition_audit a WHERE booking_id=? ORDER BY id",String.class,second);
        String acceptedReceipt=runtime.queryForObject("SELECT to_jsonb(o)::text FROM taxido.dispatch_offer o WHERE id=?",String.class,secondOffer.offerId());
        post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Synthetic demo recovery"),admin,null,200);
        post(lifecycle(second,"complete"),Map.of(),driver,null,409);
        post("/api/v1/admin/bookings/"+second+"/abort",Map.of("reasonCode","DRIVER_UNAVAILABLE"),admin,key(),404);
        HistoricalRideFixture.abort(new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)),second,admin.id());
        assertPhase(second,"ABORTED","RELEASED");
        assertRelease(second,"RIDE_ABORTED",admin.id());assertSnapshots(second,secondSnapshot,secondQuote);
        assertHistory(second,List.of("CREATE","ASSIGN","ARRIVE","START","ABORT"));
        assertThat(runtime.queryForList("SELECT to_jsonb(a)::text FROM taxido.booking_transition_audit a WHERE booking_id=? AND operation<>'ABORT' ORDER BY id",String.class,second)).isEqualTo(receipts);
        assertThat(runtime.queryForObject("SELECT to_jsonb(o)::text FROM taxido.dispatch_offer o WHERE id=?",String.class,secondOffer.offerId())).isEqualTo(acceptedReceipt);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ABORT' AND actor_type='ADMIN' AND actor_account_id=? AND octet_length(idempotency_key_hash)=32 AND octet_length(request_hash)=32",Integer.class,second,admin.id())).isEqualTo(1);
        assertThat(get("/api/v1/admin/drivers/"+driverId,admin,200).get("approvalStatus").asString()).isEqualTo("SUSPENDED");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isZero();
        assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,createBooking(),driverId)).isInstanceOf(eu.taxido.backend.drivers.application.DriverException.class);

        stage("Security: unchanged runtime ACL, CSRF, live session and ADMIN authority");
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.identity_account_role(account_id,role) VALUES (?,'ADMIN')",customer.id())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(runtime.queryForObject("SELECT has_function_privilege(current_user,'taxido.bootstrap_initial_admin(text)','EXECUTE')",Boolean.class)).isFalse();
        request("POST","/api/v1/web/auth/login",Map.of("email","demo-admin@example.test","password",UUID.randomUUID().toString()),null,null,null,403);
        request("POST","/api/v1/payment-intents",Map.of(),null,null,null,403);
        request("POST",lifecycle(first,"complete"),Map.of(),driver,null,"TAXIDO_DEV_SESSION="+driver.token(),400);
        for(String path:List.of("/api/v1/admin/debugOffer","/api/v1/admin/forceAssign","/api/v1/admin/bypassEligibility")) {
            post(path,Map.of(),admin,null,404);
        }
        post("/api/v1/auth/logout",null,admin,null,204);
        post("/api/v1/admin/bookings/"+second+"/abort",Map.of("reasonCode","DRIVER_UNAVAILABLE"),admin,key(),401);
        for(Actor actor:List.of(customer,other,driver,stranger)) {
            post("/api/v1/auth/logout",null,actor,null,204);get("/api/v1/auth/me",actor,401);
        }
        assertThat(ROUTING.calls.get()).isGreaterThanOrEqualTo(3);
        long calls=ROUTING.calls.get();
        assertThat(runtime.queryForList("SELECT reserved_units FROM taxido.google_usage_counter",Long.class)).containsExactly(calls,calls);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT'",Long.class)).isZero();
        stage("PASS: synthetic HTTP complete + capacity reuse + ADMIN abort. Containers/context close after class.");
    }

    private Actor register(String name) throws Exception {
        String email=name+"@example.test",password=UUID.randomUUID().toString();
        post("/api/v1/auth/register",Map.of("email",email,"password",password),null,null,202);
        post("/api/v1/auth/login",Map.of("email",email,"password",password),null,null,401);
        assertThat(delivery.deliverNext()).as("real SMTP delivery tick").isTrue();
        var mail=mailLatest();
        var match=Pattern.compile("(?m)^([0-9]{6})\\r?$").matcher(mail.get("Text").asString());
        assertThat(match.find()).as("Mailpit contains a verification code").isTrue();
        post("/api/v1/auth/verify-email",Map.of("email",email,"code",match.group(1)),null,null,204);
        var login=post("/api/v1/auth/login",Map.of("email",email,"password",password),null,null,200);
        var temporary=new Actor(null,login.get("accessToken").asString());
        var principal=get("/api/v1/auth/me",temporary,200);
        assertThat(principal.get("email").asString()).isEqualTo(email);
        assertThat(principal.get("roles").toString()).contains("CUSTOMER").doesNotContain("ADMIN","DRIVER");
        return new Actor(UUID.fromString(principal.get("accountId").asString()),temporary.token());
    }

    private void provisionAdmin() throws Exception {
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());var statement=connection.createStatement()) {
            statement.execute("CREATE ROLE taxido_demo_provisioner LOGIN PASSWORD '"+PROVISION_PASSWORD+"' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS IN ROLE taxido_admin_provisioner");
        }
        try (var loopback = new LoopbackTestDatabase(POSTGRES.getHost(), POSTGRES.getMappedPort(5432))) {
            var environment=Map.of("TAXIDO_LOCAL_ADMIN_BOOTSTRAP","confirm-local-initial-admin","TAXIDO_LOCAL_ADMIN_EMAIL","demo-admin@example.test",
                    "TAXIDO_DB_NAME",POSTGRES.getDatabaseName(),"TAXIDO_DB_PORT",Integer.toString(loopback.port()),
                    "TAXIDO_ADMIN_PROVISIONING_USERNAME","taxido_demo_provisioner","TAXIDO_ADMIN_PROVISIONING_PASSWORD",PROVISION_PASSWORD);
            assertThat(LocalAdminBootstrap.bootstrap(environment)).isEqualTo(admin.id());
            assertThatThrownBy(()->LocalAdminBootstrap.bootstrap(environment)).isInstanceOf(IllegalStateException.class);
        }
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());var statement=connection.createStatement()) {
            statement.execute("ALTER ROLE taxido_demo_provisioner NOLOGIN");
        }
        assertThatThrownBy(()->java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_demo_provisioner",PROVISION_PASSWORD)).isInstanceOf(java.sql.SQLException.class);
    }

    private void prepareDriverAndFleet() throws Exception {
        String driverPath="/api/v1/admin/drivers";
        driverId=UUID.fromString(post(driverPath,Map.of("accountId",driver.id()),admin,null,201).get("driverId").asString());
        post(driverPath+"/"+driverId+"/approve",null,admin,null,200);
        post(driverPath,Map.of("accountId",stranger.id()),admin,null,201);
        vehicleId=UUID.fromString(post("/api/v1/admin/vehicles",Map.of("registrationNumber","DEMO001","brand","Synthetic","model","Demo","passengerCapacity",4,"category","ECONOMY"),admin,null,201).get("vehicleId").asString());
        post("/api/v1/admin/vehicles/"+vehicleId+"/approve",null,admin,null,200);
        post("/api/v1/admin/vehicles/"+vehicleId+"/activity",Map.of("active",true),admin,null,200);
        String fleet=post("/api/v1/admin/fleets",Map.of("name","SYNTHETIC DEMO ONLY"),admin,null,201).get("fleetId").asString();
        post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",true),admin,null,200);
        post("/api/v1/admin/fleets/"+fleet+"/drivers",Map.of("driverId",driverId),admin,null,201);
        post("/api/v1/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",vehicleId),admin,null,201);
        post(driverPath+"/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null,201);
        var principal=identities.authenticate(tokens.hash(admin.token()),Instant.now()).orElseThrow();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,
                principal.roles().stream().map(role->new SimpleGrantedAuthority("ROLE_"+role.name())).toList()));
        try {drivers.setOnline(driverId,true);}finally {SecurityContextHolder.clearContext();}
        assertThat(drivers.dispatchCandidate(driverId).eligible()).isTrue();
    }

    private void createTariff() throws Exception {
        var draft=new HashMap<String,Object>();draft.put("versionNumber",1);draft.put("serviceType","TAXI");
        draft.put("vehicleCategory","ECONOMY");draft.put("currency","EUR");draft.put("perKmNet",1);draft.put("outsidePerKmNet",1);
        draft.put("minimumNet",0);draft.put("vatPercent",23);draft.put("validFrom",Instant.now().minusSeconds(60));draft.put("validUntil",Instant.now().plusSeconds(3600));
        String id=TariffFixtures.drafts(draft,body->post("/api/v1/admin/pricing/tariffs",body,admin,null,201).get("id").asString());
        post("/api/v1/admin/pricing/tariffs/"+id+"/activate",null,admin,null,200);
    }

    private UUID createBooking() throws Exception {
        var quote=post("/api/v1/quotes",Map.of("pickup",Map.of("latitude",48.1,"longitude",17.1),"dropoff",Map.of("latitude",48.3,"longitude",17.3),
                "serviceType","TAXI","vehicleCategory","ECONOMY"),customer,null,201);
        assertThat(quote.get("route").get("distanceMeters").asInt()).isEqualTo(1000);
        String key=key();var body=Map.of("intentId",key,"quoteId",quote.get("quoteId").asString());
        post("/api/v1/payment-intents",body,customer,key,200);
        var worker=app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class);worker.runBatch();worker.runBatch();
        var intent=post("/api/v1/payment-intents",body,customer,key,200);
        assertThat(post("/api/v1/payment-intents",body,customer,key,200)).isEqualTo(intent);
        var booking=get("/api/v1/bookings/"+intent.get("bookingId").asString(),customer,200);
        assertThat(booking.get("status").asString()).isEqualTo("SEARCHING");
        assertThat(booking.get("quoteId").asString()).isEqualTo(quote.get("quoteId").asString());
        assertThat(booking.get("price").get("grossTotal").decimalValue()).isEqualByComparingTo("1.23");
        UUID id=UUID.fromString(booking.get("bookingId").asString());
        assertThat(runtime.queryForObject("SELECT owner_account_id FROM taxido.booking WHERE id=?",UUID.class,id)).isEqualTo(customer.id());
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_stop WHERE booking_id=?",Integer.class,id)).isEqualTo(2);
        return id;
    }

    private void advance(UUID id) throws Exception {
        var arrived=post(lifecycle(id,"arrive"),ArrivalFixture.MANUAL,driver,null,200);assertPhase(id,"ARRIVED","ACTIVE");
        assertThat(post(lifecycle(id,"arrive"),ArrivalFixture.MANUAL,driver,null,200)).isEqualTo(arrived);
        var started=post(lifecycle(id,"start"),Map.of(),driver,null,200);assertPhase(id,"IN_PROGRESS","ACTIVE");
        assertThat(post(lifecycle(id,"start"),Map.of(),driver,null,200)).isEqualTo(started);
        assertThat(Instant.parse(started.get("startedAt").asString())).isAfterOrEqualTo(Instant.parse(arrived.get("arrivedAt").asString()));
    }
    private void assertPhase(UUID id,String state,String reservation) throws Exception {
        assertThat(get("/api/v1/bookings/"+id,customer,200).get("status").asString()).isEqualTo(state);
        assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,id)).isEqualTo(reservation);
        if(reservation.equals("ACTIVE")) assertThat(get("/api/v1/drivers/me/active-booking",driver,200).get("bookingId").asString()).isEqualTo(id.toString());
    }
    private void assertRelease(UUID id,String reason,UUID actor) {
        assertThat(runtime.queryForObject("SELECT release_reason FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,id)).isEqualTo(reason);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_release_audit WHERE booking_id=? AND actor_account_id=? AND reason_code=?",Integer.class,id,actor,reason)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT r.released_at=coalesce(b.completed_at,b.aborted_at) AND r.released_at>=b.started_at FROM taxido.dispatch_capacity_reservation r JOIN taxido.booking b ON b.id=r.booking_id WHERE b.id=?",Boolean.class,id)).isTrue();
    }
    private void assertHistory(UUID id,List<String> operations) {
        assertThat(runtime.queryForList("SELECT operation FROM taxido.booking_transition_audit WHERE booking_id=?",String.class,id)).containsExactlyInAnyOrderElementsOf(operations);
        assertThat(runtime.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,id)).isNull();
        assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='CREATE'",UUID.class,id)).isEqualTo(customer.id());
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation IN ('ASSIGN','ARRIVE','START') AND actor_account_id=? AND actor_driver_id=?",Integer.class,id,driver.id(),driverId)).isEqualTo(3);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.new_state='ACCEPTED'",Integer.class,id)).isEqualTo(1);
    }
    private String bookingSnapshot(UUID id) {
        return runtime.queryForObject("SELECT (to_jsonb(b)-ARRAY['status','arrived_at','started_at','completed_at','aborted_at','capacity_released_at','arrival_audit_booking_id','arrival_audit_operation','start_audit_booking_id','start_audit_operation','completion_audit_booking_id','completion_audit_operation','abort_audit_booking_id','abort_audit_operation'])::text FROM taxido.booking b WHERE id=?",String.class,id);
    }
    private UUID quoteId(UUID id) {return runtime.queryForObject("SELECT quote_id FROM taxido.booking WHERE id=?",UUID.class,id);}
    private String quoteSnapshot(UUID id) {return runtime.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q WHERE id=?",String.class,quoteId(id));}
    private void assertSnapshots(UUID id,String snapshot,String quote) throws Exception {
        assertThat(bookingSnapshot(id)).isEqualTo(snapshot);assertThat(quoteSnapshot(id)).isEqualTo(quote);
        var result=get("/api/v1/bookings/"+id,customer,200);
        assertThat(result.get("price").get("grossTotal").decimalValue()).isEqualByComparingTo("1.23");
        assertThat(result.has("paymentMethod")).isFalse();
        assertThat(result.toString()).doesNotContain("PAID","paymentStatus");
        assertThat(result.get("payment").get("status").asString()).isEqualTo("AUTHORIZED");assertThat(result.get("payment").get("settledAt").isNull()).isTrue();
    }
    private JsonNode mailLatest() throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://"+MAILPIT.getHost()+":"+MAILPIT.getMappedPort(8025)+"/api/v1/message/latest")).timeout(Duration.ofSeconds(20)).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);return mapper.readTree(response.body());
        }
    }
    private JsonNode get(String path,Actor actor,int status) throws Exception {return request("GET",path,null,actor,null,null,status);}
    private JsonNode post(String path,Object body,Actor actor,String key,int status) throws Exception {return request("POST",path,body,actor,key,null,status);}
    private JsonNode request(String method,String path,Object body,Actor actor,String key,String cookie,int status) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(actor!=null) builder.header("Authorization","Bearer "+actor.token());
        if(key!=null) builder.header("Idempotency-Key",key);if(cookie!=null) builder.header("Cookie",cookie);
        if(body!=null) builder.header("Content-Type","application/json");
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            // Never emit request/response bodies, passwords, mail tokens or session headers.
            System.out.println("DEMO HTTP "+method+" "+path+" -> "+response.statusCode());
            assertThat(response.statusCode()).as(method+" "+path).isEqualTo(status);
            return response.body().isBlank()?mapper.nullNode():mapper.readTree(response.body());
        }
    }
    private String lifecycle(UUID id,String action) {return "/api/v1/drivers/me/bookings/"+id+"/"+action;}
    private String key() {return UUID.randomUUID().toString();}
    private void stage(String message) {System.out.println("DEMO "+message);}
    private record Actor(UUID id,String token) {@Override public String toString() {return "Actor[id="+id+"]";}}
}
