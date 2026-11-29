package eu.taxido.backend.pricing.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GoogleUsageRepository {
    public record Usage(String unit, String period, long reserved, long nonowned, long limit, long nonownedLimit) { }
    private final JdbcTemplate jdbc;

    public GoogleUsageRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void boundLockWait() {
        jdbc.queryForObject("SELECT set_config('lock_timeout','2s',true)", String.class);
    }

    public LocalDate reserve(String scope, String unit, String purpose, long units,
            long daily, long monthly, long dailyNonowned, long monthlyNonowned) {
        return jdbc.queryForObject("SELECT taxido.reserve_google_usage(?,?,?,?,?,?,?,?)", LocalDate.class,
                scope, unit, purpose, units, daily, monthly, dailyNonowned, monthlyNonowned);
    }

    public boolean currentMonth(String scope, LocalDate month, Instant deadline) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM taxido.google_usage_period
                  WHERE approved_scope=? AND billing_month=? AND dispatch_window_open AND NOT cutover_pending
                    AND observed_at<coalesce(?::timestamptz,'infinity'::timestamptz))
                """, Boolean.class, scope, month, deadline == null ? null : Timestamp.from(deadline)));
    }

    public List<Usage> current(String scope) {
        return jdbc.query(connection -> {
            var statement=connection.prepareStatement("""
                SELECT unit_kind,period_kind,reserved_units,nonowned_units,limit_units,nonowned_limit_units
                FROM taxido.google_usage_period p LEFT JOIN taxido.google_usage_counter c
                  ON c.billing_scope=p.approved_scope AND c.period_start=CASE c.period_kind
                    WHEN 'DAY' THEN p.utc_day ELSE p.billing_month END
                WHERE p.approved_scope=? AND NOT p.cutover_pending
                """);
            statement.setString(1,scope);
            statement.setQueryTimeout(2);
            return statement;
        },(rs,row)->new Usage(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getLong(4),rs.getLong(5),rs.getLong(6)));
    }
}
