package eu.taxido.backend;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.realtime.application.RealtimeEvent;
import eu.taxido.backend.realtime.application.RealtimeReplay;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import static eu.taxido.backend.realtime.application.RealtimeReplay.ReplayStatus.*;
import static eu.taxido.backend.realtime.application.RealtimeReplay.Role.*;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
class RealtimeReplayIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-02T00:00:00Z");
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();
    private static final AtomicReference<Instant> TIME = new AtomicReference<>(NOW);

    @Container
    static final PostgisTestContainer POSTGRES = new PostgisTestContainer();
    static {
        POSTGRES.withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
                .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
                .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                        "/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                        "/opt/taxido/bootstrap.sql");
    }

    @EnableTransactionManagement
    static class TransactionConfiguration { }

    private static DataSource runtimeDataSource;
    private static JdbcTemplate owner;
    private static AnnotationConfigApplicationContext context;
    private static RealtimeReplay replay;
    private Actor driver;
    private UUID profile;

    private record Actor(UUID account, UUID session) { }

    @BeforeAll
    static void migrateV52ThroughV64() {
        var config = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false);
        assertThat(config.target("52").load().migrate().migrationsExecuted).isEqualTo(52);
        owner = new JdbcTemplate(config.getDataSource());
        UUID legacy = UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.identity_account(id,email_normalized,state,created_at,email_verified_at)
                VALUES (?,?,'ACTIVE',now(),now())
                """, legacy, legacy + "@example.test");
        assertThat(config.target("53").load().migrate().migrationsExecuted).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT enabled FROM taxido.realtime_policy", Boolean.class)).isFalse();
        owner.update("UPDATE taxido.realtime_policy SET enabled=true");
        UUID legacyDriver=UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.driver_profile(id,account_id,approval_status,created_at,updated_at)
                VALUES (?,?,'PENDING',?,?)
                """, legacyDriver, legacy, stamp(NOW), stamp(NOW));
        owner.update("UPDATE taxido.realtime_policy SET enabled=false");
        UUID previousEvent=owner.queryForObject("SELECT event_id FROM taxido.realtime_event WHERE account_id=?",
                UUID.class,legacy);
        assertThat(config.target("54").load().migrate().migrationsExecuted).isEqualTo(1);
        assertThat(config.target("55").load().migrate().migrationsExecuted).isEqualTo(1);
        var latest = config.target("latest").load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(16);
        latest.validate();
        assertThat(latest.migrate().migrationsExecuted).isZero();
        assertThat(owner.queryForObject("SELECT state FROM taxido.identity_account WHERE id=?", String.class, legacy))
                .isEqualTo("ACTIVE");
        assertThat(owner.queryForObject("SELECT event_id FROM taxido.realtime_event WHERE account_id=?",
                UUID.class,legacy)).isEqualTo(previousEvent);
        assertThat(owner.queryForObject("SELECT position FROM taxido.realtime_head WHERE account_id=?", Long.class,legacy)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT revision FROM taxido.realtime_revision WHERE account_id=?", Long.class,legacy)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT enabled FROM taxido.realtime_policy", Boolean.class)).isFalse();
        runtimeDataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_app", APP_PASSWORD);
        var jdbc = new JdbcTemplate(runtimeDataSource);
        var clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
            public Instant instant() { return TIME.get(); }
        };
        context = new AnnotationConfigApplicationContext();
        context.register(TransactionConfiguration.class);
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(runtimeDataSource));
        context.registerBean(RealtimeReplay.class, () -> new RealtimeReplay(jdbc,
                new IdentityAccountAccess(new IdentityRepository(jdbc), clock), clock,
                Base64.getUrlEncoder().encodeToString(new byte[32])));
        context.refresh();
        replay = context.getBean(RealtimeReplay.class);
    }

    @AfterAll
    static void close() { if (context != null) context.close(); }

    @Test
    void stagingRealtimeAclRejectsMissingSelectAndExcessEffectivePrivileges() throws Exception {
        String check=java.nio.file.Files.readString(Path.of("../ops/staging/runtime-check.sql"));
        String acl=check.substring(check.indexOf("WITH realtime_acl"),check.indexOf("SELECT 'D2_DB_PASS'"))
                +"SELECT allowed FROM realtime_acl";
        var runtime=new JdbcTemplate(runtimeDataSource);
        assertThat(runtime.queryForObject(acl,Boolean.class)).isTrue();
        var bootstrap=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),POSTGRES.getPassword()));
        bootstrap.execute("CREATE ROLE realtime_acl_fixture");
        bootstrap.execute("GRANT realtime_acl_fixture TO taxido_app WITH INHERIT TRUE");
        try {
            for (String table : List.of("realtime_head","realtime_offer_receipt")) {
                String column=table.equals("realtime_head")?"position":"event_id";
                for (String privilege : List.of("REFERENCES ("+column+")","MAINTAIN")) {
                    owner.execute("GRANT "+privilege+" ON taxido."+table+" TO realtime_acl_fixture");
                    try {
                        assertThat(runtime.queryForObject(acl,Boolean.class)).as(table+" "+privilege).isFalse();
                    } finally {
                        owner.execute("REVOKE "+privilege+" ON taxido."+table+" FROM realtime_acl_fixture");
                    }
                }
            }
        } finally {
            bootstrap.execute("DROP ROLE realtime_acl_fixture");
        }
        for (String[] fault : List.of(
                new String[]{"REVOKE SELECT ON taxido.realtime_head FROM taxido_app",
                             "GRANT SELECT ON taxido.realtime_head TO taxido_app"},
                new String[]{"GRANT UPDATE (position) ON taxido.realtime_head TO taxido_app",
                             "REVOKE UPDATE (position) ON taxido.realtime_head FROM taxido_app"},
                new String[]{"GRANT TRUNCATE ON taxido.realtime_event TO taxido_app",
                             "REVOKE TRUNCATE ON taxido.realtime_event FROM taxido_app"},
                new String[]{"GRANT EXECUTE ON FUNCTION taxido.signal_realtime_event() TO PUBLIC",
                             "REVOKE EXECUTE ON FUNCTION taxido.signal_realtime_event() FROM PUBLIC"})) {
            owner.execute(fault[0]);
            try {
                assertThat(runtime.queryForObject(acl,Boolean.class)).isFalse();
            } finally {
                owner.execute(fault[1]);
            }
        }
        assertThat(runtime.queryForObject(acl,Boolean.class)).isTrue();
    }

    @Test
    void postgresSignalCoalescesOnCommitAndDoesNotEscapeRollback() throws Exception {
        try (var listener=runtimeDataSource.getConnection();var statement=listener.createStatement();
             var writer=runtimeDataSource.getConnection()) {
            statement.execute("LISTEN taxido_realtime_event");
            var notifications=listener.unwrap(org.postgresql.PGConnection.class);
            policy(true);
            writer.setAutoCommit(false);
            try (var update=writer.prepareStatement("UPDATE taxido.driver_profile SET display_name=?,updated_at=? WHERE id=?")) {
                update.setString(1,"Rolled back");
                update.setTimestamp(2,stamp(NOW));
                update.setObject(3,profile);
                update.executeUpdate();
                writer.rollback();
                assertThat(notifications.getNotifications(100)).isNullOrEmpty();
                update.setString(1,"First committed name");
                update.executeUpdate();
                update.setString(1,"Final committed name");
                update.executeUpdate();
                assertThat(notifications.getNotifications(100)).isNullOrEmpty();
                writer.commit();
                assertThat(notifications.getNotifications(2000)).singleElement().satisfies(signal->{
                    assertThat(signal.getName()).isEqualTo("taxido_realtime_event");
                    assertThat(signal.getParameter()).isEmpty();
                });
            }
        }
    }

    @BeforeEach
    void setUp() {
        TIME.set(NOW);
        policy(false);
        driver = actor();
        profile = UUID.randomUUID();
        new JdbcTemplate(runtimeDataSource).update("""
                INSERT INTO taxido.driver_profile(id,account_id,approval_status,created_at,updated_at)
                VALUES (?,?,'PENDING',?,?)
                """, profile, driver.account(), stamp(NOW), stamp(NOW));
        authenticate(driver);
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @Test
    void defaultOffPreservesRestAndRuntimeCannotMutateOutbox() {
        assertThat(replay.snapshot(DRIVER, this::displayName).watermark()).isNull();
        assertThat(replay.replay(DRIVER, null, 2).status()).isEqualTo(DISABLED);
        new JdbcTemplate(runtimeDataSource).update("UPDATE taxido.driver_profile SET display_name='Disabled' WHERE id=?", profile);
        assertThat(eventCount()).isZero();
        var app = new JdbcTemplate(runtimeDataSource);
        assertThatThrownBy(() -> app.update("UPDATE taxido.realtime_policy SET enabled=true")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> app.update("DELETE FROM taxido.realtime_event")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> app.execute("""
                SELECT taxido.append_realtime_event(gen_random_uuid(),'DRIVER','readiness.changed',
                    gen_random_uuid(),now(),now()+interval '1 minute')
                """)).isInstanceOf(DataAccessException.class);
    }

    @Test
    void rollbackAndOutboxFailureRollBackBusinessAndPosition() {
        policy(true);
        String watermark = replay.snapshot(DRIVER, this::displayName).watermark();
        var tx = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        var app = new JdbcTemplate(runtimeDataSource);
        tx.executeWithoutResult(status -> {
            app.update("UPDATE taxido.driver_profile SET display_name='Rolled back' WHERE id=?", profile);
            assertThat(eventCount()).isZero();
            status.setRollbackOnly();
        });
        owner.execute("ALTER TABLE taxido.realtime_event ADD CONSTRAINT fixture_outbox_failure CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> app.update("UPDATE taxido.driver_profile SET display_name='Failed' WHERE id=?", profile))
                    .hasRootCauseInstanceOf(java.sql.SQLException.class);
        } finally {
            owner.execute("ALTER TABLE taxido.realtime_event DROP CONSTRAINT fixture_outbox_failure");
        }
        assertThat(displayName()).isNull();
        assertThat(replay.replay(DRIVER, watermark, 1).events()).isEmpty();
        app.update("UPDATE taxido.driver_profile SET display_name='Successful' WHERE id=?", profile);
        var event = replay.replay(DRIVER, watermark, 1).events().getFirst();
        assertThat(event.aggregateRevision()).isEqualTo(1);
        assertThat(displayName()).isEqualTo("Successful");
        assertThat(replay.reconcile(DRIVER, event.eventId(), event.cursor(), ignored -> displayName()))
                .contains(new RealtimeReplay.Reconciliation<>("Successful", 1));
    }

    @Test
    void reconciliationPinsStoredEventProjectionAndRevisionAcrossConcurrentCleanup() {
        policy(true);
        var app=new JdbcTemplate(runtimeDataSource);
        var before=replay.snapshot(DRIVER,this::displayName);
        app.update("UPDATE taxido.driver_profile SET display_name='Before cleanup' WHERE id=?",profile);
        var event=replay.replay(DRIVER,before.watermark(),1).events().getFirst();
        var result=replay.reconcile(DRIVER,event.eventId(),event.cursor(),stored->{
            // The migration connection is independent of the runtime transaction.
            owner.update("DELETE FROM taxido.realtime_event WHERE event_id=?",stored.eventId());
            owner.update("UPDATE taxido.driver_profile SET display_name='After cleanup' WHERE id=?",profile);
            assertThat(app.queryForObject("SELECT count(*) FROM taxido.realtime_event WHERE event_id=?",
                    Integer.class,stored.eventId())).isOne();
            return displayName();
        });
        assertThat(result).contains(new RealtimeReplay.Reconciliation<>("Before cleanup",1));
        assertThat(replay.reconcile(DRIVER,event.eventId(),event.cursor(),stored->{
            throw new AssertionError("Missing event must not authorize a read");
        })).isEmpty();
    }

    @Test
    void firstEventEstablishesBaselineAndResyncRestartsItInTheCurrentEpoch() {
        policy(true);
        var app = new JdbcTemplate(runtimeDataSource);
        new TransactionTemplate(new DataSourceTransactionManager(runtimeDataSource)).executeWithoutResult(status -> {
            for (int i = 1; i <= 41; i++) {
                app.update("UPDATE taxido.driver_profile SET display_name=? WHERE id=?", "revision " + i, profile);
            }
        });
        var before = replay.snapshot(DRIVER, this::displayName);
        assertThat(before.value()).isEqualTo("revision 41");
        app.update("UPDATE taxido.driver_profile SET display_name='revision 42' WHERE id=?", profile);
        var first = replay.replay(DRIVER, before.watermark(), 1).events().getFirst();
        assertThat(first.aggregateRevision()).isEqualTo(42);
        assertThat(replay.reconcile(DRIVER, first.eventId(), first.cursor(), ignored -> displayName()))
                .contains(new RealtimeReplay.Reconciliation<>("revision 42", 42));
        assertThat(replay.replay(DRIVER, before.watermark(), 1).events().getFirst().eventId()).isEqualTo(first.eventId());

        app.update("UPDATE taxido.driver_profile SET display_name='revision 43' WHERE id=?", profile);
        var next = replay.replay(DRIVER, first.cursor(), 1).events().getFirst();
        assertThat(next.aggregateRevision()).isEqualTo(43);
        app.update("UPDATE taxido.driver_profile SET display_name='revision 44' WHERE id=?", profile);
        assertThat(replay.reconcile(DRIVER, next.eventId(), next.cursor(), ignored -> displayName()))
                .contains(new RealtimeReplay.Reconciliation<>("revision 44", 44));
        var covered = replay.replay(DRIVER, next.cursor(), 1).events().getFirst();
        assertThat(covered.aggregateRevision()).isEqualTo(44);

        app.update("UPDATE taxido.driver_profile SET display_name='revision 45' WHERE id=?", profile);
        app.update("UPDATE taxido.driver_profile SET display_name='revision 46' WHERE id=?", profile);
        owner.update("DELETE FROM taxido.realtime_event WHERE account_id=? AND aggregate_id=? AND aggregate_revision=45",
                driver.account(), profile);
        assertThat(replay.replay(DRIVER, covered.cursor(), 10).status()).isEqualTo(RESYNC_REQUIRED);
        var recovered = replay.snapshot(DRIVER, this::displayName);
        assertThat(recovered.value()).isEqualTo("revision 46");
        app.update("UPDATE taxido.driver_profile SET display_name='revision 47' WHERE id=?", profile);
        var afterResync = replay.replay(DRIVER, recovered.watermark(), 1).events().getFirst();
        assertThat(afterResync.aggregateRevision()).isEqualTo(47);
        assertThat(replay.reconcile(DRIVER, afterResync.eventId(), afterResync.cursor(), ignored -> displayName()))
                .contains(new RealtimeReplay.Reconciliation<>("revision 47", 47));

        policy(false);
        policy(true);
        assertThat(replay.replay(DRIVER, afterResync.cursor(), 1).status()).isEqualTo(RESYNC_REQUIRED);
        assertThat(replay.reconcile(DRIVER, afterResync.eventId(), afterResync.cursor(), ignored -> { throw new AssertionError("stale epoch"); })).isEmpty();
        var newEpoch = replay.snapshot(DRIVER, this::displayName);
        app.update("UPDATE taxido.driver_profile SET display_name='revision 48' WHERE id=?", profile);
        var afterEpochChange = replay.replay(DRIVER, newEpoch.watermark(), 1).events().getFirst();
        assertThat(replay.reconcile(DRIVER, afterEpochChange.eventId(), afterEpochChange.cursor(), ignored -> displayName()))
                .contains(new RealtimeReplay.Reconciliation<>("revision 48", 48));

        var newDriver = actor();
        authenticate(newDriver);
        UUID newProfile = UUID.randomUUID();
        var empty = replay.snapshot(DRIVER, () -> List.of());
        app.update("""
                INSERT INTO taxido.driver_profile(id,account_id,approval_status,created_at,updated_at,display_name)
                VALUES (?,?,'PENDING',?,?,'New profile')
                """, newProfile, newDriver.account(), stamp(NOW), stamp(NOW));
        var created = replay.replay(DRIVER, empty.watermark(), 1).events().getFirst();
        assertThat(created.aggregateId()).isEqualTo(newProfile);
        assertThat(created.aggregateRevision()).isEqualTo(1);
        assertThat(replay.reconcile(DRIVER, created.eventId(), created.cursor(), ignored -> readDisplayName(newProfile)))
                .contains(new RealtimeReplay.Reconciliation<>("New profile", 1));
        assertThat(replay.reconcile(DRIVER, afterEpochChange.eventId(), afterEpochChange.cursor(), ignored -> { throw new AssertionError("foreign scope"); })).isEmpty();
        owner.update("DELETE FROM taxido.realtime_revision WHERE account_id=? AND aggregate_id=?",newDriver.account(),newProfile);
        assertThat(replay.reconcile(DRIVER, created.eventId(), created.cursor(), ignored -> readDisplayName(newProfile))).isEmpty();
    }

    @Test
    void snapshotRaceAndInverseCommitOrderKeepBothChangesInReplay() throws Exception {
        policy(true);
        UUID vehicle = UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,
                    approval_status,created_at,updated_at)
                VALUES (?,'RT01TEST','Synthetic','RT01',4,'ECONOMY','PENDING',?,?)
                """, vehicle, stamp(NOW), stamp(NOW));
        try (var early = runtimeDataSource.getConnection();
             var late = runtimeDataSource.getConnection();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            early.setAutoCommit(false);
            late.setAutoCommit(false);
            execute(early, "UPDATE taxido.driver_profile SET display_name='Committed last' WHERE id=?", profile);
            var snapshotEntered = new CountDownLatch(1);
            var laterCommitted = new CountDownLatch(1);
            var snapshot = executor.submit(() -> {
                authenticate(driver);
                try {
                    return replay.snapshot(DRIVER, () -> {
                        snapshotEntered.countDown();
                        await(laterCommitted);
                        return new JdbcTemplate(runtimeDataSource).queryForObject("""
                                SELECT count(*) FROM taxido.driver_vehicle_assignment WHERE driver_id=?
                                """, Integer.class, profile);
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            try {
                await(snapshotEntered);
                execute(late, """
                        INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at)
                        VALUES (gen_random_uuid(),?,?,?,?)
                        """, profile, vehicle, driver.account(), stamp(NOW.plusSeconds(1)));
                late.commit();
            } finally {
                laterCommitted.countDown();
            }
            var before = snapshot.get(10, TimeUnit.SECONDS);
            assertThat(before.value()).isZero();
            var first = replay.replay(DRIVER, before.watermark(), 1);
            assertThat(first.hasMore()).isFalse();
            assertThat(first.events()).extracting(RealtimeEvent::aggregateRevision).containsExactly(1L);
            early.commit();
            var second = replay.replay(DRIVER, first.events().getFirst().cursor(), 1);
            assertThat(second.events()).extracting(RealtimeEvent::aggregateRevision).containsExactly(2L);
            var fromStart = replay.replay(DRIVER, before.watermark(), 1);
            assertThat(fromStart.hasMore()).isTrue();
            assertThat(fromStart.events()).extracting(RealtimeEvent::eventId)
                    .containsExactly(first.events().getFirst().eventId());
            assertThat(replay.replay(DRIVER, second.events().getFirst().cursor(), 1).events()).isEmpty();
            assertThat(displayName()).isEqualTo("Committed last");
        }
    }

    @Test
    void resyncOnMissingExpiredOrForeignHistoryAndScopeChanges() {
        policy(true);
        String before = replay.snapshot(DRIVER, this::displayName).watermark();
        var app = new JdbcTemplate(runtimeDataSource);
        app.update("UPDATE taxido.driver_profile SET display_name='Changed' WHERE id=?", profile);
        assertThat(replay.replay(DRIVER, before, 100).events()).hasSize(1);
        assertThat(replay.replay(DRIVER, before + "x", 100).status()).isEqualTo(RESYNC_REQUIRED);
        assertThat(replay.replay(DRIVER, (before.startsWith("A") ? "B" : "A") + before.substring(1), 100).status())
                .isEqualTo(RESYNC_REQUIRED);
        assertThat(replay.replay(CUSTOMER, before, 100).status()).isEqualTo(RESYNC_REQUIRED);
        authenticate(actor());
        assertThat(replay.replay(DRIVER, before, 100).status()).isEqualTo(RESYNC_REQUIRED);
        authenticate(new Actor(driver.account(), session(driver.account())));
        assertThat(replay.replay(DRIVER, before, 100).status()).isEqualTo(RESYNC_REQUIRED);
        authenticate(driver);
        TIME.set(NOW.plusSeconds(300));
        assertThat(replay.replay(DRIVER, before, 100).status()).isEqualTo(RESYNC_REQUIRED);
        TIME.set(NOW.plusSeconds(600));
        assertThat(replay.replay(DRIVER, before, 100).status()).isEqualTo(RESYNC_REQUIRED);
        TIME.set(NOW);
        owner.update("DELETE FROM taxido.realtime_event WHERE account_id=?", driver.account());
        var gap = replay.replay(DRIVER, before, 100);
        assertThat(gap.status()).isEqualTo(RESYNC_REQUIRED);
        assertThat(gap.events()).isEmpty();
        var recovered = replay.snapshot(DRIVER, this::displayName);
        assertThat(recovered.value()).isEqualTo("Changed");
        assertThat(replay.replay(DRIVER, recovered.watermark(), 100).status()).isEqualTo(OK);
        policy(false);
        policy(true);
        assertThat(replay.replay(DRIVER, recovered.watermark(), 100).status()).isEqualTo(RESYNC_REQUIRED);
        owner.update("UPDATE taxido.identity_session SET revoked_at=? WHERE id=?", stamp(NOW), driver.session());
        assertThatThrownBy(() -> replay.replay(DRIVER, before, 100)).isInstanceOf(IdentityException.class);
    }

    @Test
    void boundedReplayUsesScopeAndPositionIndex() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(owner.getDataSource()));
        tx.executeWithoutResult(status -> {
            try {
                owner.update("""
                        INSERT INTO taxido.realtime_event(account_id,recipient_role,position,epoch,schema_version,
                            event_type,aggregate_id,aggregate_revision,occurred_at,expires_at)
                        SELECT a.id,'DRIVER',n,p.epoch,1,'readiness.changed',a.id,n,CURRENT_TIMESTAMP,
                            CURRENT_TIMESTAMP + interval '5 minutes'
                        FROM (SELECT gen_random_uuid() AS id FROM generate_series(1,1000)) a
                        CROSS JOIN generate_series(1,25) n CROSS JOIN taxido.realtime_policy p
                        """);
                owner.execute("ANALYZE taxido.realtime_event");
                assertThat(owner.queryForList("""
                        EXPLAIN (COSTS OFF)
                        SELECT position,event_id,event_type,schema_version,aggregate_id,aggregate_revision,occurred_at,expires_at
                        FROM taxido.realtime_event
                        WHERE account_id=? AND recipient_role='DRIVER' AND position>0 AND epoch=?
                        ORDER BY position LIMIT 10
                        """, String.class, driver.account(), owner.queryForObject("SELECT epoch FROM taxido.realtime_policy", UUID.class)))
                        .anySatisfy(line -> assertThat(line).contains("Index Scan using realtime_event_pkey"));
            } finally {
                status.setRollbackOnly();
            }
        });
    }

    private record ReceiptFixture(UUID offer,UUID event,String cursor,Instant now) { }

    private ReceiptFixture receiptFixture() {
        var now=owner.queryForObject("SELECT clock_timestamp()",(rs,n)->rs.getTimestamp(1).toInstant());
        owner.update("UPDATE taxido.identity_session SET created_at=?,expires_at=? WHERE id=?",
                stamp(now.minusSeconds(1)),stamp(now.plusSeconds(180)),driver.session());
        TIME.set(now);
        policy(true);
        UUID offer=UUID.randomUUID();
        owner.queryForObject("""
                SELECT taxido.append_realtime_event(?,'DRIVER','offer.changed',?,?,?)
                """,(rs,n)->true,driver.account(),offer,stamp(now.minusSeconds(1)),stamp(now.plusSeconds(120)));
        UUID event=owner.queryForObject("SELECT event_id FROM taxido.realtime_event WHERE aggregate_id=?",UUID.class,offer);
        return new ReceiptFixture(offer,event,replay.snapshot(DRIVER,()->true).watermark(),now);
    }

    private void ack(ReceiptFixture fixture,java.util.function.Supplier<Instant> expiry) {
        replay.recordOfferReceipt(fixture.offer(),fixture.event(),fixture.cursor(),expiry);
    }

    private int receipts(ReceiptFixture fixture) {
        return owner.queryForObject("SELECT count(*) FROM taxido.realtime_offer_receipt WHERE event_id=?",
                Integer.class,fixture.event());
    }

    @Test
    void receiptUsesDatabaseDeadlinesAndCurrentEpochEvenForDuplicate() {
        var fixture=receiptFixture();
        assertThatThrownBy(()->ack(fixture,()->fixture.now().minusSeconds(1))).isInstanceOf(IdentityException.class);
        assertThat(receipts(fixture)).isZero();
        ack(fixture,()->fixture.now().plusSeconds(120));
        ack(fixture,()->fixture.now().plusSeconds(120));
        owner.update("UPDATE taxido.realtime_event SET occurred_at=clock_timestamp()-interval '2 minutes',"
                +"expires_at=clock_timestamp()-interval '1 minute' WHERE event_id=?",fixture.event());
        assertThatThrownBy(()->ack(fixture,()->fixture.now().plusSeconds(120))).isInstanceOf(IdentityException.class);
        owner.update("UPDATE taxido.realtime_event SET expires_at=clock_timestamp()+interval '2 minutes' WHERE event_id=?",fixture.event());
        policy(false);
        policy(true);
        assertThatThrownBy(()->ack(fixture,()->fixture.now().plusSeconds(120))).isInstanceOf(IdentityException.class);
        assertThat(receipts(fixture)).isOne();
    }

    @Test
    void receiptRechecksRoleMembershipAtInsert() {
        var fixture=receiptFixture();
        assertThatThrownBy(()->ack(fixture,()->{
            owner.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",driver.account());
            return fixture.now().plusSeconds(120);
        })).isInstanceOf(IdentityException.class);
        assertThat(receipts(fixture)).isZero();
    }

    @Test
    void anExpiredSessionCannotInsertEvenWhenTheApplicationClockLags() {
        var fixture=receiptFixture();
        owner.update("UPDATE taxido.identity_session SET created_at=clock_timestamp()-interval '2 hours',"
                +"expires_at=clock_timestamp()-interval '1 hour' WHERE id=?",driver.session());
        TIME.set(fixture.now().minusSeconds(5400));
        assertThatThrownBy(()->ack(fixture,()->fixture.now().plusSeconds(120))).isInstanceOf(IdentityException.class);
        assertThat(receipts(fixture)).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"commit","rollback","session","event","offer","epoch"})
    void receiptValidatesAfterUniqueKeyWait(String outcome) throws Exception {
        var fixture=receiptFixture();
        Instant deadline=fixture.now().plusSeconds(2);
        if (outcome.equals("session")) owner.update("UPDATE taxido.identity_session SET expires_at=? WHERE id=?",
                stamp(deadline),driver.session());
        if (outcome.equals("event")) owner.update("UPDATE taxido.realtime_event SET expires_at=? WHERE event_id=?",
                stamp(deadline),fixture.event());
        var firstPid=new java.util.concurrent.CompletableFuture<Integer>();
        var release=new CountDownLatch(1);
        var transaction=new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var first=workers.submit(()->{
                authenticate(driver);
                try {
                    transaction.executeWithoutResult(status->{
                        ack(fixture,()->fixture.now().plusSeconds(120));
                        firstPid.complete(new JdbcTemplate(runtimeDataSource).queryForObject("SELECT pg_backend_pid()",Integer.class));
                        await(release);
                        if (!outcome.equals("commit")) status.setRollbackOnly();
                    });
                } finally {SecurityContextHolder.clearContext();}
            });
            int blocker=firstPid.get(5,TimeUnit.SECONDS);
            var result=workers.submit(()->{
                authenticate(driver);
                try { ack(fixture,()->outcome.equals("offer")?deadline:fixture.now().plusSeconds(120)); }
                finally { SecurityContextHolder.clearContext(); }
                return true;
            });
            try {
                awaitLockWait(blocker);
                if (outcome.equals("epoch")) {policy(false);policy(true);}
                else if (!outcome.equals("commit") && !outcome.equals("rollback")) {
                    org.awaitility.Awaitility.await().atMost(3,TimeUnit.SECONDS).until(()->
                            owner.queryForObject("SELECT clock_timestamp()>=?",Boolean.class,stamp(deadline)));
                }
            } finally {release.countDown();}
            first.get(5,TimeUnit.SECONDS);
            if (outcome.equals("commit") || outcome.equals("rollback")) {
                assertThat(result.get(5,TimeUnit.SECONDS)).isTrue();
                assertThat(receipts(fixture)).isOne();
            } else {
                assertThatThrownBy(()->result.get(5,TimeUnit.SECONDS)).hasCauseInstanceOf(IdentityException.class);
                assertThat(receipts(fixture)).isZero();
            }
        }
    }

    @Test
    void lifecycleCommitAheadOfReceiptRejectsTheWaitingWriter() throws Exception {
        var fixture=receiptFixture();
        try (var lifecycle=owner.getDataSource().getConnection();var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            lifecycle.setAutoCommit(false);
            int pid=pid(lifecycle);
            execute(lifecycle,"UPDATE taxido.identity_session SET revoked_at=clock_timestamp() WHERE id=?",driver.session());
            var result=workers.submit(()->{
                authenticate(driver);
                try {
                    assertThatThrownBy(()->ack(fixture,()->fixture.now().plusSeconds(120))).isInstanceOf(IdentityException.class);
                } finally {SecurityContextHolder.clearContext();}
            });
            try {
                awaitLockWait(pid);
            } finally {lifecycle.commit();}
            result.get(5,TimeUnit.SECONDS);
            assertThat(receipts(fixture)).isZero();
        }
    }

    @Test
    void receiptHoldingLifecycleLocksCommitsBeforeRevocation() throws Exception {
        var fixture=receiptFixture();
        try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var locked=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            var writerPid=new java.util.concurrent.atomic.AtomicInteger();
            var receipt=workers.submit(()->{
                authenticate(driver);
                try {
                    ack(fixture,()->{
                        writerPid.set(new JdbcTemplate(runtimeDataSource).queryForObject("SELECT pg_backend_pid()",Integer.class));
                        locked.countDown();
                        await(release);
                        return fixture.now().plusSeconds(120);
                    });
                } finally {SecurityContextHolder.clearContext();}
            });
            await(locked);
            var lifecycle=new TransactionTemplate(new DataSourceTransactionManager(owner.getDataSource()));
            var revoke=workers.submit(()->lifecycle.execute(status->{
                owner.queryForObject("SELECT id FROM taxido.identity_account WHERE id=? FOR UPDATE",UUID.class,driver.account());
                return owner.update("UPDATE taxido.identity_session SET revoked_at=clock_timestamp() WHERE id=?",driver.session());
            }));
            try {
                awaitLockWait(writerPid.get());
            } finally {release.countDown();}
            receipt.get(5,TimeUnit.SECONDS);
            assertThat(revoke.get(5,TimeUnit.SECONDS)).isOne();
            assertThat(receipts(fixture)).isOne();
            assertThatThrownBy(()->ack(fixture,()->fixture.now().plusSeconds(120))).isInstanceOf(IdentityException.class);
        }
    }

    private static int pid(Connection connection) throws Exception {
        try(var query=connection.createStatement();var row=query.executeQuery("SELECT pg_backend_pid()")) {
            row.next();
            return row.getInt(1);
        }
    }

    private void awaitLockWait(int blocker) {
        org.awaitility.Awaitility.await().atMost(3,TimeUnit.SECONDS).until(()->owner.queryForObject("""
                SELECT EXISTS(SELECT FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))
                """,Boolean.class,blocker));
    }

    private Actor actor() {
        UUID id = UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.identity_account(id,email_normalized,state,created_at,email_verified_at)
                VALUES (?,?,'ACTIVE',?,?)
                """, id, id + "@example.test", stamp(NOW), stamp(NOW));
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER'),(?,'DRIVER')", id, id);
        return new Actor(id, session(id));
    }

    private UUID session(UUID account) {
        UUID id = UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at)
                VALUES (?,?,decode(replace(?::text,'-','')||replace(?::text,'-',''),'hex'),?,?)
                """, id, account, id, id, stamp(NOW), stamp(NOW.plusSeconds(3600)));
        return id;
    }

    private static void authenticate(Actor actor) {
        var principal = new AuthenticatedIdentity(actor.account(), actor.session(), "synthetic@example.test",
                Set.of(AccountRole.CUSTOMER, AccountRole.DRIVER));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
    }

    private void policy(boolean enabled) {
        owner.update("UPDATE taxido.realtime_policy SET enabled=?", enabled);
    }

    private int eventCount() {
        return owner.queryForObject("SELECT count(*) FROM taxido.realtime_event WHERE account_id=?", Integer.class, driver.account());
    }

    private String displayName() {
        return readDisplayName(profile);
    }

    private String readDisplayName(UUID profile) {
        return new JdbcTemplate(runtimeDataSource).queryForObject("SELECT display_name FROM taxido.driver_profile WHERE id=?",
                String.class, profile);
    }

    private static java.sql.Timestamp stamp(Instant at) { return java.sql.Timestamp.from(at); }

    private static void execute(Connection connection, String query, Object... args) throws Exception {
        try (var statement = connection.prepareStatement(query)) {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            statement.setQueryTimeout(5);
            statement.executeUpdate();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
