package eu.taxido.backend;

import java.sql.Timestamp;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Migration-owner import of a synthetic historical ABORTED receipt; no runtime/admin abort capability. */
final class HistoricalRideFixture {
    private HistoricalRideFixture() { }

    /** Export synthetic rows for pre-V61 schemas that require embedded stop coordinates and offer previews. */
    static String copyRowsToHistoricalSchema(JdbcTemplate source,String table) {
        String sql=switch(table) {
            case "booking_stop" -> "SELECT json_agg(s)::text FROM taxido.booking_route_stop s";
            case "dispatch_offer" -> """
                    SELECT jsonb_agg(to_jsonb(o) || jsonb_build_object('route_preview',(
                        SELECT jsonb_agg(jsonb_build_object('position',s.position,'kind',s.kind,
                            'latitude',round(s.latitude,2),'longitude',round(s.longitude,2)) ORDER BY s.position)
                        FROM taxido.booking_route_stop s WHERE s.booking_id=o.booking_id
                    )))::text FROM taxido.dispatch_offer o
                    """;
            default -> "SELECT json_agg(t)::text FROM taxido."+table+" t";
        };
        String rows=source.queryForObject(sql,String.class);
        // Every target schema predates V77, which stored the XXL category as XX7.
        return rows==null?null:rows.replace("\"XXL\"","\"XX7\"");
    }

    static UUID offer(JdbcTemplate migration,UUID booking,eu.taxido.backend.drivers.application.DriverService.DispatchCandidate candidate,java.time.Instant created) {
        UUID id=UUID.randomUUID();
        var offer=new eu.taxido.backend.dispatch.domain.DispatchOffer(id,booking,candidate.driverId(),candidate.vehicleId(),candidate.assignmentId(),
                "OFFERED",created,created.plusSeconds(120),null,null,null,candidate.category(),false);
        var repository=new eu.taxido.backend.dispatch.repository.DispatchRepository(migration);
        new TransactionTemplate(new DataSourceTransactionManager(migration.getDataSource())).executeWithoutResult(tx->{
            repository.insert(offer);
            repository.audit(offer,"OFFERED","OFFER_CREATED",created);
        });
        return id;
    }
    static void abort(JdbcTemplate migration,UUID booking,UUID administrator) {
        new TransactionTemplate(new DataSourceTransactionManager(migration.getDataSource())).executeWithoutResult(tx->{
            if(!"taxido_migration".equals(migration.queryForObject("SELECT current_user",String.class))) throw new IllegalArgumentException("Historical fixture requires migration owner");
            var row=migration.queryForMap("SELECT b.status,r.id reservation,r.driver_id,greatest(clock_timestamp(),b.started_at,b.arrived_at,r.created_at) occurred FROM taxido.booking b JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id WHERE b.id=? AND r.status='ACTIVE' FOR UPDATE OF b,r",booking);
            UUID decision=UUID.randomUUID(),driver=(UUID)row.get("driver_id"),reservation=(UUID)row.get("reservation");
            Timestamp time=(Timestamp)row.get("occurred");
            byte[] hash;
            try {hash=java.security.MessageDigest.getInstance("SHA-256").digest(decision.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            catch(java.security.NoSuchAlgorithmException failure) {throw new IllegalStateException(failure);}
            migration.update("UPDATE taxido.booking SET status='ABORTED',aborted_at=? WHERE id=?",time,booking);
            migration.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code,note,idempotency_key_hash,request_hash) VALUES (?,?,'ABORT',?,'ABORTED',?,?,?,?,'ADMIN','OPERATIONAL_FAILURE','SYNTHETIC_HISTORICAL_FIXTURE',?,?)",
                    decision,booking,row.get("status"),administrator,driver,reservation,time,hash,hash);
            migration.update("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason='RIDE_ABORTED' WHERE id=?",time,reservation);
            migration.update("INSERT INTO taxido.dispatch_capacity_release_audit(id,reservation_id,booking_id,driver_id,actor_account_id,occurred_at,reason_code,decision_id) VALUES (?,?,?,?,?,?,'RIDE_ABORTED',?)",UUID.randomUUID(),reservation,booking,driver,administrator,time,decision);
        });
    }
}
