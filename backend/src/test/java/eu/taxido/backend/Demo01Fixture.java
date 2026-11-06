package eu.taxido.backend;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;

/** Protected cross-client synchronization and read-only evidence for a single disposable database. */
final class Demo01Fixture {
    static final AtomicBoolean unknownSettlement = new AtomicBoolean();
    static final AtomicReference<String> unavailableComplete = new AtomicReference<>();
    private static final Set<String> PHASES = Set.of("offline", "booking", "offer", "assigned", "arrived",
            "started", "pending", "unknown", "unknown-checked", "confirmed", "android-confirmed");
    private final Map<String, UUID> phases = new ConcurrentHashMap<>();
    private final JdbcTemplate sql;
    private final String postgresContainer;

    Demo01Fixture(JdbcTemplate sql, String postgresContainer) {
        this.sql = sql;
        this.postgresContainer = postgresContainer;
    }

    Object control(String path) {
        String[] parts = path.substring("/demo01/".length()).split("/");
        if (parts[0].equals("identity") && parts.length == 1) {
            return Map.of("springPid", ProcessHandle.current().pid(), "postgresContainer", postgresContainer,
                    "database", sql.queryForObject("SELECT current_database()", String.class),
                    "postgresVersion", sql.queryForObject("SHOW server_version", String.class),
                    "migration", sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success", Integer.class));
        }
        if (parts[0].equals("ride") && parts.length == 2) return ride(UUID.fromString(parts[1]));
        if (parts[0].equals("unknown-next") && parts.length == 1) {
            unknownSettlement.set(true);
            return Map.of("armed", true);
        }
        if (parts[0].equals("complete-unavailable") && parts.length == 2) {
            UUID id = UUID.fromString(parts[1]);
            if (!"IN_PROGRESS".equals(ride(id).get("status"))) throw new IllegalStateException("Ride not in progress");
            unavailableComplete.set("/api/v1/drivers/me/bookings/" + id + "/complete");
            return Map.of("armed", true);
        }
        if (parts[0].equals("phase") && (parts.length == 3 || parts.length == 4)
                && Set.of("CASH", "CARD").contains(parts[1]) && PHASES.contains(parts[2])) {
            String key = parts[1] + "/" + parts[2];
            if (parts.length == 4) {
                UUID id = UUID.fromString(parts[3]);
                UUID previous = phases.putIfAbsent(key, id);
                if (previous != null && !previous.equals(id)) throw new IllegalStateException("Conflicting phase");
            }
            UUID value = phases.get(key);
            return value == null ? Map.of() : Map.of("id", value);
        }
        throw new IllegalArgumentException("Unknown DEMO-01 operation");
    }

    private Map<String, Object> ride(UUID id) {
        return sql.queryForMap("""
                SELECT b.id,b.status,b.owner_account_id,b.quote_id,b.tariff_version_id,b.gross_total::text AS gross,
                  b.currency,b.payment_method,b.payment_intent_id,b.completed_at,p.id AS payment_id,
                  p.status AS payment_status,p.settled_at,p.amount::text AS payment_amount,p.intent_id,
                  i.status AS intent_status,i.authorized_at AS intent_authorized_at,
                  o.id AS offer_id,o.driver_id AS offered_driver_id,
                  (SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=b.id) AS offers,
                  (SELECT count(*) FROM taxido.dispatch_offer_audit a WHERE a.offer_id=o.id AND a.actor_type='SYSTEM' AND a.new_state='OFFERED') AS system_offers,
                  (SELECT count(*) FROM taxido.dispatch_offer_audit a WHERE a.offer_id=o.id AND a.actor_type='ADMIN' AND a.new_state='OFFERED') AS admin_offers,
                  r.id AS reservation_id,r.driver_id,r.vehicle_id,r.status AS reservation_status,r.release_reason,
                  (SELECT count(*) FROM taxido.dispatch_capacity_release_audit a WHERE a.booking_id=b.id AND a.reason_code='RIDE_COMPLETED') AS releases,
                  (SELECT count(*) FROM taxido.booking_transition_audit a WHERE a.booking_id=b.id AND a.operation='COMPLETE') AS completions,
                  (SELECT count(*) FROM taxido.driver_earning WHERE booking_id=b.id) AS earnings,
                  e.id AS earning_id,e.driver_earning::text AS driver_share,e.platform_commission::text AS commission,
                  e.policy_version,e.commission_rate::text AS rate,e.rounding,
                  (e.quote_id=b.quote_id AND e.tariff_version_id=b.tariff_version_id AND e.gross_amount=b.gross_total
                   AND e.driver_id=r.driver_id AND e.vehicle_id=r.vehicle_id AND e.accepted_offer_id=o.id
                   AND e.reservation_id=r.id AND e.currency=b.currency AND e.payment_method=b.payment_method
                   AND p.amount=b.gross_total) AS snapshot_matches,
                  (SELECT count(*) FROM taxido.earning_event v WHERE v.earning_id=e.id) AS earning_events,
                  v.payment_event_id AS settlement_event_id,pe.adapter_reference AS settlement_reference,
                  (SELECT count(*) FROM taxido.payment_event a WHERE a.payment_id=p.id) AS payment_events,
                  (SELECT count(*) FROM taxido.payment_event a WHERE a.payment_id=p.id AND a.status='DEMO_SUCCEEDED') AS successful_payments
                FROM taxido.booking b
                JOIN taxido.payment_record p ON p.booking_id=b.id
                LEFT JOIN taxido.payment_intent i ON i.id=b.payment_intent_id
                LEFT JOIN taxido.dispatch_offer o ON o.booking_id=b.id
                LEFT JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id
                LEFT JOIN taxido.driver_earning e ON e.booking_id=b.id
                LEFT JOIN taxido.earning_event v ON v.earning_id=e.id AND v.sequence=2
                LEFT JOIN taxido.payment_event pe ON pe.id=v.payment_event_id
                WHERE b.id=?
                """, id);
    }
}
