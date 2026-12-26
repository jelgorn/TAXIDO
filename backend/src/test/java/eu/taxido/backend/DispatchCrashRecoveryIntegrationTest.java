package eu.taxido.backend;

import java.nio.file.Files;
import java.util.*;
import eu.taxido.backend.dispatch.application.AutomaticOfferFixture;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP commits, independent SQL visibility, owned JVM termination and a fresh JVM on the same disposable DB. */
class DispatchCrashRecoveryIntegrationTest {
    @Test void hardCrashAfterCommittedAcceptPreservesReceiptAndSessionRecovery() throws Exception {
        verifyCrash(false);
    }
    @Test void hardCrashAfterCommittedCompletePreservesReleaseAndDurableCapture() throws Exception {
        verifyCrash(true);
    }
    private void verifyCrash(boolean complete) throws Exception {
        try(var f=new Ad03TestEnvironment(false,"earn01",TaxidoApplication.class,
                "--taxido.identity.web.development-http=false","--taxido.payments.demo.enabled=false",
                "--taxido.earnings.demo.enabled=false","--taxido.earnings.demo.policy-version=SYNTHETIC_CRASH_V1",
                "--taxido.earnings.demo.commission-rate=0.12345678",
                "--taxido.dispatch.offers.worker-enabled=false","--taxido.bookings.search.worker-enabled=false")) {
            UUID booking=f.booking();String offerPath,actionPath;
            String beforeCrash,receipt;
            String price=f.env.sql.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,booking);
            long originalPid;
            FullRideTestEnvironment.Client originalDriver;
            try(var original=new Ad03Peer(f.env)) {
                originalPid=original.process.pid();originalDriver=client(f.env,f.a.client(),original);
                // Create after peer readiness so the real 15-second response window covers HTTP ACCEPT.
                var offer=AutomaticOfferFixture.offer(f.env.app,booking,f.a.id());
                offerPath="/drivers/me/offers/"+offer.offerId()+"/accept";
                originalDriver.call("POST",offerPath,null,200);
                actionPath=complete?"/drivers/me/bookings/"+booking+"/complete":offerPath;
                if(complete) {
                    RideDriveFixture.toPickup(f.env.sql,booking);
                    originalDriver.call("POST","/drivers/me/bookings/"+booking+"/arrive",ArrivalFixture.MANUAL,200);
                    originalDriver.call("POST","/drivers/me/bookings/"+booking+"/start",null,200);
                    RideDriveFixture.toDestination(f.env.sql,booking);
                }
                receipt=originalDriver.call("POST",actionPath,null,200).toString();
                // Owner JdbcTemplate is outside the child JVM/transaction: visible receipts prove commit before kill.
                assertState(f,booking,complete);
                assertThat(f.env.sql.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo(price);
                beforeCrash=snapshot(f,booking);
                original.crash();assertThat(original.process.isAlive()).isFalse();
                assertThat(snapshot(f,booking)).isEqualTo(beforeCrash);
            }
            try(var restarted=new Ad03Peer(f.env)) {
                assertThat(restarted.process.pid()).isNotEqualTo(originalPid);
                var driver=client(f.env,originalDriver,restarted);
                var customer=client(f.env,f.customer,restarted);
                assertThat(customer.call("GET","/bookings/"+booking,null,200).get("status").asString()).isEqualTo(complete?"COMPLETED":"ASSIGNED");
                assertThat(customer.call("GET","/bookings?scope="+(complete?"HISTORY":"ACTIVE"),null,200).get("items").toString()).contains(booking.toString());
                if(complete) {
                    assertThat(customer.call("GET","/bookings?scope=ACTIVE",null,200).get("items").size()).isZero();
                    driver.call("GET","/drivers/me/active-booking",null,404);
                    var history=driver.call("GET","/drivers/me/earnings",null,200).get("items");
                    assertThat(history.size()).isZero();
                    assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation o JOIN taxido.payment_intent i ON i.id=o.intent_id WHERE i.booking_id=? AND o.kind='CAPTURE' AND o.state='READY'",Integer.class,booking)).isEqualTo(1);
                } else assertThat(driver.call("GET","/drivers/me/active-booking",null,200).get("bookingId").asString()).isEqualTo(booking.toString());
                assertThat(driver.call("POST",actionPath,null,200).toString()).isEqualTo(receipt);
                restarted.invoke(Map.of("operation","PROCESS","bookingId",booking));
                assertState(f,booking,complete);
                assertThat(snapshot(f,booking)).isEqualTo(beforeCrash);
                assertThat(f.env.sql.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo(price);
                System.out.printf("CRASH_RECOVERY phase=%s old_pid=%d new_pid=%d committed_before_kill=true receipts_unchanged=true%n",complete?"COMPLETE":"ACCEPT",originalPid,restarted.process.pid());
            }
        }
    }
    private FullRideTestEnvironment.Client client(FullRideTestEnvironment env,FullRideTestEnvironment.Client session,Ad03Peer peer) throws Exception {
        var client=env.new Client("http://127.0.0.1:"+Files.readString(peer.ready).strip());
        client.cookies.putAll(session.cookies);return client;
    }
    private void assertState(Ad03TestEnvironment f,UUID booking,boolean complete) {
        assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo(complete?"COMPLETED":"ASSIGNED");
        assertThat(f.env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,booking)).isNull();
        assertThat(f.offers(booking)).isEqualTo(1);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=? AND status='ACCEPTED'",Integer.class,booking)).isEqualTo(1);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.new_state='ACCEPTED'",Integer.class,booking)).isEqualTo(1);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ASSIGN'",Integer.class,booking)).isEqualTo(1);
        var reservation=f.env.sql.queryForMap("SELECT status,release_reason FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",booking);
        assertThat(reservation).containsEntry("status",complete?"RELEASED":"ACTIVE").containsEntry("release_reason",complete?"RIDE_COMPLETED":null);
        for(String table:List.of("dispatch_capacity_release_audit"))
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE booking_id=?",Integer.class,booking)).isEqualTo(complete?1:0);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='COMPLETE'",Integer.class,booking)).isEqualTo(complete?1:0);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.earning_event v JOIN taxido.driver_earning e ON e.id=v.earning_id WHERE e.booking_id=?",Integer.class,booking)).isZero();
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.driver_earning WHERE booking_id=?",Integer.class,booking)).isZero();
        assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("AUTHORIZED");
    }
    private String snapshot(Ad03TestEnvironment f,UUID booking) {
        return f.env.sql.queryForObject("""
                SELECT jsonb_build_object(
                  'booking',to_jsonb(b),
                  'offers',(SELECT jsonb_agg(to_jsonb(o) ORDER BY o.id) FROM taxido.dispatch_offer o WHERE o.booking_id=b.id),
                  'reservations',(SELECT jsonb_agg(to_jsonb(r) ORDER BY r.id) FROM taxido.dispatch_capacity_reservation r WHERE r.booking_id=b.id),
                  'booking_audits',(SELECT jsonb_agg(to_jsonb(a) ORDER BY a.id) FROM taxido.booking_transition_audit a WHERE a.booking_id=b.id),
                  'offer_audits',(SELECT jsonb_agg(to_jsonb(a) ORDER BY a.id) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=b.id),
                  'release_audits',(SELECT jsonb_agg(to_jsonb(a) ORDER BY a.id) FROM taxido.dispatch_capacity_release_audit a WHERE a.booking_id=b.id),
                  'earnings',(SELECT jsonb_agg(to_jsonb(e) ORDER BY e.id) FROM taxido.driver_earning e WHERE e.booking_id=b.id),
                  'earning_events',(SELECT jsonb_agg(to_jsonb(v) ORDER BY v.id) FROM taxido.earning_event v JOIN taxido.driver_earning e ON e.id=v.earning_id WHERE e.booking_id=b.id)
                )::text FROM taxido.booking b WHERE b.id=?
                """,String.class,booking);
    }
}
