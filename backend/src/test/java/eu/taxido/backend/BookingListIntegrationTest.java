package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingListQuery;
import eu.taxido.backend.bookings.repository.BookingRepository;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

/** Disposable HTTP/PostgreSQL evidence with explicit synthetic fixtures, no routing provider. */
@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingListIntegrationTest {
    private static final String APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString(),PASSWORD="Synthetic-I08-password-only";
    private static final Instant CREATED=Instant.now().minusSeconds(1800).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    private static final UUID LEGACY_OWNER=UUID.randomUUID(),TARIFF=UUID.randomUUID();
    private static JdbcTemplate owner;
    private static UUID v62Active,v62Completed;
    private static List<java.util.Map<String,Object>> v62Financial;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_i08_discovery_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("10").load().migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",LEGACY_OWNER,"synthetic-i08-history@example.test",ts(CREATED),ts(CREATED));
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",LEGACY_OWNER);profile(LEGACY_OWNER);
        var tariff=new TariffVersion(TARIFF,1,null,"TAXI","ECONOMY","EUR",TariffVersion.ALGORITHM,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,
                BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO,new BigDecimal("23"),CREATED.minusSeconds(60),CREATED.plusSeconds(86400),"DRAFT");
        TariffFixtures.preV60Active(owner,tariff,LEGACY_OWNER,CREATED);
        // Genuine pre-V16/V17 history: upgrade preserves unknown completion/abort facts.
        for(String status:List.of("COMPLETED","ABORTED","WAITING_PAYMENT")) {
            UUID id=insert(LEGACY_OWNER,CREATED);owner.update("UPDATE taxido.booking SET status=? WHERE id=?",status,id);
        }
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("61").load().migrate();
        V2SyntheticHistory.prepare(owner);
        var upgrade=Flyway.configure().dataSource(owner.getDataSource()).defaultSchema("taxido").createSchemas(false);
        assertThat(upgrade.target("62").load().migrate().migrationsExecuted).isOne();
        v62Completed=owner.queryForObject("SELECT id FROM taxido.booking WHERE owner_account_id=? AND status='COMPLETED'",UUID.class,LEGACY_OWNER);
        UUID activeOwner=UUID.randomUUID();
        owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",activeOwner,"synthetic-v62@example.test",ts(CREATED),ts(CREATED));
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",activeOwner);
        profile(activeOwner);
        v62Active=new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(owner.getDataSource()))
                .execute(tx->insert(activeOwner,CREATED));
        seedV62Routes();
        v62Financial=financialRows();
        var latest=upgrade.target("63").load();
        // A declared VIA point without a matching stop cannot be silently reattached.
        owner.update("UPDATE taxido.booking_stop SET position=3 WHERE booking_id=? AND kind='DROPOFF'",v62Active);
        assertThatThrownBy(latest::migrate).hasMessageContaining("V63: routed V62 booking has inconsistent confirmed stops");
        assertThat(latest.info().current().getVersion().toString()).isEqualTo("62");
        owner.update("UPDATE taxido.booking_stop SET position=2 WHERE booking_id=? AND kind='DROPOFF'",v62Active);
        assertThat(latest.migrate().migrationsExecuted).isOne();
        latest.validate();
        assertThat(upgrade.target("latest").load().migrate().migrationsExecuted).isEqualTo(18);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.pricing.routing.provider",()->"DISABLED");registry.add("taxido.identity.delivery-enabled",()->false);
    }
    @MockitoSpyBean private JdbcTemplate runtime;
    @MockitoSpyBean private BookingRepository repository;
    @Autowired private TransactionTemplate transactions;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy cookies;
    @LocalServerPort private int port;
    private Actor a,b;
    @BeforeEach void accounts() {
        String hash=passwords.encode(PASSWORD);a=actor("CUSTOMER",hash);b=actor("CUSTOMER",hash);
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?,?) ON CONFLICT(account_id) DO UPDATE SET password_hash=EXCLUDED.password_hash",LEGACY_OWNER,hash);
    }
    @Test void v62UpgradePreservesCardBindingAndOrderedActiveAndCompletedStops() {
        assertThat(financialRows()).isEqualTo(v62Financial);
        assertThat(v62Financial).hasSize(2).anySatisfy(row->assertThat(row.get("intent")).isNotNull());
        for(UUID booking:List.of(v62Active,v62Completed)) {
            assertThat(owner.queryForList("""
                    SELECT kind||':'||source||':'||latitude||':'||name FROM taxido.booking_route_stop
                    WHERE booking_id=? ORDER BY position
                    """,String.class,booking)).containsExactly("PICKUP:GPS:48.1234567:Pickup","VIA:MANUAL:48.2000000:Via","DROPOFF:MAP:48.3000000:Destination");
        }
        assertThat(owner.queryForObject("""
                SELECT count(*) FROM taxido.pricing_quote_route r JOIN taxido.booking b ON b.quote_id=r.quote_id
                WHERE b.id IN (?,?) AND r.acquired_at IS NULL AND NOT jsonb_exists(route,'request')
                """,Integer.class,v62Active,v62Completed)).isEqualTo(2);
    }

    private static void seedV62Routes() {
        for(UUID booking:List.of(v62Active,v62Completed)) {
            owner.update("UPDATE taxido.booking_stop SET position=2 WHERE booking_id=? AND kind='DROPOFF'",booking);
            owner.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind) VALUES (?,?,1,'VIA')",UUID.randomUUID(),booking);
            owner.update("""
                    INSERT INTO taxido.pricing_quote_route(quote_id,provider,route,point_labels)
                    SELECT quote_id,'fixture_google_v62',
                    '{"request":{"pickup":{"latitude":48.1234567,"longitude":17.1},"stops":[{"latitude":48.2,"longitude":17.2}],
                    "dropoff":{"latitude":48.3,"longitude":17.3}},"provider":"fixture_google_v62","distanceMeters":4200,"durationSeconds":700}',
                    '[{"source":"GPS","name":"Pickup"},{"source":"MANUAL","name":"Via"},{"source":"MAP","name":"Destination"}]'
                    FROM taxido.booking WHERE id=?
                    """,booking);
        }
    }

    private static List<java.util.Map<String,Object>> financialRows() {
        return owner.queryForList("""
                SELECT (to_jsonb(b)-'assignment_attempt'-'replacement_pending')::text AS booking,to_jsonb(i)::text AS intent,to_jsonb(p)::text AS payment
                FROM taxido.booking b LEFT JOIN taxido.payment_intent i ON i.id=b.payment_intent_id
                LEFT JOIN taxido.payment_record p ON p.booking_id=b.id WHERE b.id IN (?,?) ORDER BY b.id
                """,v62Active,v62Completed);
    }
    @Test void emptyAndSingleActiveAreCompactAndNoStore() throws Exception {
        var empty=list("",a);assertThat(tree(empty).get("items").size()).isZero();assertThat(tree(empty).get("nextCursor").isNull()).isTrue();
        UUID id=insertCurrent(a.id(),CREATED);var response=list("",a);var item=tree(response).get("items").get(0);
        assertThat(item.get("bookingId").asString()).isEqualTo(id.toString());assertThat(item.get("status").asString()).isEqualTo("SEARCHING");
        assertThat(item.get("grossTotal").asDecimal()).isEqualByComparingTo("1.23");
        assertThat(mapper.convertValue(item,Map.class).keySet()).containsExactlyInAnyOrder("bookingId","quoteId","status","createdAt","vehicleCategory","currency","grossTotal","stops");
        assertThat(response.body()).doesNotContain("contact","phone","latitude","longitude","snapshot","driverId");
        owner.update("DELETE FROM taxido.customer_profile WHERE account_id=?",b.id());
        assertThat(tree(list("",b)).get("items").size()).isZero();
    }
    @ParameterizedTest @ValueSource(ints={1,20,50})
    void stableKeysetAcrossSameTimestampAndMultiplePages(int limit) throws Exception {
        var expected=new ArrayList<String>();
        for(int i=0;i<55;i++)expected.add(insertCurrent(a.id(),CREATED.plusSeconds(i%3)).toString());
        expected= new ArrayList<>(owner.query("SELECT id::text FROM taxido.booking WHERE owner_account_id=? ORDER BY created_at DESC,id DESC",(rs,row)->rs.getString(1),a.id()));
        if(limit==20)assertThat(tree(list("",a)).get("items").size()).isEqualTo(20);
        var found=new ArrayList<String>();String cursor=null;int pages=0;
        do {
            var page=tree(list("?scope=ACTIVE&limit="+limit+(cursor==null?"":"&cursor="+cursor),a));
            assertThat(page.get("items").size()).isBetween(1,limit);page.get("items").forEach(item->found.add(item.get("bookingId").asString()));
            cursor=page.get("nextCursor").isNull()?null:page.get("nextCursor").asString();assertThat(++pages).isLessThanOrEqualTo(55);
        } while(cursor!=null);
        assertThat(found).containsExactlyElementsOf(expected).doesNotHaveDuplicates();
    }
    @Test void scopesContainEverySupportedStateAndHistoricalTerminalNeedsNoBilling() throws Exception {
        UUID searching=insertCurrent(a.id(),CREATED),cancelled=insertCurrent(a.id(),CREATED),expired=insertCurrent(a.id(),CREATED);
        transitionSearch(cancelled,a.id(),"CANCELLED");transitionSearch(expired,a.id(),"EXPIRED");
        for(String status:List.of("ASSIGNED","ARRIVED","IN_PROGRESS"))assigned(a.id(),status);
        assertThat(statuses(tree(list("?scope=ACTIVE",a)))).containsExactlyInAnyOrder("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS");
        assertThat(statuses(tree(list("?scope=HISTORY",a)))).containsExactlyInAnyOrder("CANCELLED","EXPIRED");
        var legacy=new Actor(LEGACY_OWNER,a.email(),session(LEGACY_OWNER));
        assertThat(statuses(tree(list("?scope=HISTORY",legacy)))).containsExactlyInAnyOrder("COMPLETED","ABORTED");
        assertThat(statuses(tree(list("?scope=ACTIVE",legacy)))).isEmpty();
        assertThat(owner.queryForObject("SELECT completed_at IS NULL AND aborted_at IS NULL FROM taxido.booking WHERE owner_account_id=? AND status='COMPLETED'",Boolean.class,LEGACY_OWNER)).isTrue();
        assertThat(owner.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,searching)).isEqualTo("SEARCHING");
    }
    @ParameterizedTest @ValueSource(strings={"?limit=0","?limit=51","?limit=","?limit=no","?scope=ALL","?scope=active","?scope=","?cursor=bad","?cursor=","?limit=1&limit=2","?scope=ACTIVE&scope=HISTORY","?cursor=x&cursor=y","?ownerAccountId=other","?customerId=other","?status=SEARCHING","?offset=10"})
    void rejectsInvalidUnknownAndRepeatedParameters(String query) throws Exception {error(listRaw(query,a,null),400,"INVALID_REQUEST");}
    @Test void everyPageIsOwnerScopedEvenWithAnotherAccountsCursor() throws Exception {
        for(int i=0;i<3;i++)insertCurrent(a.id(),CREATED);UUID own=insertCurrent(b.id(),CREATED.minusSeconds(1));
        String cursor=tree(list("?limit=1",a)).get("nextCursor").asString();var response=tree(list("?limit=50&cursor="+cursor,b));
        assertThat(ids(response)).containsExactly(own.toString());assertThat(response.get("nextCursor").isNull()).isTrue();
        error(listRaw("?ownerAccountId="+a.id(),b,null),400,"INVALID_REQUEST");
    }
    @Test void newRowsAndStatusChangesHaveDocumentedNonSnapshotSemantics() throws Exception {
        UUID old=insertCurrent(a.id(),CREATED),middle=insertCurrent(a.id(),CREATED.plusSeconds(1));
        var first=tree(list("?limit=1",a));String cursor=first.get("nextCursor").asString();
        UUID newest=insertCurrent(a.id(),CREATED.plusSeconds(2));transitionSearch(old,a.id(),"CANCELLED");
        assertThat(ids(tree(list("?limit=1&cursor="+cursor,a)))).isEmpty();
        assertThat(ids(tree(list("?scope=ACTIVE",a)))).containsExactly(newest.toString(),middle.toString());
        assertThat(ids(tree(list("?scope=HISTORY",a)))).containsExactly(old.toString());
    }
    @Test void unauthorizedRolesRevokedAndDeactivatedSessionsCannotBrowse() throws Exception {
        error(listRaw("",null,null),401,"UNAUTHENTICATED");
        for(String role:List.of("DRIVER","ADMIN"))error(listRaw("",actor(role,passwords.encode(PASSWORD)),null),403,"FORBIDDEN");
        owner.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",a.id());error(listRaw("",a,null),401,"UNAUTHENTICATED");
        owner.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",b.id());error(listRaw("",b,null),401,"UNAUTHENTICATED");
    }
    @Test void actualBookingStoreFailureIs503WithoutSensitiveDetails() throws Exception {
        owner.execute("REVOKE SELECT ON taxido.booking FROM taxido_app");
        try {var response=listRaw("",a,null);error(response,503,"BOOKINGS_UNAVAILABLE");assertThat(response.body()).doesNotContain("permission denied","SELECT","taxido_app",APP_PASSWORD,a.token());}
        finally {owner.execute("GRANT SELECT ON taxido.booking TO taxido_app");}
    }
    @Test void oneBoundedReadOnlyQueryLoadsOnlyAddressSummariesAndNoSnapshotsReceiptsOrWrites() throws Exception {
        for(int i=0;i<4;i++)insertCurrent(a.id(),CREATED);String before=databaseSnapshot();
        doAnswer(i->{assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();return i.callRealMethod();}).when(repository).listOwn(any(),any());
        clearInvocations(runtime);list("?limit=2",a);
        // Count RowMapper query entries; JdbcTemplate internally delegates to another query overload.
        var reads=mockingDetails(runtime).getInvocations().stream().filter(i->i.getArguments().length>1 && i.getArgument(1) instanceof org.springframework.jdbc.core.RowMapper<?> && i.getArgument(0) instanceof String sql && sql.contains("taxido.booking")).toList();
        assertThat(reads).hasSize(1);String sql=reads.getFirst().getArgument(0);
        assertThat(sql).contains("owner_account_id=?","ORDER BY created_at DESC,id DESC LIMIT ?").contains("booking_route_stop","formattedAddress").doesNotContain("SELECT *","JOIN","latitude","longitude","idempotency","snapshot","FOR UPDATE","OFFSET");
        assertThat((Object[])reads.getFirst().getRawArguments()[2]).containsExactly(a.id(),3);
        assertThat(databaseSnapshot()).isEqualTo(before);
    }
    @Test void isolatedRealHttpLoginsCookieAndBearerDiscoverOnlyTheirOwnCurrentBookings() throws Exception {
        UUID first=insertCurrent(a.id(),CREATED),second=insertCurrent(a.id(),CREATED);insertCurrent(b.id(),CREATED);
        var receipt=request("GET","/api/v1/bookings/"+first,null,a,new LinkedHashMap<>());assertThat(receipt.statusCode()).isEqualTo(200);
        repository.complete(a.id(),new byte[32],new byte[32],mapper.readValue(receipt.body(),eu.taxido.backend.bookings.application.BookingView.class));
        var jarA=loginCookies(a);var jarB=loginCookies(b);
        var page=tree(listRaw("?scope=ACTIVE&limit=1",null,jarA));assertThat(page.get("items").size()).isEqualTo(1);
        String cursor=page.get("nextCursor").asString();var next=tree(listRaw("?scope=ACTIVE&limit=1&cursor="+cursor,null,jarA));
        assertThat(ids(page)).doesNotContainAnyElementsOf(ids(next));assertThat(next.get("nextCursor").isNull()).isTrue();
        assertThat(ids(tree(listRaw("?scope=ACTIVE",null,jarB)))).doesNotContain(first.toString(),second.toString());
        assertThat(statuses(tree(listRaw("?scope=HISTORY",null,jarA)))).isEmpty();
        transitionSearch(first,a.id(),"CANCELLED");assertThat(ids(tree(listRaw("?scope=HISTORY",null,jarA)))).containsExactly(first.toString());
        assertThat(owner.queryForObject("SELECT response_snapshot->>'status' FROM taxido.booking_creation_idempotency WHERE booking_id=?",String.class,first)).isEqualTo("SEARCHING");
        var mobile=request("POST","/api/v1/auth/login",Map.of("email",a.email(),"password",PASSWORD),null,new LinkedHashMap<>());
        assertThat(mobile.statusCode()).isEqualTo(200);var bearer=new Actor(a.id(),a.email(),tree(mobile).get("accessToken").asString());
        assertThat(ids(tree(list("?scope=ACTIVE",bearer)))).containsExactly(second.toString());
        Files.writeString(Path.of("target/i08-http-e2e.txt"),"PASS: isolated Spring/PostgreSQL; actual A/B cookie logins and Bearer login; owner lists, keyset pages, live cancel visibility; no routing provider\n");
    }
    @Test void existingOwnerCreatedIndexSupportsFirstAndCursorPagesWithoutNewIndex() throws Exception {
        for(int i=0;i<80;i++)insertCurrent(a.id(),CREATED.plusSeconds(i));
        var page=tree(list("?limit=1",a));var cursor=BookingListQuery.parse(null,"1",page.get("nextCursor").asString()).cursor();
        owner.execute("ANALYZE taxido.booking");var plan=new StringBuilder();
        for(boolean continuation:List.of(false,true)) {
            var args=new ArrayList<Object>();args.add(a.id());
            String sql="EXPLAIN (ANALYZE,BUFFERS) SELECT id,quote_id,status,created_at,vehicle_category,currency,gross_total FROM taxido.booking WHERE owner_account_id=? AND status IN ('SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS')";
            if(continuation) {sql+=" AND (created_at,id)<(?,?)";args.add(ts(cursor.createdAt()));args.add(cursor.bookingId());}
            sql+=" ORDER BY created_at DESC,id DESC LIMIT ?";args.add(21);
            String text=String.join("\n",owner.query(sql,(rs,row)->rs.getString(1),args.toArray()));
            assertThat(text).contains("booking_owner_created_idx").doesNotContain("Sort  (");plan.append(continuation?"CURSOR PAGE\n":"FIRST PAGE\n").append(text).append('\n');
        }
        Files.writeString(Path.of("target/i08-query-plan.txt"),plan);
    }

    private Actor actor(String role,String hash) {
        UUID id=UUID.randomUUID();String email="synthetic-i08-"+id+"@example.test";
        owner.update("INSERT INTO taxido.identity_account(id,email_normalized,state,created_at,email_verified_at) VALUES (?,?,'ACTIVE',now(),now())",id,email);
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);owner.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        if(role.equals("CUSTOMER"))profile(id);return new Actor(id,email,session(id));
    }
    private String session(UUID account) {String token=tokens.generate();owner.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '30 minutes')",UUID.randomUUID(),account,tokens.hash(token));return token;}
    private static void profile(UUID id) {owner.update("INSERT INTO taxido.customer_profile(id,account_id,first_name,last_name,phone_number,created_at,updated_at) VALUES (?,?,'Synthetic','I08','+421900000000',?,?)",UUID.randomUUID(),id,ts(CREATED),ts(CREATED));}
    private static UUID insert(UUID account,Instant at) {
        UUID id=UUID.randomUUID(),quote=UUID.randomUUID();
        String snapshot="""
                {"quoteId":"%s","ownerAccountId":"%s","tariff":{"id":"%s","vehicleCategory":"ECONOMY","serviceType":"TAXI"},"currency":"EUR","createdAt":"%s","expiresAt":"%s","breakdown":{"netTotal":1,"vatTotal":0.23,"grossTotal":1.23}}
                """.formatted(quote,account,TARIFF,at,at.plusSeconds(300));
        owner.update("INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot) VALUES (?,?,?,?,?,'EUR',1,.23,1.23,?::jsonb)",quote,account,TARIFF,ts(at),ts(at.plusSeconds(300)),snapshot);
        UUID intent=GoPaySqlFixture.current(owner)?GoPaySqlFixture.authorize(owner,quote,at):null;
        if(intent!=null) owner.update("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,payment_intent_id) VALUES (?,(SELECT id FROM taxido.customer_profile WHERE account_id=?),?,?,'SEARCHING','CARD',?,'Synthetic I08','+421900000000',?,'ECONOMY','EUR',1,.23,1.23,?::jsonb,?)",id,account,account,quote,ts(at),TARIFF,snapshot,intent); else owner.update("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot) VALUES (?,(SELECT id FROM taxido.customer_profile WHERE account_id=?),?,?,'SEARCHING','CASH',?,'Synthetic I08','+421900000000',?,'ECONOMY','EUR',1,.23,1.23,?::jsonb)",id,account,account,quote,ts(at),TARIFF,snapshot);
        new BookingRepository(owner,new ObjectMapper()).audit(id,account,at);
        for(int i=0;i<2;i++) {
            String kind=i==0?"PICKUP":"DROPOFF";
            if(intent==null)owner.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,?,?,48,17)",UUID.randomUUID(),id,i,kind);
            else owner.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind) VALUES (?,?,?,?)",UUID.randomUUID(),id,i,kind);
        }
        if(intent!=null)GoPaySqlFixture.bind(owner,intent,id,at);
        return id;
    }
    private UUID insertCurrent(UUID account,Instant at) {return new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(owner.getDataSource())).execute(tx->insert(account,at));}
    private void transitionSearch(UUID id,UUID account,String status) {
        transactions.executeWithoutResult(tx->{runtime.update("UPDATE taxido.booking SET status=? WHERE id=?",status,id);new BookingRepository(runtime,mapper).transitionAudit(id,eu.taxido.backend.bookings.domain.BookingStatus.valueOf(status),status.equals("CANCELLED")?account:null,Instant.now());});
    }
    private void assigned(UUID account,String status) {
        // Valid database lifecycle fixtures use the existing receipt-integrity invariants.
        UUID id=insertCurrent(account,CREATED),admin=actor("ADMIN",passwords.encode(PASSWORD)).id(),driverAccount=actor("DRIVER",passwords.encode(PASSWORD)).id(),driver=UUID.randomUUID(),vehicle=UUID.randomUUID(),assignment=UUID.randomUUID(),offer=UUID.randomUUID(),reservation=UUID.randomUUID();
        owner.update("INSERT INTO taxido.driver_profile(id,account_id,approval_status,online,approved_by,approved_at,created_at,updated_at) VALUES (?,?,'APPROVED',true,?,?,?,?)",driver,driverAccount,admin,ts(CREATED),ts(CREATED),ts(CREATED));
        owner.update("INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,approval_status,active,approved_by,approved_at,created_at,updated_at) VALUES (?,?,'Synthetic','I08',4,'ECONOMY','APPROVED',true,?,?,?,?)",vehicle,"I08"+vehicle.toString().substring(0,7).toUpperCase(java.util.Locale.ROOT),admin,ts(CREATED),ts(CREATED),ts(CREATED));
        owner.update("INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at) VALUES (?,?,?,?,?)",assignment,driver,vehicle,admin,ts(CREATED));
        new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(owner.getDataSource())).executeWithoutResult(tx->{
            owner.update("INSERT INTO taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,route_preview,vehicle_category) VALUES (?,?,?,?,?,'OFFERED',?,?,'[]','ECONOMY')",offer,id,driver,vehicle,assignment,ts(CREATED),ts(CREATED.plusSeconds(120)));
            owner.update("INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,occurred_at,reason_code) VALUES (?,?,?,NULL,'OFFERED','SYSTEM',?,'OFFER_CREATED')",UUID.randomUUID(),offer,driver,ts(CREATED));
            owner.update("INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)",reservation,id,driver,vehicle,offer,ts(CREATED.plusSeconds(1)));
            owner.update("UPDATE taxido.dispatch_offer SET status='ACCEPTED',responded_at=?,closed_at=?,reason_code='DRIVER_ACCEPTED' WHERE id=?",ts(CREATED.plusSeconds(1)),ts(CREATED.plusSeconds(1)),offer);
            owner.update("INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code) VALUES (?,?,?,'OFFERED','ACCEPTED','DRIVER',?,?,'DRIVER_ACCEPTED')",UUID.randomUUID(),offer,driver,driver,ts(CREATED.plusSeconds(1)));
            owner.update("UPDATE taxido.booking SET status='ASSIGNED' WHERE id=?",id);new BookingRepository(owner,mapper).assignmentAudit(id,driverAccount,driver,reservation,CREATED.plusSeconds(1));
            if(!status.equals("ASSIGNED")) {owner.update("UPDATE taxido.booking SET status='ARRIVED',arrived_at=? WHERE id=?",ts(CREATED.plusSeconds(2)),id);ArrivalFixture.historicalAudit(owner,id,driverAccount,driver,reservation,CREATED.plusSeconds(2));}
            if(status.equals("IN_PROGRESS")) {owner.update("UPDATE taxido.booking SET status='IN_PROGRESS',started_at=? WHERE id=?",ts(CREATED.plusSeconds(3)),id);new BookingRepository(owner,mapper).startAudit(id,driverAccount,driver,reservation,CREATED.plusSeconds(3));}
        });
    }
    private List<String> statuses(JsonNode page) {var result=new ArrayList<String>();page.get("items").forEach(item->result.add(item.get("status").asString()));return result;}
    private List<String> ids(JsonNode page) {var result=new ArrayList<String>();page.get("items").forEach(item->result.add(item.get("bookingId").asString()));return result;}
    private String databaseSnapshot() {return owner.queryForObject("SELECT jsonb_build_array((SELECT jsonb_agg(to_jsonb(b) ORDER BY id) FROM taxido.booking b),(SELECT jsonb_agg(to_jsonb(s) ORDER BY id) FROM taxido.booking_stop s),(SELECT jsonb_agg(to_jsonb(a) ORDER BY id) FROM taxido.booking_transition_audit a),(SELECT jsonb_agg(to_jsonb(i) ORDER BY booking_id) FROM taxido.booking_creation_idempotency i))::text",String.class);}
    private static Timestamp ts(Instant at) {return Timestamp.from(at);}
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private void error(HttpResponse<String> response,int status,String code) {assertThat(response.statusCode()).isEqualTo(status);assertThat(tree(response).get("code").asString()).isEqualTo(code);assertThat(response.headers().firstValue("cache-control")).contains("no-store");}
    private HttpResponse<String> list(String query,Actor actor) throws Exception {var response=listRaw(query,actor,null);assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("cache-control")).contains("no-store");return response;}
    private HttpResponse<String> listRaw(String query,Actor actor,Map<String,String> jar) throws Exception {return request("GET","/api/v1/bookings"+query,null,actor,jar==null?new LinkedHashMap<>():jar);}
    private Map<String,String> loginCookies(Actor actor) throws Exception {var jar=new LinkedHashMap<String,String>();request("GET","/api/v1/web/auth/csrf",null,null,jar);assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",actor.email(),"password",PASSWORD),null,jar).statusCode()).isEqualTo(204);return jar;}
    private HttpResponse<String> request(String method,String path,Object body,Actor actor,Map<String,String> jar) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(actor!=null)builder.header("Authorization","Bearer "+actor.token());
        if(!jar.isEmpty())builder.header("Cookie",jar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(method.equals("POST") && jar.containsKey(cookies.csrfCookieName()))builder.header("X-XSRF-TOKEN",jar.get(cookies.csrfCookieName()));
        if(body!=null)builder.header("Content-Type","application/json");builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());for(String header:response.headers().allValues("set-cookie")) {var cookie=HttpCookie.parse(header).getFirst();jar.put(cookie.getName(),cookie.getValue());}return response;}
    }
    private record Actor(UUID id,String email,String token) {@Override public String toString(){return "SyntheticActor[redacted]";}}
}
