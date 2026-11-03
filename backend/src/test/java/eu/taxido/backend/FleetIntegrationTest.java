package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.fleet.application.FleetPolicy;
import eu.taxido.backend.fleet.application.FleetService;
import eu.taxido.backend.fleet.repository.FleetRepository;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class FleetIntegrationTest {
    private static final String PASSWORD="Fleet-integration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/fleets";
    private static final String ADMIN="/api/v1/admin/fleets";
    @Container static final PostgreSQLContainer POSTGRES=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_fleet_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    private static Flyway flyway;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("7").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(21);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
    }
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private FleetPolicy policy;
    @Autowired private FleetService fleets;
    @Autowired private DriverService drivers;
    @Autowired private IdentityRepository identities;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private FleetRepository repository;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,manager,otherManager,customer,driver;
    private UUID first,second,managerMembership;
    private String passwordHash;
    private final Map<String,String> jar=new LinkedHashMap<>();

    @BeforeEach void fixture() {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.fleet CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.vehicle CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        passwordHash=passwords.encode(PASSWORD);jar.clear();
        admin=seed("admin@example.test","ADMIN");manager=seed("manager@example.test","CUSTOMER");
        otherManager=seed("other-manager@example.test","CUSTOMER");customer=seed("member@example.test","CUSTOMER");driver=seed("driver@example.test","DRIVER");
        first=fixtureFleet("First fleet");second=fixtureFleet("Second fleet");
        managerMembership=fixtureManager(first,manager);fixtureManager(second,otherManager);
    }
    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @Test void administratorCreatesInactiveFleetAndAudit() throws Exception {
        var response=post(ADMIN,Map.of("name","  New fleet  "),admin);
        assertThat(response.statusCode()).isEqualTo(201);
        var body=tree(response);assertThat(body.get("active").asBoolean()).isFalse();assertThat(body.get("name").asString()).isEqualTo("New fleet");
        assertThat(response.headers().firstValue("location")).contains(API+"/"+body.get("fleetId").asString());
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.fleet_audit",UUID.class)).isEqualTo(admin.id());
        assertThat(get(API+"/"+body.get("fleetId").asString(),admin).statusCode()).isEqualTo(200);
    }

    @ParameterizedTest @ValueSource(strings={"customer","manager","driver"})
    void ordinaryGlobalRolesAndScopedManagerCannotCreateFleet(String who) throws Exception {
        Actor actor=switch(who) {case "manager"->manager;case "driver"->driver;default->customer;};
        assertThat(post(ADMIN,Map.of("name","Forbidden"),actor).statusCode()).isEqualTo(403);
        assertThat(count("fleet")).isEqualTo(2);assertThat(count("fleet_audit")).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"", "  ", "bad\nname"})
    void fleetCreationRejectsInvalidName(String name) throws Exception {
        assertThat(post(ADMIN,Map.of("name",name),admin).statusCode()).isEqualTo(400);
        assertThat(post(ADMIN,Map.of("name","x".repeat(161)),admin).statusCode()).isEqualTo(400);
        assertThat(count("fleet")).isEqualTo(2);
    }

    @Test void managerGrantIsScopedAndDoesNotChangeGlobalRoles() throws Exception {
        var response=post(ADMIN+"/"+second+"/managers",Map.of("accountId",customer.id()),admin);
        assertThat(response.statusCode()).isEqualTo(200);assertThat(tree(response).get("role").asString()).isEqualTo("MANAGER");
        assertThat(get(API+"/"+second,customer).statusCode()).isEqualTo(200);
        assertThat(get(API+"/"+first,customer).statusCode()).isEqualTo(404);
        assertThat(runtime.queryForList("SELECT role FROM taxido.identity_account_role WHERE account_id=?",String.class,customer.id())).containsExactly("CUSTOMER");
        assertThat(post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),customer).statusCode()).isEqualTo(403);
    }

    @Test void managerSeesOnlyOwnFleetAndAdminSeesAll() throws Exception {
        assertThat(get(API+"/"+first,manager).statusCode()).isEqualTo(200);
        var rows=tree(get(API,manager)).get("items");assertThat(rows.size()).isEqualTo(1);
        assertThat(rows.get(0).get("fleetId").asString()).isEqualTo(first.toString());
        assertThat(tree(get(API,admin)).get("items").size()).isEqualTo(2);
        assertThat(tree(get(API,customer)).get("items").isEmpty()).isTrue();
        assertThat(get(API+"/"+first,customer).statusCode()).isEqualTo(404);
        assertThat(get(API+"/"+first,null).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest @ValueSource(strings={"", "/members", "/drivers", "/vehicles", "/audit"})
    void changingFleetUuidNeverExposesOtherTenantData(String suffix) throws Exception {
        var foreign=get(API+"/"+second+suffix,manager);var absent=get(API+"/"+UUID.randomUUID()+suffix,manager);
        assertThat(foreign.statusCode()).isEqualTo(404);assertThat(absent.statusCode()).isEqualTo(404);
        assertThat(foreign.body()).isEqualTo(absent.body()).doesNotContain("Second fleet",otherManager.id().toString());
    }

    @Test void revokeManagerImmediatelyInvalidatesExistingBearerSession() throws Exception {
        assertThat(get(API+"/"+first,manager).statusCode()).isEqualTo(200);
        assertThat(post(ADMIN+"/"+first+"/managers/"+manager.id()+"/revoke",reason(),admin).statusCode()).isEqualTo(204);
        assertThat(get(API+"/"+first,manager).statusCode()).isEqualTo(404);
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager).statusCode()).isEqualTo(404);
        assertThat(runtime.queryForObject("SELECT ended_at IS NOT NULL FROM taxido.fleet_membership WHERE id=?",Boolean.class,managerMembership)).isTrue();
        assertThat(tree(get(API,manager)).get("items").isEmpty()).isTrue();
    }

    @Test void deactivationBlocksManagerAndOperationalContextWithoutDeletingHistory() throws Exception {
        var d=onboard(driver);var v=vehicle("BA123AB");affiliate(first,"drivers","driverId",d);affiliate(first,"vehicles","vehicleId",v);
        assertThat(policy.operationalContext(UUID.fromString(d),UUID.fromString(v)).allowed()).isTrue();
        assertThat(post(ADMIN+"/"+first+"/activity",Map.of("active",false,"reason","Temporary review."),admin).statusCode()).isEqualTo(200);
        assertThat(get(API+"/"+first,manager).statusCode()).isEqualTo(404);
        assertThat(get(API+"/"+first,admin).statusCode()).isEqualTo(200);
        assertThat(policy.operationalContext(UUID.fromString(d),UUID.fromString(v)).allowed()).isFalse();
        assertThat(count("fleet_driver_affiliation")).isEqualTo(1);
        assertThat(post(ADMIN+"/"+first+"/activity",Map.of("active",true),admin).statusCode()).isEqualTo(200);
        assertThat(get(API+"/"+first,manager).statusCode()).isEqualTo(200);
    }

    @Test void adminCanConfigureInactiveFleetButManagerCannotActivateIt() throws Exception {
        assertThat(post(ADMIN+"/"+first+"/activity",Map.of("active",false),admin).statusCode()).isEqualTo(400);
        assertThat(post(ADMIN+"/"+first+"/activity",Map.of("active",false,"reason","Review."),admin).statusCode()).isEqualTo(200);
        assertThat(post(ADMIN+"/"+first+"/activity",Map.of("active",true),manager).statusCode()).isEqualTo(403);
        assertThat(post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),admin).statusCode()).isEqualTo(200);
        assertThat(get(API+"/"+first,customer).statusCode()).isEqualTo(404);
    }

    @Test void managerManagesOnlyOrdinaryMembershipsAndHistoryIsRetained() throws Exception {
        var added=post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager);assertThat(added.statusCode()).isEqualTo(201);
        String id=tree(added).get("membershipId").asString();
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager).statusCode()).isEqualTo(409);
        assertThat(get(API+"/"+first,customer).statusCode()).isEqualTo(404);
        assertThat(post(API+"/"+first+"/members/"+id+"/end",reason(),manager).statusCode()).isEqualTo(204);
        assertThat(tree(get(API+"/"+first+"/members",manager)).get("items").size()).isEqualTo(1);
        assertThat(tree(get(API+"/"+first+"/members?history=true",manager)).get("items").size()).isEqualTo(2);
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager).statusCode()).isEqualTo(201);
        assertThat(count("fleet_membership")).isEqualTo(4);
        assertThat(post(API+"/"+first+"/members/"+managerMembership+"/end",reason(),manager).statusCode()).isEqualTo(403);
    }

    @Test void managerCannotModifyForeignMembershipEvenThroughOwnFleetUrl() throws Exception {
        var member=tree(post(API+"/"+second+"/members",Map.of("accountId",customer.id()),otherManager)).get("membershipId").asString();
        assertThat(post(API+"/"+first+"/members/"+member+"/end",reason(),manager).statusCode()).isEqualTo(404);
        assertThat(post(API+"/"+second+"/members/"+member+"/end",reason(),manager).statusCode()).isEqualTo(404);
        assertThat(runtime.queryForObject("SELECT ended_at IS NULL FROM taxido.fleet_membership WHERE id=?",Boolean.class,UUID.fromString(member))).isTrue();
    }

    @Test void memberPromotionPreservesHistoryAndRevocationCannotBeSelfReversed() throws Exception {
        var original=post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager);
        assertThat(original.statusCode()).isEqualTo(201);
        assertThat(post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),admin).statusCode()).isEqualTo(200);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.fleet_membership WHERE account_id=?",Integer.class,customer.id())).isEqualTo(2);
        assertThat(post(ADMIN+"/"+first+"/managers/"+customer.id()+"/revoke",reason(),admin).statusCode()).isEqualTo(204);
        assertThat(post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),customer).statusCode()).isEqualTo(403);
    }

    @ParameterizedTest @ValueSource(strings={"PENDING_VERIFICATION","DISABLED"})
    void membershipsAndManagerGrantsRequireVerifiedActiveAccount(String state) throws Exception {
        migration.update("UPDATE taxido.identity_account SET state=?,email_verified_at=NULL WHERE id=?",state,customer.id());
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager).statusCode()).isEqualTo(400);
        assertThat(post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),admin).statusCode()).isEqualTo(400);
    }

    @Test void standaloneDriverAndVehicleContinueWorkingWithoutFleet() throws Exception {
        var d=readyDriver(driver);var v=readyVehicle("BA123AB");
        assertThat(assign(d,v).statusCode()).isEqualTo(201);
        var context=policy.operationalContext(UUID.fromString(d),UUID.fromString(v));
        assertThat(context.allowed()).isTrue();assertThat(context.driverFleetId()).isNull();assertThat(context.vehicleFleetId()).isNull();
        assertThat(get("/api/v1/drivers/me",driver).statusCode()).isEqualTo(200);
    }

    @Test void pendingDriverAndVehicleCanAffiliateButMembershipNeverApprovesThem() throws Exception {
        var d=onboard(driver);var v=vehicle("BA123AB");affiliate(first,"drivers","driverId",d);affiliate(first,"vehicles","vehicleId",v);
        assertThat(assign(d,v).statusCode()).isEqualTo(409);
        assertThat(runtime.queryForObject("SELECT approval_status FROM taxido.driver_profile",String.class)).isEqualTo("PENDING");
        assertThat(runtime.queryForObject("SELECT approval_status FROM taxido.vehicle",String.class)).isEqualTo("PENDING");
        assertThat(runtime.queryForObject("SELECT online FROM taxido.driver_profile",Boolean.class)).isFalse();
        assertThat(runtime.queryForObject("SELECT active FROM taxido.vehicle",Boolean.class)).isFalse();
    }

    @Test void vehicleApprovalAndDriverApprovalAreStillEnforcedSeparately() throws Exception {
        var d=readyDriver(driver);var v=vehicle("BA123AB");affiliate(first,"drivers","driverId",d);affiliate(first,"vehicles","vehicleId",v);
        assertThat(assign(d,v).statusCode()).isEqualTo(409);
        post("/api/v1/admin/vehicles/"+v+"/approve",null,admin);post("/api/v1/admin/vehicles/"+v+"/activity",Map.of("active",true),admin);
        post("/api/v1/admin/drivers/"+d+"/suspend",reason(),admin);
        assertThat(assign(d,v).statusCode()).isEqualTo(409);
    }

    @Test void managerReadsOwnResourcesAndCannotClaimAnyResources() throws Exception {
        var d=onboard(driver);var v=vehicle("BA123AB");affiliate(first,"drivers","driverId",d);affiliate(first,"vehicles","vehicleId",v);
        var ds=tree(get(API+"/"+first+"/drivers",manager)).get("items");var vs=tree(get(API+"/"+first+"/vehicles",manager)).get("items");
        assertThat(ds.get(0).get("driver").get("driverId").asString()).isEqualTo(d);
        assertThat(vs.get(0).get("vehicle").get("registrationNumber").asString()).isEqualTo("BA123AB");
        for(UUID fleet:List.of(first,second)) {
            assertThat(post(ADMIN+"/"+fleet+"/drivers",Map.of("driverId",d),manager).statusCode()).isEqualTo(403);
            assertThat(post(ADMIN+"/"+fleet+"/vehicles",Map.of("vehicleId",v),manager).statusCode()).isEqualTo(403);
        }
        assertThat(get("/api/v1/admin/drivers/"+d,manager).statusCode()).isEqualTo(403);
        assertThat(post("/api/v1/admin/vehicles/"+v+"/approve",null,manager).statusCode()).isEqualTo(403);
    }

    @Test void onlySharedActiveFleetOrFullyIndependentPairMayBeAssigned() throws Exception {
        var d=readyDriver(driver);var v=readyVehicle("BA123AB");affiliate(first,"drivers","driverId",d);
        assertThat(assign(d,v).statusCode()).isEqualTo(409);
        String other=affiliate(second,"vehicles","vehicleId",v);
        assertThat(assign(d,v).statusCode()).isEqualTo(409);
        assertThat(post(API+"/"+second+"/vehicles/"+other+"/end",reason(),otherManager).statusCode()).isEqualTo(204);
        affiliate(first,"vehicles","vehicleId",v);assertThat(assign(d,v).statusCode()).isEqualTo(201);
    }

    @Test void affiliationCannotMoveWhileDriverVehicleAssignmentIsOpen() throws Exception {
        var d=readyDriver(driver);var v=readyVehicle("BA123AB");String da=affiliate(first,"drivers","driverId",d),va=affiliate(first,"vehicles","vehicleId",v);
        assertThat(assign(d,v).statusCode()).isEqualTo(201);
        assertThat(post(API+"/"+first+"/drivers/"+da+"/end",reason(),manager).statusCode()).isEqualTo(409);
        assertThat(post(API+"/"+first+"/vehicles/"+va+"/end",reason(),manager).statusCode()).isEqualTo(409);
        assertThat(post("/api/v1/admin/drivers/"+d+"/vehicle-assignments/current/end",null,admin).statusCode()).isEqualTo(204);
        assertThat(post(API+"/"+first+"/drivers/"+da+"/end",reason(),manager).statusCode()).isEqualTo(204);
        assertThat(post(API+"/"+first+"/vehicles/"+va+"/end",reason(),manager).statusCode()).isEqualTo(204);
        assertThat(count("driver_vehicle_assignment")).isEqualTo(1);
    }

    @Test void standaloneAssignedResourcesCannotBeSilentlyAffiliated() throws Exception {
        var d=readyDriver(driver);var v=readyVehicle("BA123AB");assertThat(assign(d,v).statusCode()).isEqualTo(201);
        assertThat(post(ADMIN+"/"+first+"/drivers",Map.of("driverId",d),admin).statusCode()).isEqualTo(409);
        assertThat(post(ADMIN+"/"+first+"/vehicles",Map.of("vehicleId",v),admin).statusCode()).isEqualTo(409);
    }

    @Test void managerCannotEndForeignAffiliationBySubstitutingFleetOrAffiliationUuid() throws Exception {
        var d=onboard(driver);var v=vehicle("BA123AB");String da=affiliate(second,"drivers","driverId",d),va=affiliate(second,"vehicles","vehicleId",v);
        for(String path:List.of("drivers/"+da,"vehicles/"+va)) {
            assertThat(post(API+"/"+first+"/"+path+"/end",reason(),manager).statusCode()).isEqualTo(404);
            assertThat(post(API+"/"+second+"/"+path+"/end",reason(),manager).statusCode()).isEqualTo(404);
        }
        assertThat(runtime.queryForObject("SELECT ended_at IS NULL FROM taxido.fleet_vehicle_affiliation",Boolean.class)).isTrue();
    }

    @Test void endedAffiliationsKeepIdsAndTimesWithoutLeakingCurrentDetailsAfterTransfer() throws Exception {
        var d=onboard(driver);var v=vehicle("BA123AB");String da=affiliate(first,"drivers","driverId",d),va=affiliate(first,"vehicles","vehicleId",v);
        post(API+"/"+first+"/drivers/"+da+"/end",reason(),manager);post(API+"/"+first+"/vehicles/"+va+"/end",reason(),manager);
        affiliate(second,"drivers","driverId",d);affiliate(second,"vehicles","vehicleId",v);
        assertThat(tree(get(API+"/"+first+"/drivers",manager)).get("items").isEmpty()).isTrue();
        var history=tree(get(API+"/"+first+"/drivers?history=true",manager)).get("items").get(0);
        assertThat(history.get("driver").isNull()).isTrue();assertThat(history.get("affiliation").get("endedAt").isNull()).isFalse();
        assertThat(history.get("affiliation").get("resourceId").asString()).isEqualTo(d);
        assertThat(tree(get(API+"/"+first+"/vehicles?history=true",manager)).get("items").get(0).get("vehicle").isNull()).isTrue();
        assertThat(count("fleet_driver_affiliation")).isEqualTo(2);assertThat(count("fleet_vehicle_affiliation")).isEqualTo(2);
    }

    @Test void concurrentDriverAffiliationsToDifferentFleetsLeaveOneActiveRow() throws Exception {
        var d=onboard(driver);
        assertThat(race(()->post(ADMIN+"/"+first+"/drivers",Map.of("driverId",d),admin).statusCode(),
                ()->post(ADMIN+"/"+second+"/drivers",Map.of("driverId",d),admin).statusCode())).containsExactlyInAnyOrder(201,409);
        assertThat(count("fleet_driver_affiliation")).isEqualTo(1);assertThat(count("fleet_audit")).isEqualTo(1);
    }

    @Test void concurrentVehicleAffiliationsToDifferentFleetsLeaveOneActiveRow() throws Exception {
        var v=vehicle("BA123AB");
        assertThat(race(()->post(ADMIN+"/"+first+"/vehicles",Map.of("vehicleId",v),admin).statusCode(),
                ()->post(ADMIN+"/"+second+"/vehicles",Map.of("vehicleId",v),admin).statusCode())).containsExactlyInAnyOrder(201,409);
        assertThat(count("fleet_vehicle_affiliation")).isEqualTo(1);
    }

    @Test void concurrentAffiliationAgainstStandaloneAssignmentCannotCreateMixedContext() throws Exception {
        var d=readyDriver(driver);var v=readyVehicle("BA123AB");
        var outcomes=race(()->post(ADMIN+"/"+first+"/drivers",Map.of("driverId",d),admin).statusCode(),()->assign(d,v).statusCode());
        assertThat(outcomes).containsExactlyInAnyOrder(201,409);
        int affiliations=count("fleet_driver_affiliation"),assignments=count("driver_vehicle_assignment");
        assertThat(affiliations+assignments).isEqualTo(1);
    }

    @Test void deactivatingFleetImmediatelyRemovesDriverEligibilityButKeepsAssignment() throws Exception {
        var d=readyDriver(driver);var v=readyVehicle("BA123AB");affiliate(first,"drivers","driverId",d);affiliate(first,"vehicles","vehicleId",v);
        assertThat(assign(d,v).statusCode()).isEqualTo(201);installAdmin();drivers.setOnline(UUID.fromString(d),true);
        assertThat(drivers.eligibility(UUID.fromString(d)).eligible()).isTrue();
        assertThat(post(ADMIN+"/"+first+"/activity",Map.of("active",false,"reason","Review."),admin).statusCode()).isEqualTo(200);
        assertThat(drivers.eligibility(UUID.fromString(d)).eligible()).isFalse();assertThat(count("driver_vehicle_assignment")).isEqualTo(1);
    }

    @Test void concurrentManagerGrantsAreIdempotentAndKeepOneCurrentMembership() throws Exception {
        assertThat(race(()->post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),admin).statusCode(),
                ()->post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),admin).statusCode())).containsOnly(200);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.fleet_membership WHERE account_id=?",Integer.class,customer.id())).isEqualTo(1);
        assertThat(count("fleet_audit")).isEqualTo(1);
    }

    @Test void permissionIsRecheckedAfterWaitingForConcurrentRevocation() throws Exception {
        installAdmin();var pending=new AtomicReference<Future<Integer>>();
        var observer=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));
        try(var pool=Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status->{
                policy.lockContext();
                pending.set(pool.submit(()->post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager).statusCode()));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean waiting=false;
                while(System.nanoTime()<deadline) {
                    waiting=Boolean.TRUE.equals(observer.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity "
                            +"WHERE datname=current_database() AND usename='taxido_app' AND wait_event='advisory')",Boolean.class));
                    if(waiting) break;
                    try {Thread.sleep(25);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
                }
                assertThat(waiting).isTrue();fleets.revokeManager(first,manager.id(),"Concurrent revocation.");
            });
            assertThat(pending.get().get(15,TimeUnit.SECONDS)).isEqualTo(404);
        }
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.fleet_membership WHERE account_id=?",Integer.class,customer.id())).isZero();
    }

    @Test void businessAuditContainsActorBeforeAfterReasonAndFullHistory() throws Exception {
        var added=post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager);
        post(API+"/"+first+"/members/"+tree(added).get("membershipId").asString()+"/end",Map.of("reason","  Membership ended.  "),manager);
        var history=tree(get(API+"/"+first+"/audit",manager)).get("items");assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(0).get("operation").asString()).isEqualTo("MEMBER_ADDED");
        assertThat(history.get(1).get("previousState").asString()).isEqualTo("MEMBER");
        assertThat(history.get(1).get("newState").asString()).isEqualTo("ENDED");
        assertThat(history.get(1).get("reason").asString()).isEqualTo("Membership ended.");
        for(var event:history) {assertThat(event.get("actorAccountId").asString()).isEqualTo(manager.id().toString());assertThat(event.get("occurredAt").asString()).isNotEmpty();}
    }

    @Test void failedAuditRollsBackFleetCreationAndReturnsSafeError() throws Exception {
        failAudit();var response=post(ADMIN,Map.of("name","Not persisted"),admin);
        assertThat(response.statusCode()).isEqualTo(503);assertThat(response.body()).doesNotContain("sensitive",admin.token(),"SQLException");
        assertThat(count("fleet")).isEqualTo(2);assertThat(count("fleet_audit")).isZero();
    }

    @Test void failedPromotionAuditRollsBackPermissionAndRetainsOriginalMembership() throws Exception {
        var original=post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager);assertThat(original.statusCode()).isEqualTo(201);
        failAudit();assertThat(post(ADMIN+"/"+first+"/managers",Map.of("accountId",customer.id()),admin).statusCode()).isEqualTo(503);
        assertThat(runtime.queryForList("SELECT role FROM taxido.fleet_membership WHERE account_id=? AND ended_at IS NULL",String.class,customer.id())).containsExactly("MEMBER");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.fleet_membership WHERE account_id=?",Integer.class,customer.id())).isEqualTo(1);
    }

    @Test void failedAffiliationAuditRollsBackAffiliation() throws Exception {
        var d=onboard(driver);failAudit();
        assertThat(post(ADMIN+"/"+first+"/drivers",Map.of("driverId",d),admin).statusCode()).isEqualTo(503);
        assertThat(count("fleet_driver_affiliation")).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"size=0","size=101","page=-1","page=10001","page=abc"})
    void allListsValidatePaginationBounds(String query) throws Exception {
        for(String suffix:List.of("","/members","/drivers","/vehicles","/audit")) {
            String path=suffix.isEmpty()?API:API+"/"+first+suffix;
            assertThat(get(path+"?"+query,manager).statusCode()).isEqualTo(400);
        }
    }

    @Test void listsAreBoundedDeterministicAndScopedBeforePagination() throws Exception {
        var firstPage=tree(get(API+"?size=1&page=0",admin));var secondPage=tree(get(API+"?size=1&page=1",admin));
        assertThat(firstPage.get("items").size()).isEqualTo(1);assertThat(firstPage.get("hasNext").asBoolean()).isTrue();
        assertThat(secondPage.get("items").size()).isEqualTo(1);assertThat(secondPage.get("hasNext").asBoolean()).isFalse();
        assertThat(firstPage.get("items").get(0).get("fleetId").asString()).isNotEqualTo(secondPage.get("items").get(0).get("fleetId").asString());
        assertThat(tree(get(API+"?size=1",manager)).get("items").get(0).get("fleetId").asString()).isEqualTo(first.toString());
    }

    @Test void privilegedFieldsAndUnknownIdentifiersCannotBeSmuggledInDto() throws Exception {
        assertThat(post(ADMIN,Map.of("name","Invalid","active",true),admin).statusCode()).isEqualTo(400);
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",customer.id(),"role","MANAGER"),manager).statusCode()).isEqualTo(400);
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",customer.id(),"actorAccountId",admin.id()),manager).statusCode()).isEqualTo(400);
        assertThat(post(ADMIN+"/"+first+"/drivers",Map.of("driverId",UUID.randomUUID()),admin).statusCode()).isEqualTo(404);
        assertThat(post(ADMIN+"/"+first+"/vehicles",Map.of("vehicleId",UUID.randomUUID()),admin).statusCode()).isEqualTo(404);
        assertThat(post(API+"/"+first+"/members",Map.of("accountId",UUID.randomUUID()),manager).statusCode()).isEqualTo(400);
        assertThat(get(API+"/invalid",manager).statusCode()).isEqualTo(400);
    }

    @Test void cookieManagerNeedsCsrfAndLosesPermissionWithoutNewLogin() throws Exception {
        login(manager);
        assertThat(request("POST",API+"/"+first+"/members",Map.of("accountId",customer.id()),null,null,jar).statusCode()).isEqualTo(403);
        csrf();assertThat(request("POST",API+"/"+first+"/members",Map.of("accountId",customer.id()),null,"wrong",jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",API+"/"+first+"/members",Map.of("accountId",customer.id()),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(201);
        assertThat(request("GET",API+"/"+second,null,null,null,jar).statusCode()).isEqualTo(404);
        assertThat(request("POST",ADMIN,Map.of("name","Forbidden"),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(403);
        post(ADMIN+"/"+first+"/managers/"+manager.id()+"/revoke",reason(),admin);
        assertThat(request("GET",API+"/"+first,null,null,null,jar).statusCode()).isEqualTo(404);
    }

    @Test void cookieAdminCreationRequiresCsrfAndMixedTransportIsRejected() throws Exception {
        login(admin);csrf();
        assertThat(request("POST",ADMIN,Map.of("name","New"),null,null,jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",ADMIN,Map.of("name","New"),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(201);
        assertThat(request("GET",API+"/"+first,null,admin.token(),null,jar).statusCode()).isEqualTo(400);
    }

    @Test void expiredRevokedDisabledSessionsAndRemovedAdminRoleCannotManageFleet() throws Exception {
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",manager.id());
        assertThat(get(API+"/"+first,manager).statusCode()).isEqualTo(401);
        migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",otherManager.id());
        assertThat(get(API+"/"+second,otherManager).statusCode()).isEqualTo(401);
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());
        assertThat(post(ADMIN,Map.of("name","Forbidden"),admin).statusCode()).isEqualTo(403);
        assertThat(request("GET",API,null,"forged",null,new LinkedHashMap<>()).statusCode()).isEqualTo(401);
    }

    @Test void v8UpgradeIsRepeatableAndRuntimeLacksDdlDeleteOrAuditMutation() {
        assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("28");
        for(String table:List.of("fleet","fleet_membership","fleet_driver_affiliation","fleet_vehicle_affiliation","fleet_audit")) {
            for(String sql:List.of("ALTER TABLE taxido."+table+" ADD bad integer","DROP TABLE taxido."+table,"TRUNCATE taxido."+table,"DELETE FROM taxido."+table)) {
                assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
            }
        }
        assertThatThrownBy(()->runtime.execute("UPDATE taxido.fleet_audit SET reason='changed'")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("UPDATE taxido.fleet_membership SET role='MANAGER'")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("CREATE TABLE taxido.bad_fleet(id integer)")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("SELECT * FROM taxido.flyway_schema_history")).isInstanceOf(DataAccessException.class);
    }

    @Test void databaseIndependentlyEnforcesMembershipAffiliationAndForeignKeyConstraints() throws Exception {
        var d=onboard(driver);var v=vehicle("BA123AB");affiliate(first,"drivers","driverId",d);affiliate(first,"vehicles","vehicleId",v);
        assertThatThrownBy(()->fixtureManager(first,manager)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->rawAffiliation("driver",second,UUID.fromString(d))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->rawAffiliation("vehicle",second,UUID.fromString(v))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->rawAffiliation("driver",first,UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.update("UPDATE taxido.fleet_membership SET role='ADMIN' WHERE id=?",managerMembership)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.update("UPDATE taxido.fleet_membership SET ended_at=now() WHERE id=?",managerMembership)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.fleet_driver_affiliation SET fleet_id=?",second)).isInstanceOf(DataAccessException.class);
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void normalFleetOperationsDoNotLogSensitiveInputs(CapturedOutput output) throws Exception {
        var member=post(API+"/"+first+"/members",Map.of("accountId",customer.id()),manager);
        post(API+"/"+first+"/members/"+tree(member).get("membershipId").asString()+"/end",Map.of("reason","Private review note."),manager);
        get(API+"/"+first+"/audit",manager);
        assertThat(output.getAll()).doesNotContain(PASSWORD,APP_PASSWORD,admin.token(),manager.token(),customer.email(),"Private review note.");
    }

    private void failAudit() {doThrow(new DataAccessResourceFailureException("sensitive fleet audit failure")).when(repository).audit(any(),any(),any(),any(),any(),any(),any(),any());}
    private void installAdmin() {
        var principal=identities.authenticate(tokens.hash(admin.token()),Instant.now()).orElseThrow();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }
    private void rawAffiliation(String type,UUID fleet,UUID id) {
        runtime.update("INSERT INTO taxido.fleet_"+type+"_affiliation(id,fleet_id,"+type+"_id,started_by,started_at) VALUES (?,?,?,?,now())",
                UUID.randomUUID(),fleet,id,admin.id());
    }
    private int count(String table) {return runtime.queryForObject("SELECT count(*) FROM taxido."+table,Integer.class);}
    private UUID fixtureFleet(String name) {UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.fleet VALUES (?,?,true,now(),now())",id,name);return id;}
    private UUID fixtureManager(UUID fleet,Actor actor) {
        UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.fleet_membership(id,fleet_id,account_id,role,started_by,started_at) VALUES (?,?,?,'MANAGER',?,now())",id,fleet,actor.id(),admin.id());return id;
    }
    private Actor seed(String email,String role) {
        UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,passwordHash);migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",UUID.randomUUID(),id,tokens.hash(token));
        return new Actor(id,email,token);
    }
    private Map<String,String> reason() {return Map.of("reason","Administrative review.");}
    private String onboard(Actor actor) throws Exception {
        var r=post("/api/v1/admin/drivers",Map.of("accountId",actor.id()),admin);assertThat(r.statusCode()).isEqualTo(201);return tree(r).get("driverId").asString();
    }
    private String readyDriver(Actor actor) throws Exception {var d=onboard(actor);assertThat(post("/api/v1/admin/drivers/"+d+"/approve",null,admin).statusCode()).isEqualTo(200);return d;}
    private String vehicle(String plate) throws Exception {
        var r=post("/api/v1/admin/vehicles",Map.of("registrationNumber",plate,"brand","Test Brand","model","Test Model","passengerCapacity",4,"category","ECONOMY"),admin);
        assertThat(r.statusCode()).isEqualTo(201);return tree(r).get("vehicleId").asString();
    }
    private String readyVehicle(String plate) throws Exception {var v=vehicle(plate);post("/api/v1/admin/vehicles/"+v+"/approve",null,admin);post("/api/v1/admin/vehicles/"+v+"/activity",Map.of("active",true),admin);return v;}
    private String affiliate(UUID fleet,String path,String key,String id) throws Exception {
        var r=post(ADMIN+"/"+fleet+"/"+path,Map.of(key,id),admin);assertThat(r.statusCode()).isEqualTo(201);return tree(r).get("affiliationId").asString();
    }
    private HttpResponse<String> assign(String d,String v) throws Exception {return post("/api/v1/admin/drivers/"+d+"/vehicle-assignments",Map.of("vehicleId",v),admin);}
    private <T> List<T> race(Callable<T> one,Callable<T> two) throws Exception {
        var start=new CountDownLatch(1);try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{start.await();return one.call();});var b=pool.submit(()->{start.await();return two.call();});start.countDown();
            return List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
        }
    }
    private HttpResponse<String> get(String path,Actor actor) throws Exception {return request("GET",path,null,actor==null?null:actor.token(),null,new LinkedHashMap<>());}
    private HttpResponse<String> post(String path,Object body,Actor actor) throws Exception {return request("POST",path,body,actor.token(),null,new LinkedHashMap<>());}
    private void csrf() throws Exception {assertThat(request("GET","/api/v1/web/auth/csrf",null,null,null,jar).statusCode()).isEqualTo(200);}
    private void login(Actor actor) throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",actor.email(),"password",PASSWORD),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);
    }
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private HttpResponse<String> request(String method,String path,Object body,String bearer,String csrf,Map<String,String> cookieJar) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(!cookieJar.isEmpty()) builder.header("Cookie",cookieJar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(bearer!=null) builder.header("Authorization","Bearer "+bearer);if(csrf!=null) builder.header("X-XSRF-TOKEN",csrf);
        if(body!=null) builder.header("Content-Type","application/json");
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            for(String header:response.headers().allValues("set-cookie")) {var cookie=HttpCookie.parse(header).getFirst();if(cookie.getMaxAge()==0) cookieJar.remove(cookie.getName());else cookieJar.put(cookie.getName(),cookie.getValue());}
            return response;
        }
    }
    private record Actor(UUID id,String email,String token) {@Override public String toString() {return "Actor[id="+id+"]";}}
}
