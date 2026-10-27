package eu.taxido.backend;

import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository;
import org.junit.jupiter.api.*;
import org.springframework.test.util.AopTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AutomaticOrchestrationIntegrationTest {
    AutomaticDispatchAd02IntegrationTest f;AutomaticDispatchCoordination coordination;AutomaticDispatchOrchestrator orchestration;
    @BeforeAll void start() throws Exception {
        f=new AutomaticDispatchAd02IntegrationTest();f.startWith("--taxido.dispatch.automatic.lease-duration=PT2S","--taxido.dispatch.automatic.response-window=PT2S","--taxido.dispatch.automatic.poll-delay=PT0.1S");
        coordination=f.env.app.getBean(AutomaticDispatchCoordination.class);orchestration=f.env.app.getBean(AutomaticDispatchOrchestrator.class);
    }
    @BeforeEach void restore() throws Exception {f.restore();}
    @AfterAll void stop() {if(f!=null) f.stop();}
    @Test void concurrentClaimsHaveOneOwnerAndGeneration() throws Exception {
        UUID id=f.booking();var go=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var one=pool.submit(()->{go.await();return coordination.claim(id);});var two=pool.submit(()->{go.await();return coordination.claim(id);});go.countDown();
            assertThat(List.of(one.get(5,TimeUnit.SECONDS),two.get(5,TimeUnit.SECONDS)).stream().filter(Optional::isPresent).count()).isEqualTo(1);
        }
        assertThat(f.env.sql.queryForObject("SELECT generation FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,id)).isEqualTo(1);
    }
    @Test void sequentialDeclineThenAcceptStopsWorkflowAndPreservesPairs() throws Exception {
        UUID id=f.booking();orchestration.process(id);var first=offer(id);var driver=driver(first);
        orchestration.process(id);assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(1);
        driver.client().call("POST","/drivers/me/offers/"+first+"/decline",null,200);
        until(()->{orchestration.process(id);return f.count("dispatch_offer",id,"true")==2;});
        UUID second=f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);var next=driver(second);
        assertThat(next.id()).isNotEqualTo(driver.id());assertThat(f.count("dispatch_capacity_reservation",id,"true")).isZero();
        next.client().call("POST","/drivers/me/offers/"+second+"/accept",null,200);
        until(()->{orchestration.process(id);return mode(id).equals("TERMINAL");});
        assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(2);assertThat(f.count("dispatch_capacity_reservation",id,"status='ACTIVE'")).isEqualTo(1);f.complete(next,id);
    }
    @Test void expiredPhysicalOfferIsClosedBeforeNextCreate() throws Exception {
        UUID id=f.booking();orchestration.process(id);UUID first=offer(id);f.clock.now=f.clock.now.plusSeconds(3);
        until(()->{orchestration.process(id);return f.count("dispatch_offer",id,"true")==2;});
        assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,first)).isEqualTo("EXPIRED");
        assertThat(f.count("dispatch_offer",id,"status='OFFERED'")).isEqualTo(1);
    }
    @Test void expiredLeaseRejectsOldProviderDecisionAndNewGenerationCanCommit() throws Exception {
        UUID id=f.booking();var a=coordination.claim(id).orElseThrow();assertThat(f.dispatch.prepareAutomatic(a)).isTrue();
        var pickup=f.bookings.pickupForDispatch(id).orElseThrow();var candidates=f.geo.nearest(pickup,5000,List.of());
        var batch=f.env.app.getBean(DriverPickupEtaProvider.class).estimate(pickup,candidates,f.clock.now.plusSeconds(4),(n,r)->coordination.reserveEta(a,n,r));
        var old=AutomaticOfferTestBridge.decision(batch.results().getFirst(),a);Thread.sleep(2100);
        var b=coordination.claim(id).orElseThrow();assertThat(b.generation()).isGreaterThan(a.generation());
        assertThatThrownBy(()->f.dispatch.createAutomaticOffer(old)).isInstanceOf(DispatchException.class).extracting(e->((DispatchException)e).code()).isEqualTo("CLAIM_FENCED");
        assertThat(f.dispatch.prepareAutomatic(b)).isTrue();assertThat(f.evaluation.evaluate(b).status()).isEqualTo(AutomaticDispatchEvaluation.Status.CREATED);
        assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(1);
    }
    @Test void adminTakeoverFencesPreparedWorkerAndAllowsMultipleManualOffers() throws Exception {
        UUID id=f.booking();var claim=coordination.claim(id).orElseThrow();assertThat(f.dispatch.prepareAutomatic(claim)).isTrue();
        var pickup=f.bookings.pickupForDispatch(id).orElseThrow();var locations=f.geo.nearest(pickup,5000,List.of());
        var batch=f.env.app.getBean(DriverPickupEtaProvider.class).estimate(pickup,locations,f.clock.now.plusSeconds(4),(n,r)->coordination.reserveEta(claim,n,r));
        var receipt=f.admin.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,200);assertThat(receipt.get("changed").asBoolean()).isTrue();
        assertThatThrownBy(()->f.dispatch.createAutomaticOffer(AutomaticOfferTestBridge.decision(batch.results().getFirst(),claim))).isInstanceOf(DispatchException.class);
        assertThat(f.admin.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,200).get("changed").asBoolean()).isFalse();
        for(var driver:List.of(f.near,f.far)) f.admin.call("POST","/admin/dispatch/offers",Map.of("bookingId",id,"driverId",driver.id()),201);
        orchestration.process(id);assertThat(mode(id)).isEqualTo("MANUAL_TAKEOVER");assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(2);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_audit WHERE booking_id=? AND actor_type='ADMIN'",Integer.class,id)).isEqualTo(1);
    }
    @Test void pendingOfferRejectsTakeoverAndNewAdminCreate() throws Exception {
        UUID id=f.booking();orchestration.process(id);
        f.admin.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,409);
        var pending=offer(id);var other=driver(pending).id().equals(f.near.id())?f.far:f.near;
        f.admin.call("POST","/admin/dispatch/offers",Map.of("bookingId",id,"driverId",other.id()),409);
        assertThat(mode(id)).isEqualTo("AUTO");assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(1);
    }
    @Test void exceptionBeforeCommitRollsBackOfferAndCoordinationTogether() throws Exception {
        UUID id=f.booking();var claim=coordination.claim(id).orElseThrow();f.dispatch.prepareAutomatic(claim);
        var target=AopTestUtils.<AutomaticDispatchRepository>getUltimateTargetObject(f.env.app.getBean(AutomaticDispatchRepository.class));
        doAnswer(invocation->{invocation.callRealMethod();throw new IllegalStateException("Synthetic crash before commit");}).when(target).committed(eq(id),any(),any(),anyBoolean());
        try {assertThatThrownBy(()->f.evaluation.evaluate(claim)).isInstanceOf(RuntimeException.class);
            assertThat(f.count("dispatch_offer",id,"true")).isZero();assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isNull();
        } finally {reset(target);}
    }
    @Test void customerCancellationTerminatesWorkflowWithoutCapacity() throws Exception {
        UUID id=f.booking();orchestration.process(id);f.customer.call("POST","/bookings/"+id+"/cancel",null,200);
        until(()->{orchestration.process(id);return mode(id).equals("TERMINAL");});
        assertThat(f.count("dispatch_offer",id,"status='OFFERED'")).isZero();assertThat(f.count("dispatch_capacity_reservation",id,"true")).isZero();
    }
    @Test void leaseExpiringAfterInsertButBeforeCommitRollsBackBothRecords() throws Exception {
        UUID id=f.booking();var claim=coordination.claim(id).orElseThrow();f.dispatch.prepareAutomatic(claim);
        var target=AopTestUtils.<AutomaticDispatchRepository>getUltimateTargetObject(f.env.app.getBean(AutomaticDispatchRepository.class));
        doAnswer(invocation->{invocation.callRealMethod();Thread.sleep(2100);return null;}).when(target).committed(eq(id),any(),any(),anyBoolean());
        try {
            assertThatThrownBy(()->f.evaluation.evaluate(claim)).isInstanceOf(RuntimeException.class);
            assertThat(f.count("dispatch_offer",id,"true")).isZero();
            assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isNull();
        } finally {reset(target);}
    }
    @Test void concurrentAdminTakeoversAreOneAuditedTransition() throws Exception {
        UUID id=f.booking();coordination.claim(id).orElseThrow();
        var other=f.env.client();other.login(f.env.adminEmail);var go=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var one=pool.submit(()->{go.await();return f.admin.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,200).get("changed").asBoolean();});
            var two=pool.submit(()->{go.await();return other.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,200).get("changed").asBoolean();});go.countDown();
            assertThat(List.of(one.get(5,TimeUnit.SECONDS),two.get(5,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_audit WHERE booking_id=? AND actor_type='ADMIN'",Integer.class,id)).isEqualTo(1);
    }
    @Test void exhaustedAutomaticWorkflowCanBeExplicitlyTakenOverButNeverReenabled() throws Exception {
        UUID id=f.booking();coordination.claim(id).orElseThrow();
        var tx=new org.springframework.transaction.support.TransactionTemplate(f.env.app.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        tx.executeWithoutResult(s->f.env.app.getBean(AutomaticDispatchRepository.class).terminal(id,"ATTEMPTS_EXHAUSTED"));
        assertThat(f.admin.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,200).get("changed").asBoolean()).isTrue();
        assertThat(coordination.claim(id)).isEmpty();assertThat(mode(id)).isEqualTo("MANUAL_TAKEOVER");
        assertThatThrownBy(()->f.env.sql.update("UPDATE taxido.automatic_dispatch_state SET mode='AUTO' WHERE booking_id=?",id)).isInstanceOf(RuntimeException.class);
    }
    @Test void legacyManualHistoryIsNeverAutomaticallyEnrolled() throws Exception {
        UUID id=f.booking();f.dispatch.offer(id,f.near.id());
        assertThat(coordination.claim(id)).isEmpty();assertThat(mode(id)).isEqualTo("MANUAL_TAKEOVER");
        assertThat(f.env.sql.queryForObject("SELECT last_outcome FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,id)).isEqualTo("MANUAL_HISTORY");
    }
    @Test void nullDeadlineIsNotDiscoveredAndDirectClaimFailsClosedWithoutProviderUse() throws Exception {
        UUID id=f.booking();f.env.sql.update("UPDATE taxido.booking SET search_deadline=NULL WHERE id=?",id);
        assertThat(coordination.due()).doesNotContain(id);orchestration.process(id);
        assertThat(mode(id)).isEqualTo("TERMINAL");assertThat(f.count("dispatch_offer",id,"true")).isZero();
        assertThat(f.env.sql.queryForObject("SELECT eta_requests FROM taxido.automatic_dispatch_state WHERE booking_id=?",Integer.class,id)).isZero();
    }
    @Test void takeoverRequiresRealAdminAndDoesNotExposeAWorkerTrigger() throws Exception {
        UUID id=f.booking();f.customer.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,403);
        f.customer.call("POST","/dispatch/auto-assign",null,403);
        assertThat(f.env.app.getBean("requestMappingHandlerMapping",org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class).getHandlerMethods().keySet().toString()).doesNotContain("/dispatch/auto-assign");
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_state WHERE booking_id=?",Integer.class,id)).isZero();
    }
    @Test void v25RuntimeGrantsAreColumnScopedAndAuditHasNoMutationPrivileges() {
        for(String table:List.of("automatic_dispatch_state","automatic_dispatch_audit","automatic_dispatch_quota","automatic_dispatch_quota_slot")) {
            assertThat(f.env.sql.queryForObject("SELECT has_table_privilege('taxido_app',?,'DELETE')",Boolean.class,"taxido."+table)).isFalse();
            assertThat(f.env.sql.queryForObject("SELECT has_table_privilege('taxido_app',?,'UPDATE')",Boolean.class,"taxido."+table)).isFalse();
        }
        assertThat(f.env.sql.queryForObject("SELECT has_column_privilege('taxido_app','taxido.automatic_dispatch_state','booking_id','UPDATE')",Boolean.class)).isFalse();
        assertThat(f.env.sql.queryForObject("SELECT has_column_privilege('taxido_app','taxido.automatic_dispatch_state','generation','UPDATE')",Boolean.class)).isTrue();
        assertThat(f.env.sql.queryForObject("SELECT has_schema_privilege('taxido_app','taxido','CREATE')",Boolean.class)).isFalse();
    }
    UUID offer(UUID id) {return f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);}
    AutomaticDispatchAd02IntegrationTest.Driver driver(UUID offer) {UUID id=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,offer);return id.equals(f.near.id())?f.near:f.far;}
    String mode(UUID id) {return f.env.sql.queryForObject("SELECT mode FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,id);}
    static void until(Callable<Boolean> condition) throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<end) {if(condition.call()) return;Thread.sleep(50);}throw new AssertionError("Bounded orchestration wait expired");}
}
