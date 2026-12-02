package eu.taxido.backend.realtime.application;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.function.Supplier;

import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.realtime.application.RealtimeEvent.EventType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Consistent snapshot, reconciliation and bounded reads of the commit-ordered outbox. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW, timeout = 5)
public class RealtimeReplay {
    private final JdbcTemplate sql;
    private final IdentityAccountAccess identity;
    private final Clock clock;
    private final RealtimeCursor cursors;

    public RealtimeReplay(JdbcTemplate sql, IdentityAccountAccess identity, Clock clock,
                          @Value("${taxido.realtime.cursor-key:}") String key) {
        this.sql = sql;
        this.identity = identity;
        this.clock = clock;
        this.cursors = key.isBlank() ? null : new RealtimeCursor(key);
    }

    public enum Role { CUSTOMER, DRIVER }
    public enum ReplayStatus { OK, RESYNC_REQUIRED, DISABLED }
    record RecipientScope(UUID account, Role role, UUID session) {
        IdentityAccountAccess.SessionScope identityScope() {
            return new IdentityAccountAccess.SessionScope(account,session,
                    eu.taxido.backend.identity.domain.AccountRole.valueOf(role.name()));
        }
        Audience audience() {return new Audience(account,role);}
    }
    record Audience(UUID account, Role role) { }
    record Start(RecipientScope scope, UUID epoch, long position, ReplayStatus status) { }
    record Heads(UUID epoch, boolean enabled, Map<Audience,Long> positions) { }
    enum Grant { ALLOWED, POLICY, SESSION }
    public record Snapshot<T>(T value, String watermark) { }
    public record Reconciliation<T>(T value, long aggregateRevision) { }
    enum Failure { HISTORY, EXPIRED, CONTRACT }
    public record Page(ReplayStatus status,List<RealtimeEvent> events,boolean hasMore,Failure failure) {
        Page(ReplayStatus status,List<RealtimeEvent> events,boolean hasMore) {this(status,events,hasMore,null);}
    }
    private record Head(boolean enabled, UUID epoch, long position) { }
    private record Row(long position, UUID id, String type, int version, UUID aggregate, long revision,
                       Instant occurred, Instant expires) { }

    /** The supplied REST composition must cover the entire role stream within this MVCC view. */
    public <T> Snapshot<T> snapshot(Role role, Supplier<T> readAuthorizedState) {
        return snapshot(role,readAuthorizedState,false);
    }

    public <T> Snapshot<T> snapshot(Role role,Supplier<T> readAuthorizedState,boolean requireDelivery) {
        var scope = scope(role);
        var head = head(scope);
        if (requireDelivery && (!head.enabled() || cursors==null)) throw RealtimeProjections.disabled();
        T value = readAuthorizedState.get();
        String watermark = head.enabled() && cursors != null
                ? cursors.issue(scope, head.epoch(), head.position(), clock.instant()) : null;
        return new Snapshot<>(value, watermark);
    }

    /** A targeted read proves a revision in the event cursor's scope and epoch without minting a watermark. */
    public <T> Optional<Reconciliation<T>> reconcile(Role role, RealtimeEvent event, Supplier<T> readAuthorizedState) {
        var scope = scope(role);
        var head = head(scope);
        if (!head.enabled() || cursors == null) return Optional.empty();
        long position = cursors.validate(event.cursor(), scope, head.epoch(), clock.instant());
        if (position <= 0 || position > head.position()) return Optional.empty();
        T value = readAuthorizedState.get();
        long revision = sql.query("""
                SELECT revision FROM taxido.realtime_revision
                WHERE account_id=? AND recipient_role=? AND event_type=? AND aggregate_id=?
                """, (rs, n) -> rs.getLong(1), scope.account(), role.name(), event.eventType().wireName(), event.aggregateId())
                .stream().findFirst().orElse(0L);
        return revision >= event.aggregateRevision() ? Optional.of(new Reconciliation<>(value, revision)) : Optional.empty();
    }

    public Page replay(Role role, String token, int limit) {
        var start=start(role,token);
        return start.status()==ReplayStatus.OK ? read(start.scope(),start.epoch(),start.position(),limit)
                : new Page(start.status(),List.of(),false);
    }

