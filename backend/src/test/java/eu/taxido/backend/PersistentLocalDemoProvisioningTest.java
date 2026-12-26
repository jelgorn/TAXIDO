package eu.taxido.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

@Testcontainers
class PersistentLocalDemoProvisioningTest {
    private static final String APP = UUID.randomUUID().toString();
    private static final String MIGRATION = UUID.randomUUID().toString();
    private static final String PASSWORD = UUID.randomUUID() + "-Demo1!";
    private static final String VERIFICATION_SECRET = UUID.randomUUID().toString()+UUID.randomUUID();
    @Container static final GenericContainer<?> MAIL = new GenericContainer<>("axllent/mailpit:v1.32.0")
        .withExposedPorts(1025,8025).waitingFor(Wait.forHttp("/api/v1/messages").forPort(8025));

    @Container static final PostgreSQLContainer DB = new PostgisTestContainer()
        .withDatabaseName("taxido_provisioning_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
        .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
        .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
        .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");

    @Test void resumesAfterVehicleAndTariffCreation() throws Exception {
        Flyway.configure().dataSource(DB.getJdbcUrl(),"taxido_migration",MIGRATION)
            .defaultSchema("taxido").createSchemas(false).load().migrate();
        var fixtureSql = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword()));
        var reads = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),"taxido_app",APP));
        UUID admin=UUID.randomUUID(), first=UUID.randomUUID(), second=UUID.randomUUID();
        try(var app=startSpring(); var http=HttpClient.newHttpClient()) {
            var encoded=app.getBean(PasswordEncoder.class).encode(PASSWORD);
            identity(fixtureSql,admin,"pricing-admin","ADMIN",encoded);
            identity(fixtureSql,first,"driver","CUSTOMER",encoded);
            identity(fixtureSql,second,"driver-two","CUSTOMER",encoded);
            var api=api(app);
            verifyBootstrapRecovery(fixtureSql,reads,admin);
            var token=new ObjectMapper().readTree(post(http,api+"/auth/login",null,
                new ObjectMapper().writeValueAsString(java.util.Map.of("email","pricing-admin@next-auth.example.test","password",PASSWORD)),200)).get("accessToken").asString();
            post(http,api+"/admin/vehicles",token,"""
                {"registrationNumber":"AUTO05C","brand":"Synthetic","model":"Persistent Demo","passengerCapacity":6,"category":"ECONOMY"}
                """,201);
            post(http,api+"/admin/pricing/tariffs",token,"""
                {"versionNumber":1,"serviceType":"TAXI","vehicleCategory":"ECONOMY","currency":"EUR",
                "perKmNet":1.5,"outsidePerKmNet":1.5,"minimumNet":6,"vatPercent":23,
                "validFrom":"2025-01-01T00:00:00Z","validUntil":"2100-01-01T00:00:00Z"}
                """,201);
            assertThat(reads.queryForObject("SELECT approval_status FROM taxido.vehicle",String.class)).isEqualTo("PENDING");
            assertThat(reads.queryForObject("SELECT status FROM taxido.pricing_tariff_version",String.class)).isEqualTo("DRAFT");

            var driver=new PersistentLocalDemo(reads,api,PASSWORD).provisionResources(admin,first,second);
            assertThat(new PersistentLocalDemo(reads,api,PASSWORD).provisionResources(admin,first,second)).isEqualTo(driver);
            assertThat(reads.queryForObject("SELECT count(*) FROM taxido.vehicle WHERE active AND approval_status='APPROVED'",Integer.class)).isEqualTo(1);
            assertThat(reads.queryForObject("SELECT count(*) FROM taxido.pricing_tariff_version WHERE status='ACTIVE'",Integer.class)).isEqualTo(4);
            assertThat(reads.queryForObject("SELECT count(*) FROM taxido.driver_vehicle_assignment WHERE ended_at IS NULL",Integer.class)).isEqualTo(1);

            post(http,api+"/admin/pricing/tariffs",token,"""
                {"versionNumber":2,"serviceType":"TAXI","vehicleCategory":"ECONOMY","currency":"EUR",
                "perKmNet":2,"outsidePerKmNet":2,"minimumNet":6,"vatPercent":23,
                "validFrom":"2025-01-01T00:00:00Z","validUntil":"2100-01-01T00:00:00Z"}
                """,201);
            assertThatThrownBy(() -> new PersistentLocalDemo(reads,api,PASSWORD).provisionResources(admin,first,second))
                .isInstanceOf(IllegalStateException.class).hasMessage("Ambiguous demo tariff: ECONOMY");
            assertThat(reads.queryForObject("SELECT status FROM taxido.pricing_tariff_version WHERE version_number=2",String.class))
                .isEqualTo("DRAFT");
        }
    }

    private static void verifyBootstrapRecovery(JdbcTemplate fixtureSql,JdbcTemplate reads,UUID admin) {
        fixtureSql.execute("CREATE ROLE taxido_demo_provisioner LOGIN IN ROLE taxido_admin_provisioner");
        assertThat(PersistentLocalDemo.disableExistingProvisioner(reads,admin,()->fixtureSql)).isTrue();
        assertThat(fixtureSql.queryForObject("SELECT rolcanlogin FROM pg_roles WHERE rolname='taxido_demo_provisioner'",Boolean.class)).isFalse();
    }

    @Test void registrationContinuesAcrossSpringRestartsAndDemoReusesTheAccount() throws Exception {
        Flyway.configure().dataSource(DB.getJdbcUrl(),"taxido_migration",MIGRATION)
            .defaultSchema("taxido").createSchemas(false).load().migrate();
        var reads = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),"taxido_app",APP));
        var json=new ObjectMapper();
        String email="restart-demo@next-auth.example.test", registration, completion;
        try(var app=startSpring(); var http=HttpClient.newHttpClient()) {
            registration=json.readTree(post(http,api(app)+"/auth/registration",null,
                json.writeValueAsString(java.util.Map.of("email",email)),202)).get("registrationToken").asString();
        }
        // The queued mail, the code and the right to finish each outlive the process that created them.
        try(var app=startSpring(); var http=HttpClient.newHttpClient()) {
            assertThat(app.getBean(eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher.class).deliverNext()).isTrue();
        }
        try(var app=startSpring(); var http=HttpClient.newHttpClient()) {
            completion=json.readTree(post(http,api(app)+"/auth/registration/verify",null,json.writeValueAsString(java.util.Map.of(
                "registrationToken",registration,"email",email,"code",latestCode(http,json))),200)).get("completionToken").asString();
            assertThat(reads.queryForObject("SELECT count(*) FROM taxido.identity_account WHERE email_normalized=?",Integer.class,email)).isZero();
        }
        String mailpit="http://"+MAIL.getHost()+":"+MAIL.getMappedPort(8025);
        try(var app=startSpring(); var http=HttpClient.newHttpClient()) {
            post(http,api(app)+"/auth/registration/complete",null,json.writeValueAsString(java.util.Map.of("registrationToken",registration,
                "completionToken",completion,"email",email,"password",PASSWORD)),200);
            UUID account=reads.queryForObject("SELECT id FROM taxido.identity_account WHERE email_normalized=? AND state='ACTIVE'",UUID.class,email);
            Runnable deliver=app.getBean(eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher.class)::deliverNext;
            var demo=new PersistentLocalDemo(reads,api(app),PASSWORD);
            assertThat(demo.account(email,mailpit,deliver)).isEqualTo(account);
            assertThat(demo.account("fresh-demo@next-auth.example.test",mailpit,deliver)).isNotEqualTo(account);
        }
    }

    private static String latestCode(HttpClient http,ObjectMapper json) throws Exception {
        var latest=http.send(HttpRequest.newBuilder(URI.create("http://"+MAIL.getHost()+":"+MAIL.getMappedPort(8025)+"/api/v1/message/latest")).GET().build(),HttpResponse.BodyHandlers.ofString());
        var match=java.util.regex.Pattern.compile("(?m)^([0-9]{6})\\r?$").matcher(json.readTree(latest.body()).get("Text").asString());
        assertThat(match.find()).isTrue();
        return match.group(1);
    }

    private static ServletWebServerApplicationContext startSpring() {
        return (ServletWebServerApplicationContext)new SpringApplicationBuilder(TaxidoApplication.class).profiles("test").run(
            "--server.address=127.0.0.1","--server.port=0","--spring.datasource.url="+DB.getJdbcUrl(),"--spring.datasource.password="+APP,
            "--spring.mail.host="+MAIL.getHost(),"--spring.mail.port="+MAIL.getMappedPort(1025),
            "--taxido.identity.delivery-enabled=false","--taxido.identity.verification.hmac-secret="+VERIFICATION_SECRET);
    }

    private static String api(ServletWebServerApplicationContext app) {
        return "http://127.0.0.1:"+app.getWebServer().getPort()+"/api/v1";
    }

    private static void identity(JdbcTemplate sql,UUID id,String name,String role,String password) {
        sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,name+"@next-auth.example.test");
        sql.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,password);
        sql.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
    }

    private static String post(HttpClient http,String url,String token,String json,int status) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(url)).header("Content-Type","application/json");
        if(token!=null) request.header("Authorization","Bearer "+token);
        var response=http.send(request.POST(HttpRequest.BodyPublishers.ofString(json)).build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("POST %s",URI.create(url).getPath()).isEqualTo(status);
        return response.body();
    }
}
