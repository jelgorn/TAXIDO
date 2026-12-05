package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import eu.taxido.backend.drivers.application.DriverException;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.application.DriverView;
import eu.taxido.backend.drivers.repository.DriverRepository;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.vehicles.application.VehicleException;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.vehicles.application.VehicleView;
import eu.taxido.backend.vehicles.domain.Vehicle;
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
class DriversVehiclesIntegrationTest {
    private static final String PASSWORD="Driver-vehicle-integration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String BASE="/api/v1/drivers/me";

    @Container
    static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_driver_vehicle_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");
    private static Flyway flyway;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("5").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(52);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
    }

    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private IdentityRepository identities;
    @Autowired private DriverService drivers;
    @Autowired private VehicleService vehicles;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy policy;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private DriverRepository driverRepository;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin;
    private Actor driver;
    private Actor customer;
    private final Map<String,String> jar=new LinkedHashMap<>();

    @BeforeEach
    void fixture() {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        truncateAccounts();
        migration.execute("TRUNCATE taxido.vehicle CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");
        admin=seed("admin@example.test", "ADMIN");
        driver=seed("driver@example.test", "DRIVER");
        customer=seed("customer@example.test", "CUSTOMER");
        install(admin);
    }
    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    private void truncateAccounts() {
        // Match cleanup_mobile_push(): lock push_event before the cascade reaches device registrations.
        migration.execute("TRUNCATE taxido.push_event, taxido.identity_account CASCADE");
    }

    @Test
    void fixtureCanOverlapPushRetention() throws Exception {
        var owner=migration.getDataSource();
        try (var executor=Executors.newSingleThreadExecutor();
             var retention=owner.getConnection(); var sql=retention.createStatement()) {
            retention.setAutoCommit(false);
            // Pause at the first DELETE in cleanup_mobile_push(), even on an empty outbox.
            sql.execute("DELETE FROM taxido.push_event WHERE false");
            try (var row=sql.executeQuery("SELECT pg_backend_pid()")) {
                row.next();
                int pid=row.getInt(1);
                var cleanup=executor.submit(this::truncateAccounts);
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() ->
                        migration.queryForObject("SELECT EXISTS (SELECT FROM pg_locks WHERE relation="
                                + "'taxido.push_event'::regclass AND mode='AccessExclusiveLock' AND NOT granted "
                                + "AND ?=ANY(pg_blocking_pids(pid)))", Boolean.class, pid));
                sql.execute("SELECT taxido.cleanup_mobile_push()");
                retention.commit();
                cleanup.get(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void createsPendingOfflineDriverUsingExistingDriverAccount() {
        var view=drivers.create(driver.accountId());
        assertThat(view.accountId()).isEqualTo(driver.accountId());
        assertThat(view.driverId()).isNotEqualTo(driver.accountId());
        assertThat(view.approvalStatus()).isEqualTo("PENDING");
        assertThat(view.online()).isFalse();
        assertThat(view.approvedAt()).isNull();
        assertThat(drivers.eligibility(view.driverId()).eligible()).isFalse();
    }

    @Test
    void duplicateDriverAndMissingOrWrongRoleAccountsAreRejected() {
        drivers.create(driver.accountId());
        assertThatThrownBy(() -> drivers.create(driver.accountId())).isInstanceOf(DriverException.class);
        assertThatThrownBy(() -> drivers.create(customer.accountId())).isInstanceOf(IdentityException.class);
        assertThatThrownBy(() -> drivers.create(UUID.randomUUID())).isInstanceOf(IdentityException.class);
        assertThat(count("driver_profile")).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT role FROM taxido.identity_account_role WHERE account_id=?",
                String.class, customer.accountId())).isEqualTo("CUSTOMER");
    }

    @Test
    void createApproveAndAssignRequireLiveAdministratorSession() {
        var d=drivers.create(driver.accountId());
        var v=vehicle("BA123AB");
        install(driver);
        assertThatThrownBy(() -> drivers.approve(d.driverId())).isInstanceOf(IdentityException.class);
        assertThatThrownBy(() -> drivers.setOnline(d.driverId(), true)).isInstanceOf(IdentityException.class);
        assertThatThrownBy(() -> drivers.assignVehicle(d.driverId(), v.vehicleId())).isInstanceOf(IdentityException.class);
        assertThatThrownBy(() -> vehicles.approve(v.vehicleId())).isInstanceOf(IdentityException.class);
        assertThatThrownBy(() -> vehicles.create("BA456CD", "Brand", "Model", 4, Vehicle.Category.ECONOMY))
                .isInstanceOf(IdentityException.class);
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> drivers.create(driver.accountId())).isInstanceOf(IdentityException.class);
    }

    @Test
    void privilegedOperationsRecheckDatabaseRolesSessionRevocationAndExpiry() {
        var d=drivers.create(driver.accountId());
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?", admin.accountId());
        assertThatThrownBy(() -> drivers.approve(d.driverId())).isInstanceOf(IdentityException.class);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'ADMIN')", admin.accountId());
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?", admin.accountId());
        assertThatThrownBy(() -> drivers.approve(d.driverId())).isInstanceOf(IdentityException.class);
        migration.update("UPDATE taxido.identity_session SET revoked_at=NULL, created_at=now()-interval '1 hour', "
                + "expires_at=now()-interval '1 second' WHERE account_id=?", admin.accountId());
        assertThatThrownBy(() -> drivers.approve(d.driverId())).isInstanceOf(IdentityException.class);
    }

    @Test
    void merelyClaimingAdminAuthorityDoesNotAuthorizeInternalUseCases() {
        var fake=UsernamePasswordAuthenticationToken.authenticated("unverified", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(fake);
        assertThatThrownBy(() -> drivers.create(driver.accountId())).isInstanceOf(IdentityException.class);
        var forged=new AuthenticatedIdentity(customer.accountId(), sessionId(customer), customer.email(), Set.of(AccountRole.ADMIN));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(forged, null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        assertThatThrownBy(() -> drivers.create(driver.accountId())).isInstanceOf(IdentityException.class);
    }

    @Test
    void reducedSecurityContextDoesNotGainAdminAuthorityFromDatabaseRoleAlone() {
        var principal=identities.authenticate(tokens.hash(admin.token()), Instant.now()).orElseThrow();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_DRIVER"))));
        assertThatThrownBy(() -> drivers.create(driver.accountId())).isInstanceOf(IdentityException.class);
    }

    @Test
    void administratorWithDriverRoleCannotApproveOwnDriverProfile() {
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'DRIVER')", admin.accountId());
        var own=drivers.create(admin.accountId());
        assertThatThrownBy(() -> drivers.approve(own.driverId())).isInstanceOf(IdentityException.class);
        assertThat(runtime.queryForObject("SELECT approval_status FROM taxido.driver_profile", String.class)).isEqualTo("PENDING");
    }

    @Test
    void driverApprovalOnlineAndAccountStatusRemainSeparate() {
        var d=drivers.create(driver.accountId());
        assertThatThrownBy(() -> drivers.setOnline(d.driverId(), true)).isInstanceOf(DriverException.class);
        drivers.approve(d.driverId());
        var online=drivers.setOnline(d.driverId(), true);
        assertThat(online.online()).isTrue();
        assertThat(drivers.eligibility(d.driverId()).eligible()).isFalse(); // No vehicle.
        drivers.suspend(d.driverId());
        assertThat(drivers.me(driver.accountId()).online()).isFalse();
        assertThat(drivers.me(driver.accountId()).approvalStatus()).isEqualTo("SUSPENDED");
    }

    @Test
    void normalizedVehicleStartsPendingAndInactiveWithSeparateIdAndTimes() {
        var v=vehicle(" ba-123 ab ");
        assertThat(v.registrationNumber()).isEqualTo("BA123AB");
        assertThat(v.approvalStatus()).isEqualTo("PENDING");
        assertThat(v.active()).isFalse();
        assertThat(v.passengerCapacity()).isEqualTo(4);
        assertThat(v.category()).isEqualTo("ECONOMY");
        assertThat(vehicles.eligibility(v.vehicleId()).eligible()).isFalse();
        assertThatThrownBy(() -> vehicle("BA 123-AB")).isInstanceOf(VehicleException.class);
    }

    @ParameterizedTest
    @ValueSource(strings={"", "ABC", "ABCDEFGHIJK", "BA/123AB", "ŽA123AB", "ß12345", "BA\n123AB"})
    void invalidRegistrationNumbersAreRejected(String plate) {
        assertThatThrownBy(() -> vehicle(plate)).isInstanceOf(IllegalArgumentException.class);
        assertThat(count("vehicle")).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints={-1,0,9,100})
    void invalidPassengerCapacityIsRejected(int capacity) {
        assertThatThrownBy(() -> vehicles.create("BA123AB", "Brand", "Model", capacity, Vehicle.Category.ECONOMY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void categoryBrandAndModelAreValidatedWithoutLoggingRejectedValues() {
        assertThatThrownBy(() -> vehicles.create("BA123AB", "Brand", "Model", 4, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vehicles.create("BA123AB", " ", "Model", 4, Vehicle.Category.ECONOMY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vehicles.create("BA123AB", "Brand", "x".repeat(101), 4, Vehicle.Category.ECONOMY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vehicles.create("BA123AB", "Bad\nBrand", "Model", 4, Vehicle.Category.ECONOMY)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void vehicleApprovalAndActivityAreBothRequired() {
        var v=vehicle("BA123AB");
        vehicles.setActive(v.vehicleId(), true);
        assertThat(vehicles.eligibility(v.vehicleId()).eligible()).isFalse();
        vehicles.approve(v.vehicleId());
        assertThat(vehicles.eligibility(v.vehicleId()).eligible()).isTrue();
        vehicles.suspend(v.vehicleId());
        assertThat(vehicles.eligibility(v.vehicleId()).active()).isTrue();
        assertThat(vehicles.eligibility(v.vehicleId()).eligible()).isFalse();
    }

    @Test
    void approvedOfflineDriverMayBeAdministrativelyAssignedButIsNotReadyForRide() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        var a=drivers.assignVehicle(d.driverId(), v.vehicleId());
        assertThat(a.vehicle().vehicleId()).isEqualTo(v.vehicleId());
        assertThat(a.endedAt()).isNull();
        assertThat(drivers.eligibility(d.driverId()).activeVehicleId()).isEqualTo(v.vehicleId());
        assertThat(drivers.eligibility(d.driverId()).eligible()).isFalse();
        drivers.setOnline(d.driverId(), true);
        assertThat(drivers.eligibility(d.driverId()).eligible()).isTrue();
    }

    @Test
    void pendingDriverOrPendingInactiveVehicleCannotBeAssigned() {
        var d=drivers.create(driver.accountId()); var v=readyVehicle("BA123AB");
        assertThatThrownBy(() -> drivers.assignVehicle(d.driverId(), v.vehicleId())).isInstanceOf(DriverException.class);
        drivers.approve(d.driverId()); var pending=vehicle("BA456CD");
        assertThatThrownBy(() -> drivers.assignVehicle(d.driverId(), pending.vehicleId())).isInstanceOf(DriverException.class);
        vehicles.approve(pending.vehicleId());
        assertThatThrownBy(() -> drivers.assignVehicle(d.driverId(), pending.vehicleId())).isInstanceOf(DriverException.class);
        assertThat(count("driver_vehicle_assignment")).isZero();
    }

    @Test
    void duplicateOrConflictingActiveAssignmentsAreRejected() {
        var first=readyDriver(driver.accountId()); var one=readyVehicle("BA123AB"); var two=readyVehicle("BA456CD");
        var other=seed("other-driver@example.test", "DRIVER"); var second=readyDriver(other.accountId());
        drivers.assignVehicle(first.driverId(), one.vehicleId());
        assertThatThrownBy(() -> drivers.assignVehicle(first.driverId(), one.vehicleId())).isInstanceOf(DriverException.class);
        assertThatThrownBy(() -> drivers.assignVehicle(first.driverId(), two.vehicleId())).isInstanceOf(DriverException.class);
        assertThatThrownBy(() -> drivers.assignVehicle(second.driverId(), one.vehicleId())).isInstanceOf(DriverException.class);
        assertThat(count("driver_vehicle_assignment")).isEqualTo(1);
    }

    @Test
    void endingAndReassigningPreservesHistoryIncludingSamePair() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        var first=drivers.assignVehicle(d.driverId(), v.vehicleId());
        drivers.endAssignment(d.driverId());
        assertThat(runtime.queryForObject("""
                SELECT a.ended_at=h.occurred_at AND a.ended_by=h.actor_account_id
                FROM taxido.driver_vehicle_assignment a JOIN taxido.driver_administration_audit h
                  ON h.assignment_id=a.id AND h.operation='END_ASSIGNMENT' WHERE a.id=?
                """,Boolean.class,first.assignmentId())).isTrue();
        var second=drivers.assignVehicle(d.driverId(), v.vehicleId());
        assertThat(second.assignmentId()).isNotEqualTo(first.assignmentId());
        var history=drivers.ownVehicles(driver.accountId());
        assertThat(history).hasSize(2);
        assertThat(history.getFirst().endedAt()).isNotNull();
        assertThat(history.getLast().endedAt()).isNull();
    }

    @Test
    void vehicleCanBeUsedByDifferentDriversAtDifferentTimesWithoutExposingOtherDriver() throws Exception {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        var other=seed("other-driver@example.test", "DRIVER"); var next=readyDriver(other.accountId());
        drivers.assignVehicle(d.driverId(), v.vehicleId()); drivers.endAssignment(d.driverId());
        drivers.assignVehicle(next.driverId(), v.vehicleId());
        var history=http("GET", BASE+"/vehicles", null, driver.token(), null, new LinkedHashMap<>());
        assertThat(history.statusCode()).isEqualTo(200);
        assertThat(tree(history)).hasSize(1);
        assertThat(history.body()).doesNotContain(other.email(), other.accountId().toString(), next.driverId().toString());
    }

    @Test
    void eligibilityReactsToVehicleSuspensionInactivityDriverRoleAndAccountState() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        drivers.assignVehicle(d.driverId(), v.vehicleId()); drivers.setOnline(d.driverId(), true);
        assertThat(drivers.eligibility(d.driverId()).eligible()).isTrue();
        vehicles.setActive(v.vehicleId(), false);
        assertThat(drivers.eligibility(d.driverId()).eligible()).isFalse();
        vehicles.setActive(v.vehicleId(), true); vehicles.suspend(v.vehicleId());
        assertThat(drivers.eligibility(d.driverId()).eligible()).isFalse();
        vehicles.approve(v.vehicleId());
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?", driver.accountId());
        assertThat(drivers.eligibility(d.driverId()).accountEligible()).isFalse();
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'DRIVER')", driver.accountId());
        migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", driver.accountId());
        assertThat(drivers.eligibility(d.driverId()).eligible()).isFalse();
        assertThat(drivers.eligibility(d.driverId()).online()).isTrue(); // Separate availability flag.
    }

    @Test
    void eligibilityReadsDoNotReserveCapacityOrChangeAssignments() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        drivers.assignVehicle(d.driverId(), v.vehicleId()); drivers.setOnline(d.driverId(), true);
        assertThat(drivers.eligibility(d.driverId())).isEqualTo(drivers.eligibility(d.driverId()));
        assertThat(count("driver_vehicle_assignment")).isEqualTo(1);
        assertThat(drivers.eligibility(UUID.randomUUID()).exists()).isFalse();
        assertThat(vehicles.eligibility(UUID.randomUUID()).exists()).isFalse();
    }

    @Test
    void concurrentSameDriverCreationCannotProduceDuplicates() throws Exception {
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            var one=executor.submit(() -> createOutcome(start)); var two=executor.submit(() -> createOutcome(start));
            start.countDown();
            assertThat(List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder("created", "conflict");
        }
        assertThat(count("driver_profile")).isEqualTo(1);
    }

    @Test
    void twoDriversCompetingForOneVehicleLeaveOnlyOneActiveAssignment() throws Exception {
        var d=readyDriver(driver.accountId()); var other=seed("other-driver@example.test", "DRIVER");
        var second=readyDriver(other.accountId()); var v=readyVehicle("BA123AB");
        raceAssignments(d.driverId(), v.vehicleId(), second.driverId(), v.vehicleId());
    }

    @Test
    void twoVehiclesCompetingForOneDriverLeaveOnlyOneActiveAssignment() throws Exception {
        var d=readyDriver(driver.accountId()); var first=readyVehicle("BA123AB"); var second=readyVehicle("BA456CD");
        raceAssignments(d.driverId(), first.vehicleId(), d.driverId(), second.vehicleId());
    }

    @Test
    void concurrentSuspensionAndAssignmentCannotLeaveAnEligibleVehicle() throws Exception {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        drivers.setOnline(d.driverId(), true);
        var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var assignment=executor.submit(() -> assignmentOutcome(start, d.driverId(), v.vehicleId()));
            var suspension=executor.submit(() -> {
                start.await();
                return asAdmin(() -> vehicles.suspend(v.vehicleId()));
            });
            start.countDown();
            assertThat(assignment.get(20,TimeUnit.SECONDS)).isIn("assigned", "conflict");
            assertThat(suspension.get(20,TimeUnit.SECONDS).approvalStatus()).isEqualTo("SUSPENDED");
        }
        assertThat(drivers.eligibility(d.driverId()).eligible()).isFalse();
    }

    @Test
    void assignmentStateAndRelatedChangesRollbackTogether() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            drivers.assignVehicle(d.driverId(), v.vehicleId()); drivers.setOnline(d.driverId(), true);
            throw new IllegalStateException("Test rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("driver_vehicle_assignment")).isZero();
        assertThat(drivers.me(driver.accountId()).online()).isFalse();
    }

    @Test
    void lockRefreshDoesNotUseAnEarlierCachedVehicleEligibilityDecision() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB");
        transactions.executeWithoutResult(status -> {
            assertThat(vehicles.get(v.vehicleId()).active()).isTrue();
            runtime.update("UPDATE taxido.vehicle SET active=false WHERE id=?", v.vehicleId());
            assertThatThrownBy(() -> drivers.assignVehicle(d.driverId(), v.vehicleId())).isInstanceOf(DriverException.class);
            status.setRollbackOnly();
        });
        assertThat(count("driver_vehicle_assignment")).isZero();
    }

    @Test
    void allThreeHttpEndpointsReturnOnlyCurrentDriversData() throws Exception {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB"); drivers.assignVehicle(d.driverId(), v.vehicleId());
        var other=seed("other-driver@example.test", "DRIVER"); var second=readyDriver(other.accountId());
        var otherVehicle=readyVehicle("KE999ZZ"); drivers.assignVehicle(second.driverId(), otherVehicle.vehicleId());
        var me=get(BASE+"?accountId="+other.accountId()+"&driverId="+second.driverId(), driver);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(tree(me).get("driverId").asString()).isEqualTo(d.driverId().toString());
        var history=get(BASE+"/vehicles", driver);
        assertThat(history.statusCode()).isEqualTo(200);
        assertThat(history.body()).contains("BA123AB").doesNotContain("KE999ZZ", other.email(), other.accountId().toString());
        var active=get(BASE+"/active-vehicle", driver);
        assertThat(active.statusCode()).isEqualTo(200);
        assertThat(tree(active).get("vehicleId").asString()).isEqualTo(v.vehicleId().toString());
        assertThat(active.headers().firstValue("cache-control")).contains("no-store");
        assertThat(me.body()).doesNotContain("password", "hash", "email", "session", "approvedBy");
    }

    @Test
    void missingDriverOrActiveVehicleIs404AndHistoryIsEmptyWithoutWrites() throws Exception {
        assertThat(get(BASE, driver).statusCode()).isEqualTo(404);
        assertThat(count("driver_profile")).isZero();
        drivers.create(driver.accountId());
        assertThat(get(BASE+"/active-vehicle", driver).statusCode()).isEqualTo(404);
        assertThat(tree(get(BASE+"/vehicles", driver))).isEmpty();
        assertThat(count("driver_vehicle_assignment")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings={"", "/vehicles", "/active-vehicle"})
    void anonymousAndCustomerRequestsAreRejected(String suffix) throws Exception {
        assertThat(get(BASE+suffix, null).statusCode()).isEqualTo(401);
        assertThat(get(BASE+suffix, customer).statusCode()).isEqualTo(403);
        assertThat(get(BASE+suffix, admin).statusCode()).isEqualTo(403);
    }

    @Test
    void noPublicDriverRegistrationApprovalOrVehicleMutationExists() throws Exception {
        var d=drivers.create(driver.accountId());
        for (String path:List.of("/api/v1/drivers/register", "/api/v1/drivers/me", "/api/v1/drivers/"+d.driverId()+"/approve",
                "/api/v1/admin/drivers/approve", "/api/v1/vehicles")) {
            assertThat(http("POST", path, Map.of("approvalStatus", "APPROVED", "accountId", admin.accountId()), driver.token(), null,
                    new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        }
        assertThat(drivers.me(driver.accountId()).approvalStatus()).isEqualTo("PENDING");
        assertThat(count("vehicle")).isZero();
    }

    @Test
    void webCookieReadAndCsrfOnForbiddenMutationsKeepExistingTransportRules() throws Exception {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB"); drivers.assignVehicle(d.driverId(), v.vehicleId());
        csrf();
        assertThat(http("POST", "/api/v1/web/auth/login", Map.of("email", driver.email(), "password", PASSWORD), null,
                jar.get(policy.csrfCookieName()), jar).statusCode()).isEqualTo(204);
        for (String suffix:List.of("", "/vehicles", "/active-vehicle")) {
            assertThat(http("GET", BASE+suffix, null, null, null, jar).statusCode()).isEqualTo(200);
        }
        var noCsrf=http("POST", BASE, Map.of("approvalStatus", "APPROVED"), null, null, jar);
        assertThat(noCsrf.statusCode()).isEqualTo(403);
        assertThat(tree(noCsrf).get("code").asString()).isEqualTo("CSRF_INVALID");
        csrf();
        assertThat(http("POST", BASE, Map.of("approvalStatus", "APPROVED"), null, jar.get(policy.csrfCookieName()), jar)
                .statusCode()).isEqualTo(403);
        assertThat(http("GET", BASE, null, driver.token(), null, jar).statusCode()).isEqualTo(400);
    }

    @Test
    void accountDeactivationAndRoleRemovalImmediatelyStopDriverHttpAccess() throws Exception {
        drivers.create(driver.accountId());
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?", driver.accountId());
        assertThat(get(BASE, driver).statusCode()).isEqualTo(403);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'DRIVER')", driver.accountId());
        migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", driver.accountId());
        assertThat(get(BASE, driver).statusCode()).isEqualTo(401);
    }

    @Test
    void changingCustomerProfileOnMultiRoleAccountDoesNotChangeDriverApproval() throws Exception {
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", driver.accountId());
        var d=drivers.create(driver.accountId());
        assertThat(http("POST", "/api/v1/customers/me", Map.of("firstName", "Test", "lastName", "Customer", "phoneNumber", "+421900123456"),
                driver.token(), null, new LinkedHashMap<>()).statusCode()).isEqualTo(201);
        assertThat(http("PATCH", "/api/v1/customers/me", Map.of("firstName", "Changed"), driver.token(), null, new LinkedHashMap<>())
                .statusCode()).isEqualTo(200);
        assertThat(drivers.me(driver.accountId()).driverId()).isEqualTo(d.driverId());
        assertThat(drivers.me(driver.accountId()).approvalStatus()).isEqualTo("PENDING");
    }

    @Test
    void v6UpgradeRepeatValidateAndRuntimeDdlHistoryProtection() {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("57");
        for (String table:List.of("driver_profile", "vehicle", "driver_vehicle_assignment")) {
            for (String sql:List.of("ALTER TABLE taxido."+table+" ADD bad integer", "DROP TABLE taxido."+table,
                    "TRUNCATE taxido."+table, "DELETE FROM taxido."+table)) {
                assertThatThrownBy(() -> runtime.execute(sql)).isInstanceOf(DataAccessException.class);
            }
        }
        assertThatThrownBy(() -> runtime.execute("CREATE TABLE taxido.bad_driver(id integer)")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.execute("SELECT * FROM taxido.flyway_schema_history")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void databaseEnforcesForeignKeysApprovalChecksAndBothActiveAssignmentConstraints() {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB"); var a=drivers.assignVehicle(d.driverId(), v.vehicleId());
        var other=seed("other-driver@example.test", "DRIVER"); var second=readyDriver(other.accountId()); var v2=readyVehicle("KE999ZZ");
        assertThatThrownBy(() -> insertAssignment(d.driverId(), v2.vehicleId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertAssignment(second.driverId(), v.vehicleId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertAssignment(UUID.randomUUID(), v2.vehicleId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertAssignment(second.driverId(), UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.driver_profile SET approved_by=account_id WHERE id=?", d.driverId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.driver_profile SET approval_status='PENDING', online=true WHERE id=?", d.driverId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.execute("UPDATE taxido.vehicle SET registration_number=registration_number")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.execute("UPDATE taxido.driver_profile SET account_id=account_id")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.execute("UPDATE taxido.driver_vehicle_assignment SET vehicle_id=vehicle_id")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> migration.update("UPDATE taxido.vehicle SET passenger_capacity=0 WHERE id=?", v.vehicleId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> migration.update("UPDATE taxido.vehicle SET category='UNKNOWN' WHERE id=?", v.vehicleId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> migration.update("UPDATE taxido.vehicle SET registration_number='bad-plate' WHERE id=?", v.vehicleId()))
                .isInstanceOf(DataAccessException.class);
        assertThat(runtime.queryForObject("SELECT ended_at IS NULL FROM taxido.driver_vehicle_assignment WHERE id=?", Boolean.class, a.assignmentId()))
                .isTrue();
    }

    @Test
    void driverDataStoreFailureIsSafeUniformJson() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive driver details")).when(driverRepository).findByAccountId(any());
        var response=get(BASE, driver);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(tree(response).get("code").asString()).isEqualTo("DRIVERS_UNAVAILABLE");
        assertThat(response.body()).doesNotContain("sensitive", driver.token(), driver.email(), "SQLException");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void normalDriverOperationsDoNotLogCredentialsOrVehicleData(CapturedOutput output) throws Exception {
        var d=readyDriver(driver.accountId()); var v=readyVehicle("BA123AB"); drivers.assignVehicle(d.driverId(), v.vehicleId());
        get(BASE, driver); get(BASE+"/vehicles", driver);
        assertThat(output.getAll()).doesNotContain(PASSWORD, driver.token(), admin.token(), driver.email(), "BA123AB");
    }

    private Actor seed(String email, String role) {
        UUID account=UUID.randomUUID();
        migration.update("INSERT INTO taxido.identity_account VALUES (?, ?, 'ACTIVE', now(), now())", account, email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", account, passwords.encode(PASSWORD));
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, ?)", account, role);
        String token=tokens.generate();
        migration.update("INSERT INTO taxido.identity_session(id, account_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, ?, now(), now()+interval '15 minutes')", UUID.randomUUID(), account, tokens.hash(token));
        return new Actor(account, email, token);
    }
    private UUID sessionId(Actor actor) { return identities.authenticate(tokens.hash(actor.token()), Instant.now()).orElseThrow().sessionId(); }
    private void install(Actor actor) {
        var principal=identities.authenticate(tokens.hash(actor.token()), Instant.now()).orElseThrow();
        var authorities=principal.roles().stream().map(role -> new SimpleGrantedAuthority("ROLE_"+role.name())).toList();
        var context=SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities));
        SecurityContextHolder.setContext(context);
    }
    private <T> T asAdmin(Callable<T> operation) throws Exception {
        install(admin);
        try { return operation.call(); } finally { SecurityContextHolder.clearContext(); }
    }
    private DriverView readyDriver(UUID account) { var d=drivers.create(account); return drivers.approve(d.driverId()); }
    private VehicleView vehicle(String plate) { return vehicles.create(plate, "Test Brand", "Test Model", 4, Vehicle.Category.ECONOMY); }
    private VehicleView readyVehicle(String plate) {
        var v=vehicle(plate); vehicles.approve(v.vehicleId()); return vehicles.setActive(v.vehicleId(), true);
    }
    private int count(String table) { return runtime.queryForObject("SELECT count(*) FROM taxido."+table, Integer.class); }
    private String createOutcome(CountDownLatch start) throws Exception {
        start.await();
        return asAdmin(() -> { try { drivers.create(driver.accountId()); return "created"; } catch (DriverException e) { return "conflict"; } });
    }
    private void raceAssignments(UUID d1, UUID v1, UUID d2, UUID v2) throws Exception {
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            var one=executor.submit(() -> assignmentOutcome(start,d1,v1)); var two=executor.submit(() -> assignmentOutcome(start,d2,v2));
            start.countDown();
            assertThat(List.of(one.get(20,TimeUnit.SECONDS),two.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("assigned","conflict");
        }
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_vehicle_assignment WHERE ended_at IS NULL",Integer.class)).isEqualTo(1);
    }
    private String assignmentOutcome(CountDownLatch start, UUID d, UUID v) throws Exception {
        start.await();
        return asAdmin(() -> { try { drivers.assignVehicle(d,v); return "assigned"; } catch(DriverException e) { return "conflict"; } });
    }
    private void insertAssignment(UUID d, UUID v) {
        runtime.update("INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at) VALUES (?,?,?,?,now())",
                UUID.randomUUID(),d,v,admin.accountId());
    }
    private HttpResponse<String> get(String path, Actor actor) throws Exception {
        return http("GET",path,null,actor==null?null:actor.token(),null,new LinkedHashMap<>());
    }
    private void csrf() throws Exception { assertThat(http("GET","/api/v1/web/auth/csrf",null,null,null,jar).statusCode()).isEqualTo(200); }
    private JsonNode tree(HttpResponse<String> response) { return mapper.readTree(response.body()); }
    private HttpResponse<String> http(String method,String path,Object body,String bearer,String csrf,Map<String,String> cookies) throws Exception {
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
    private record Actor(UUID accountId,String email,String token) {
        @Override public String toString() { return "Actor[accountId="+accountId+"]"; }
    }
}