    public Start start(Role role,String token) {
        var scope=scope(role);
        var head=head(scope);
        if (!head.enabled() || cursors==null) return new Start(scope,head.epoch(),0,ReplayStatus.DISABLED);
        long after=cursors.validate(token,scope,head.epoch(),clock.instant());
        var status=after<0 || after>head.position()?ReplayStatus.RESYNC_REQUIRED:ReplayStatus.OK;
        return new Start(scope,head.epoch(),after,status);
    }

    public Page read(RecipientScope scope,UUID epoch,long after,int limit) {
        if (limit<1 || limit>100) throw new IllegalArgumentException("Replay limit must be between 1 and 100");
        var head=head(scope);
        if (!head.enabled() || cursors==null) return new Page(ReplayStatus.DISABLED,List.of(),false);
        if (!head.epoch().equals(epoch) || after>head.position()) return resync();
        Instant now = clock.instant();
        var rows = sql.query("""
                SELECT position,event_id,event_type,schema_version,aggregate_id,aggregate_revision,occurred_at,expires_at
                FROM taxido.realtime_event
                WHERE account_id=? AND recipient_role=? AND position>? AND epoch=?
                ORDER BY position LIMIT ?
                """, this::row, scope.account(), scope.role().name(), after, head.epoch(), limit);

        var events = new ArrayList<RealtimeEvent>(rows.size());
        for (Row row : rows) {
            if (row.position()!=after+1) return resync();
            if (!row.expires().isAfter(now)) return resync(Failure.EXPIRED);
            var event=event(row,scope,epoch,now);
            if (event.isEmpty()) return resync(Failure.CONTRACT);
            after = row.position();
            events.add(event.get());
        }
        boolean hasMore = after < head.position();
        if (hasMore && rows.size() < limit) return resync();
        return new Page(ReplayStatus.OK, List.copyOf(events), hasMore);
    }

    public Optional<RealtimeEvent> scopedEvent(Role role,UUID eventId,String token) {
        var scope=scope(role);
        var head=head(scope);
        if (!head.enabled() || cursors==null) return Optional.empty();
        Instant now=clock.instant();
        long position=cursors.validate(token,scope,head.epoch(),now);
        if (position<=0 || position>head.position()) return Optional.empty();
        return sql.query("""
                SELECT position,event_id,event_type,schema_version,aggregate_id,aggregate_revision,occurred_at,expires_at
                FROM taxido.realtime_event WHERE account_id=? AND recipient_role=? AND epoch=? AND event_id=? AND position=?
                """,this::row,scope.account(),role.name(),head.epoch(),eventId,position).stream().findFirst()
                .flatMap(row->event(row,scope,head.epoch(),now));
    }

    public Heads heads(List<Audience> audiences) {
        return sql.query(connection->{
            var statement=connection.prepareStatement("""
                    SELECT p.enabled,p.epoch,a.account,a.role,coalesce(h.position,0)
                    FROM taxido.realtime_policy p
                    LEFT JOIN unnest(?::uuid[],?::text[]) a(account,role) ON true
                    LEFT JOIN taxido.realtime_head h ON h.account_id=a.account AND h.recipient_role=a.role
                    WHERE p.singleton
                    """);
            statement.setArray(1,connection.createArrayOf("uuid",audiences.stream().map(Audience::account).toArray()));
            statement.setArray(2,connection.createArrayOf("text",audiences.stream().map(a->a.role().name()).toArray()));
            return statement;
        },rs->{
            if (!rs.next()) throw new IllegalStateException("Realtime policy missing");
            boolean enabled=rs.getBoolean(1) && cursors!=null;
            UUID epoch=rs.getObject(2,UUID.class);
            Map<Audience,Long> positions=new HashMap<>();
            do {
                UUID account=rs.getObject(3,UUID.class);
                if (account!=null) positions.put(new Audience(account,Role.valueOf(rs.getString(4))),rs.getLong(5));
            } while (rs.next());
            return new Heads(epoch,enabled,Map.copyOf(positions));
        });
    }

    record Receipt(boolean inserted,Instant occurredAt) { }

