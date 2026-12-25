package eu.taxido.backend;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

import eu.taxido.backend.drivers.application.DriverException;
import eu.taxido.backend.drivers.application.DriverRegistration;
import eu.taxido.backend.drivers.application.DriverRegistration.Kind;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.infrastructure.DriverFileStore;
import eu.taxido.backend.drivers.repository.DriverRegistrationRepository;
import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/** Self-service driver profile with synthetic data and synthetic images only. */
@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DriverRegistrationIntegrationTest {
    private static final String PASSWORD="Synthetic-registration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String BASE="/api/v1/driver-registration";

    @Container
    static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_driver_registration_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");
    @TempDir static Path files;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load().migrate();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("taxido.identity.delivery-enabled", () -> false);
        registry.add("taxido.driver-registration.storage-dir", () -> files.toString());
    }

    @Autowired private JdbcTemplate runtime;
    @Autowired private ObjectMapper mapper;
    @Autowired private IdentityEmailDispatcher dispatcher;
    @Autowired private DriverService drivers;
    @Autowired private DriverRegistration registration;
    @MockitoSpyBean private DriverRegistrationRepository registrations;
    @MockitoSpyBean private VerificationCodes codes;
    @MockitoBean private JavaMailSender mail;
    @LocalServerPort private int port;
    private JdbcTemplate migration;

    @BeforeEach void clean() {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.push_event, taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");
        doReturn("123456").when(codes).generate();
        doReturn(new jakarta.mail.internet.MimeMessage((jakarta.mail.Session)null)).when(mail).createMimeMessage();
    }

    @org.junit.jupiter.api.BeforeEach void emptyStorage() throws IOException {
        for(Path file:stored())Files.delete(file);
    }

    @Test void newDriverRegistersResumesAndCompletesWithoutGainingAnyRightToDrive() throws Exception {
        var account=Map.of("email","new.driver@example.test","password",PASSWORD,"firstName","Test",
                "lastName","Vodič","phone","00421 900 000 000","acceptedTerms",true);
        assertThat(json("POST",BASE+"/account",account,null).statusCode()).isEqualTo(202);
        // Unverified: no session, and the app can tell it has to resume verification.
        assertThat(json("POST","/api/v1/auth/login",Map.of("email","new.driver@example.test","password",PASSWORD,
                "resumeVerification",true),null).statusCode()).isEqualTo(403);
        assertThat(dispatcher.deliverNext()).isTrue();
        assertThat(json("POST","/api/v1/auth/verify-email",Map.of("email","new.driver@example.test","code","123456"),null)
                .statusCode()).isEqualTo(204);
        // The same request for a taken address answers the same and changes nothing.
        var other=new java.util.HashMap<String,Object>(account);other.put("firstName","Intruder");
        assertThat(json("POST",BASE+"/account",other,null).statusCode()).isEqualTo(202);
        String token=login("new.driver@example.test");
        var draft=body(send("GET",BASE,null,null,token));
        assertThat(draft.get("firstName").asString()).isEqualTo("Test");
        assertThat(draft.get("phone").asString()).isEqualTo("+421900000000");
        assertThat(draft.get("completed").asBoolean()).isFalse();
        assertThat(roles()).containsExactly("CUSTOMER");
        assertThat(send("POST",BASE+"/complete",null,null,token).statusCode()).isEqualTo(409);

        assertThat(upload(token,"PROFILE",image("jpeg",900,900),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(upload(token,"LICENCE_FRONT",image("jpeg",1200,800),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(upload(token,"LICENCE_BACK",image("png",1200,800),"image/png").statusCode()).isEqualTo(200);
        assertThat(json("PUT",BASE+"/vehicle",Map.of("brand","Synthetic","model","Sedan","year",2022,"color","Čierna",
                "plate","BA 000-AA","seats",4),token).statusCode()).isEqualTo(200);
        assertThat(upload(token,"VEHICLE",image("jpeg",1600,900),"image/jpeg").statusCode()).isEqualTo(200);
        // A later sign-in resumes exactly where the draft was.
        token=login("new.driver@example.test");
        var resumed=body(send("GET",BASE,null,null,token));
        assertThat(resumed.get("vehicle").get("plate").asString()).isEqualTo("BA000AA");
        assertThat(resumed.get("files").size()).isEqualTo(4);

        var done=send("POST",BASE+"/complete",null,null,token);
        assertThat(done.statusCode()).isEqualTo(200);
        assertThat(body(done).get("completed").asBoolean()).isTrue();
        assertThat(send("POST",BASE+"/complete",null,null,token).statusCode()).isEqualTo(200);
        assertThat(roles()).containsExactly("CUSTOMER","DRIVER");
        assertThat(runtime.queryForObject("SELECT source FROM taxido.identity_role_grant_audit",String.class)).isEqualTo("SELF_REGISTRATION");
        var profile=body(send("GET","/api/v1/drivers/me/profile",null,null,token));
        assertThat(profile.get("approvalStatus").asString()).isEqualTo("PENDING");
        assertThat(profile.get("displayName").asString()).isEqualTo("Test Vodič");
        assertThat(send("GET","/api/v1/drivers/me/profile-image",null,null,token).statusCode()).isEqualTo(200);
        var online=json("PATCH","/api/v1/drivers/me/presence",Map.of("online",true),token);
        assertThat(online.statusCode()).isEqualTo(409);
        assertThat(online.body()).contains("DRIVER_NOT_APPROVED");
        assertThat(drivers.eligibility(UUID.fromString(profile.get("driverId").asString())).eligible()).isFalse();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.vehicle",Integer.class)).isZero();

        // Updates after completion replace files and keep only one per kind.
        assertThat(json("PUT",BASE+"/personal",Map.of("firstName","Nové","lastName","Meno","phone","+421911111111",
                "acceptedTerms",true),token).statusCode()).isEqualTo(200);
        assertThat(upload(token,"LICENCE_FRONT",image("jpeg",800,600),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(upload(token,"PROFILE",image("jpeg",500,500),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(body(send("GET","/api/v1/drivers/me/profile",null,null,token)).get("displayName").asString()).isEqualTo("Nové Meno");
        assertThat(stored()).hasSize(4);
        assertThat(json("POST","/api/v1/auth/password-reset/request",Map.of("email","new.driver@example.test"),null)
                .statusCode()).isEqualTo(202);
    }

    @Test void documentsBelongOnlyToTheirOwnerAndTheDatabaseGrantsNoRoleWithoutACompletedProfile() throws Exception {
        String owner=verified("owner@example.test"),stranger=verified("stranger@example.test");
        assertThat(upload(owner,"LICENCE_FRONT",image("jpeg",800,600),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(send("GET",BASE+"/files/LICENCE_FRONT",null,null,owner).statusCode()).isEqualTo(200);
        assertThat(send("GET",BASE+"/files/LICENCE_FRONT",null,null,stranger).statusCode()).isEqualTo(404);
        assertThat(send("GET",BASE+"/files/LICENCE_FRONT",null,null,null).statusCode()).isEqualTo(401);
        assertThat(upload(null,"LICENCE_FRONT",image("jpeg",800,600),"image/jpeg").statusCode()).isIn(401,403);
        assertThat(send("GET",BASE+"/files/..%2F..%2Fapplication.yaml",null,null,stranger).statusCode()).isIn(400,404);
        UUID account=runtime.queryForObject("SELECT id FROM taxido.identity_account WHERE email_normalized='owner@example.test'",UUID.class);
        assertThatThrownBy(() -> runtime.queryForList("SELECT taxido.grant_registered_driver_role(?,now())",account))
                .isInstanceOf(DataAccessException.class);
        assertThat(send("GET","/api/v1/drivers/me",null,null,owner).statusCode()).isEqualTo(403);
    }

    @Test void hostileUploadsAreRefusedAndAcceptedImagesKeepOnlyPixels() throws Exception {
        String token=verified("hostile@example.test");
        byte[] zip=zip("payload.sh","#!/bin/sh\nrm -rf /");
        byte[] script="<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);
        byte[] jpeg=image("jpeg",600,600);
        for(var rejected:List.of(
                Map.entry(zip,"image/png"),Map.entry(script,"image/jpeg"),Map.entry(jpeg,"image/png"),
                Map.entry(pngHeader(30000,30000),"image/png"),Map.entry(pngHeader(5000,5000),"image/png"),
                Map.entry(pngHeader(600,600),"image/png"),Map.entry(java.util.Arrays.copyOf(jpeg,40),"image/jpeg"),
                Map.entry(image("png",50,50),"image/png"),Map.entry(new byte[0],"image/jpeg"))) {
            var response=upload(token,"VEHICLE",rejected.getKey(),rejected.getValue());
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).contains("INVALID_IMAGE");
        }
        assertThat(upload(token,"VEHICLE",script,"text/html").statusCode()).isEqualTo(415);
        assertThat(upload(token,"VEHICLE",zip,"application/zip").statusCode()).isEqualTo(415);
        // Only the headers are sent: the refusal comes from the declared length, before any byte of the body.
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("PUT "+BASE+"/files/VEHICLE HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: image/jpeg\r\n"
                    +"Authorization: Bearer "+token+"\r\nContent-Length: "+(8*1024*1024+1)+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            var status=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII)).readLine();
            assertThat(status).startsWith("HTTP/1.1 413");
        }
        assertThat(stored()).isEmpty();

        // A valid photo carrying EXIF metadata and an appended archive: only re-encoded pixels survive.
        var polyglot=new ByteArrayOutputStream();
        byte[] exif="Exif\0\0GPS-SECRET-LOCATION".getBytes(StandardCharsets.UTF_8);
        polyglot.write(jpeg,0,2);polyglot.write(0xFF);polyglot.write(0xE1);
        polyglot.write((exif.length+2)>>8);polyglot.write((exif.length+2)&0xFF);polyglot.write(exif);
        polyglot.write(jpeg,2,jpeg.length-2);polyglot.write(zip);
        assertThat(upload(token,"VEHICLE",polyglot.toByteArray(),"image/jpeg").statusCode()).isEqualTo(200);
        var saved=stored();
        assertThat(saved).hasSize(1);
        assertThat(saved.getFirst().getFileName().toString()).matches("[0-9a-f-]{36}");
        String content=new String(Files.readAllBytes(saved.getFirst()),StandardCharsets.ISO_8859_1);
        assertThat(content).doesNotContain("GPS-SECRET-LOCATION","payload.sh","rm -rf");
        assertThat(ImageIO.read(new ByteArrayInputStream(Files.readAllBytes(saved.getFirst()))).getWidth()).isEqualTo(600);

        migration.update("UPDATE taxido.driver_registration SET upload_count=30,upload_window_started_at=now()");
        assertThat(upload(token,"VEHICLE",jpeg,"image/jpeg").statusCode()).isEqualTo(429);
        assertThat(stored()).hasSize(1);
        // The files of other tests share the directory.
        Files.delete(saved.getFirst());
    }

    @Test void aRolledBackReplacementKeepsTheOldDocumentAndLeavesNoFile() throws Exception {
        String token=verified("rollback@example.test");
        assertThat(upload(token,"LICENCE_FRONT",image("jpeg",600,400),"image/jpeg").statusCode()).isEqualTo(200);
        var before=stored();
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic")).when(registrations)
                .file(any(),eq(Kind.LICENCE_FRONT),any(),any());
        var failed=upload(token,"LICENCE_FRONT",image("jpeg",800,600),"image/jpeg");
        assertThat(failed.statusCode()).isEqualTo(503);
        assertThat(failed.body()).doesNotContain("synthetic");
        assertThat(stored()).isEqualTo(before);
        assertThat(width(token,"LICENCE_FRONT")).isEqualTo(600);
        org.mockito.Mockito.doCallRealMethod().when(registrations).file(any(),any(),any(),any());
        assertThat(upload(token,"LICENCE_FRONT",image("jpeg",800,600),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(stored()).hasSize(1).doesNotContainAnyElementsOf(before);
        assertThat(width(token,"LICENCE_FRONT")).isEqualTo(800);
    }

    @Test void aCommitThatReachedTheDatabaseButFailedForTheBackendNeverLosesTheReferencedFile() throws Exception {
        String token=verified("unknown.commit@example.test");
        doAnswer(call -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("synthetic lost acknowledgement"); }
            });
            return call.callRealMethod();
        }).when(registrations).file(any(),any(),any(),any());
        assertThat(upload(token,"LICENCE_BACK",image("jpeg",640,480),"image/jpeg").statusCode()).isEqualTo(500);
        assertThat(width(token,"LICENCE_BACK")).isEqualTo(640);
        org.mockito.Mockito.doCallRealMethod().when(registrations).file(any(),any(),any(),any());
        assertThat(upload(token,"LICENCE_BACK",image("jpeg",700,480),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(stored()).hasSize(1);
        assertThat(width(token,"LICENCE_BACK")).isEqualTo(700);
    }

    @Test void aConnectionLostDuringTheUploadStoresNothingAndTheRetryWorks() throws Exception {
        String token=verified("lost@example.test");
        byte[] photo=image("jpeg",900,700);
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            socket.getOutputStream().write(("PUT "+BASE+"/files/VEHICLE HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: image/jpeg\r\n"
                    +"Authorization: Bearer "+token+"\r\nContent-Length: "+photo.length+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(photo,0,photo.length/2);
        }
        assertThat(body(send("GET",BASE,null,null,token)).get("files").size()).isZero();
        assertThat(upload(token,"VEHICLE",photo,"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(stored()).hasSize(1);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_registration_file",Integer.class)).isOne();
    }

    @Test void cleanupRemovesOnlyOldUnreferencedFilesLeftByARestart() throws Exception {
        String token=verified("orphans@example.test");
        assertThat(upload(token,"VEHICLE",image("jpeg",600,600),"image/jpeg").statusCode()).isEqualTo(200);
        Path referenced=stored().getFirst();
        // What a backend killed before the rename, before the commit and before the removal of a replaced file leaves.
        Path interrupted=aged(UUID.randomUUID()+".part",25), orphan=aged(UUID.randomUUID().toString(),25);
        Path uploading=aged(UUID.randomUUID()+".part",23), uncommitted=aged(UUID.randomUUID().toString(),23);
        Path foreign=aged("lost+found.txt",999);
        Files.setLastModifiedTime(referenced,FileTime.from(Instant.now().minus(Duration.ofDays(400))));
        assertThat(registration.removeOrphanedFiles()).isEqualTo(2);
        assertThat(stored()).containsExactlyInAnyOrder(referenced,uploading,uncommitted,foreign).doesNotContain(interrupted,orphan);
        assertThat(width(token,"VEHICLE")).isEqualTo(600);

        // Without an answer from the database nothing is removed.
        Files.setLastModifiedTime(uncommitted,FileTime.from(Instant.now().minus(Duration.ofDays(2))));
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic")).when(registrations).referenced(any());
        assertThatThrownBy(registration::removeOrphanedFiles).isInstanceOf(DataAccessException.class);
        assertThat(stored()).contains(uncommitted,referenced);
    }

    @Test void aLostFileIsAskedForAgainAndUnavailableStorageIsReported() throws Exception {
        String token=verified("missing@example.test");
        for(Kind kind:Kind.values()) assertThat(upload(token,kind.name(),image("jpeg",500,500),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(json("PUT",BASE+"/personal",Map.of("firstName","A","lastName","B","phone","+421900000000",
                "acceptedTerms",true),token).statusCode()).isEqualTo(200);
        assertThat(json("PUT",BASE+"/vehicle",Map.of("brand","A","model","B","year",2020,"color","C",
                "plate","BA000AA","seats",4),token).statusCode()).isEqualTo(200);
        UUID lost=runtime.queryForObject("SELECT file_id FROM taxido.driver_registration_file WHERE kind='LICENCE_BACK'",UUID.class);
        Files.delete(files.resolve(lost.toString()));
        var view=body(send("GET",BASE,null,null,token)).get("files");
        assertThat(view.has("LICENCE_BACK")).isFalse();
        assertThat(view.size()).isEqualTo(3);
        assertThat(send("POST",BASE+"/complete",null,null,token).body()).contains("REGISTRATION_INCOMPLETE");
        assertThat(upload(token,"LICENCE_BACK",image("jpeg",500,500),"image/jpeg").statusCode()).isEqualTo(200);
        assertThat(send("POST",BASE+"/complete",null,null,token).statusCode()).isEqualTo(200);

        Path occupied=Files.writeString(files.resolve("not-a-directory"),"synthetic");
        assertThatThrownBy(() -> new DriverFileStore(occupied.toString()).write(UUID.randomUUID(),new byte[]{1}))
                .isInstanceOfSatisfying(DriverException.class,failure -> {
                    assertThat(failure.code()).isEqualTo("STORAGE_UNAVAILABLE");
                    assertThat(failure.getMessage()).doesNotContain(occupied.toString());
                });
    }

    @Test void inputIsValidated() throws Exception {
        String token=verified("input@example.test");
        assertThat(json("PUT",BASE+"/personal",Map.of("firstName","A","lastName","B","phone","0900 000 000",
                "acceptedTerms",true),token).statusCode()).isEqualTo(400);
        assertThat(json("PUT",BASE+"/personal",Map.of("firstName","A","lastName","B","phone","+421900000000",
                "acceptedTerms",false),token).statusCode()).isEqualTo(400);
        assertThat(json("PUT",BASE+"/vehicle",Map.of("brand","A","model","B","year",1800,"color","C",
                "plate","BA000AA","seats",4),token).statusCode()).isEqualTo(400);
        assertThat(json("PUT",BASE+"/vehicle",Map.of("brand","A","model","B","year",2020,"color","C",
                "plate","<x>","seats",9),token).statusCode()).isEqualTo(400);
    }

    private String verified(String email) throws Exception {
        assertThat(json("POST","/api/v1/auth/register",Map.of("email",email,"password",PASSWORD),null).statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverNext()).isTrue();
        assertThat(json("POST","/api/v1/auth/verify-email",Map.of("email",email,"code","123456"),null).statusCode()).isEqualTo(204);
        return login(email);
    }
    private String login(String email) throws Exception {
        var response=json("POST","/api/v1/auth/login",Map.of("email",email,"password",PASSWORD),null);
        assertThat(response.statusCode()).isEqualTo(200);
        return body(response).get("accessToken").asString();
    }
    private List<String> roles() {
        return runtime.queryForList("SELECT role FROM taxido.identity_account_role ORDER BY role",String.class);
    }
    private int width(String token,String kind) throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+BASE+"/files/"+kind))
                    .header("Authorization","Bearer "+token).build(),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
            return ImageIO.read(new ByteArrayInputStream(response.body())).getWidth();
        }
    }
    private static Path aged(String name,int hours) throws IOException {
        Path file=Files.writeString(files.resolve(name),"synthetic");
        return Files.setLastModifiedTime(file,FileTime.from(Instant.now().minus(Duration.ofHours(hours))));
    }
    private static List<Path> stored() throws IOException {
        try(var list=Files.list(files)) { return list.toList(); }
    }
    private JsonNode body(HttpResponse<String> response) throws Exception { return mapper.readTree(response.body()); }
    private HttpResponse<String> json(String method,String path,Object body,String token) throws Exception {
        return send(method,path,mapper.writeValueAsBytes(body),"application/json",token);
    }
    private HttpResponse<String> upload(String token,String kind,byte[] bytes,String type) throws Exception {
        return send("PUT",BASE+"/files/"+kind,bytes,type,token);
    }
    private HttpResponse<String> send(String method,String path,byte[] bytes,String type,String token) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).method(method,
                bytes==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(bytes));
        if(type!=null)request.header("Content-Type",type);
        if(token!=null)request.header("Authorization","Bearer "+token);
        try(var client=HttpClient.newHttpClient()) { return client.send(request.build(),HttpResponse.BodyHandlers.ofString()); }
    }
    private static byte[] image(String format,int width,int height) throws IOException {
        var output=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB),format,output);
        return output.toByteArray();
    }
    /** A tiny PNG that only claims its dimensions. */
    private static byte[] pngHeader(int width,int height) {
        var ihdr=ByteBuffer.allocate(17).put("IHDR".getBytes(StandardCharsets.US_ASCII)).putInt(width).putInt(height)
                .put(new byte[]{8,2,0,0,0}).array();
        var crc=new CRC32();crc.update(ihdr);
        return ByteBuffer.allocate(33).put(new byte[]{(byte)0x89,'P','N','G',13,10,26,10}).putInt(13).put(ihdr)
                .putInt((int)crc.getValue()).array();
    }
    private static byte[] zip(String name,String content) throws IOException {
        var output=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry(name));zip.write(content.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
        }
        return output.toByteArray();
    }
}
