package eu.taxido.backend.drivers.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverRegistration.Kind;
import eu.taxido.backend.drivers.application.DriverRegistration.Vehicle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DriverRegistrationRepository {
    private final JdbcTemplate jdbc;
    public DriverRegistrationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Draft(String firstName, String lastName, String phone, boolean termsAccepted, Vehicle vehicle, boolean completed) {
        @Override public String toString() { return "Draft[redacted]"; }
    }

    public Optional<Draft> find(UUID account) {
        return jdbc.query("SELECT * FROM taxido.driver_registration WHERE account_id=?", (row, n) -> new Draft(
                row.getString("first_name"), row.getString("last_name"), row.getString("phone"),
                row.getTimestamp("terms_accepted_at") != null,
                row.getString("vehicle_brand") == null ? null : new Vehicle(row.getString("vehicle_brand"),
                        row.getString("vehicle_model"), row.getInt("vehicle_year"), row.getString("vehicle_color"),
                        row.getString("vehicle_plate"), row.getInt("vehicle_seats")),
                row.getTimestamp("completed_at") != null), account).stream().findFirst();
    }

    /** Creates the draft if needed and serializes every writer of one registration. */
    public void lock(UUID account, Instant now) {
        jdbc.update("INSERT INTO taxido.driver_registration(account_id,updated_at) VALUES (?,?) ON CONFLICT DO NOTHING",
                account, stamp(now));
        jdbc.queryForObject("SELECT account_id FROM taxido.driver_registration WHERE account_id=? FOR UPDATE", UUID.class, account);
    }

    public void personal(UUID account, String firstName, String lastName, String phone, Instant now) {
        jdbc.update("""
                UPDATE taxido.driver_registration SET first_name=?,last_name=?,phone=?,
                terms_accepted_at=coalesce(terms_accepted_at,?),updated_at=? WHERE account_id=?
                """, firstName, lastName, phone, stamp(now), stamp(now), account);
    }

    public void vehicle(UUID account, Vehicle v, Instant now) {
        jdbc.update("""
                UPDATE taxido.driver_registration SET vehicle_brand=?,vehicle_model=?,vehicle_year=?,vehicle_color=?,
                vehicle_plate=?,vehicle_seats=?,updated_at=? WHERE account_id=?
                """, v.brand(), v.model(), v.year(), v.color(), v.plate(), v.seats(), stamp(now), account);
    }

    /** Counts one upload in a rolling day and refuses past [limit]. */
    public boolean admitUpload(UUID account, int limit, Instant now) {
        Instant windowStart = now.minus(1, ChronoUnit.DAYS);
        return jdbc.update("""
                UPDATE taxido.driver_registration SET
                upload_count=CASE WHEN upload_window_started_at>? THEN upload_count+1 ELSE 1 END,
                upload_window_started_at=CASE WHEN upload_window_started_at>? THEN upload_window_started_at ELSE ? END
                WHERE account_id=? AND (upload_window_started_at IS NULL OR upload_window_started_at<=? OR upload_count<?)
                """, stamp(windowStart), stamp(windowStart), stamp(now), account, stamp(windowStart), limit) == 1;
    }

    public void file(UUID account, Kind kind, UUID file, Instant now) {
        jdbc.update("""
                INSERT INTO taxido.driver_registration_file(account_id,kind,file_id,uploaded_at) VALUES (?,?,?,?)
                ON CONFLICT (account_id,kind) DO UPDATE SET file_id=excluded.file_id,uploaded_at=excluded.uploaded_at
                """, account, kind.name(), file, stamp(now));
    }

    public Map<Kind, UUID> files(UUID account) {
        var files = new LinkedHashMap<Kind, UUID>();
        jdbc.query("SELECT kind,file_id FROM taxido.driver_registration_file WHERE account_id=? ORDER BY kind",
                row -> { files.put(Kind.valueOf(row.getString(1)), row.getObject(2, UUID.class)); }, account);
        return files;
    }

    /** The subset of [files] that some registration still refers to. */
    public Set<UUID> referenced(Collection<UUID> files) {
        return new HashSet<>(jdbc.query("SELECT file_id FROM taxido.driver_registration_file WHERE file_id=ANY(?)",
                statement -> statement.setArray(1, statement.getConnection().createArrayOf("uuid", files.toArray())),
                (row, n) -> row.getObject(1, UUID.class)));
    }

    public void completed(UUID account, Instant now) {
        jdbc.update("UPDATE taxido.driver_registration SET completed_at=coalesce(completed_at,?),updated_at=? WHERE account_id=?",
                stamp(now), stamp(now), account);
    }

    private static Timestamp stamp(Instant now) { return Timestamp.from(now.truncatedTo(ChronoUnit.MICROS)); }
}
