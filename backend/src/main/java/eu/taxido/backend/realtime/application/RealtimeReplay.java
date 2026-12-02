package eu.taxido.backend.realtime.application;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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

/** Internal entry point for authorized snapshots and replay. No transport consumes it in RT-01. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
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
    record RecipientScope(UUID account, Role role, UUID session) { }
    public record Snapshot<T>(T value, String watermark) { }
    public record Reconciliation<T>(T value, long aggregateRevision) { }
    public record Page(ReplayStatus status, List<RealtimeEvent> events, boolean hasMore) { }
    private record Head(boolean enabled, UUID epoch, long position) { }
    private record Row(long position, UUID id, String type, int version, UUID aggregate, long revision,
                       Instant occurred, Instant expires) { }

    /** The supplied REST composition must cover the entire role stream within this MVCC view. */
    public <T> Snapshot<T> snapshot(Role role, Supplier<T> readAuthorizedState) {
        var scope = scope(role);
        var head = head(scope);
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
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Replay limit must be between 1 and 100");
        var scope = scope(role);
        var head = head(scope);
        if (!head.enabled() || cursors == null) return new Page(ReplayStatus.DISABLED, List.of(), false);
        Instant now = clock.instant();
        long after = cursors.validate(token, scope, head.epoch(), now);
        if (after < 0 || after > head.position()) return resync();
        var rows = sql.query("""
                SELECT position,event_id,event_type,schema_version,aggregate_id,aggregate_revision,occurred_at,expires_at
                FROM taxido.realtime_event
                WHERE account_id=? AND recipient_role=? AND position>? AND epoch=?
                ORDER BY position LIMIT ?
                """, (rs, n) -> new Row(rs.getLong("position"), rs.getObject("event_id", UUID.class),
                rs.getString("event_type"), rs.getInt("schema_version"), rs.getObject("aggregate_id", UUID.class),
                rs.getLong("aggregate_revision"), rs.getTimestamp("occurred_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()), scope.account(), role.name(), after, head.epoch(), limit);

        var events = new ArrayList<RealtimeEvent>(rows.size());
        for (Row row : rows) {
            var type = EventType.fromWire(row.type());
            if (row.position() != after + 1 || row.version() != 1 || type == null || !row.expires().isAfter(now)) {
                return resync();
            }
            after = row.position();
            events.add(new RealtimeEvent(row.id(), type, row.version(), type.aggregate(), row.aggregate(), row.revision(),
                    row.occurred(), cursors.issue(scope, head.epoch(), after, now), row.expires(),
                    new RealtimeEvent.Invalidation(row.aggregate())));
        }
        boolean hasMore = after < head.position();
        if (hasMore && rows.size() < limit) return resync();
        return new Page(ReplayStatus.OK, List.copyOf(events), hasMore);
    }

    private RecipientScope scope(Role role) {
        UUID account = identity.requireAuthenticatedAccount();
        switch (role) {
            case CUSTOMER -> identity.requireActiveCustomer(account);
            case DRIVER -> identity.requireActiveDriver(account);
        }
        return new RecipientScope(account, role, identity.currentSessionId());
    }

    private Head head(RecipientScope scope) {
        return sql.queryForObject("""
                SELECT p.enabled,p.epoch,coalesce(h.position,0) FROM taxido.realtime_policy p
                LEFT JOIN taxido.realtime_head h ON h.account_id=? AND h.recipient_role=?
                WHERE p.singleton
                """, (rs, n) -> new Head(rs.getBoolean(1), rs.getObject(2, UUID.class), rs.getLong(3)),
                scope.account(), scope.role().name());
    }

    private Page resync() { return new Page(ReplayStatus.RESYNC_REQUIRED, List.of(), false); }
}
