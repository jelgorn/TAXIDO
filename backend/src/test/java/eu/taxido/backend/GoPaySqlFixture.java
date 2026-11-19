package eu.taxido.backend;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.payments.application.AuthorizedIntentAccess;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import eu.taxido.backend.payments.repository.PaymentRepository;
import eu.taxido.backend.bookings.repository.BookingRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** SQL constraint fixtures only: explicit controlled provider observations, never live-provider evidence. */
final class GoPaySqlFixture {
    private static final AtomicLong IDS=new AtomicLong(6000000000L);
    static boolean current(JdbcTemplate db) {return Boolean.TRUE.equals(db.queryForObject("SELECT to_regclass('taxido.gopay_payment') IS NOT NULL",Boolean.class));}
    static UUID authorize(JdbcTemplate db,UUID quote,Instant at) {
        var q=db.queryForMap("SELECT * FROM taxido.pricing_quote WHERE id=?",quote);
        UUID owner=(UUID)q.get("owner_account_id"),id=UUID.randomUUID();byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);
        var intents=new PaymentIntentRepository(db);var ops=new GoPayOperationRepository(db);
        intents.insert(id,owner,quote,(UUID)q.get("tariff_version_id"),(java.math.BigDecimal)q.get("gross_total"),(String)q.get("currency"),at,((java.sql.Timestamp)q.get("expires_at")).toInstant(),key);
        var i=intents.byId(id).orElseThrow();intents.event(i,"CREATE",null,key,at);ops.insert(i,"SANDBOX",1234567890L);
        ops.enqueue(id,"CREATE",i.amount().movePointRight(2).longValueExact(),owner,key,null);
        var op=ops.request(owner,key).orElseThrow();op=ops.claim(op);intents.change(i,"UNKNOWN",null,null,null,null);intents.event(i,"AUTHORIZE_STARTED",null,key,at);
        var payment=new GoPayPaymentGateway.Payment(Long.toString(IDS.incrementAndGet()),id,i.amount().movePointRight(2).longValueExact(),"EUR",GoPayPaymentGateway.State.CREATED,null);
        var p=ops.provider(id,false);var observation=ops.observe(op,p,payment,at);ops.verified(p,payment,observation,at,null,null,null,0,"OPEN");ops.finish(op,"FINISHED");
        ops.status(id,at);UUID status=db.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind='STATUS'",UUID.class,id);op=ops.claim(ops.operation(status,false).orElseThrow());
        payment=new GoPayPaymentGateway.Payment(payment.id(),id,payment.amountCents(),"EUR",GoPayPaymentGateway.State.AUTHORIZED,null);p=ops.provider(id,false);observation=ops.observe(op,p,payment,at);
        ops.verified(p,payment,observation,at,at,null,null,0,"OPEN");ops.finish(op,"FINISHED");i=intents.byId(id).orElseThrow();intents.change(i,"AUTHORIZED",at,null,null,null);intents.event(i,"RECONCILE_RESULT","SUCCESS",key,at);
        return id;
    }
    static void bind(JdbcTemplate db,UUID intent,UUID booking,Instant at) {
        var intents=new PaymentIntentRepository(db);var i=intents.byId(intent).orElseThrow();
        var snapshot=new BookingRepository(db,new ObjectMapper()).paymentSnapshot(booking,null,false).orElseThrow();
        new PaymentRepository(db).bind(snapshot,new AuthorizedIntentAccess.Authorization(intent,at,i.reference()),at);
        intents.change(i,"BOOKING_CREATED",at,booking,null,null);intents.event(i,"BOOKING_CREATED",null,i.key(),at);
    }
    private GoPaySqlFixture() { }
}
