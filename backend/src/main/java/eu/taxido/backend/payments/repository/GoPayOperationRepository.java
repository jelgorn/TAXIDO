package eu.taxido.backend.payments.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Provider-specific extension of PaymentIntent; no Booking or foreign-domain SQL. */
@Repository
public class GoPayOperationRepository {
    public static final int STATUS_ATTEMPTS=6;
    /** With the half-hour cap this outlasts the four-day authorization; V75 enforces the same bound. */
    public static final int UNSENT_ATTEMPTS=200;
    private static final int STATUS_DEADLINE_SECONDS=180;
    private final JdbcTemplate jdbc;
    public GoPayOperationRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Provider(UUID intent,String environment,long merchant,String paymentId,UUID order,long cents,String state,String disposition,
            Instant authorized,Instant captured,Instant voided,long refunded,int revision) {
        @Override public String toString() {return "GoPayProvider[redacted]";}
    }
    public record Operation(UUID id,UUID intent,String kind,long cents,String state,UUID actor,byte[] key,UUID lease,int revision,String approval,
            int attempts,int recoveryAttempts,String sendCertainty,String reviewReason) {
        @Override public String toString() {return "GoPayOperation[redacted]";}
    }
    public Optional<Operation> request(UUID actor,byte[] key) {
        return jdbc.query("SELECT id FROM taxido.gopay_operation WHERE requested_by=? AND key_hash=?",(r,n)->r.getObject(1,UUID.class),actor,key).stream().findFirst().flatMap(id->operation(id,false));
    }
    public record Candidate(UUID operation,UUID intent,UUID owner) { }
    public Optional<Candidate> reviewTarget(UUID operation) {
        return jdbc.query("""
                SELECT o.intent_id,p.owner_account_id FROM taxido.gopay_operation o
                JOIN taxido.gopay_payment p ON p.intent_id=o.intent_id WHERE o.id=?
                """,(r,n)->new Candidate(operation,r.getObject(1,UUID.class),r.getObject(2,UUID.class)),operation).stream().findFirst();
    }
    public Optional<Candidate> notificationTarget(String environment,long merchant,long payment) {
        return jdbc.query("SELECT g.intent_id,i.owner_account_id FROM taxido.gopay_payment g JOIN taxido.payment_intent i ON i.id=g.intent_id WHERE g.environment=? AND g.merchant_goid=? AND g.provider_payment_id=?",(r,n)->new Candidate(null,r.getObject(1,UUID.class),r.getObject(2,UUID.class)),environment,merchant,payment).stream().findFirst();
    }
    public boolean notification(String environment,long merchant,long payment) {
        return jdbc.queryForObject("INSERT INTO taxido.gopay_notification(environment,merchant_goid,provider_payment_id,minute_bucket) VALUES (?,?,?,date_trunc('minute',clock_timestamp())) ON CONFLICT(environment,merchant_goid,provider_payment_id,minute_bucket) DO UPDATE SET received_count=least(taxido.gopay_notification.received_count+1,100) RETURNING received_count",Integer.class,environment,merchant,payment)==1;
    }
    public record Backlog(String operation,String state,long count,Instant oldest) { }
    public List<Backlog> backlog() {return jdbc.query("SELECT kind,state,count(*) total,min(created_at) oldest FROM taxido.gopay_operation GROUP BY kind,state ORDER BY kind,state",(r,n)->new Backlog(r.getString(1),r.getString(2),r.getLong(3),r.getTimestamp(4).toInstant()));}
    public long expiringHolds() {return jdbc.queryForObject("SELECT count(*) FROM taxido.gopay_payment p JOIN taxido.payment_intent i ON i.id=p.intent_id WHERE p.authorized_at IS NOT NULL AND p.captured_at IS NULL AND p.voided_at IS NULL AND i.created_at+interval '4 days'<=clock_timestamp()+interval '6 hours'",Long.class);}
    public long stuckAuthorizations() {return jdbc.queryForObject("SELECT count(*) FROM taxido.payment_intent WHERE mode='GOPAY' AND status='AUTHORIZED' AND authorized_at<clock_timestamp()-interval '1 minute'",Long.class);}
    public record ReviewOperation(UUID operationId,String kind,String state,String sendCertainty,String reviewReason) { }
    public record Evidence(UUID intentId,String environment,String providerState,String disposition,long amountCents,
            Instant authorizedAt,Instant capturedAt,Instant voidedAt,long refundedCents,long notifications,long observations,List<ReviewOperation> reviewOperations) { }
    public Optional<Evidence> evidence(UUID intent) {
        var review=jdbc.query("SELECT id,kind,state,send_certainty,review_reason FROM taxido.gopay_operation WHERE intent_id=? AND state IN ('UNKNOWN','REVIEW') ORDER BY kind",
                (r,n)->new ReviewOperation(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4),r.getString(5)),intent);
        return jdbc.query("SELECT p.*,(SELECT count(*) FROM taxido.gopay_notification n WHERE n.environment=p.environment AND n.merchant_goid=p.merchant_goid AND n.provider_payment_id=p.provider_payment_id) notifications,(SELECT count(*) FROM taxido.gopay_observation o WHERE o.intent_id=p.intent_id) observations FROM taxido.gopay_payment p WHERE intent_id=?",
            (r,n)->new Evidence(intent,r.getString("environment"),r.getString("provider_state"),r.getString("disposition"),r.getLong("amount_cents"),time(r,"authorized_at"),time(r,"captured_at"),time(r,"voided_at"),r.getLong("refunded_cents"),r.getLong("notifications"),r.getLong("observations"),review),intent).stream().findFirst();
    }
    private static Instant time(java.sql.ResultSet r,String name) throws java.sql.SQLException {var t=r.getTimestamp(name);return t==null?null:t.toInstant();}
    public Provider provider(UUID intent,boolean lock) {
        return jdbc.queryForObject("SELECT * FROM taxido.gopay_payment WHERE intent_id=?"+(lock?" FOR UPDATE":""),(r,n)->new Provider(intent,r.getString("environment"),r.getLong("merchant_goid"),r.getString("provider_payment_id"),r.getObject("order_reference",UUID.class),r.getLong("amount_cents"),r.getString("provider_state"),r.getString("disposition"),time(r,"authorized_at"),time(r,"captured_at"),time(r,"voided_at"),r.getLong("refunded_cents"),r.getInt("revision")),intent);
    }
    public void insert(PaymentIntentRepository.Intent i,String environment,long merchant) {
        jdbc.update("INSERT INTO taxido.gopay_payment(intent_id,environment,merchant_goid,order_reference,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,quote_expires_at) VALUES (?,?,?,?,?,?,?,?,?,?)",i.id(),environment,merchant,i.id(),i.owner(),i.quote(),i.tariff(),i.amount().movePointRight(2).longValueExact(),i.currency(),Timestamp.from(i.expires()));
    }
    public void enqueue(UUID intent,String kind,long cents,UUID actor,byte[] key,String approval) {
        jdbc.update("INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,requested_by,key_hash,approval_reference) VALUES (?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",UUID.randomUUID(),intent,kind,cents,actor,key,approval);
    }
    public boolean stagingOperationApproved(UUID intent,String kind,long cents) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM taxido.sandbox_quote_approval a
                   JOIN taxido.sandbox_financial_reservation r ON r.intent_id=a.intent_id AND r.budget_id=a.budget_id
                       AND r.owner_account_id=a.owner_account_id AND r.amount_cents=a.amount_cents
                   WHERE a.intent_id=? AND a.amount_cents=? AND (? IN ('CREATE','VOID') OR ?='CAPTURE' AND a.allow_capture))
                """,Boolean.class,intent,cents,kind,kind));
    }
    public void status(UUID intent,long delaySeconds) {
        scheduleStatus(intent,delaySeconds,false);
    }
    public void lateStatus(UUID intent) {
        scheduleStatus(intent,0,true);
    }
    private void scheduleStatus(UUID intent,long delaySeconds,boolean late) {
        jdbc.update("""
                INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash,next_attempt_at,recovery_deadline)
                VALUES (?,?,'STATUS',0,?,clock_timestamp()+?*interval '1 second',clock_timestamp()+?*interval '1 second') ON CONFLICT DO NOTHING
                """,UUID.randomUUID(),intent,new byte[32],delaySeconds,STATUS_DEADLINE_SECONDS);
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='READY',next_attempt_at=clock_timestamp()+?*interval '1 second',
                  recovery_deadline=coalesce(recovery_deadline,clock_timestamp()+?*interval '1 second'),revision=revision+1
                WHERE intent_id=? AND kind='STATUS' AND (state IN ('UNKNOWN','FINISHED','FAILED') OR ? AND state='REVIEW')
                """,delaySeconds,STATUS_DEADLINE_SECONDS,intent,late);
    }
    public boolean activeStatus(UUID intent) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM taxido.gopay_operation WHERE intent_id=? AND kind='STATUS' AND state IN ('READY','IN_FLIGHT'))
                """,Boolean.class,intent));
    }
    public boolean statusDeadlineReached(Operation op) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT recovery_deadline<=clock_timestamp()+interval '24 seconds' FROM taxido.gopay_operation WHERE id=?
                """,Boolean.class,op.id()));
    }
    public List<Candidate> candidates(int limit) {
        return jdbc.query("SELECT o.id,o.intent_id,p.owner_account_id FROM taxido.gopay_operation o JOIN taxido.gopay_payment p ON p.intent_id=o.intent_id WHERE o.state='READY' AND o.next_attempt_at<=clock_timestamp() ORDER BY o.next_attempt_at,o.id LIMIT ?",(r,n)->new Candidate(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),limit);
    }
    /**
     * Exhausted status work whose result is still open: the read interval grows with the age of the payment, up to an hour.
     * A captured payment is read once a day, so a refund made outside TAXIDO is found even when its notification is lost.
     */
    public List<Candidate> lateStatuses(String environment,long merchant,int limit) {
        return jdbc.query("""
                SELECT o.id,o.intent_id,p.owner_account_id FROM taxido.gopay_operation o
                JOIN taxido.gopay_payment p ON p.intent_id=o.intent_id JOIN taxido.payment_intent i ON i.id=o.intent_id
                WHERE o.kind='STATUS' AND o.state IN ('REVIEW','FINISHED') AND p.provider_payment_id IS NOT NULL
                  AND p.environment=? AND p.merchant_goid=? AND i.created_at>clock_timestamp()-interval '14 days'
                  AND (o.state='REVIEW' AND o.next_attempt_at<=clock_timestamp()-least(interval '1 hour',
                        greatest(interval '15 seconds',(clock_timestamp()-i.created_at)/10))
                    OR o.state='FINISHED' AND p.captured_at IS NOT NULL AND p.refunded_cents=0
                        AND o.next_attempt_at<=clock_timestamp()-interval '1 day'
                    OR o.state='FINISHED' AND i.booking_id IS NOT NULL AND p.authorized_at IS NOT NULL
                        AND p.captured_at IS NULL AND p.voided_at IS NULL
                        AND NOT EXISTS(SELECT 1 FROM taxido.lost_reservation l WHERE l.intent_id=p.intent_id)
                        AND o.next_attempt_at<=clock_timestamp()-interval '5 minutes')
                ORDER BY o.next_attempt_at,o.id LIMIT ?
                """,(r,n)->new Candidate(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),environment,merchant,limit);
    }
    /** The lost CREATE response held the only copy of the hosted URL, so nobody can pay these payments any more. */
    public List<Candidate> undeliveredCheckouts(Instant now,int limit) {
        return jdbc.query("""
                SELECT o.id,o.intent_id,p.owner_account_id FROM taxido.gopay_operation o
                JOIN taxido.gopay_payment p ON p.intent_id=o.intent_id JOIN taxido.payment_intent i ON i.id=o.intent_id
                WHERE o.kind='CREATE' AND o.state='REVIEW' AND o.review_reason='MISSING_PROVIDER_ID'
                  AND p.provider_payment_id IS NULL AND i.status='UNKNOWN' AND i.expires_at<=?
                ORDER BY i.expires_at,o.id LIMIT ?
                """,(r,n)->new Candidate(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),Timestamp.from(now),limit);
    }
    public Optional<Operation> operation(UUID id,boolean lock) {
        return jdbc.query("SELECT * FROM taxido.gopay_operation WHERE id=?"+(lock?" FOR UPDATE SKIP LOCKED":""),(r,n)->new Operation(r.getObject("id",UUID.class),r.getObject("intent_id",UUID.class),r.getString("kind"),r.getLong("amount_cents"),r.getString("state"),r.getObject("requested_by",UUID.class),r.getBytes("key_hash"),r.getObject("lease_token",UUID.class),r.getInt("revision"),r.getString("approval_reference"),r.getInt("attempts"),r.getInt("recovery_attempts"),r.getString("send_certainty"),r.getString("review_reason")),id).stream().findFirst();
    }
    public Operation claim(Operation op) {
        UUID lease=UUID.randomUUID();
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='IN_FLIGHT',lease_token=?,lease_until=clock_timestamp()+interval '90 seconds',
                  attempts=attempts+1,revision=revision+1,
                  send_certainty=CASE WHEN kind<>'STATUS' THEN 'POSSIBLY_SENT' END,
                  recovery_attempts=recovery_attempts+CASE WHEN kind='STATUS' AND review_reason IS NULL THEN 1 ELSE 0 END,
                  recovery_deadline=CASE WHEN kind='STATUS' THEN coalesce(recovery_deadline,clock_timestamp()+?*interval '1 second') END
                WHERE id=? AND state='READY'
                """,lease,STATUS_DEADLINE_SECONDS,op.id());
        return operation(op.id(),false).orElseThrow();
    }
    public boolean ownsLease(Operation op) {
        return !jdbc.queryForList("""
                SELECT id FROM taxido.gopay_operation
                WHERE id=? AND state='IN_FLIGHT' AND lease_token=? AND lease_until>clock_timestamp()
                FOR UPDATE
                """,UUID.class,op.id(),op.lease()).isEmpty();
    }
    public void finish(Operation op,String state) {
        jdbc.update("UPDATE taxido.gopay_operation SET state=?,lease_token=NULL,lease_until=NULL,revision=revision+1 WHERE id=? AND lease_token=? AND state='IN_FLIGHT'",state,op.id(),op.lease());
    }
    public void failNotSent(Operation op,String reason) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='FAILED',send_certainty='NOT_SENT',review_reason=?,
                  lease_token=NULL,lease_until=NULL,revision=revision+1
                WHERE id=? AND lease_token=? AND state='IN_FLIGHT'
                """,reason,op.id(),op.lease());
    }
    public void retryNotSent(Operation op) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='READY',send_certainty='NOT_SENT',lease_token=NULL,lease_until=NULL,
                  next_attempt_at=clock_timestamp()+?*interval '1 second',revision=revision+1
                WHERE id=? AND lease_token=? AND state='IN_FLIGHT'
                """,op.kind().equals("CREATE")?op.attempts()*3L:Math.min(1800,3L<<Math.min(10,op.attempts()-1)),op.id(),op.lease());
    }
    public void retryStatus(Operation op,long delaySeconds) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='READY',lease_token=NULL,lease_until=NULL,
                  next_attempt_at=least(recovery_deadline,clock_timestamp()+?*interval '1 second'),revision=revision+1
                WHERE id=? AND lease_token=? AND state='IN_FLIGHT'
                """,delaySeconds,op.id(),op.lease());
    }
    public void finishStatus(Operation op,boolean bindingPending) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='FINISHED',lease_token=NULL,lease_until=NULL,review_reason=NULL,
                  recovery_attempts=CASE WHEN ? THEN recovery_attempts ELSE 0 END,
                  recovery_deadline=CASE WHEN ? THEN recovery_deadline END,revision=revision+1
                WHERE id=? AND lease_token=? AND state='IN_FLIGHT'
                """,bindingPending,bindingPending,op.id(),op.lease());
    }
    public void bindingComplete(UUID intent) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET recovery_attempts=0,recovery_deadline=NULL,revision=revision+1
                WHERE intent_id=? AND kind='STATUS' AND state='FINISHED' AND recovery_deadline IS NOT NULL
                """,intent);
    }
    public void review(Operation op,String reason,boolean notSent) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='REVIEW',lease_token=NULL,lease_until=NULL,review_reason=?,
                  send_certainty=CASE WHEN ? THEN 'NOT_SENT' ELSE send_certainty END,revision=revision+1
                WHERE id=? AND (state IN ('READY','UNKNOWN') OR state='IN_FLIGHT' AND lease_token=?)
                """,reason,notSent,op.id(),op.lease());
    }
    public void reviewUncertainMutations(UUID intent,String reason) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state='REVIEW',review_reason=?,revision=revision+1
                WHERE intent_id=? AND kind<>'STATUS' AND state='UNKNOWN'
                """,reason,intent);
    }
    public UUID observe(Operation op,Provider p,GoPayPaymentGateway.Payment payment,Instant at) {
        UUID observation=UUID.randomUUID();
        jdbc.update("INSERT INTO taxido.gopay_observation(id,intent_id,operation_id,lease_token,environment,merchant_goid,provider_payment_id,order_reference,amount_cents,currency,provider_state,observed_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",observation,p.intent(),op.id(),op.lease(),p.environment(),p.merchant(),Long.parseLong(payment.id()),payment.order(),payment.amountCents(),payment.currency(),payment.state().name(),Timestamp.from(at));return observation;
    }
    /** GoPay ended the hold on its own. Recorded once, from the observation that proved it. */
    public void lose(UUID intent,UUID observation,String bookingStatus,Instant at) {
        jdbc.update("INSERT INTO taxido.lost_reservation(intent_id,observation_id,booking_status,detected_at) VALUES (?,?,?,?) ON CONFLICT(intent_id) DO NOTHING",
                intent,observation,bookingStatus,Timestamp.from(at));
    }
    public Optional<UUID> lostObservation(UUID intent) {
        return jdbc.queryForList("SELECT observation_id FROM taxido.lost_reservation WHERE intent_id=?",UUID.class,intent).stream().findFirst();
    }
    /** Only for a ride that will never be charged: a lost hold then reads as released. */
    public UUID owner(UUID intent) {return jdbc.queryForObject("SELECT owner_account_id FROM taxido.gopay_payment WHERE intent_id=?",UUID.class,intent);}
    public void releaseLost(UUID intent,Instant at) {
        jdbc.update("UPDATE taxido.gopay_payment SET voided_at=?,disposition='OPEN',revision=revision+1 WHERE intent_id=? AND voided_at IS NULL",Timestamp.from(at),intent);
    }
    /** Lost holds whose booking still has to be ended: a started or completed ride has its receipt moved to reconciliation. */
    public List<UUID> unfundedBookings(int limit) {
        return jdbc.queryForList("SELECT p.booking_id FROM taxido.lost_reservation l JOIN taxido.payment_record p ON p.intent_id=l.intent_id WHERE p.status='AUTHORIZED' ORDER BY l.detected_at,p.booking_id LIMIT ?",UUID.class,limit);
    }
    public void verified(Provider p,GoPayPaymentGateway.Payment payment,UUID observation,Instant at,Instant authorized,Instant captured,Instant voided,long refunded,String disposition) {
        jdbc.update("UPDATE taxido.gopay_payment SET provider_payment_id=?,provider_state=?,checkout_url=?,last_observation_id=?,last_verified_at=?,authorized_at=?,captured_at=?,voided_at=?,refunded_cents=?,disposition=?,revision=revision+1 WHERE intent_id=?",Long.parseLong(payment.id()),payment.state().name(),authorized!=null?null:payment.checkoutUrl()==null?null:payment.checkoutUrl().toString(),observation,Timestamp.from(at),stamp(authorized),stamp(captured),stamp(voided),refunded,disposition,p.intent());
    }
    private static Timestamp stamp(Instant at) {return at==null?null:Timestamp.from(at);}
    public void disposition(UUID intent,String disposition) {
        jdbc.update("UPDATE taxido.gopay_payment SET disposition=?,revision=revision+1 WHERE intent_id=? AND disposition<>?",disposition,intent,disposition);
    }
    public List<Candidate> expiredLeases(int limit) {
        return jdbc.query("SELECT o.id,o.intent_id,p.owner_account_id FROM taxido.gopay_operation o JOIN taxido.gopay_payment p ON p.intent_id=o.intent_id WHERE o.state='IN_FLIGHT' AND o.lease_until<=clock_timestamp() ORDER BY o.lease_until,o.id LIMIT ?",(r,n)->new Candidate(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),limit);
    }
    public boolean expireLease(UUID operation) {
        return jdbc.update("""
                UPDATE taxido.gopay_operation SET state='UNKNOWN',lease_token=NULL,lease_until=NULL,
                  send_certainty=CASE WHEN kind<>'STATUS' THEN 'POSSIBLY_SENT' END,revision=revision+1
                WHERE id=? AND state='IN_FLIGHT' AND lease_until<=clock_timestamp()
                """,operation)>0;
    }
    public boolean unresolved(UUID intent,String kind) {
        return unresolvedOperation(intent,kind).isPresent();
    }
    public Optional<UUID> unresolvedOperation(UUID intent,String kind) {
        return jdbc.queryForList("""
                SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind=?
                  AND (state IN ('IN_FLIGHT','UNKNOWN') OR state='REVIEW' AND review_reason IS NOT NULL
                       AND send_certainty IS DISTINCT FROM 'NOT_SENT')
                """,UUID.class,intent,kind).stream().findFirst();
    }
    public boolean capturePending(UUID intent) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM taxido.gopay_operation
                    WHERE intent_id=? AND kind='CAPTURE' AND state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW'))
                """,Boolean.class,intent));
    }
    public String historyReconciliation(UUID intent) {
        return jdbc.queryForObject("""
                SELECT CASE
                  WHEN p.disposition='REVIEW' OR EXISTS (SELECT 1 FROM taxido.gopay_operation o
                    WHERE o.intent_id=p.intent_id AND o.kind IN ('CAPTURE','VOID','REFUND') AND o.state='REVIEW') THEN 'REVIEW'
                  WHEN EXISTS (SELECT 1 FROM taxido.gopay_operation o
                    WHERE o.intent_id=p.intent_id AND o.kind IN ('CAPTURE','VOID','REFUND') AND o.state='UNKNOWN') THEN 'UNKNOWN'
                END FROM taxido.gopay_payment p WHERE p.intent_id=?
                """,String.class,intent);
    }
    public void resolved(UUID intent,String kind,String state) {
        jdbc.update("""
                UPDATE taxido.gopay_operation SET state=?,revision=revision+1 WHERE intent_id=? AND kind=?
                  AND (state='UNKNOWN' OR state='REVIEW' AND review_reason IS NOT NULL AND send_certainty IS DISTINCT FROM 'NOT_SENT')
                """,state,intent,kind);
    }
    public record ReviewRequest(UUID id,UUID operation,UUID intent,String reason,String evidenceReference,long paymentId,String outcome,UUID observation) {
        @Override public String toString() {return "GoPayReviewRequest[redacted]";}
    }
    public Optional<ReviewRequest> reviewRequest(UUID actor,byte[] key) {
        return reviewRequest("actor_account_id=? AND key_hash=?",actor,key);
    }
    public Optional<ReviewRequest> queuedReview(UUID intent) {
        return reviewRequest("intent_id=? AND outcome='QUEUED'",intent);
    }
    public boolean reviewRateLimited(UUID intent,UUID actor) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM taxido.gopay_review_request
                        WHERE intent_id=? AND requested_at>statement_timestamp()-interval '1 minute')>=2
                    OR (SELECT count(*) FROM taxido.gopay_review_request
                        WHERE actor_account_id=? AND requested_at>statement_timestamp()-interval '1 minute')>=12
                """,Boolean.class,intent,actor));
    }
    private Optional<ReviewRequest> reviewRequest(String criteria,Object... parameters) {
        return jdbc.query("SELECT * FROM taxido.gopay_review_request WHERE "+criteria,(r,n)->new ReviewRequest(
                r.getObject("id",UUID.class),r.getObject("operation_id",UUID.class),r.getObject("intent_id",UUID.class),
                r.getString("reason"),r.getString("evidence_reference"),r.getLong("candidate_payment_id"),r.getString("outcome"),
                r.getObject("observation_id",UUID.class)),parameters).stream().findFirst();
    }
    public void requestReview(Operation op,UUID actor,byte[] key,String reason,String evidence,long paymentId) {
        jdbc.update("""
                INSERT INTO taxido.gopay_review_request(id,intent_id,operation_id,actor_account_id,key_hash,reason,evidence_reference,candidate_payment_id)
                VALUES (?,?,?,?,?,?,?,?)
                """,UUID.randomUUID(),op.intent(),op.id(),actor,key,reason,evidence,paymentId);
    }
    public void finishReview(ReviewRequest request,UUID observation) {
        if(request==null)return;
        jdbc.update("""
                UPDATE taxido.gopay_review_request SET outcome=?,observation_id=?,completed_at=clock_timestamp()
                WHERE id=? AND outcome='QUEUED'
                """,observation==null?"UNVERIFIED":"VERIFIED",observation,request.id());
    }
}
