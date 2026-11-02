package eu.taxido.backend;
import java.util.*;
import java.net.URI;
import java.net.http.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
/** Real driver PUT in disposable I26 gate, never a direct GPS/booking SQL mutation. */
final class TrackingBrowserFixture {
    static void control(String action,ConfigurableApplicationContext app,JdbcTemplate sql,Map<String,UUID> accounts) throws Exception {
        String[] parts=action.split("/");UUID booking=UUID.fromString(parts[2]);
        if(!"yes".equals(System.getenv("TAXIDO_NEXT_BOOKING_LIFECYCLE")) || !accounts.get("one").equals(sql.queryForObject("SELECT owner_account_id FROM taxido.booking WHERE id=?",UUID.class,booking)))throw new IllegalStateException("Isolated owner required");
        var tokens=app.getBean(TokenSecrets.class);String token=tokens.generate();
        sql.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '1 hour')",UUID.randomUUID(),accounts.get("driver"),tokens.hash(token));
        var now=sql.queryForObject("SELECT clock_timestamp()",java.sql.Timestamp.class).toInstant();
        String body=app.getBean(tools.jackson.databind.ObjectMapper.class).writeValueAsString(Map.of("latitude",0.0,"longitude",parts.length>3?0.001:0.0,"accuracyMeters",5.0,"observedAt",now));
        try(var http=HttpClient.newHttpClient()){
            var reply=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:18160/api/v1/drivers/me/bookings/"+booking+"/location")).header("Authorization","Bearer "+token).header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.discarding());
            if(reply.statusCode()!=200)throw new IllegalStateException("Isolated driver PUT rejected: "+reply.statusCode());
        }
    }
}
