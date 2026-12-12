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
        var op=claim(db,ops,id,"CREATE",i.amount().movePointRight(2).longValueExact(),owner,key);
        intents.change(i,"UNKNOWN",null,null,null,null);intents.event(i,"AUTHORIZE_STARTED",null,key,at);
        var payment=new GoPayPaymentGateway.Payment(Long.toString(IDS.incrementAndGet()),id,i.amount().movePointRight(2).longValueExact(),"EUR",GoPayPaymentGateway.State.CREATED,null);
        var p=ops.provider(id,false);var observation=ops.observe(op,p,payment,at);ops.verified(p,payment,observation,at,null,null,null,0,"OPEN");ops.finish(op,"FINISHED");
        op=claim(db,ops,id,"STATUS",0,null,new byte[32]);
        payment=new GoPayPaymentGateway.Payment(payment.id(),id,payment.amountCents(),"EUR",GoPayPaymentGateway.State.AUTHORIZED,null);p=ops.provider(id,false);observation=ops.observe(op,p,payment,at);
        ops.verified(p,payment,observation,at,at,null,null,0,"OPEN");ops.finish(op,"FINISHED");i=intents.byId(id).orElseThrow();intents.change(i,"AUTHORIZED",at,null,null,null);intents.event(i,"RECONCILE_RESULT","SUCCESS",key,at);
        return id;
    }
    // Historical constraint tests seed evidence on their pinned pre-V64 schemas as well.
    private static GoPayOperationRepository.Operation claim(JdbcTemplate db,GoPayOperationRepository ops,UUID intent,
            String kind,long cents,UUID actor,byte[] key) {
        ops.enqueue(intent,kind,cents,actor,key,null);
        UUID lease=UUID.randomUUID();
        UUID op=db.queryForObject("""
                UPDATE taxido.gopay_operation SET state='IN_FLIGHT',lease_token=?,lease_until=clock_timestamp()+interval '90 seconds',
                  attempts=1,revision=1 WHERE intent_id=? AND kind=? RETURNING id
                """,UUID.class,lease,intent,kind);
        return new GoPayOperationRepository.Operation(op,intent,kind,cents,"IN_FLIGHT",actor,key,lease,1,null,1,0,null,null);
    }
    static void bind(JdbcTemplate db,UUID intent,UUID booking,Instant at) {
        var intents=new PaymentIntentRepository(db);var i=intents.byId(intent).orElseThrow();
        var snapshot=new BookingRepository(db,new ObjectMapper()).paymentSnapshot(booking,null,false).orElseThrow();
        new PaymentRepository(db).bind(snapshot,new AuthorizedIntentAccess.Authorization(intent,at,i.reference()),at);
        intents.change(i,"BOOKING_CREATED",at,booking,null,null);intents.event(i,"BOOKING_CREATED",null,i.key(),at);
    }
    private GoPaySqlFixture() { }
}
