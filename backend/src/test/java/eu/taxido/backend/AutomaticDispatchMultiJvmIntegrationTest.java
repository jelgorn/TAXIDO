package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.dispatch.application.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AutomaticDispatchMultiJvmIntegrationTest {
    @Test void twoActualJvmSchedulersCreateOneOfferAndDeclineContinuesToOtherDriver() throws Exception {
        try(var f=new Ad03TestEnvironment(true);var peer=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true")) {
            UUID id=f.booking();AutomaticOrchestrationIntegrationTest.until(()->f.offers(id)==1);
            UUID first=f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=?",UUID.class,id);
            UUID driver=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,first);assertThat(driver).isEqualTo(f.a.id());
            Thread.sleep(300);assertThat(f.offers(id)).isEqualTo(1);assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isEqualTo(first);
            f.a.client().call("POST","/drivers/me/offers/"+first+"/decline",null,200);
            AutomaticOrchestrationIntegrationTest.until(()->f.offers(id)==2);
            UUID second=f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);
            f.b.client().call("POST","/drivers/me/offers/"+second+"/accept",null,200);
            AutomaticOrchestrationIntegrationTest.until(()->f.env.sql.queryForObject("SELECT mode FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,id).equals("TERMINAL"));
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id)).isEqualTo(1);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.actor_type='ADMIN'",Integer.class,id)).isZero();
        }
    }
    @Test void persistentRollingBudgetCannotBeBypassedBySecondJvmOrRestart() throws Exception {
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.elements-per-minute=4","--taxido.dispatch.automatic.calls-per-minute=2")) {
            var coordination=f.env.app.getBean(AutomaticDispatchCoordination.class);UUID one=f.booking(),two=f.booking();
            try(var peer=new Ad03Peer(f.env)) {
                var a=coordination.claim(one).orElseThrow();var b=peer.claim(two);assertThat(b).isNotNull();
                assertThat(coordination.reserveEta(a,2,true)).isTrue();
                assertThat(peer.invoke(Map.of("operation","RESERVE","claim",b,"elements",2,"round",true)).get("allowed").asBoolean()).isTrue();
                assertThat(coordination.reserveEta(a,1,true)).isFalse();
                peer.crash(); // Reserved units survive an ungraceful process death before network I/O.
            }
            try(var restarted=new Ad03Peer(f.env)) {
                var claim=coordination.claim(f.booking()).orElseThrow();
                assertThat(restarted.invoke(Map.of("operation","RESERVE","claim",claim,"elements",1,"round",true)).get("allowed").asBoolean()).isFalse();
                assertThat(f.env.sql.queryForObject("SELECT sum(elements) FROM taxido.automatic_dispatch_quota_slot WHERE used_at>clock_timestamp()-interval '60 seconds'",Integer.class)).isEqualTo(4);
                assertThat(f.env.sql.queryForObject("SELECT sum(eta_elements) FROM taxido.automatic_dispatch_state",Integer.class)).isEqualTo(4);
            }
        }
    }
    @Test void hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer() throws Exception {
        // Readiness is fixture setup, not part of the fixed 15-second offer response window.
        try(var f=new Ad03TestEnvironment(false);var peer=new Ad03Peer(f.env);var restarted=new Ad03Peer(f.env)) {
            f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
            UUID id=f.booking();
            trace(f,id,"booking-created",ProcessHandle.current().pid());
            trace(f,id,"recovery-peer-already-ready",restarted.process.pid());
            peer.invoke(Map.of("operation","CRASH_AFTER_COMMIT","bookingId",id));assertThat(peer.process.isAlive()).isFalse();
            trace(f,id,"after-hard-crash",peer.process.pid());
            assertThat(f.offers(id)).isEqualTo(1);UUID original=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(original).isNotNull();
            AutomaticOrchestrationIntegrationTest.until(()->f.env.sql.queryForObject("SELECT next_attempt_at<=clock_timestamp() FROM taxido.automatic_dispatch_state WHERE booking_id=?",Boolean.class,id));
            assertThat(f.env.sql.queryForObject("SELECT expires_at=created_at+interval '15 seconds' AND expires_at>clock_timestamp() FROM taxido.dispatch_offer WHERE id=?",Boolean.class,original)).isTrue();
            restarted.invoke(Map.of("operation","PROCESS","bookingId",id));
            trace(f,id,"after-valid-recovery",restarted.process.pid());
            assertThat(f.offers(id)).isEqualTo(1);
            assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isEqualTo(original);
            assertThat(f.env.sql.queryForObject("SELECT status='OFFERED' AND expires_at>clock_timestamp() FROM taxido.dispatch_offer WHERE id=?",Boolean.class,original)).isTrue();
            assertThat(f.env.sql.queryForObject("SELECT generation FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,id)).isEqualTo(2);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND previous_state IS NULL",Integer.class,original)).isEqualTo(1);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,id)).isZero();
            UUID driver=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,original);
            var client=driver.equals(f.a.id())?f.a.client():f.b.client();
            client.call("POST","/drivers/me/offers/"+original+"/accept",null,200);
            client.call("POST","/drivers/me/offers/"+original+"/accept",null,200);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id)).isEqualTo(1);
        }
    }
    @Test void hardProcessCrashAfterOfferCommitDoesNotRecoverExpiredOffer() throws Exception {
        try(var f=new Ad03TestEnvironment(false);var peer=new Ad03Peer(f.env)) {
            f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
            UUID id=f.booking();
            trace(f,id,"expiry-booking-created",ProcessHandle.current().pid());
            peer.invoke(Map.of("operation","CRASH_AFTER_COMMIT","bookingId",id));assertThat(peer.process.isAlive()).isFalse();
            UUID original=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(original).isNotNull();
            trace(f,id,"expiry-after-hard-crash",peer.process.pid());
            // Keep the cold restart and real expiration worker; wait on the authoritative deadline, not a guessed sleep.
            try(var restarted=new Ad03Peer(f.env)) {
                trace(f,id,"expiry-cold-restart-ready",restarted.process.pid());
                AutomaticOrchestrationIntegrationTest.until(20,()->f.env.sql.queryForObject("SELECT status='EXPIRED' AND clock_timestamp()>=expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,original));
                trace(f,id,"before-expired-recovery",restarted.process.pid());
                assertThat(f.env.sql.queryForObject("SELECT reason_code FROM taxido.dispatch_offer WHERE id=?",String.class,original)).isEqualTo("OFFER_TTL_ELAPSED");
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,id)).isZero();
                f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
                restarted.invoke(Map.of("operation","PROCESS","bookingId",id));
                trace(f,id,"after-expired-recovery",restarted.process.pid());
                assertThat(f.offers(id)).isEqualTo(2);
                UUID next=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(next).isNotNull().isNotEqualTo(original);
                assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,original)).isEqualTo("EXPIRED");
                assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,id)).isEqualTo("SEARCHING");
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",Integer.class,id)).isEqualTo(1);
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND new_state='EXPIRED'",Integer.class,original)).isEqualTo(1);
                UUID driver=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,next);
                (driver.equals(f.a.id())?f.a.client():f.b.client()).call("POST","/drivers/me/offers/"+next+"/accept",null,200);
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id)).isEqualTo(1);
            }
        }
    }
    private static void trace(Ad03TestEnvironment f,UUID id,String phase,long pid) {
        System.out.println("DEMO10 "+phase+" pid="+pid+" "+f.env.sql.queryForMap("SELECT clock_timestamp() AS db_now,b.created_at AS booking_created,b.status AS booking_status,s.active_offer_id,s.claim_owner,s.generation,s.lease_until,s.next_attempt_at,s.last_outcome,s.updated_at AS workflow_updated FROM taxido.booking b LEFT JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id WHERE b.id=?",id));
        System.out.println("DEMO10 "+phase+" offers="+f.env.sql.queryForList("SELECT id,status,created_at,expires_at,closed_at,reason_code,last_checked_at FROM taxido.dispatch_offer WHERE booking_id=? ORDER BY created_at",id)+" reservations="+f.env.sql.queryForList("SELECT status,created_at,released_at FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",id));
    }
    @Test void suspendedOldJvmCannotCommitAfterLeaseTakenByNewJvm() throws Exception {
        Path gate=Path.of("target/ad03-fence-"+UUID.randomUUID());
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.lease-duration=PT2S");var old=new Ad03Peer(f.env,gate)) {
            UUID id=f.booking();
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var pending=pool.submit(()->old.invoke(Map.of("operation","PROCESS","bookingId",id)));
                AutomaticOrchestrationIntegrationTest.until(()->Files.exists(Path.of(gate+".entered")));
                trace(f,id,"old-generation-paused",old.process.pid());Thread.sleep(2100);
                try(var next=new Ad03Peer(f.env)) {
                    f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
                    next.invoke(Map.of("operation","PROCESS","bookingId",id));assertThat(f.offers(id)).isEqualTo(1);
                    trace(f,id,"new-generation-committed",next.process.pid());
                    Files.writeString(Path.of(gate+".release"),"release");pending.get(10,TimeUnit.SECONDS);
                    assertThat(f.offers(id)).isEqualTo(1);assertThat(f.env.sql.queryForObject("SELECT generation FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,id)).isGreaterThanOrEqualTo(2);
                    trace(f,id,"old-generation-fenced",old.process.pid());
                }
            }
        } finally {Files.deleteIfExists(Path.of(gate+".entered"));Files.deleteIfExists(Path.of(gate+".release"));}
    }
}