    @Transactional(isolation=Isolation.READ_COMMITTED,timeout=5)
    public Receipt recordOfferReceipt(UUID offer,UUID id,String token,Supplier<Instant> ownedOfferExpiry) {
        var start=start(Role.DRIVER,token);
        if (start.status()!=ReplayStatus.OK || start.position()==0) throw RealtimeProjections.resync();
        var scope=start.scope();
        Instant sessionExpiry=identity.lockSessionExpiry(scope.identityScope());
        Instant offerExpiry=ownedOfferExpiry.get();
        return sql.query("""
                WITH entitlement AS MATERIALIZED (
                    SELECT e.event_id,e.occurred_at FROM taxido.realtime_policy p
                    JOIN taxido.realtime_event e ON e.epoch=p.epoch
                    JOIN taxido.identity_account_role r ON r.account_id=e.account_id AND r.role=e.recipient_role
                    WHERE p.singleton AND p.enabled AND p.epoch=? AND e.account_id=? AND e.recipient_role='DRIVER'
                      AND e.position=? AND e.event_id=? AND e.event_type='offer.changed' AND e.aggregate_id=?
                      AND e.schema_version=1 AND e.aggregate_revision BETWEEN 1 AND 9007199254740991
                      AND e.expires_at>e.occurred_at AND clock_timestamp()<LEAST(e.expires_at,?::timestamptz,?::timestamptz)
                ), inserted AS (
                    INSERT INTO taxido.realtime_offer_receipt(session_id,event_id)
                    SELECT ?,event_id FROM entitlement ON CONFLICT DO NOTHING RETURNING TRUE
                )
                SELECT EXISTS(SELECT FROM inserted),occurred_at FROM entitlement
                """,(rs,n)->new Receipt(rs.getBoolean(1),rs.getTimestamp(2).toInstant()),start.epoch(),scope.account(),
                start.position(),id,offer,java.sql.Timestamp.from(sessionExpiry),java.sql.Timestamp.from(offerExpiry),
                scope.session()).stream().findFirst().orElseThrow(RealtimeProjections::resync);
    }

    record Admission<T>(Grant grant,T value) { }

    /** Invoked by the servlet writer only after the common field prefix has entered the transport. */
    public <T> Admission<T> admitFrame(RecipientScope scope,UUID epoch,Supplier<T> authorizedFrame) {
        Grant grant=grant(scope,epoch);
        return new Admission<>(grant,grant==Grant.ALLOWED?authorizedFrame.get():null);
    }

    private Grant grant(RecipientScope scope,UUID epoch) {
        var current=head(scope);
        if (!current.enabled() || cursors==null || !current.epoch().equals(epoch)) return Grant.POLICY;
        return identity.liveSessions(List.of(scope.identityScope())).contains(scope.identityScope())
                ? Grant.ALLOWED : Grant.SESSION;
    }

    RecipientScope scope(Role role) {
        UUID account = identity.requireAuthenticatedAccount();
        switch (role) {
            case CUSTOMER -> identity.requireActiveCustomer(account);
            case DRIVER -> identity.requireActiveDriver(account);
        }
        return new RecipientScope(account, role, identity.currentSessionId());
    }

    private Row row(java.sql.ResultSet rs,int n) throws java.sql.SQLException {
        return new Row(rs.getLong("position"),rs.getObject("event_id",UUID.class),
                rs.getString("event_type"),rs.getInt("schema_version"),rs.getObject("aggregate_id",UUID.class),
                rs.getLong("aggregate_revision"),rs.getTimestamp("occurred_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant());
    }

    private Optional<RealtimeEvent> event(Row row,RecipientScope scope,UUID epoch,Instant now) {
        var type=EventType.fromWire(row.type());
        if (row.version()!=1 || type==null || row.revision()<1 || row.revision()>9007199254740991L
                || !row.expires().isAfter(now) || !row.expires().isAfter(row.occurred())) return Optional.empty();
        return Optional.of(new RealtimeEvent(row.id(),type,row.version(),type.aggregate(),row.aggregate(),row.revision(),
                row.occurred(),cursors.issue(scope,epoch,row.position(),now),row.expires(),
                new RealtimeEvent.Invalidation(row.aggregate())));
    }

    private Head head(RecipientScope scope) {
        return sql.queryForObject("""
                SELECT p.enabled,p.epoch,coalesce(h.position,0) FROM taxido.realtime_policy p
                LEFT JOIN taxido.realtime_head h ON h.account_id=? AND h.recipient_role=?
                WHERE p.singleton
                """, (rs, n) -> new Head(rs.getBoolean(1), rs.getObject(2, UUID.class), rs.getLong(3)),
                scope.account(), scope.role().name());
    }

    private Page resync() {return resync(Failure.HISTORY);}
    private Page resync(Failure failure) {return new Page(ReplayStatus.RESYNC_REQUIRED,List.of(),false,failure);}
}
