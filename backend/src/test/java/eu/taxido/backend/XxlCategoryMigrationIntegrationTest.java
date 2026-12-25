package eu.taxido.backend;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.*;

/** V76 renames the stored XX7 category to XXL in columns and JSON snapshots, and changes nothing else. */
@Testcontainers
class XxlCategoryMigrationIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString();
    private static final List<String> TABLES=List.of("vehicle","pricing_tariff_version","pricing_quote","booking",
            "booking_creation_idempotency","dispatch_offer","dispatch_ride_snapshot");
    @Container
    static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_xxl_category").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");

    @Test void renamesEveryStoredCategoryAndKeepsTheGuards() {
        String url=POSTGRES.getJdbcUrl();
        var upgrade=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false);
        upgrade.target("75").load().migrate();
        var owner=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION));
        seed(url,"XX7","AUDIT07");
        seed(url,"ECONOMY","AUDIT04");
        var before=TABLES.stream().map(t->rows(owner,t)).toList();
        assertThat(before).allSatisfy(rows->assertThat(rows).hasSize(2).anyMatch(row->row.contains("\"XX7\"")));
        var triggers=triggers(owner);

        var latest=upgrade.target("76").load();
        assertThat(latest.migrate().migrationsExecuted).isOne();
        latest.validate();

        for(int i=0;i<TABLES.size();i++)
            assertThat(rows(owner,TABLES.get(i))).as(TABLES.get(i))
                    .containsExactlyInAnyOrderElementsOf(before.get(i).stream().map(row->row.replace("\"XX7\"","\"XXL\"")).toList());
        assertThat(triggers(owner)).isEqualTo(triggers);
        assertThatThrownBy(()->owner.update("UPDATE taxido.vehicle SET category='XX7'")).hasMessageContaining("vehicle_category_check");
        assertThatThrownBy(()->owner.update("UPDATE taxido.dispatch_offer SET vehicle_category='BUSINESS'"))
                .hasMessageContaining("immutable");
        assertThatThrownBy(()->owner.update("UPDATE taxido.pricing_tariff_version SET vehicle_category='BUSINESS'"))
                .hasMessageContaining("published tariff mutation");
    }

    private static List<String> rows(JdbcTemplate db,String table) {
        return db.queryForList("SELECT to_jsonb(t)::text FROM taxido."+table+" t",String.class);
    }
    private static List<String> triggers(JdbcTemplate db) {
        return db.queryForList("""
                SELECT tgrelid::regclass||':'||tgname||':'||tgenabled::text FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                WHERE c.relnamespace='taxido'::regnamespace AND NOT tgisinternal ORDER BY 1
                """,String.class);
    }

    /** One completed-looking row per table. Replica mode skips triggers and foreign keys; CHECK constraints still apply. */
    private static void seed(String url,String category,String plate) {
        var source=new SingleConnectionDataSource(url,POSTGRES.getUsername(),POSTGRES.getPassword(),true);
        try {
            var db=new JdbcTemplate(source);
            db.execute("SET session_replication_role=replica");
            UUID account=UUID.randomUUID(),driver=UUID.randomUUID(),vehicle=UUID.randomUUID(),tariff=UUID.randomUUID(),
                    quote=UUID.randomUUID(),booking=UUID.randomUUID(),reservation=UUID.randomUUID();
            String at="2026-01-01T10:00:00Z",until="2026-01-01T10:05:00Z";
            db.update("""
                    INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,approval_status,created_at,updated_at)
                    VALUES (?,?,'Test','Fixture',7,?,'PENDING',?::timestamptz,?::timestamptz)
                    """,vehicle,plate,category,at,at);
            db.update("""
                    INSERT INTO taxido.pricing_tariff_version(id,version_number,service_type,vehicle_category,currency,algorithm,
                        entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,
                        valid_from,valid_until,status,created_by,created_at,activated_by,activated_at,set_member)
                    VALUES (?,1,'TAXI',?,'EUR','LEGACY_KM_MIN_V1',0,0,0,1,1,0,23,?::timestamptz,?::timestamptz,'ACTIVE',?,?::timestamptz,?,?::timestamptz,false)
                    """,tariff,category,at,until,account,at,account,at);
            String snapshot="""
                    {"quoteId":"%s","ownerAccountId":"%s","tariff":{"id":"%s","vehicleCategory":"%s","serviceType":"TAXI"},
                     "currency":"EUR","createdAt":"%s","expiresAt":"%s","breakdown":{"netTotal":1,"vatTotal":0.23,"grossTotal":1.23}}
                    """.formatted(quote,account,tariff,category,at,until);
            db.update("""
                    INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,
                        net_total,vat_total,gross_total,snapshot)
                    VALUES (?,?,?,?::timestamptz,?::timestamptz,'EUR',1,.23,1.23,?::jsonb)
                    """,quote,account,tariff,at,until,snapshot);
            db.update("""
                    INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,
                        contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,
                        search_deadline,payment_intent_id)
                    VALUES (?,?,?,?,'SEARCHING','CARD',?::timestamptz,'Fixture','+421900000000',?,?,'EUR',1,.23,1.23,?::jsonb,
                        ?::timestamptz,?)
                    """,booking,UUID.randomUUID(),account,quote,at,tariff,category,snapshot,until,UUID.randomUUID());
            db.update("""
                    INSERT INTO taxido.booking_creation_idempotency(owner_account_id,operation,key_hash,request_hash,booking_id,created_at,response_snapshot)
                    VALUES (?,'CREATE_BOOKING_V1',?,?,?,?::timestamptz,?::jsonb)
                    """,account,new byte[32],new byte[32],booking,at,"""
                    {"bookingId":"%s","status":"SEARCHING","paymentMethod":"CARD","price":{"vehicleCategory":"%s"},"stops":[]}
                    """.formatted(booking,category));
            db.update("""
                    INSERT INTO taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,vehicle_category)
                    VALUES (?,?,?,?,?,'OFFERED',?::timestamptz,?::timestamptz,?)
                    """,UUID.randomUUID(),booking,driver,vehicle,UUID.randomUUID(),at,until,category);
            db.update("""
                    INSERT INTO taxido.dispatch_ride_snapshot(reservation_id,booking_id,driver_id,vehicle_id,brand,model,registration_number,category)
                    VALUES (?,?,?,?,'Test','Fixture',?,?)
                    """,reservation,booking,driver,vehicle,plate,category);
        } finally {source.destroy();}
    }
}
