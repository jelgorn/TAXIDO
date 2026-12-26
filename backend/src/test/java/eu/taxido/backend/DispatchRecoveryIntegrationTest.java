package eu.taxido.backend;

import java.net.ServerSocket;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.application.AutomaticDispatchOrchestrator;
import eu.taxido.backend.dispatch.application.DispatchService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import static org.assertj.core.api.Assertions.*;

/** BUG-001: neither a missing Driver nor a Matrix outage may end the dispatch of a Booking that stays SEARCHING. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DispatchRecoveryIntegrationTest {
    static final int BUDGET=4;
    AutomaticDispatchAd02IntegrationTest f;AutomaticDispatchOrchestrator orchestration;

    @BeforeAll void start() throws Exception {
        int port;try(var socket=new ServerSocket(0)) {port=socket.getLocalPort();}
        f=new AutomaticDispatchAd02IntegrationTest();
        f.startWith("--server.port="+port,"--taxido.dispatch.automatic.max-booking-attempts="+BUDGET,
                "--taxido.dispatch.automatic.poll-delay=PT0.1S","--taxido.dispatch.automatic.retries=0",
                "--taxido.dispatch.automatic.response-timeout=PT0.6S","--taxido.dispatch.automatic.connect-timeout=PT0.3S",
                "--taxido.dispatch.automatic.breaker-samples=100","--taxido.dispatch.automatic.retry-backoff-min=PT0.1S");
        orchestration=f.env.app.getBean(AutomaticDispatchOrchestrator.class);
    }
    @BeforeEach void restore() throws Exception {f.restore();}
    @AfterEach void noSearchingBookingIsAbandoned() {
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.booking b JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id "
                +"WHERE b.status='SEARCHING' AND b.search_deadline>clock_timestamp() AND s.mode<>'AUTO'",Integer.class)).isZero();
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM (SELECT driver_id FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE' GROUP BY 1 HAVING count(*)>1) x",Integer.class)).isZero();
    }
    @AfterAll void stop() {if(f!=null) f.stop();}

    @Test void searchWithoutDriversOutlivesTheBudgetAndOffersWhenOneComesOnline() throws Exception {
        offline();UUID id=f.booking();int calls=f.matrix.calls.get();
        for(int i=0;i<BUDGET*3;i++) run(id);
        assertThat(state(id,"mode")).isEqualTo("AUTO");
        assertThat(state(id,"last_outcome")).isEqualTo("NO_MATCHABLE_DRIVERS");
        assertThat(f.matrix.calls.get()).isEqualTo(calls);
        assertThat(nextAttemptIn(id)).isBetween(0.0,15.1);
        assertThat(status(id)).isEqualTo("SEARCHING");
        online(f.near);run(id);
        assertThat(f.count("dispatch_offer",id,"status='OFFERED'")).isEqualTo(1);
        assertThat(f.matrix.calls.get()).isEqualTo(calls+1);
        cancel(id);
    }
    @ParameterizedTest @ValueSource(ints={429,503,0})
    void providerFailureRecoversBeforeTheDeadline(int failure) throws Exception {
        UUID id=f.booking();int calls=f.matrix.calls.get();
        fail(failure);run(id);run(id);run(id);
        assertThat(state(id,"mode")).isEqualTo("AUTO");
        assertThat(status(id)).isEqualTo("SEARCHING");
        assertThat(f.count("dispatch_offer",id,"true")).isZero();
        assertThat(f.matrix.calls.get()).isEqualTo(calls+3);
        f.matrix.status=200;f.matrix.beforeResponse=()->{};
        run(id);
        assertThat(f.count("dispatch_offer",id,"status='OFFERED'")).isEqualTo(1);
        assertThat(f.matrix.calls.get()).isEqualTo(calls+BUDGET);
        cancel(id);
    }
    @Test void secondHalfOfTheMatrixBudgetIsSpreadOverTheRemainingSearch() throws Exception {
        UUID id=f.booking();fail(503);int calls=f.matrix.calls.get();
        run(id);assertThat(nextAttemptIn(id)).isLessThan(1.0);
        run(id);assertThat(nextAttemptIn(id)).isBetween(1800.0/3-30,1800.0/3+1);
        // Not due yet: polling the Booking again costs no provider call.
        orchestration.process(id);orchestration.process(id);
        assertThat(f.matrix.calls.get()).isEqualTo(calls+2);
        cancel(id);
    }
    @Test void noDriverUntilTheDeadlineExpiresTheBookingAndReleasesTheHoldOnce() throws Exception {
        offline();UUID id=f.booking();deadlineIn(id,6);run(id);
        assertThat(state(id,"mode")).isEqualTo("AUTO");
        assertThat(state(id,"last_outcome")).isEqualTo("AWAITING_DEADLINE");
        assertThat(status(id)).isEqualTo("SEARCHING");
        AutomaticOrchestrationIntegrationTest.until(10,()->{f.clock.now=dbNow();bookings().expireDueBatch();return status(id).equals("EXPIRED");});
        bookings().expireDueBatch();run(id);run(id);
        assertThat(state(id,"mode")).isEqualTo("TERMINAL");
        assertThat(voids(id)).isEqualTo(1);
        release(id);
        assertThat(f.customer.call("GET","/bookings/"+id,null,200).get("status").asString()).isEqualTo("EXPIRED");
    }
    @Test void everyDriverDecliningKeepsTheSearchOpenWithoutFurtherProviderCalls() throws Exception {
        UUID id=f.booking();int calls=f.matrix.calls.get();
        run(id);decline(id);run(id);decline(id);
        for(int i=0;i<BUDGET*2;i++) run(id);
        assertThat(state(id,"mode")).isEqualTo("AUTO");
        assertThat(status(id)).isEqualTo("SEARCHING");
        assertThat(f.count("dispatch_offer",id,"status='DECLINED'")).isEqualTo(2);
        assertThat(f.matrix.calls.get()).isEqualTo(calls+2);
        cancel(id);
    }
    @Test void spentOfferBudgetEndsTheBookingInsteadOfAbandoningIt() throws Exception {
        UUID id=f.booking();run(id);UUID first=offer(id);decline(id);
        f.env.sql.update("UPDATE taxido.automatic_dispatch_state SET offered_count=? WHERE booking_id=?",BUDGET,id);
        int calls=f.matrix.calls.get();run(id);run(id);
        assertThat(status(id)).isEqualTo("EXPIRED");
        assertThat(state(id,"mode")).isEqualTo("TERMINAL");
        assertThat(state(id,"last_outcome")).isEqualTo("ATTEMPTS_EXHAUSTED");
        assertThat(voids(id)).isEqualTo(1);
        assertThat(f.matrix.calls.get()).isEqualTo(calls);
        driver(first).client().call("POST","/drivers/me/offers/"+first+"/accept",null,409);
    }
    @Test void cancellationDuringRetryStopsProviderCallsAndReleasesOnce() throws Exception {
        UUID id=f.booking();fail(503);run(id);cancel(id);f.matrix.status=200;int calls=f.matrix.calls.get();
        run(id);run(id);
        assertThat(state(id,"mode")).isEqualTo("TERMINAL");
        assertThat(f.count("dispatch_offer",id,"true")).isZero();
        assertThat(f.matrix.calls.get()).isEqualTo(calls);
        assertThat(voids(id)).isEqualTo(1);
    }
    @Test void offerCanBeAcceptedJustBeforeTheDeadline() throws Exception {
        UUID id=f.booking();deadlineIn(id,18);run(id);UUID offer=offer(id);
        assertThat(state(id,"mode")).isEqualTo("AUTO");
        AutomaticOrchestrationIntegrationTest.until(20,()->Boolean.TRUE.equals(f.env.sql.queryForObject(
                "SELECT clock_timestamp()>=expires_at-interval '2 seconds' FROM taxido.dispatch_offer WHERE id=?",Boolean.class,offer)));
        f.clock.now=dbNow();var driver=driver(offer);
        driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,200);
        run(id);
        assertThat(status(id)).isEqualTo("ASSIGNED");
        assertThat(voids(id)).isZero();
        f.complete(driver,id);
    }
    @Test void acceptanceRacingExpiryHasExactlyOneOutcome() throws Exception {
        var outcomes=new TreeSet<Integer>();
        for(int round=0;round<6;round++) {
            restore();
            UUID id=f.booking();deadlineIn(id,40);run(id);UUID offer=offer(id);var driver=driver(offer);
            var deadline=f.env.sql.queryForObject("SELECT search_deadline FROM taxido.booking WHERE id=?",Timestamp.class,id).toInstant();
            var go=new CountDownLatch(1);
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var accept=pool.submit(()->{go.await();return driver.client().send("POST","/drivers/me/offers/"+offer+"/accept",null,null,false).statusCode();});
                int delay=round*15;
                var expire=pool.submit(()->{go.await();Thread.sleep(delay);f.clock.now=deadline;return bookings().expireDueBatch();});
                go.countDown();int code=accept.get(15,TimeUnit.SECONDS);expire.get(15,TimeUnit.SECONDS);
                bookings().expireDueBatch();run(id);
                outcomes.add(code);
                if(code==200) {
                    assertThat(status(id)).isEqualTo("ASSIGNED");
                    assertThat(voids(id)).isZero();
                    f.complete(driver,id);
                    // Capture now: the clock of this round is ahead and the next round resets it.
                    f.env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class).runBatch();
                } else {
                    assertThat(status(id)).isEqualTo("EXPIRED");
                    assertThat(f.count("dispatch_capacity_reservation",id,"true")).isZero();
                    assertThat(voids(id)).isEqualTo(1);
                    release(id);
                }
            }
        }
        System.out.println("Accept/expiry race HTTP outcomes: "+outcomes);
    }
    @Test void concurrentBookingsNeverShareADriver() throws Exception {
        var ids=new ArrayList<UUID>();for(int i=0;i<4;i++) ids.add(f.booking());
        int calls=f.matrix.calls.get();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            for(var future:pool.invokeAll(ids.stream().<Callable<Void>>map(id->()->{orchestration.process(id);return null;}).toList())) future.get();
        }
        for(int i=0;i<3;i++) for(var id:ids) run(id);
        assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE status='OFFERED'",Integer.class)).isEqualTo(2);
        assertThat(f.env.sql.queryForObject("SELECT count(DISTINCT driver_id) FROM taxido.dispatch_offer WHERE status='OFFERED'",Integer.class)).isEqualTo(2);
        for(var id:ids) assertThat(state(id,"mode")).isEqualTo("AUTO");
        // Bookings left without a free Driver cost nothing at the provider.
        assertThat(f.matrix.calls.get()-calls).isLessThanOrEqualTo(4);
        for(var id:ids) cancel(id);
    }
    @Test void restartWhileWaitingForDriversResumesTheSearch() throws Exception {
        offline();UUID id=f.booking();run(id);restart();
        online(f.near);run(id);
        assertThat(f.count("dispatch_offer",id,"status='OFFERED'")).isEqualTo(1);
        cancel(id);
    }
    @Test void restartDuringAnActiveOfferKeepsThatOneOffer() throws Exception {
        UUID id=f.booking();run(id);UUID offer=offer(id);var driver=driver(offer);restart();run(id);run(id);
        assertThat(f.count("dispatch_offer",id,"true")).isEqualTo(1);
        f.clock.now=dbNow();
        driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,200);
        f.complete(driver,id);
    }

    private void restart() {
        f.env.app.close();
        f.env.app=new SpringApplicationBuilder(TaxidoApplication.class)
                .sources(AutomaticDispatchAd02IntegrationTest.TimeConfiguration.class,GoPayTestConfiguration.class)
                .profiles("local","test").run(f.env.runtimeArguments);
        f.clock=f.env.app.getBean(AutomaticDispatchAd02IntegrationTest.ClockSource.class);f.clock.now=dbNow();
        f.bookings=f.env.app.getBean(BookingService.class);f.dispatch=f.env.app.getBean(DispatchService.class);
        f.geo=f.env.app.getBean(eu.taxido.backend.dispatch.application.GeographicDriverDiscovery.class);
        f.evaluation=f.env.app.getBean(eu.taxido.backend.dispatch.application.AutomaticDispatchEvaluation.class);
        orchestration=f.env.app.getBean(AutomaticDispatchOrchestrator.class);
    }
    /** Runs one due evaluation, as the worker would once the backoff elapses. */
    private void run(UUID id) {
        f.env.sql.update("UPDATE taxido.automatic_dispatch_state SET next_attempt_at=clock_timestamp() WHERE booking_id=?",id);
        // A scheduled wake-up moves next_attempt_at; a test that inspects it reads before the next call.
        orchestration.process(id);
    }
    private void fail(int status) {
        if(status==0) f.matrix.beforeResponse=()->{try {Thread.sleep(900);} catch(InterruptedException stop) {Thread.currentThread().interrupt();}};
        else f.matrix.status=status;
    }
    private void offline() throws Exception {for(var d:List.of(f.near,f.far)) d.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);}
    private void online(AutomaticDispatchAd02IntegrationTest.Driver d) throws Exception {
        d.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        f.clock.now=dbNow().plusSeconds(3);f.gps(d,48.1235,17.1235,10);
    }
    private BookingService bookings() {return f.env.app.getBean(BookingService.class);}
    private java.time.Instant dbNow() {return f.env.sql.queryForObject("SELECT clock_timestamp()",Timestamp.class).toInstant();}
    private void deadlineIn(UUID id,int seconds) {f.env.sql.update("UPDATE taxido.booking SET search_deadline=clock_timestamp()+(?*interval '1 second') WHERE id=?",seconds,id);}
    private String state(UUID id,String column) {return f.env.sql.queryForObject("SELECT "+column+" FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,id);}
    private double nextAttemptIn(UUID id) {return f.env.sql.queryForObject("SELECT extract(epoch FROM next_attempt_at-clock_timestamp()) FROM taxido.automatic_dispatch_state WHERE booking_id=?",Double.class,id);}
    private String status(UUID id) {return f.env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,id);}
    private UUID offer(UUID id) {return f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);}
    private AutomaticDispatchAd02IntegrationTest.Driver driver(UUID offer) {
        return f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,offer).equals(f.near.id())?f.near:f.far;
    }
    private void decline(UUID id) throws Exception {UUID offer=offer(id);driver(offer).client().call("POST","/drivers/me/offers/"+offer+"/decline",null,200);}
    private void cancel(UUID id) throws Exception {f.customer.call("POST","/bookings/"+id+"/cancel",null,200);}
    /** Runs the existing payment worker: the hold is released at the (synthetic) provider, still by one operation. */
    private void release(UUID id) {
        f.env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class).runBatch();
        assertThat(f.env.sql.queryForObject("SELECT g.voided_at IS NOT NULL FROM taxido.gopay_payment g JOIN taxido.payment_intent i ON i.id=g.intent_id WHERE i.booking_id=?",Boolean.class,id)).isTrue();
        assertThat(voids(id)).isEqualTo(1);
    }
    private int voids(UUID id) {
        return f.env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation o JOIN taxido.payment_intent i ON i.id=o.intent_id WHERE i.booking_id=? AND o.kind='VOID'",Integer.class,id);
    }
}
