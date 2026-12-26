package eu.taxido.backend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BootstrapIntegrationTest {

    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgisTestContainer()
            .withDatabaseName("taxido_test")
            .withUsername("taxido_test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");

    private static Flyway flyway;
    private static MigrateResult initialMigration;

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        // Provision with the migration role before starting the runtime context.
        flyway = migrationConfiguration("classpath:db/migration");
        initialMigration = flyway.migrate();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "taxido_app");
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
    }

    private static Flyway migrationConfiguration(String location) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido")
                .schemas("taxido")
                .createSchemas(false)
                .cleanDisabled(true)
                .locations(location)
                .load();
    }

    @Autowired
    private ApplicationContext context;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    @Test
    void applicationStartsWithRuntimeRoleAndWithoutRuntimeFlyway() {
        assertThat(context).isNotNull();
        assertThat(POSTGRES.isRunning()).isTrue();
        assertThat(jdbc.queryForObject("select current_user", String.class)).isEqualTo("taxido_app");
        assertThat(context.getBeansOfType(Flyway.class)).isEmpty();
        assertThat(context.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto"))
                .isEqualTo("validate");
    }

    @Test
    void v1AndV2AreAppliedByMigrationRole() {
        assertThat(initialMigration.migrationsExecuted).isEqualTo(MigrationCatalog.total());
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo(MigrationCatalog.latest());
        assertThat(jdbc.queryForObject("select metadata_value from taxido.application_metadata "
                + "where metadata_key = 'bootstrap.version'", String.class)).isEqualTo("1");
    }

    @Test
    void repeatMigrationIsSafeAndChecksumValidationPasses() throws SQLException {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD);
             var statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from taxido.flyway_schema_history "
                     + "where version = '1' and success")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void changedMigrationFailsChecksumValidation(@TempDir Path directory) throws IOException {
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V1__create_application_metadata.sql")) {
            assertThat(stream).isNotNull();
            String modified = new String(stream.readAllBytes(), StandardCharsets.UTF_8) + "\nSELECT 42;\n";
            Files.writeString(directory.resolve("V1__create_application_metadata.sql"), modified);
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V2__create_identity.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V2__create_identity.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V3__create_refresh_sessions.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V3__create_refresh_sessions.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V4__create_password_reset.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V4__create_password_reset.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V5__create_customers.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V5__create_customers.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V6__create_drivers_vehicles.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V6__create_drivers_vehicles.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V7__create_onboarding_audit.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V7__create_onboarding_audit.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V8__create_fleet.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V8__create_fleet.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V9__create_pricing.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V9__create_pricing.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V10__create_bookings.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V10__create_bookings.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V11__booking_state_transitions.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V11__booking_state_transitions.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V12__create_dispatch_offers.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V12__create_dispatch_offers.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V13__atomic_dispatch_acceptance.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V13__atomic_dispatch_acceptance.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V14__booking_driver_arrival.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V14__booking_driver_arrival.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V17__administrative_ride_recovery.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V17__administrative_ride_recovery.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V16__booking_ride_completion.sql")) {
            Files.write(directory.resolve("V16__booking_ride_completion.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V15__booking_ride_start.sql")) {
            assertThat(stream).isNotNull();
            Files.write(directory.resolve("V15__booking_ride_start.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V18__booking_state_receipt_integrity.sql")) {
            Files.write(directory.resolve("V18__booking_state_receipt_integrity.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V19__immutable_historical_closures.sql")) {
            Files.write(directory.resolve("V19__immutable_historical_closures.sql"), stream.readAllBytes());
        }
        try (var stream = getClass().getResourceAsStream("/db/migration/V20__runtime_least_privilege.sql")) {
            Files.write(directory.resolve("V20__runtime_least_privilege.sql"), stream.readAllBytes());
        }
        var result = migrationConfiguration("filesystem:" + directory).validateWithResult();
        assertThat(result.validationSuccessful).isFalse();
        assertThat(result.invalidMigrations).hasSize(1);
        assertThat(result.invalidMigrations.getFirst().errorDetails.errorCode.toString())
                .isEqualTo("CHECKSUM_MISMATCH");
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
    }

    @Test
    void runtimeCanPerformOnlyRequiredMetadataCrud() {
        assertThat(jdbc.queryForObject("SELECT metadata_value FROM taxido.application_metadata WHERE metadata_key='bootstrap.version'",String.class)).isEqualTo("1");
        for(String statement:java.util.List.of("INSERT INTO taxido.application_metadata VALUES ('denied','value')",
                "UPDATE taxido.application_metadata SET metadata_value='denied' WHERE metadata_key='bootstrap.version'",
                "DELETE FROM taxido.application_metadata WHERE metadata_key='bootstrap.version'")) {
            assertThatThrownBy(()->jdbc.execute(statement)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThat(jdbc.queryForObject("SELECT metadata_value FROM taxido.application_metadata WHERE metadata_key='bootstrap.version'",String.class)).isEqualTo("1");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "create table taxido.forbidden (id integer)",
            "create table public.forbidden (id integer)",
            "create schema forbidden",
            "create temporary table forbidden (id integer)",
            "alter table taxido.application_metadata add column forbidden integer",
            "drop table taxido.application_metadata",
            "truncate table taxido.application_metadata",
            "select * from taxido.flyway_schema_history",
            "set role taxido_migration"
    })
    void runtimeCannotPerformDdlOrAccessMigrationPrivileges(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.execute(sql))
                    .isInstanceOf(SQLException.class)
                    .extracting(error -> ((SQLException) error).getSQLState())
                    .isEqualTo("42501");
        }
    }

    @Test
    void healthIsPublicAndContainsNoInternalDetails() throws Exception {
        var response = get("/actuator/health");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"status\":\"UP\"}");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
    }

    @Test
    void unauthenticatedDomainApiIsRejectedWithoutLoginRedirect() throws Exception {
        var response = get("/api/v1/bookings");
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().allValues("location")).isEmpty();
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/env", "/actuator/configprops",
            "/actuator/beans", "/actuator/health/db", "/login"})
    void internalManagementAndLoginAreNotPublic(String path) throws Exception {
        assertThat(get(path).statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
