package eu.taxido.backend.pricing.repository;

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

    public void reserve(String scope, String unit, String purpose, long units,
            long daily, long monthly, long dailyNonowned, long monthlyNonowned) {
        jdbc.queryForObject("SELECT taxido.reserve_google_usage(?,?,?,?,?,?,?,?)", Boolean.class,
                scope, unit, purpose, units, daily, monthly, dailyNonowned, monthlyNonowned);
    }

    public List<Usage> current(String scope) {
        return jdbc.query(connection -> {
            var statement=connection.prepareStatement("""
                WITH utc AS (SELECT (statement_timestamp() AT TIME ZONE 'UTC')::date AS today)
                SELECT unit_kind,period_kind,reserved_units,nonowned_units,limit_units,nonowned_limit_units
                FROM taxido.google_usage_counter, utc
                WHERE billing_scope=? AND period_start=CASE period_kind
                    WHEN 'DAY' THEN utc.today ELSE date_trunc('month',utc.today::timestamp)::date END
                """);
            statement.setString(1,scope);
            statement.setQueryTimeout(2);
            return statement;
        },(rs,row)->new Usage(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getLong(4),rs.getLong(5),rs.getLong(6)));
    }
}
