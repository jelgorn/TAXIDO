import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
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
        var versions = java.util.Arrays.stream(flyway.info().applied()).map(m -> m.getVersion().getVersion()).toList();
        if (!versions.equals(java.util.stream.IntStream.rangeClosed(1, 57).mapToObj(Integer::toString).toList()))
            throw new AssertionError("V1-V57 required");
        String file = Files.readString(Path.of("ops/staging/runtime-check.sql"));
        String begin = "BEGIN READ ONLY;";
        String query = file.substring(file.indexOf(begin) + begin.length(), file.lastIndexOf("ROLLBACK;"));
        if (!runtimeCheck(query)) throw new AssertionError("Runtime TLS/grants check failed");
        try (var owner = connect("test_bootstrap", value("D2_TEST_BOOTSTRAP_PASSWORD")); var s = owner.createStatement()) {
            s.execute("GRANT CREATE ON SCHEMA taxido TO taxido_app");
            if (runtimeCheck(query)) throw new AssertionError("Unsafe runtime schema privilege was accepted");
            s.execute("REVOKE CREATE ON SCHEMA taxido FROM taxido_app");
            s.execute("GRANT UPDATE(reserved_cents) ON taxido.sandbox_financial_budget TO taxido_app");
            if (runtimeCheck(query)) throw new AssertionError("Unsafe budget column write was accepted");
            s.execute("REVOKE UPDATE(reserved_cents) ON taxido.sandbox_financial_budget FROM taxido_app");
            s.execute("GRANT UPDATE(reserved_units) ON taxido.google_usage_counter TO taxido_app");
            if (runtimeCheck(query)) throw new AssertionError("Unsafe Google counter column write was accepted");
            s.execute("REVOKE UPDATE(reserved_units) ON taxido.google_usage_counter FROM taxido_app");
            s.execute("GRANT UPDATE(approved_scope) ON taxido.google_billing_policy TO taxido_app");
            if (runtimeCheck(query)) throw new AssertionError("Unsafe Google scope column write was accepted");
            s.execute("REVOKE UPDATE(approved_scope) ON taxido.google_billing_policy FROM taxido_app");
        }
        if (!runtimeCheck(query)) throw new AssertionError("Restored permissions failed");
        System.out.println("D2_LOCAL_DB_PASS: TLS verify-full, PostGIS, V1-V57, runtime grants, elevated-privilege rejection");
        if (args.length == 2) packaged(Path.of(args[0]), Path.of(args[1]));
    }

    static void packaged(Path jar, Path log) throws Exception {
        var javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var config = Path.of("ops/staging/application-staging.properties").toAbsolutePath().toUri();
        var launch = new ProcessBuilder(javaExecutable, "-jar",jar.toString(),"--server.port=0",
                "--spring.profiles.active=staging","--spring.config.additional-location="+config);
        launch.environment().keySet().removeIf(k -> k.startsWith("SPRING_") || k.startsWith("TAXIDO_")
                || k.startsWith("GOOGLE_") || javaOptions(k));
        for (String line : Files.readAllLines(Path.of("ops/staging/backend.env.example"))) {
            int delimiter = line.indexOf('=');
            if (delimiter > 0 && !line.startsWith("#")) launch.environment().put(line.substring(0,delimiter),line.substring(delimiter+1));
        }
        launch.environment().remove("SPRING_CONFIG_ADDITIONAL_LOCATION");
        launch.environment().put("TAXIDO_DB_URL",value("D2_TEST_JDBC"));
        launch.environment().put("TAXIDO_DB_APP_PASSWORD",value("D2_TEST_APP_PASSWORD"));
        launch.environment().put("TAXIDO_VERIFICATION_HMAC_SECRET",
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new java.security.SecureRandom().generateSeed(32)));
        launch.redirectErrorStream(true).redirectOutput(log.toFile());
        var child = launch.start();
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            String base = null;
            var deadline = Instant.now().plusSeconds(45);
            var port = Pattern.compile("Tomcat started on port ([0-9]+)");
            while (Instant.now().isBefore(deadline) && child.isAlive()) {
                var found = port.matcher(Files.exists(log) ? Files.readString(log) : "");
                if (found.find()) { base = "http://127.0.0.1:"+found.group(1); break; }
                Thread.sleep(250);
            }
            if (base == null) throw new AssertionError("Packaged staging runtime failed to start");
            var health = get(http,base+"/actuator/health");
            if (health.statusCode()!=200 || !health.body().matches("\\s*\\{\\s*\"status\"\\s*:\\s*\"UP\"\\s*}\\s*"))
                throw new AssertionError("Private health failed");
            for (String path : java.util.List.of("/api/v1/customers/me","/api/v1/drivers/me","/api/v1/payments/methods")) {
                if (get(http,base+path).statusCode()!=401) throw new AssertionError("Bearer boundary failed");
            }
            if (get(http,base+"/actuator/env").statusCode()==200) throw new AssertionError("Unexpected management exposure");
            System.out.println("D2_PACKAGED_PASS: staging profile, Flyway off at startup, private health, bearer required");
        } finally {
            child.destroy();
            if (!child.waitFor(15,TimeUnit.SECONDS)) {
                child.destroyForcibly();
                if (!child.waitFor(5,TimeUnit.SECONDS)) throw new AssertionError("Packaged runtime did not exit");
            }
        }
    }
    static boolean javaOptions(String key) {
        return java.util.Set.of("JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS","CLASSPATH").contains(key);
    }
    static HttpResponse<String> get(HttpClient http, String uri) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
