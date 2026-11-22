import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;

/** Local disposable DB test only, never packaged in the application JAR. */
public class LocalDbGate {
    static String value(String name) { return System.getenv(name); }
    static Connection connect(String user, String password) throws Exception {
        return DriverManager.getConnection(value("D2_TEST_JDBC"), user, password);
    }
    static boolean runtimeCheck(String sql) throws Exception {
        try (var c = connect("taxido_app", value("D2_TEST_APP_PASSWORD"))) {
            c.setReadOnly(true);
            c.setAutoCommit(false);
            try (var s = c.createStatement(); var r = s.executeQuery(sql)) {
                boolean pass = r.next() && r.getString(1).equals("D2_DB_PASS");
                c.rollback();
                return pass;
            }
        }
    }
    public static void main(String[] args) throws Exception {
        if (!value("D2_TEST_JDBC").matches("jdbc:postgresql://localhost:[0-9]+/taxido_d2_staging\\?sslmode=verify-full&sslrootcert=.+"))
            throw new IllegalArgumentException("Disposable loopback TLS DB only");
        var flyway = Flyway.configure().dataSource(value("D2_TEST_JDBC"), "taxido_migration", value("D2_TEST_MIGRATION_PASSWORD"))
                .defaultSchema("taxido").schemas("taxido").createSchemas(false).cleanDisabled(true)
                .locations("filesystem:" + Path.of("backend/src/main/resources/db/migration").toAbsolutePath()).load();
        flyway.migrate();
        flyway.validate();
        if (flyway.info().applied().length != 26) throw new AssertionError("V1-V26 required");
        String file = Files.readString(Path.of("ops/staging/runtime-check.sql"));
        String query = file.substring(file.indexOf("SELECT 'D2_DB_PASS'"), file.lastIndexOf("ROLLBACK;"));
        if (!runtimeCheck(query)) throw new AssertionError("Runtime TLS/grants check failed");
        try (var owner = connect("test_bootstrap", value("D2_TEST_BOOTSTRAP_PASSWORD")); var s = owner.createStatement()) {
            s.execute("GRANT CREATE ON SCHEMA taxido TO taxido_app");
            if (runtimeCheck(query)) throw new AssertionError("Unsafe runtime schema privilege was accepted");
            s.execute("REVOKE CREATE ON SCHEMA taxido FROM taxido_app");
        }
        if (!runtimeCheck(query)) throw new AssertionError("Restored permissions failed");
        System.out.println("D2_LOCAL_DB_PASS: TLS verify-full, V1-V26, runtime grants, elevated-privilege rejection");
    }
}
