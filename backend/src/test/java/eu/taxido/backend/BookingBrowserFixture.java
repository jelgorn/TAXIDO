package eu.taxido.backend;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** Private disposable Next/Spring/PG gate controls; never included in production artifacts. */
final class BookingBrowserFixture {
    static final AtomicBoolean loseAcknowledgement=new AtomicBoolean(),hideReads=new AtomicBoolean();
    static final AtomicInteger posts=new AtomicInteger(),details=new AtomicInteger(),lists=new AtomicInteger(),lost=new AtomicInteger();
    static void control(String action,ConfigurableApplicationContext app,JdbcTemplate sql,Map<String,UUID> accounts) {
        if(action.startsWith("/booking-track-upload/")) {try {TrackingBrowserFixture.control(action,app,sql,accounts);}catch(Exception failure){throw new IllegalStateException("Isolated tracking control failed",failure);}return;}
        if(action.equals("/booking-list-seed")) {BookingListBrowserFixture.seed(app,sql,accounts);return;}
        if(action.startsWith("/booking-life-")) {BookingLifecycleBrowserFixture.control(action,app,sql,accounts);return;}
        switch(action) {
            case "/booking-reset" -> {loseAcknowledgement.set(false);hideReads.set(false);}
            case "/booking-lose" -> loseAcknowledgement.set(true);
            case "/booking-lose-hidden" -> {loseAcknowledgement.set(true);hideReads.set(true);}
            case "/booking-read-on" -> hideReads.set(false);
            case "/booking-read-off" -> hideReads.set(true);
            case "/booking-disable-outage" -> sql.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",accounts.get("outage"));
            case "/booking-cancel-latest" -> {
                UUID id=sql.queryForObject("SELECT id FROM taxido.booking WHERE owner_account_id=? ORDER BY created_at DESC,id DESC LIMIT 1",UUID.class,accounts.get("one"));
                var now=app.getBean(PublicRideOptionsBrowserFixture.FixtureClock.class).instant();
                byte[] hash=sql.queryForObject("SELECT token_hash FROM taxido.identity_session WHERE account_id=? AND revoked_at IS NULL AND expires_at>? ORDER BY created_at DESC LIMIT 1",byte[].class,accounts.get("one"),java.sql.Timestamp.from(now));
                var principal=app.getBean(IdentityRepository.class).authenticate(hash,now).orElseThrow();
                try {
                    SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,principal.roles().stream().map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList()));
                    app.getBean(BookingService.class).cancel(id);
                } finally {SecurityContextHolder.clearContext();}
            }
            case "/booking-state" -> { }
            default -> throw new IllegalArgumentException("Unknown booking fixture control");
        }
    }
    static Map<String,Object> state(JdbcTemplate sql) {
        var result=new LinkedHashMap<String,Object>();result.put("createPosts",posts.get());result.put("detailGets",details.get());result.put("listGets",lists.get());result.put("lostAcknowledgements",lost.get());
        result.put("sqlExecutions",AssignmentSqlCounter.sql.get());result.put("httpOperations",AssignmentSqlCounter.http.get());
        result.put("postgresVersion",sql.queryForObject("SHOW server_version",String.class));
        for(String table:java.util.List.of("booking","booking_stop","booking_transition_audit","booking_creation_idempotency","pricing_quote","payment_intent","payment_intent_event"))
            result.put(table,sql.queryForObject("SELECT count(*) FROM taxido."+table,Long.class));
        result.put("authorizations",NextAuthBrowserFixture.authorizations.get());result.put("reconciliations",NextAuthBrowserFixture.reconciliations.get());
        result.put("snapshotParity",sql.queryForObject("SELECT NOT EXISTS(SELECT 1 FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id WHERE b.quote_snapshot<>q.snapshot)",Boolean.class));
        result.put("distinctQuotes",sql.queryForObject("SELECT count(DISTINCT quote_id) FROM taxido.booking",Long.class));return result;
    }
}
