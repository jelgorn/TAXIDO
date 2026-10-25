package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import eu.taxido.backend.drivers.repository.DriverAuditRepository;
import eu.taxido.backend.drivers.repository.DriverRepository;
import eu.taxido.backend.identity.infrastructure.LocalAdminBootstrap;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.vehicles.repository.VehicleAuditRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DriverOnboardingIntegrationTest {
    private static final String PASSWORD="Onboarding-integration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String PROVISION_PASSWORD=UUID.randomUUID().toString();
    private static final String DRIVERS="/api/v1/admin/drivers";
    private static final String VEHICLES="/api/v1/admin/vehicles";
    @Container
    static final PostgreSQLContainer POSTGRES=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_onboarding_local").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");
    private static Flyway flyway;
    private static LoopbackTestDatabase bootstrapDatabase;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws java.io.IOException {
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());var statement=connection.createStatement()) {
            statement.execute("CREATE ROLE taxido_test_provisioner LOGIN PASSWORD '"+PROVISION_PASSWORD+"' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS IN ROLE taxido_admin_provisioner");
        } catch(java.sql.SQLException failure){throw new IllegalStateException("Test provisioning principal setup failed",failure);}

        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("6").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(16);
        bootstrapDatabase=new LoopbackTestDatabase(POSTGRES.getHost(),POSTGRES.getMappedPort(5432));
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password",()->APP_PASSWORD);
    }
    @AfterAll static void closeBootstrapDatabase() throws java.io.IOException {
        if(bootstrapDatabase!=null) bootstrapDatabase.close();
    }
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy policy;
    @MockitoSpyBean private DriverRepository driverRepository;
    @MockitoSpyBean private DriverAuditRepository driverAudit;
    @MockitoSpyBean private VehicleAuditRepository vehicleAudit;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin;
    private Actor customer;
    private final Map<String,String> jar=new LinkedHashMap<>();

    @BeforeEach void fixture() {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.vehicle CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");
        jar.clear();
        admin=seed("admin@example.test","ADMIN");
        customer=seed("candidate@example.test","CUSTOMER");
    }

    @Test void adminCreatesPendingOfflineProfileAndGrantsOnlyDriverRoleAtomically() throws Exception {
        var response=post(DRIVERS,Map.of("accountId",customer.id()));
        assertThat(response.statusCode()).isEqualTo(201);
        var body=tree(response);
        assertThat(body.get("accountId").asString()).isEqualTo(customer.id().toString());
        assertThat(body.get("approvalStatus").asString()).isEqualTo("PENDING");
        assertThat(body.get("online").asBoolean()).isFalse();
        assertThat(body.get("approvedAt").isNull()).isTrue();
        assertThat(response.headers().firstValue("location")).contains(DRIVERS+"/"+body.get("driverId").asString());
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        assertThat(roles(customer)).containsExactlyInAnyOrder("CUSTOMER","DRIVER");
        assertThat(count("identity_role_grant_audit")).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.identity_role_grant_audit",UUID.class)).isEqualTo(admin.id());
        assertThat(count("driver_administration_audit")).isEqualTo(1);
        assertThat(get("/api/v1/drivers/me",customer).statusCode()).isEqualTo(200);
    }

    @Test void customerCannotOnboardOrChooseRoleThroughPublicRegistration() throws Exception {
        assertThat(request("POST",DRIVERS,Map.of("accountId",customer.id()),customer.token(),null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        for (String role:List.of("DRIVER","ADMIN")) {
            assertThat(request("POST","/api/v1/auth/register",Map.of("email","attempt@example.test","password",PASSWORD,"roles",List.of(role)),
                    null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(400);
        }
        assertThat(roles(customer)).containsExactly("CUSTOMER");
        assertThat(count("driver_profile")).isZero();
        assertThat(count("identity_role_grant_audit")).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"PENDING_VERIFICATION","DISABLED"})
    void onboardingRejectsUnverifiedOrDisabledAccount(String state) throws Exception {
        migration.update("UPDATE taxido.identity_account SET state=?,email_verified_at=NULL WHERE id=?",state,customer.id());
        assertThat(post(DRIVERS,Map.of("accountId",customer.id())).statusCode()).isEqualTo(400);
        assertThat(roles(customer)).containsExactly("CUSTOMER");
        assertThat(count("driver_profile")).isZero();
    }

    @Test void nonexistentAccountAndMalformedOrPrivilegedInputAreRejected() throws Exception {
        assertThat(post(DRIVERS,Map.of("accountId",UUID.randomUUID())).statusCode()).isEqualTo(400);
        for (Object body:List.of(Map.of(),Map.of("accountId","invalid"),Map.of("accountId",customer.id(),"actorAccountId",admin.id()),
                Map.of("accountId",customer.id(),"approvalStatus","APPROVED"),Map.of("accountId",customer.id(),"role","ADMIN"))) {
            assertThat(post(DRIVERS,body).statusCode()).isEqualTo(400);
        }
        assertThat(count("driver_profile")).isZero();
        assertThat(roles(customer)).containsExactly("CUSTOMER");
    }

    @Test void duplicateOnboardingPreservesOneRoleProfileAndAudit() throws Exception {
        var id=onboard(customer);
        assertThat(post(DRIVERS,Map.of("accountId",customer.id())).statusCode()).isEqualTo(409);
        assertThat(count("driver_profile")).isEqualTo(1);
        assertThat(count("driver_administration_audit")).isEqualTo(1);
        assertThat(count("identity_role_grant_audit")).isEqualTo(1);
        assertThat(get(DRIVERS+"/"+id,admin).statusCode()).isEqualTo(200);
    }

    @Test void approvalRequiresOtherAdministratorAndDoesNotEnableOnline() throws Exception {
        var id=onboard(customer);
        assertThat(request("POST",DRIVERS+"/"+id+"/approve",null,customer.token(),null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        assertThat(tree(post(DRIVERS+"/"+id+"/approve",null)).get("approvalStatus").asString()).isEqualTo("APPROVED");
        assertThat(tree(get(DRIVERS+"/"+id,admin)).get("online").asBoolean()).isFalse();
        var own=onboard(admin);
        assertThat(post(DRIVERS+"/"+own+"/approve",null).statusCode()).isEqualTo(403);
    }

    @Test void rejectSuspendAndRestoreKeepCompleteHistoryAndReasons() throws Exception {
        var id=onboard(customer);
        assertThat(post(DRIVERS+"/"+id+"/reject",Map.of("reason","  Eligibility review incomplete.  ")).statusCode()).isEqualTo(200);
        assertThat(post(DRIVERS+"/"+id+"/approve",null).statusCode()).isEqualTo(200);
        assertThat(post(DRIVERS+"/"+id+"/reject",Map.of("reason","Use suspension.")).statusCode()).isEqualTo(409);
        assertThat(post(DRIVERS+"/"+id+"/suspend",Map.of("reason","Administrative review required.")).statusCode()).isEqualTo(200);
        assertThat(request("POST",DRIVERS+"/"+id+"/approve",null,customer.token(),null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        assertThat(tree(get("/api/v1/drivers/me",customer)).get("approvalStatus").asString()).isEqualTo("SUSPENDED");
        assertThat(post(DRIVERS+"/"+id+"/approve",null).statusCode()).isEqualTo(200);
        var audit=tree(get(DRIVERS+"/"+id+"/audit",admin));
        assertThat(audit.size()).isEqualTo(5);
        assertThat(audit.get(0).get("previousState").isNull()).isTrue();
        assertThat(audit.get(1).get("previousState").asString()).isEqualTo("PENDING");
        assertThat(audit.get(1).get("newState").asString()).isEqualTo("REJECTED");
        assertThat(audit.get(1).get("reason").asString()).isEqualTo("Eligibility review incomplete.");
        assertThat(audit.get(3).get("reason").asString()).isEqualTo("Administrative review required.");
        for (var event:audit) {
            assertThat(event.get("actorAccountId").asString()).isEqualTo(admin.id().toString());
            assertThat(event.get("occurredAt").asString()).isNotEmpty();
            assertThat(event.get("newOnline").asBoolean()).isFalse();
        }
    }

    @Test void repeatedDecisionsDoNotAppendFakeChangesOrReplaceReasons() throws Exception {
        var id=onboard(customer);
        post(DRIVERS+"/"+id+"/reject",Map.of("reason","Original reason."));
        post(DRIVERS+"/"+id+"/reject",Map.of("reason","Replacement rejected by no-op."));
        post(DRIVERS+"/"+id+"/approve",null); post(DRIVERS+"/"+id+"/approve",null);
        post(DRIVERS+"/"+id+"/suspend",Map.of("reason","Review.")); post(DRIVERS+"/"+id+"/suspend",Map.of("reason","Other."));
        assertThat(count("driver_administration_audit")).isEqualTo(4);
        assertThat(runtime.queryForObject("SELECT reason FROM taxido.driver_administration_audit WHERE operation='REJECT'",String.class)).isEqualTo("Original reason.");
    }

    @ParameterizedTest @ValueSource(strings={"", "  ", "line\nbreak"})
    void decisionsRequireSafeNonemptyReason(String reason) throws Exception {
        var id=onboard(customer);
        for(String action:List.of("reject","suspend")) {
            assertThat(post(DRIVERS+"/"+id+"/"+action,Map.of("reason",reason)).statusCode()).isEqualTo(400);
            assertThat(post(DRIVERS+"/"+id+"/"+action,Map.of("reason","x".repeat(501))).statusCode()).isEqualTo(400);
        }
        assertThat(count("driver_administration_audit")).isEqualTo(1);
    }

    @Test void administratorReadAndAuditAreDeniedToCustomerDriverAndAnonymous() throws Exception {
        var id=onboard(customer);
        var vehicle=createVehicle("BA123AB");
        for(String path:List.of(DRIVERS+"/"+id,DRIVERS+"/"+id+"/audit",VEHICLES+"/"+vehicle,VEHICLES+"/"+vehicle+"/audit")) {
            assertThat(get(path,customer).statusCode()).isEqualTo(403);
            assertThat(get(path,null).statusCode()).isEqualTo(401);
        }
        assertThat(get(DRIVERS+"/"+UUID.randomUUID(),admin).statusCode()).isEqualTo(404);
        assertThat(get(VEHICLES+"/"+UUID.randomUUID(),admin).statusCode()).isEqualTo(404);
        assertThat(get(DRIVERS+"/invalid",admin).statusCode()).isEqualTo(400);
    }

    @Test void profileFailureRollsBackNewRoleAndBothAudits() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive profile failure")).when(driverRepository).saveAndFlush(any());
        var response=post(DRIVERS,Map.of("accountId",customer.id()));
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).doesNotContain("sensitive",customer.email(),admin.token(),"SQLException");
        assertEmptyOnboarding();
    }

    @Test void driverAuditFailureRollsBackProfileAndRole() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive audit failure")).when(driverAudit)
                .append(any(),any(),any(),any(),any(),anyBoolean(),any(),any(),any(),any(),any());
        assertThat(post(DRIVERS,Map.of("accountId",customer.id())).statusCode()).isEqualTo(503);
        assertEmptyOnboarding();
    }

    @Test void roleAuditFailureRollsBackPrivilegedRole() throws Exception {
        migration.execute("REVOKE INSERT ON taxido.identity_role_grant_audit FROM taxido_role_writer");
        try {
            assertThat(post(DRIVERS,Map.of("accountId",customer.id())).statusCode()).isEqualTo(503);
            assertEmptyOnboarding();
        } finally { migration.execute("GRANT INSERT ON taxido.identity_role_grant_audit TO taxido_role_writer"); }
    }

    @Test void concurrentOnboardingSerializesOnAccountAndGrantsRoleOnlyOnce() throws Exception {
        assertThat(race(()->post(DRIVERS,Map.of("accountId",customer.id())).statusCode(),
                ()->post(DRIVERS,Map.of("accountId",customer.id())).statusCode())).containsExactlyInAnyOrder(201,409);
        assertThat(count("driver_profile")).isEqualTo(1);
        assertThat(count("identity_role_grant_audit")).isEqualTo(1);
        assertThat(count("driver_administration_audit")).isEqualTo(1);
    }

    @Test void concurrentApproveAndSuspendHaveConsistentAuditChain() throws Exception {
        var id=onboard(customer);
        assertThat(race(()->post(DRIVERS+"/"+id+"/approve",null).statusCode(),
                ()->post(DRIVERS+"/"+id+"/suspend",Map.of("reason","Concurrent review.")).statusCode())).containsOnly(200);
        var events=tree(get(DRIVERS+"/"+id+"/audit",admin));
        assertThat(events.size()).isEqualTo(3);
        assertThat(events.get(2).get("previousState").asString()).isEqualTo(events.get(1).get("newState").asString());
        assertThat(tree(get(DRIVERS+"/"+id,admin)).get("approvalStatus").asString()).isEqualTo(events.get(2).get("newState").asString());
    }

    @Test void vehicleCreationApprovalAndActivityAreSeparateAuditedOperations() throws Exception {
        var id=createVehicle(" ba-123 ab ");
        var pending=tree(get(VEHICLES+"/"+id,admin));
        assertThat(pending.get("registrationNumber").asString()).isEqualTo("BA123AB");
        assertThat(pending.get("approvalStatus").asString()).isEqualTo("PENDING");
        assertThat(pending.get("active").asBoolean()).isFalse();
        assertThat(post(VEHICLES+"/"+id+"/approve",null).statusCode()).isEqualTo(200);
        assertThat(tree(get(VEHICLES+"/"+id,admin)).get("active").asBoolean()).isFalse();
        assertThat(post(VEHICLES+"/"+id+"/activity",Map.of("active",true)).statusCode()).isEqualTo(200);
        assertThat(tree(get(VEHICLES+"/"+id+"/audit",admin)).size()).isEqualTo(3);
        assertThat(post(VEHICLES,vehicleBody("BA 123-AB")).statusCode()).isEqualTo(409);
    }

    @Test void vehicleRejectionSuspensionAndAuditAreAdministratorOnly() throws Exception {
        var id=createVehicle("BA123AB");
        assertThat(request("POST",VEHICLES+"/"+id+"/approve",null,customer.token(),null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        assertThat(post(VEHICLES+"/"+id+"/reject",Map.of("reason","Review not completed.")).statusCode()).isEqualTo(200);
        assertThat(tree(get(VEHICLES+"/"+id,admin)).get("approvalStatus").asString()).isEqualTo("REJECTED");
        post(VEHICLES+"/"+id+"/approve",null);
        assertThat(post(VEHICLES+"/"+id+"/reject",Map.of("reason","Use suspension.")).statusCode()).isEqualTo(409);
        assertThat(post(VEHICLES+"/"+id+"/suspend",Map.of("reason","Pending review.")).statusCode()).isEqualTo(200);
        var events=tree(get(VEHICLES+"/"+id+"/audit",admin));
        assertThat(events.size()).isEqualTo(4);
        assertThat(events.get(1).get("reason").asString()).isEqualTo("Review not completed.");
        assertThat(events.get(3).get("actorAccountId").asString()).isEqualTo(admin.id().toString());
    }

    @ParameterizedTest @ValueSource(strings={"registrationNumber","brand","model","passengerCapacity","category"})
    void vehicleRequestValidatesRequiredFields(String field) throws Exception {
        var body=new HashMap<String,Object>(vehicleBody("BA123AB")); body.remove(field);
        assertThat(post(VEHICLES,body).statusCode()).isEqualTo(400);
        assertThat(count("vehicle")).isZero();
    }

    @Test void vehicleRejectsInvalidDescriptorsCapacityCategoryAndMassAssignment() throws Exception {
        for (Map<String,Object> change:List.<Map<String,Object>>of(Map.of("registrationNumber","ŽA123AB"),Map.of("brand","bad\nbrand"),
                Map.of("passengerCapacity",9),Map.of("category","INVENTED"),Map.of("active",true),Map.of("approvedBy",admin.id()))) {
            var body=new HashMap<String,Object>(vehicleBody("BA123AB")); body.putAll(change);
            assertThat(post(VEHICLES,body).statusCode()).isEqualTo(400);
        }
        assertThat(count("vehicle")).isZero();
    }

    @Test void vehicleAuditFailureRollsBackCreation() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive vehicle audit failure")).when(vehicleAudit)
                .append(any(),any(),any(),any(),any(),anyBoolean(),any(),any(),any());
        assertThat(post(VEHICLES,vehicleBody("BA123AB")).statusCode()).isEqualTo(503);
        assertThat(count("vehicle")).isZero();
    }

    @Test void assignmentApiPreservesBothUniqueConstraintsAndHistoricalAudit() throws Exception {
        var d1=onboard(customer); post(DRIVERS+"/"+d1+"/approve",null);
        var other=seed("other@example.test","CUSTOMER"); var d2=onboard(other); post(DRIVERS+"/"+d2+"/approve",null);
        var v1=readyVehicle("BA123AB"); var v2=readyVehicle("KE456CD");
        assertThat(post(DRIVERS+"/"+d1+"/vehicle-assignments",Map.of("vehicleId",v1)).statusCode()).isEqualTo(201);
        assertThat(post(DRIVERS+"/"+d1+"/vehicle-assignments",Map.of("vehicleId",v2)).statusCode()).isEqualTo(409);
        assertThat(post(DRIVERS+"/"+d2+"/vehicle-assignments",Map.of("vehicleId",v1)).statusCode()).isEqualTo(409);
        assertThat(post(DRIVERS+"/"+d1+"/vehicle-assignments/current/end",null).statusCode()).isEqualTo(204);
        assertThat(post(DRIVERS+"/"+d2+"/vehicle-assignments",Map.of("vehicleId",v1)).statusCode()).isEqualTo(201);
        assertThat(count("driver_vehicle_assignment")).isEqualTo(2);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_vehicle_assignment WHERE ended_at IS NOT NULL",Integer.class)).isEqualTo(1);
        var events=tree(get(DRIVERS+"/"+d1+"/audit",admin));
        assertThat(events.get(2).get("operation").asString()).isEqualTo("ASSIGN_VEHICLE");
        assertThat(events.get(3).get("operation").asString()).isEqualTo("END_ASSIGNMENT");
        assertThat(events.get(3).get("assignmentId").asString()).isEqualTo(events.get(2).get("assignmentId").asString());
    }

    @Test void pendingRejectedAndSuspendedDriversCannotBeAssigned() throws Exception {
        var id=onboard(customer); var v=readyVehicle("BA123AB");
        for(String action:List.of("pending","reject","suspend")) {
            if(!action.equals("pending")) post(DRIVERS+"/"+id+"/"+action,Map.of("reason","Not eligible."));
            assertThat(post(DRIVERS+"/"+id+"/vehicle-assignments",Map.of("vehicleId",v)).statusCode()).isEqualTo(409);
        }
        assertThat(count("driver_vehicle_assignment")).isZero();
    }

    @Test void administratorCookieTransportRequiresValidCsrfForEveryWrite() throws Exception {
        csrf();
        assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",admin.email(),"password",PASSWORD),null,
                jar.get(policy.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        assertThat(request("POST",DRIVERS,Map.of("accountId",customer.id()),null,null,jar).statusCode()).isEqualTo(403);
        csrf();
        assertThat(request("POST",DRIVERS,Map.of("accountId",customer.id()),null,"invalid",jar).statusCode()).isEqualTo(403);
        var created=request("POST",DRIVERS,Map.of("accountId",customer.id()),null,jar.get(policy.csrfCookieName()),jar);
        assertThat(created.statusCode()).isEqualTo(201);
        var id=tree(created).get("driverId").asString();
        assertThat(request("POST",DRIVERS+"/"+id+"/approve",null,null,null,jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",DRIVERS+"/"+id+"/approve",null,null,jar.get(policy.csrfCookieName()),jar).statusCode()).isEqualTo(200);
        assertThat(request("POST",VEHICLES,vehicleBody("BA123AB"),null,null,jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",VEHICLES,vehicleBody("BA123AB"),null,jar.get(policy.csrfCookieName()),jar).statusCode()).isEqualTo(201);
        assertThat(request("POST",DRIVERS,Map.of("accountId",customer.id()),admin.token(),jar.get(policy.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());
        assertThat(request("POST",VEHICLES,vehicleBody("KE456CD"),null,jar.get(policy.csrfCookieName()),jar).statusCode()).isEqualTo(403);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",admin.id());
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",admin.id());
        assertThat(request("POST",VEHICLES,vehicleBody("KE456CD"),null,jar.get(policy.csrfCookieName()),jar).statusCode()).isEqualTo(401);
    }

    @Test void staleRoleRevokedSessionAndForgedBearerCannotAdminister() throws Exception {
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());
        assertThat(post(DRIVERS,Map.of("accountId",customer.id())).statusCode()).isEqualTo(403);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",admin.id());
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",admin.id());
        assertThat(post(DRIVERS,Map.of("accountId",customer.id())).statusCode()).isEqualTo(401);
        assertThat(request("POST",DRIVERS,Map.of("accountId",customer.id()),"forged",null,new LinkedHashMap<>()).statusCode()).isEqualTo(401);
        assertEmptyOnboarding();
    }

    @Test void v7UpgradesV6AndRuntimeCanOnlyReadAppendAuditsWithoutDdl() throws Exception {
        onboard(customer); createVehicle("BA123AB");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("22");
        for(String table:List.of("identity_role_grant_audit","driver_administration_audit","vehicle_administration_audit")) {
            assertThat(count(table)).isEqualTo(1);
            for(String sql:List.of("UPDATE taxido."+table+" SET id=id","DELETE FROM taxido."+table,
                    "TRUNCATE taxido."+table,"ALTER TABLE taxido."+table+" ADD bad integer","DROP TABLE taxido."+table)) {
                assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
            }
        }
        assertThatThrownBy(()->runtime.execute("CREATE TABLE taxido.bad_admin(id integer)")).isInstanceOf(DataAccessException.class);
    }

    @Test void localBootstrapPromotesOnlyExistingVerifiedAccountWithoutChangingCredentials() throws Exception {
        removeInitialAdmin();
        var before=runtime.queryForObject("SELECT password_hash FROM taxido.identity_credentials WHERE account_id=?",String.class,customer.id());
        assertThat(LocalAdminBootstrap.bootstrap(bootstrapEnvironment(customer))).isEqualTo(customer.id());
        assertThat(roles(customer)).containsExactlyInAnyOrder("CUSTOMER","ADMIN");
        assertThat(runtime.queryForObject("SELECT password_hash FROM taxido.identity_credentials WHERE account_id=?",String.class,customer.id())).isEqualTo(before);
        assertThat(count("identity_account")).isEqualTo(2);
        assertThat(runtime.queryForObject("SELECT source FROM taxido.identity_role_grant_audit",String.class)).isEqualTo("LOCAL_BOOTSTRAP");
        assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.identity_role_grant_audit",UUID.class)).isNull();
        assertThatThrownBy(()->LocalAdminBootstrap.bootstrap(bootstrapEnvironment(admin))).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest @ValueSource(strings={"flag","remote","database","port"})
    void bootstrapRefusesMissingConfirmationOrNonlocalConfiguration(String invalid) {
        var env=bootstrapEnvironment(customer);
        switch(invalid) {
            case "flag" -> env.remove("TAXIDO_LOCAL_ADMIN_BOOTSTRAP");
            case "remote" -> env.put("TAXIDO_DB_URL","jdbc:postgresql://remote.example/taxido_local");
            case "database" -> env.put("TAXIDO_DB_NAME","production");
            case "port" -> env.put("TAXIDO_DB_PORT","65536");
            default -> throw new IllegalArgumentException();
        }
        assertThatThrownBy(()->LocalAdminBootstrap.bootstrap(env)).isInstanceOf(IllegalArgumentException.class);
        assertThat(roles(customer)).containsExactly("CUSTOMER");
    }

    @ParameterizedTest @ValueSource(strings={"PENDING_VERIFICATION","DISABLED","MISSING"})
    void bootstrapCannotPromoteIneligibleAccount(String state) {
        removeInitialAdmin();
        var env=bootstrapEnvironment(customer);
        if(state.equals("MISSING")) env.put("TAXIDO_LOCAL_ADMIN_EMAIL","missing@example.test");
        else migration.update("UPDATE taxido.identity_account SET state=?,email_verified_at=NULL WHERE id=?",state,customer.id());
        assertThatThrownBy(()->LocalAdminBootstrap.bootstrap(env)).isInstanceOf(IllegalStateException.class);
        assertThat(roles(customer)).containsExactly("CUSTOMER");
        assertThat(count("identity_role_grant_audit")).isZero();
    }

    @Test void concurrentBootstrapCreatesExactlyOneInitialAdmin() throws Exception {
        removeInitialAdmin();
        assertThat(race(()->bootstrapOutcome(customer),()->bootstrapOutcome(admin))).containsExactlyInAnyOrder("granted","refused");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_account_role WHERE role='ADMIN'",Integer.class)).isEqualTo(1);
        assertThat(count("identity_role_grant_audit")).isEqualTo(1);
    }

    @Test void bootstrapAuditFailureRollsBackAdminGrant() {
        removeInitialAdmin();
        migration.execute("REVOKE INSERT ON taxido.identity_role_grant_audit FROM taxido_role_writer");
        try {
            assertThatThrownBy(()->LocalAdminBootstrap.bootstrap(bootstrapEnvironment(customer))).isInstanceOf(java.sql.SQLException.class);
            assertThat(roles(customer)).containsExactly("CUSTOMER");
            assertThat(count("identity_role_grant_audit")).isZero();
        } finally { migration.execute("GRANT INSERT ON taxido.identity_role_grant_audit TO taxido_role_writer"); }
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void successfulAdministrationDoesNotLogCredentialsOrReasons(CapturedOutput output) throws Exception {
        var id=onboard(customer);
        post(DRIVERS+"/"+id+"/reject",Map.of("reason","Private administrative review note."));
        get(DRIVERS+"/"+id+"/audit",admin);
        assertThat(output.getAll()).doesNotContain(PASSWORD,APP_PASSWORD,PROVISION_PASSWORD,admin.token(),customer.token(),customer.email(),"Private administrative review note.");
    }

    private void assertEmptyOnboarding() {
        assertThat(roles(customer)).containsExactly("CUSTOMER");
        assertThat(count("driver_profile")).isZero();
        assertThat(count("driver_administration_audit")).isZero();
        assertThat(count("identity_role_grant_audit")).isZero();
    }
    private void removeInitialAdmin() { migration.update("DELETE FROM taxido.identity_account_role WHERE role='ADMIN'"); }
    private Map<String,String> bootstrapEnvironment(Actor account) {
        return new HashMap<>(Map.of("TAXIDO_LOCAL_ADMIN_BOOTSTRAP","confirm-local-initial-admin",
                "TAXIDO_DB_NAME",POSTGRES.getDatabaseName(),"TAXIDO_DB_PORT",Integer.toString(bootstrapDatabase.port()),
                "TAXIDO_ADMIN_PROVISIONING_USERNAME","taxido_test_provisioner","TAXIDO_ADMIN_PROVISIONING_PASSWORD",PROVISION_PASSWORD,"TAXIDO_LOCAL_ADMIN_EMAIL",account.email()));
    }
    private String bootstrapOutcome(Actor account) throws Exception {
        try { LocalAdminBootstrap.bootstrap(bootstrapEnvironment(account)); return "granted"; }
        catch(IllegalStateException refused) { return "refused"; }
    }
    private <T> List<T> race(Callable<T> one,Callable<T> two) throws Exception {
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{start.await();return one.call();});
            var b=pool.submit(()->{start.await();return two.call();}); start.countDown();
            return List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
        }
    }
    private Actor seed(String email,String role) {
        UUID id=UUID.randomUUID();
        migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,passwords.encode(PASSWORD));
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        String token=tokens.generate();
        migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",
                UUID.randomUUID(),id,tokens.hash(token));
        return new Actor(id,email,token);
    }
    private List<String> roles(Actor actor) { return runtime.queryForList("SELECT role FROM taxido.identity_account_role WHERE account_id=?",String.class,actor.id()); }
    private int count(String table) { return runtime.queryForObject("SELECT count(*) FROM taxido."+table,Integer.class); }
    private String onboard(Actor account) throws Exception {
        var response=post(DRIVERS,Map.of("accountId",account.id())); assertThat(response.statusCode()).isEqualTo(201);
        return tree(response).get("driverId").asString();
    }
    private Map<String,Object> vehicleBody(String plate) {
        return Map.of("registrationNumber",plate,"brand","Test Brand","model","Test Model","passengerCapacity",4,"category","ECONOMY");
    }
    private String createVehicle(String plate) throws Exception {
        var response=post(VEHICLES,vehicleBody(plate)); assertThat(response.statusCode()).isEqualTo(201);
        return tree(response).get("vehicleId").asString();
    }
    private String readyVehicle(String plate) throws Exception {
        var id=createVehicle(plate); assertThat(post(VEHICLES+"/"+id+"/approve",null).statusCode()).isEqualTo(200);
        assertThat(post(VEHICLES+"/"+id+"/activity",Map.of("active",true)).statusCode()).isEqualTo(200); return id;
    }
    private HttpResponse<String> post(String path,Object body) throws Exception { return request("POST",path,body,admin.token(),null,new LinkedHashMap<>()); }
    private HttpResponse<String> get(String path,Actor actor) throws Exception { return request("GET",path,null,actor==null?null:actor.token(),null,new LinkedHashMap<>()); }
    private void csrf() throws Exception { assertThat(request("GET","/api/v1/web/auth/csrf",null,null,null,jar).statusCode()).isEqualTo(200); }
    private JsonNode tree(HttpResponse<String> response) { return mapper.readTree(response.body()); }
    private HttpResponse<String> request(String method,String path,Object body,String bearer,String csrf,Map<String,String> cookies) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(!cookies.isEmpty()) builder.header("Cookie",cookies.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(bearer!=null) builder.header("Authorization","Bearer "+bearer);
        if(csrf!=null) builder.header("X-XSRF-TOKEN",csrf);
        if(body!=null) builder.header("Content-Type","application/json");
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            for(String header:response.headers().allValues("set-cookie")) {
                var cookie=HttpCookie.parse(header).getFirst();
                if(cookie.getMaxAge()==0) cookies.remove(cookie.getName()); else cookies.put(cookie.getName(),cookie.getValue());
            }
            return response;
        }
    }
    private record Actor(UUID id,String email,String token) {
        @Override public String toString() { return "Actor[id="+id+"]"; }
    }
}
