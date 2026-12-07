package eu.taxido.backend.earnings.repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingPaymentAccess;
import eu.taxido.backend.earnings.application.DemoCommissionPolicy;
import eu.taxido.backend.earnings.application.EarningView;
import eu.taxido.backend.earnings.application.EarningsSummary;
import eu.taxido.backend.earnings.application.SandboxCommissionPolicy;
import eu.taxido.backend.earnings.application.SandboxEarningView;
import eu.taxido.backend.earnings.application.SandboxEarningsSummary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EarningsRepository {
    private final JdbcTemplate jdbc;
    public EarningsRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}

    public void accrue(BookingPaymentAccess.Snapshot booking,UUID driver,UUID owner,UUID vehicle,UUID reservation,UUID offer,DemoCommissionPolicy policy,Instant now) {
        jdbc.update("INSERT INTO taxido.earning_account(id,driver_id,account_id,created_at) VALUES (?,?,?,?) ON CONFLICT(driver_id) DO NOTHING",UUID.randomUUID(),driver,owner,Timestamp.from(now));
        jdbc.update("INSERT INTO taxido.earning_commission_policy(version,rate,currency,rounding,created_at) VALUES (?,?,?,'HALF_UP',?) ON CONFLICT(version) DO NOTHING",policy.version(),policy.rate(),booking.currency(),Timestamp.from(now));
        var commission=policy.commission(booking.amount());UUID id=UUID.randomUUID();
        // The composite policy FK rejects reuse of a version with different terms, including across JVMs.
        jdbc.update("""
                INSERT INTO taxido.driver_earning(id,earning_account_id,booking_id,reservation_id,driver_id,vehicle_id,accepted_offer_id,
                    quote_id,tariff_version_id,payment_method,gross_amount,currency,policy_version,commission_rate,rounding,
                    platform_commission,driver_earning,completed_at,created_at)
                SELECT ?,id,?,?,?,?,?,?,?,?,?,?,?,?,'HALF_UP',?,?,?,? FROM taxido.earning_account WHERE driver_id=? AND account_id=?
                """,id,booking.id(),reservation,driver,vehicle,offer,booking.quoteId(),booking.tariffVersionId(),booking.method(),booking.amount(),booking.currency(),policy.version(),policy.rate(),commission,booking.amount().subtract(commission),Timestamp.from(booking.completedAt()),Timestamp.from(now),driver,owner);
        jdbc.update("INSERT INTO taxido.earning_event(id,earning_id,sequence,type,occurred_at) VALUES (?,?,1,'EARNING_RECORDED',?)",UUID.randomUUID(),id,Timestamp.from(now));
    }
    public void confirm(UUID booking,UUID payment,UUID event,Instant at) {
        jdbc.update("""
                INSERT INTO taxido.earning_event(id,earning_id,sequence,type,occurred_at,payment_id,payment_event_id)
                SELECT ?,id,2,'PAYMENT_CONFIRMED_DEMO',?,?,? FROM taxido.driver_earning WHERE booking_id=?
                ON CONFLICT(earning_id,sequence) DO NOTHING
                """,UUID.randomUUID(),Timestamp.from(at),payment,event,booking);
    }
    public EarningsSummary summary(UUID driver) {
        return jdbc.queryForObject("""
                SELECT count(*) AS rides,coalesce(sum(e.gross_amount),0)::numeric(30,2) AS gross,
                    coalesce(sum(e.platform_commission),0)::numeric(30,2) AS commission,
                    coalesce(sum(e.driver_earning),0)::numeric(30,2) AS earned,
                    coalesce(sum(e.driver_earning) FILTER(WHERE v.id IS NULL),0)::numeric(30,2) AS pending,
                    coalesce(sum(e.driver_earning) FILTER(WHERE v.id IS NOT NULL),0)::numeric(30,2) AS confirmed
                FROM taxido.driver_earning e JOIN taxido.earning_account a ON a.id=e.earning_account_id
                LEFT JOIN taxido.earning_event v ON v.earning_id=e.id AND v.sequence=2 WHERE a.driver_id=?
                """,(rs,row)->new EarningsSummary("EUR",rs.getLong("rides"),rs.getBigDecimal("gross"),rs.getBigDecimal("commission"),rs.getBigDecimal("earned"),rs.getBigDecimal("pending"),rs.getBigDecimal("confirmed")),driver);
    }
    public List<EarningView> history(UUID driver,int offset,int limit) {
        return jdbc.query("""
                SELECT e.*,CASE WHEN v.id IS NULL THEN 'EARNING_RECORDED' ELSE 'PAYMENT_CONFIRMED_DEMO' END AS status
                FROM taxido.driver_earning e JOIN taxido.earning_account a ON a.id=e.earning_account_id
                LEFT JOIN taxido.earning_event v ON v.earning_id=e.id AND v.sequence=2 WHERE a.driver_id=?
                ORDER BY e.completed_at DESC,e.id DESC LIMIT ? OFFSET ?
                """,(rs,row)->new EarningView(rs.getObject("id",UUID.class),rs.getObject("booking_id",UUID.class),rs.getTimestamp("completed_at").toInstant(),rs.getString("payment_method"),rs.getString("currency"),rs.getBigDecimal("gross_amount"),rs.getBigDecimal("platform_commission"),rs.getBigDecimal("driver_earning"),rs.getString("status")),driver,limit,offset);
    }

    public boolean hasSandboxCommissionPolicy(short version) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM taxido.sandbox_commission_policy WHERE version=?)
                """,Boolean.class,version));
    }
    public void admitSandbox(BookingPaymentAccess.Snapshot booking,UUID payment,SandboxCommissionPolicy policy) {
        int admitted=jdbc.update("""
                INSERT INTO taxido.sandbox_earning_terms(booking_id,payment_id,booked_at,activated_at,activation_reference,
                    policy_version,commission_rate,commission_basis,rounding,gross_amount,currency,payment_method,environment)
                SELECT ?,?,?,?,?,version,rate,basis,rounding,?,currency,payment_method,environment
                FROM taxido.sandbox_commission_policy WHERE version=? AND currency=? AND payment_method=?
                """,booking.id(),payment,Timestamp.from(booking.createdAt()),Timestamp.from(policy.activatedAt()),
                policy.reference(),booking.amount(),policy.version(),booking.currency(),booking.method());
        if(admitted!=1) throw new IllegalStateException("Selected Sandbox commission policy does not apply to the booking.");
    }
    public Optional<SandboxTerms> sandboxTerms(UUID booking) {
        return jdbc.query("SELECT gross_amount,commission_rate,rounding FROM taxido.sandbox_earning_terms WHERE booking_id=?",
                (r,n)->new SandboxTerms(r.getBigDecimal(1),r.getBigDecimal(2),RoundingMode.valueOf(r.getString(3))),booking)
                .stream().findFirst();
    }
    public void accrueSandbox(UUID booking,UUID driver,UUID reservation,Instant completedAt,SandboxTerms terms) {
        BigDecimal commission=SandboxCommissionPolicy.commission(terms.gross(),terms.rate(),terms.rounding());
        jdbc.update("""
                INSERT INTO taxido.sandbox_driver_earning(booking_id,driver_id,reservation_id,completed_at,platform_commission,driver_earning)
                VALUES (?,?,?,?,?,?) ON CONFLICT(booking_id) DO NOTHING
                """,booking,driver,reservation,Timestamp.from(completedAt),commission,terms.gross().subtract(commission));
    }
    public List<SandboxEarningView> sandboxHistory(UUID driver,int offset,int limit) {
        return jdbc.query("""
                SELECT * FROM taxido.sandbox_earning_read WHERE driver_id=?
                ORDER BY completed_at DESC,booking_id DESC LIMIT ? OFFSET ?
                """,this::sandboxEarning,driver,limit,offset);
    }
    public Optional<SandboxEarningView> sandboxDetail(UUID driver,UUID booking) {
        return jdbc.query("SELECT * FROM taxido.sandbox_earning_read WHERE driver_id=? AND booking_id=?",
                this::sandboxEarning,driver,booking).stream().findFirst();
    }
    private SandboxEarningView sandboxEarning(ResultSet r,int row) throws SQLException {
        String status=r.getString("status");
        var earning=r.getBigDecimal("driver_earning");
        var adjustment=("REFUNDED".equals(status) || "VOIDED".equals(status))?earning.negate():BigDecimal.ZERO.setScale(2);
        return new SandboxEarningView(r.getObject("booking_id",UUID.class),r.getTimestamp("completed_at").toInstant(),
                r.getBigDecimal("gross_amount"),r.getBigDecimal("platform_commission"),earning,adjustment,earning.add(adjustment),
                r.getString("currency"),r.getString("payment_method"),r.getString("environment"),r.getInt("policy_version"),
                r.getBigDecimal("commission_rate"),r.getString("commission_basis"),r.getString("rounding"),r.getString("payment_status"),status);
    }
    public SandboxEarningsSummary.Totals sandboxTotals(UUID driver,Instant from,Instant until) {
        String sql="""
                SELECT count(*) AS rides,
                    coalesce(sum(gross_amount) FILTER(WHERE status NOT IN ('REFUNDED','VOIDED')),0)::numeric(30,2) AS gross,
                    coalesce(sum(platform_commission) FILTER(WHERE status NOT IN ('REFUNDED','VOIDED')),0)::numeric(30,2) AS commission,
                    coalesce(sum(driver_earning) FILTER(WHERE status NOT IN ('REFUNDED','VOIDED')),0)::numeric(30,2) AS earned,
                    coalesce(sum(driver_earning) FILTER(WHERE status IN ('PENDING','UNKNOWN','REVIEW')),0)::numeric(30,2) AS pending,
                    coalesce(sum(driver_earning) FILTER(WHERE status='CONFIRMED'),0)::numeric(30,2) AS confirmed,
                    count(*) FILTER(WHERE status IN ('UNKNOWN','REVIEW')) AS reconciliation,
                    count(*) FILTER(WHERE status='REFUNDED') AS refunded
                FROM taxido.sandbox_earning_read WHERE driver_id=?
                """;
        Object[] parameters={driver};
        if(from!=null) {
            sql+=" AND completed_at>=? AND completed_at<?";
            parameters=new Object[]{driver,Timestamp.from(from),Timestamp.from(until)};
        }
        return jdbc.queryForObject(sql,(r,n)->new SandboxEarningsSummary.Totals(r.getLong("rides"),r.getBigDecimal("gross"),
                r.getBigDecimal("commission"),r.getBigDecimal("earned"),r.getBigDecimal("pending"),r.getBigDecimal("confirmed"),
                r.getLong("reconciliation"),r.getLong("refunded")),parameters);
    }
    public record SandboxTerms(BigDecimal gross,BigDecimal rate,RoundingMode rounding) { }
}
