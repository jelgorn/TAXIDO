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
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.response-window=PT30S")) {
            UUID id=f.booking(),original;
            try(var peer=new Ad03Peer(f.env)) {
                peer.invoke(Map.of("operation","CRASH_AFTER_COMMIT","bookingId",id));assertThat(peer.process.isAlive()).isFalse();
                assertThat(f.offers(id)).isEqualTo(1);original=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(original).isNotNull();
            }
            try(var restarted=new Ad03Peer(f.env)) {
                restarted.invoke(Map.of("operation","PROCESS","bookingId",id));assertThat(f.offers(id)).isEqualTo(1);
                assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isEqualTo(original);
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND previous_state IS NULL",Integer.class,original)).isEqualTo(1);
            }
        }
    }
    @Test void suspendedOldJvmCannotCommitAfterLeaseTakenByNewJvm() throws Exception {
        Path gate=Path.of("target/ad03-fence-"+UUID.randomUUID());
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.lease-duration=PT2S");var old=new Ad03Peer(f.env,gate)) {
            UUID id=f.booking();
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var pending=pool.submit(()->old.invoke(Map.of("operation","PROCESS","bookingId",id)));
                AutomaticOrchestrationIntegrationTest.until(()->Files.exists(Path.of(gate+".entered")));Thread.sleep(2100);
                try(var next=new Ad03Peer(f.env)) {
                    f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
                    next.invoke(Map.of("operation","PROCESS","bookingId",id));assertThat(f.offers(id)).isEqualTo(1);
                    Files.writeString(Path.of(gate+".release"),"release");pending.get(10,TimeUnit.SECONDS);
                    assertThat(f.offers(id)).isEqualTo(1);assertThat(f.env.sql.queryForObject("SELECT generation FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,id)).isGreaterThanOrEqualTo(2);
                }
            }
        } finally {Files.deleteIfExists(Path.of(gate+".entered"));Files.deleteIfExists(Path.of(gate+".release"));}
    }
}
