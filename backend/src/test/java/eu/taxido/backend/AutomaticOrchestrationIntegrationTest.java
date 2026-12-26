package eu.taxido.backend;

import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AutomaticOrchestrationIntegrationTest {
    AutomaticDispatchAd02IntegrationTest f;AutomaticDispatchCoordination coordination;AutomaticDispatchOrchestrator orchestration;
    @BeforeAll void start() throws Exception {
        f=new AutomaticDispatchAd02IntegrationTest();f.startWith("--taxido.dispatch.automatic.lease-duration=PT2S","--taxido.dispatch.automatic.poll-delay=PT0.1S");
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
        UUID id=f.booking();orchestration.process(id);UUID first=offer(id);
        assertThat(f.env.sql.queryForObject("SELECT extract(epoch FROM expires_at-created_at) FROM taxido.dispatch_offer WHERE id=?",Double.class,first)).isEqualTo(15.0);
        until(18,()->Boolean.TRUE.equals(f.env.sql.queryForObject("SELECT clock_timestamp()>=expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,first)));
        driver(first).client().call("POST","/drivers/me/offers/"+first+"/accept",null,409);
        until(()->{orchestration.process(id);return f.count("dispatch_offer",id,"true")==2;});
        assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,first)).isEqualTo("EXPIRED");
        assertThat(f.count("dispatch_offer",id,"status='OFFERED'")).isEqualTo(1);
    }
    @Test void offlineDriverIsSkippedAndStaleGpsCannotAccept() throws Exception {
        UUID id=f.booking();orchestration.process(id);UUID first=offer(id);var firstDriver=driver(first);
        firstDriver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
        until(()->{orchestration.process(id);return f.count("dispatch_offer",id,"true")==2;});
        UUID second=offer(id);assertThat(driver(second).id()).isNotEqualTo(firstDriver.id());
        f.clock.now=f.clock.now.plusSeconds(31);
        driver(second).client().call("POST","/drivers/me/offers/"+second+"/accept",null,409);
        // A GPS gap alone keeps the offer open until its own deadline, so a new fix can still accept it.
        orchestration.process(id);
        assertThat(offer(id)).isEqualTo(second);
        until(20,()->{orchestration.process(id);return f.count("dispatch_offer",id,"status='EXPIRED'")==1;});
        assertThat(f.count("dispatch_offer",id,"status='REVOKED'")).isEqualTo(1);
        assertThat(f.count("dispatch_capacity_reservation",id,"true")).isZero();
    }
    @Test void emptySearchRetriesWhenNewLocationArrives() throws Exception {
        for(var driver:List.of(f.near,f.far)) driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
        UUID id=f.booking();orchestration.process(id);
        assertThat(f.env.sql.queryForObject("SELECT last_outcome FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,id)).isEqualTo("NO_MATCHABLE_DRIVERS");
        f.near.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        f.clock.now=f.clock.now.plusSeconds(3);f.gps(f.near,48.1235,17.1235,10);
        until(()->{orchestration.process(id);return f.count("dispatch_offer",id,"status='OFFERED'")==1;});
        assertThat(driver(offer(id)).id()).isEqualTo(f.near.id());
    }
    @Test
    void realWorkerAdvancesAfterTimeoutAndDecline() throws Exception {
        try(var live=new Ad03TestEnvironment(true,"earn01",TaxidoApplication.class,
                "--taxido.dispatch.automatic.poll-delay=PT1S","--taxido.dispatch.offers.poll-delay=PT30S",
                "--taxido.identity.web.development-http=false","--taxido.payments.demo.enabled=true")) {
            var c=live.driver("C");live.gps(c,48.14,17.14);
            UUID id=live.booking();
            until(()->live.offers(id)==1);
            UUID first=live.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=?",UUID.class,id);
            var firstDriver=realDriver(live,c,first);
            var firstView=firstDriver.client().call("GET","/drivers/me/offers/"+first,null,200);
            var created=java.time.Instant.parse(firstView.get("createdAt").asString());
            var expires=java.time.Instant.parse(firstView.get("expiresAt").asString());
            assertThat(expires).isEqualTo(created.plusSeconds(15));
            assertThat(java.time.Instant.parse(firstView.get("serverNow").asString())).isBetween(created,expires);
            var firstQuote=quoteSnapshot(live,id);
            acceptAcrossDeadline(live,firstDriver,first);
            until(20,()->live.offers(id)==2);
            assertThat(live.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,id)).isZero();
            UUID second=live.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);
            firstDriver.client().call("POST","/drivers/me/offers/"+first+"/accept",null,409);
            realDriver(live,c,second).client().call("POST","/drivers/me/offers/"+second+"/decline",null,200);
            until(()->live.offers(id)==3);
            UUID third=live.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);
            var thirdDriver=realDriver(live,c,third);
            thirdDriver.client().call("POST","/drivers/me/offers/"+third+"/accept",null,200);
            assertThat(live.env.sql.queryForList("SELECT status FROM taxido.dispatch_offer WHERE booking_id=? ORDER BY created_at",String.class,id))
                    .containsExactly("EXPIRED","DECLINED","ACCEPTED");
            assertThat(live.env.sql.queryForObject("SELECT count(DISTINCT driver_id) FROM taxido.dispatch_offer WHERE booking_id=?",Integer.class,id)).isEqualTo(3);
            double timeout=advanceSeconds(live,first,second,"expires_at"),decline=advanceSeconds(live,second,third,"responded_at");
            assertThat(timeout).isBetween(0.0,3.0);assertThat(decline).isBetween(0.0,3.0);
            int elements=live.matrix.requests.stream().mapToInt(request->request.get("origins").size()).sum();
            double matched=live.env.sql.queryForObject("SELECT extract(epoch FROM o.responded_at-b.created_at) "
                    +"FROM taxido.dispatch_offer o JOIN taxido.booking b ON b.id=o.booking_id WHERE o.id=?",Double.class,third);
            System.out.printf(Locale.ROOT,"Dispatch scheduling %s: timeout %.3fs, decline %.3fs, matching %.3fs, matrix %d calls/%d elements%n",
                    "POSTGIS",timeout,decline,matched,live.matrix.calls.get(),elements);
            completeAndSettle(live,thirdDriver,id,firstQuote);
            UUID card=live.booking("CARD");
            var cardQuote=quoteSnapshot(live,card);
            until(()->live.offers(card)==1);
            UUID cardOffer=live.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=?",UUID.class,card);
            var cardDriver=realDriver(live,c,cardOffer);
            cardDriver.client().call("POST","/drivers/me/offers/"+cardOffer+"/accept",null,200);
            completeAndSettle(live,cardDriver,card,cardQuote);
            UUID declined=live.booking();
            for(int count=1;count<=3;count++) {
                int expected=count;
                until(()->live.offers(declined)==expected);
                UUID offer=live.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,declined);
                realDriver(live,c,offer).client().call("POST","/drivers/me/offers/"+offer+"/decline",null,200);
            }
            until(()->"NO_MATCHABLE_DRIVERS".equals(live.env.sql.queryForObject(
                    "SELECT last_outcome FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,declined)));
            assertThat(live.env.sql.queryForObject("SELECT count(DISTINCT driver_id) FROM taxido.dispatch_offer WHERE booking_id=? AND status='DECLINED'",
                    Integer.class,declined)).isEqualTo(3);
        }
    }
    private static void acceptAcrossDeadline(Ad03TestEnvironment live,Ad03TestEnvironment.Driver driver,UUID offer) throws Exception {
        var account=live.env.sql.queryForObject("SELECT account_id FROM taxido.driver_profile WHERE id=?",UUID.class,driver.id());
        var session=live.env.sql.queryForObject("SELECT id FROM taxido.identity_session WHERE account_id=? AND revoked_at IS NULL ORDER BY created_at DESC LIMIT 1",UUID.class,account);
        var principal=new AuthenticatedIdentity(account,session,driver.email(),Set.of(AccountRole.DRIVER));
        var authentication=new UsernamePasswordAuthenticationToken(principal,null,List.of(new SimpleGrantedAuthority("ROLE_DRIVER")));
        var service=live.env.app.getBean(DispatchService.class);
        var tx=new TransactionTemplate(live.env.app.getBean(PlatformTransactionManager.class));
        until(16,()->Boolean.TRUE.equals(live.env.sql.queryForObject("SELECT clock_timestamp()>=expires_at-interval '2 seconds' FROM taxido.dispatch_offer WHERE id=?",Boolean.class,offer)));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            assertThatThrownBy(()->tx.executeWithoutResult(status->{
                assertThat(service.accept(offer).status()).isEqualTo("ASSIGNED");
                try {until(4,()->Boolean.TRUE.equals(live.env.sql.queryForObject("SELECT clock_timestamp()>=expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,offer)));}
                catch(Exception failure) {throw new AssertionError(failure);}
            })).hasStackTraceContaining("Automatic offer expired before response commit");
        } finally {SecurityContextHolder.clearContext();}
    }
    private static String quoteSnapshot(Ad03TestEnvironment live,UUID booking) {
        return live.env.sql.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,booking);
    }
    private static void completeAndSettle(Ad03TestEnvironment live,Ad03TestEnvironment.Driver driver,UUID booking,String quote) throws Exception {
        java.util.Map<String,Object> before=null;
        for(String action:List.of("arrive","start","complete")) {
            if(action.equals("arrive")) RideDriveFixture.toPickup(live.env.sql,booking);
            if(action.equals("complete")) before=live.env.sql.queryForMap("SELECT driver_id,latitude,longitude FROM taxido.driver_current_location WHERE driver_id=(SELECT driver_id FROM taxido.dispatch_capacity_reservation WHERE booking_id=?)",booking);
            if(action.equals("complete")) RideDriveFixture.toDestination(live.env.sql,booking);
            driver.client().call("POST","/drivers/me/bookings/"+booking+"/"+action,ArrivalFixture.body(action,null),200);
        }
        // The next scenario starts with this Driver back where the previous ride picked up.
        live.env.sql.update("UPDATE taxido.driver_current_location SET latitude=?,longitude=?,observed_at=observed_at+interval '1 millisecond',received_at=received_at+interval '1 millisecond' WHERE driver_id=?",
                before.get("latitude"),before.get("longitude"),before.get("driver_id"));
        live.env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class).runBatch();
        assertThat(live.customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(quoteSnapshot(live,booking)).isEqualTo(quote);
    }
    private static Ad03TestEnvironment.Driver realDriver(Ad03TestEnvironment live,Ad03TestEnvironment.Driver third,UUID offer) {
        UUID id=live.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,offer);
        return List.of(live.a,live.b,third).stream().filter(d->d.id().equals(id)).findFirst().orElseThrow();
    }
    private static double advanceSeconds(Ad03TestEnvironment live,UUID previous,UUID next,String boundary) {
        return live.env.sql.queryForObject("SELECT extract(epoch FROM b.created_at-a."+boundary+") FROM taxido.dispatch_offer a,taxido.dispatch_offer b WHERE a.id=? AND b.id=?",
                Double.class,previous,next);
    }
    @Test void expiredLeaseRejectsOldProviderDecisionAndNewGenerationCanCommit() throws Exception {
        UUID id=f.booking();var a=coordination.claim(id).orElseThrow();assertThat(f.dispatch.prepareAutomatic(a)).isTrue();
        var pickup=f.bookings.pickupForDispatch(id).orElseThrow();var candidates=f.geo.nearest(pickup,5000,List.of());
        var batch=f.env.app.getBean(DriverPickupEtaProvider.class).estimateClaimed(pickup,candidates,f.clock.now.plusSeconds(4),a,coordination);
        var old=AutomaticOfferTestBridge.decision(batch.results().getFirst(),a);Thread.sleep(2100);
        var b=coordination.claim(id).orElseThrow();assertThat(b.generation()).isGreaterThan(a.generation());
        assertThatThrownBy(()->f.dispatch.createAutomaticOffer(old)).isInstanceOf(DispatchException.class).extracting(e->((DispatchException)e).code()).isEqualTo("CLAIM_FENCED");
        assertThat(f.dispatch.prepareAutomatic(b)).isTrue();assertThat(f.evaluation.evaluate(b).status()).isEqualTo(AutomaticDispatchEvaluation.Status.CREATED);
        assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(1);
    }


    @Test void exceptionBeforeCommitRollsBackOfferAndCoordinationTogether() throws Exception {
        UUID id=f.booking();var claim=coordination.claim(id).orElseThrow();f.dispatch.prepareAutomatic(claim);
        var target=AopTestUtils.<AutomaticDispatchRepository>getUltimateTargetObject(f.env.app.getBean(AutomaticDispatchRepository.class));
        doAnswer(invocation->{invocation.callRealMethod();throw new IllegalStateException("Synthetic crash before commit");}).when(target).committed(eq(id),any(),any(),any(),anyBoolean());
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
        doAnswer(invocation->{invocation.callRealMethod();Thread.sleep(2100);return null;}).when(target).committed(eq(id),any(),any(),any(),anyBoolean());
        try {
            assertThatThrownBy(()->f.evaluation.evaluate(claim)).isInstanceOf(RuntimeException.class);
            assertThat(f.count("dispatch_offer",id,"true")).isZero();
            assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isNull();
        } finally {reset(target);}
    }

    @Test void exhaustedWorkflowCannotBeManuallyTakenOverOrReenabled() throws Exception {
        UUID id=f.booking();coordination.claim(id).orElseThrow();
        var tx=new org.springframework.transaction.support.TransactionTemplate(f.env.app.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        tx.executeWithoutResult(state->f.env.app.getBean(AutomaticDispatchRepository.class).terminal(id,"ATTEMPTS_EXHAUSTED"));
        f.admin.call("POST","/admin/dispatch/queue/"+id+"/manual-takeover",null,404);
        assertThat(coordination.claim(id)).isEmpty();assertThat(mode(id)).isEqualTo("TERMINAL");
        assertThatThrownBy(()->f.env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class).update("UPDATE taxido.automatic_dispatch_state SET mode='MANUAL_TAKEOVER' WHERE booking_id=?",id)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->f.env.sql.update("UPDATE taxido.automatic_dispatch_state SET mode='AUTO' WHERE booking_id=?",id)).isInstanceOf(RuntimeException.class);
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
        for(String table:List.of("automatic_dispatch_state","automatic_dispatch_audit")) {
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
    static void until(Callable<Boolean> condition) throws Exception {until(8,condition);}
    static void until(int seconds,Callable<Boolean> condition) throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);while(System.nanoTime()<end) {if(condition.call()) return;Thread.sleep(50);}throw new AssertionError("Bounded orchestration wait expired");}
}
