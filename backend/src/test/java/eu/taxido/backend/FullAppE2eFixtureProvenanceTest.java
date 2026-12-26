package eu.taxido.backend;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
class FullAppE2eFixtureProvenanceTest {
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();
    private static final UUID DRIVER = UUID.randomUUID();
    @Container
    static final PostgreSQLContainer POSTGRES = database();
    private static JdbcTemplate sql;

    private static PostgreSQLContainer database() {
        return new PostgisTestContainer().withDatabaseName("taxido_ad03_provenance")
            .withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()), "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()), "/opt/taxido/bootstrap.sql");
    }
    private static JdbcTemplate sql(PostgreSQLContainer postgres) {
        return new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
    }
    @BeforeAll
    static void migrate() {
        sql = sql(POSTGRES);
        Flyway.configure().dataSource(sql.getDataSource()).defaultSchema("taxido").createSchemas(false).load().migrate();
        sql.execute("CREATE TABLE taxido.fullapp_provenance_history_backup AS SELECT * FROM taxido.flyway_schema_history");
    }
    @AfterEach
    void restoreOnlyThisDisposableHistory() {
        sql.execute("DELETE FROM taxido.flyway_schema_history");
        sql.execute("INSERT INTO taxido.flyway_schema_history SELECT * FROM taxido.fullapp_provenance_history_backup");
    }
    @Test
    void theCurrentSchemaPreservesTheExactRunnerIdentityContract() {
        var identity = FullAppE2eFixture.verifiedIdentity(sql, POSTGRES.getContainerId(), DRIVER);
        assertThat(identity).isEqualTo(Map.of("springPid", ProcessHandle.current().pid(), "database", POSTGRES.getDatabaseName(),
            "postgresContainer", POSTGRES.getContainerId(), "driverId", DRIVER.toString(), "migration", MigrationCatalog.latestVersion()));
        assertThat(identity.get("migration")).isInstanceOf(Integer.class);
        assertThat(FullAppE2eFixture.verifiedIdentity(sql, POSTGRES.getContainerId(), DRIVER)).isEqualTo(identity);
    }
    @Test
    void anOlderRealSchemaCannotProduceAManifest() {
        try (var postgres = database()) {
            postgres.start();
            var oldSql = sql(postgres);
            var oldFlyway = Flyway.configure().dataSource(oldSql.getDataSource()).defaultSchema("taxido").createSchemas(false).target("40").load();
            oldFlyway.migrate();
            assertThat(oldFlyway.info().current().getVersion().toString()).isEqualTo("40");
            assertThatThrownBy(() -> FullAppE2eFixture.verifiedIdentity(oldSql, postgres.getContainerId(), DRIVER))
                .isInstanceOfAny(FlywayException.class, AssertionError.class);
        }
    }
    @ParameterizedTest
    @ValueSource(strings = {"MISSING", "FAILED", "FUTURE", "FORGED", "CHECKSUM", "ORDER", "EMPTY"})
    void incompleteOrUnverifiedHistoryCannotProduceAManifest(String cause) {
        switch (cause) {
            case "MISSING" -> sql.update("DELETE FROM taxido.flyway_schema_history WHERE version='17'");
            case "FAILED" -> sql.update("UPDATE taxido.flyway_schema_history SET success=false WHERE version='41'");
            case "FUTURE" -> sql.update("UPDATE taxido.flyway_schema_history SET version=? WHERE version=?",
                Integer.toString(MigrationCatalog.latestVersion() + 1), MigrationCatalog.latest());
            case "FORGED" -> sql.update("UPDATE taxido.flyway_schema_history SET version='41.1' WHERE version='17'");
            case "CHECKSUM" -> sql.update("UPDATE taxido.flyway_schema_history SET checksum=checksum+1 WHERE version='41'");
            case "ORDER" -> sql.update("UPDATE taxido.flyway_schema_history SET installed_rank=100 WHERE version='40'");
            case "EMPTY" -> sql.update("DELETE FROM taxido.flyway_schema_history");
            default -> throw new IllegalArgumentException(cause);
        }
        if (cause.equals("FORGED"))
            assertThat(sql.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE success", Integer.class)).isEqualTo(MigrationCatalog.total());
        assertThatThrownBy(() -> FullAppE2eFixture.verifiedIdentity(sql, POSTGRES.getContainerId(), DRIVER))
            .isInstanceOfAny(FlywayException.class, AssertionError.class);
    }
    @Test
    void databaseFailureHasNoExpectedVersionFallback() throws SQLException {
        var unavailable = mock(DataSource.class);
        when(unavailable.getConnection()).thenThrow(new SQLException("Controlled unavailable provenance database"));
        assertThatThrownBy(() -> FullAppE2eFixture.verifiedIdentity(new JdbcTemplate(unavailable), POSTGRES.getContainerId(), DRIVER))
            .isInstanceOf(FlywayException.class);
    }
}
