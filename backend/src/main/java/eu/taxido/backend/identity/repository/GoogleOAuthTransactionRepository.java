package eu.taxido.backend.identity.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class GoogleOAuthTransactionRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public GoogleOAuthTransactionRepository(JdbcTemplate jdbc, ObjectMapper mapper) { this.jdbc = jdbc; this.mapper = mapper; }

    public void create(UUID id, byte[] ticket, byte[] browser, String intent, UUID account, UUID session, String returnTo, Instant now) {
        jdbc.update("""
                INSERT INTO taxido.identity_oauth_transaction(id,ticket_hash,browser_hash,intent,account_id,session_id,return_to,created_at,expires_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, id, ticket, browser, intent, account, session, returnTo, Timestamp.from(now), Timestamp.from(now.plusSeconds(300)));
    }

    public Optional<Flow> claimTicket(byte[] ticket, byte[] browser, Instant now) {
        return jdbc.query("""
                UPDATE taxido.identity_oauth_transaction SET started_at=?
                WHERE ticket_hash=? AND browser_hash=? AND started_at IS NULL AND expires_at>? RETURNING *
                """, this::flow, Timestamp.from(now), ticket, browser, Timestamp.from(now)).stream().findFirst();
    }

    public void save(UUID id, byte[] state, OAuth2AuthorizationRequest request) {
        var stored = new Stored(request.getAuthorizationUri(), request.getClientId(), request.getRedirectUri(), request.getScopes(),
                request.getState(), request.getAttributes(), request.getAdditionalParameters());
        if (jdbc.update("UPDATE taxido.identity_oauth_transaction SET state_hash=?,authorization_request=?::jsonb "
                + "WHERE id=? AND started_at IS NOT NULL AND state_hash IS NULL", state, mapper.writeValueAsString(stored), id) != 1) {
            throw new IllegalStateException("OAuth transaction is not available");
        }
    }

    public Optional<Flow> byState(byte[] state, byte[] browser, Instant now, boolean consume) {
        String sql = (consume ? "UPDATE taxido.identity_oauth_transaction SET consumed_at=?" : "SELECT * FROM taxido.identity_oauth_transaction")
                + " WHERE state_hash=? AND browser_hash=? AND expires_at>? AND consumed_at IS NULL" + (consume ? " RETURNING *" : "");
        Object[] arguments = consume ? new Object[]{Timestamp.from(now), state, browser, Timestamp.from(now)}
                : new Object[]{state, browser, Timestamp.from(now)};
        return jdbc.query(sql, this::flow, arguments).stream().findFirst();
    }

    public boolean lockForCompletion(UUID id, Instant now) {
        return !jdbc.query("SELECT id FROM taxido.identity_oauth_transaction WHERE id=? AND consumed_at IS NOT NULL "
                + "AND completed_at IS NULL AND expires_at>? FOR UPDATE", (rs, row) -> rs.getObject(1), id, Timestamp.from(now)).isEmpty();
    }

    public void completed(UUID id, byte[] accessHash, Instant now) {
        jdbc.update("UPDATE taxido.identity_oauth_transaction SET completed_at=?,authorization_request=NULL, "
                + "issued_session_id=(SELECT id FROM taxido.identity_session WHERE token_hash=?) WHERE id=?", Timestamp.from(now), accessHash, id);
    }

    public java.util.List<AuthenticatedIdentity> lockIssuedSessions(byte[] browser) {
        return jdbc.query("""
                SELECT s.id,s.account_id,a.email_normalized FROM taxido.identity_oauth_transaction o
                LEFT JOIN taxido.identity_session s ON s.id=o.issued_session_id
                LEFT JOIN taxido.identity_account a ON a.id=s.account_id WHERE o.browser_hash=? FOR UPDATE OF o
                """, (rs, row) -> rs.getObject("id") == null ? null : new AuthenticatedIdentity(rs.getObject("account_id", UUID.class),
                rs.getObject("id", UUID.class), rs.getString("email_normalized"), Set.of()), browser).stream().filter(java.util.Objects::nonNull).toList();
    }
    public void cancel(byte[] browser) { jdbc.update("DELETE FROM taxido.identity_oauth_transaction WHERE browser_hash=?", browser); }

    public OAuth2AuthorizationRequest request(Flow flow) {
        var stored = mapper.readValue(flow.authorizationRequest(), Stored.class);
        return OAuth2AuthorizationRequest.authorizationCode().authorizationUri(stored.authorizationUri()).clientId(stored.clientId())
                .redirectUri(stored.redirectUri()).scopes(stored.scopes()).state(stored.state())
                .attributes(stored.attributes()).additionalParameters(stored.additional()).build();
    }

    public void purge(Instant now) { jdbc.update("DELETE FROM taxido.identity_oauth_transaction WHERE expires_at<=?", Timestamp.from(now)); }

    private Flow flow(ResultSet rs, int row) throws SQLException {
        return new Flow(rs.getObject("id", UUID.class), rs.getString("intent"), rs.getObject("account_id", UUID.class),
                rs.getObject("session_id", UUID.class), rs.getString("return_to"), rs.getTimestamp("expires_at").toInstant(), rs.getString("authorization_request"));
    }

    public record Flow(UUID id, String intent, UUID accountId, UUID sessionId, String returnTo, Instant expiresAt, String authorizationRequest) {
        @Override public String toString() { return "OAuthFlow[intent=" + intent + "]"; }
    }
    public record Stored(String authorizationUri, String clientId, String redirectUri, Set<String> scopes, String state,
                         Map<String, Object> attributes, Map<String, Object> additional) {
        @Override public String toString() { return "OAuthAuthorizationRequest[redacted]"; }
    }
}
