package eu.taxido.backend;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.application.AutomaticOfferFixture;
import eu.taxido.backend.operations.application.RideWatch;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** RIDE-CANCELLATION-RECOVERY-01: nobody stays stuck in a ride, and money follows the ride exactly once. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RideRecoveryIntegrationTest {
    private FullRideTestEnvironment env;
    private FullRideTestEnvironment.Client admin,customer;
    private Driver driver;
    private record Driver(FullRideTestEnvironment.Client client,UUID id,UUID vehicle,String email) {
        Map<String,?> release(String reason) {return Map.of("driverId",id,"vehicleId",vehicle,"reason",reason);}
    }

    @BeforeAll void start() throws Exception {
        env=new FullRideTestEnvironment("i19",GoPayTestConfiguration.class,"--taxido.earnings.sandbox.enabled=true",
                "--taxido.earnings.sandbox.activation-at=2026-01-01T00:00:00Z","--taxido.earnings.sandbox.policy-version=1",
                "--taxido.earnings.sandbox.activation-reference=CONTROLLED_RECOVERY_ONLY","--taxido.operations.enabled=true",
                "--taxido.recovery.worker-enabled=false","--taxido.recovery.unreachable-after=PT2S","--taxido.recovery.release-assigned-after=PT4S",
                "--taxido.recovery.release-arrived-after=PT6S","--taxido.recovery.signal-lost-after=PT2S","--taxido.recovery.ride-overdue-after=PT3S");
        admin=env.client();admin.login(env.adminEmail);
    }
    @AfterAll void stop() {if(env!=null)env.close();}
    @BeforeEach void setup() throws Exception {
        env.sql.update("DELETE FROM taxido.identity_rate_limit");
        // Earlier tests leave rides behind on purpose; they must not be offered to this test's driver.
        env.sql.update("UPDATE taxido.driver_profile SET online=false");
        driver=driver();
        customer=env.client();customer.register("recovery-customer-"+UUID.randomUUID().toString().substring(0,8)+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Recovery","phoneNumber","+421900000002"),201);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void customerCancelsAnAssignedRideOnceWithoutAFee(boolean arrived) throws Exception {
        UUID id=booking();UUID offer=assign(id,driver);
        if(arrived) driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        var cancelled=customer.call("POST","/bookings/"+id+"/cancel",null,200);
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(customer.call("POST","/bookings/"+id+"/cancel",null,200).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(events(id,"RELEASE")).isOne();
        assertThat(events(id,"CANCEL")).isOne();
        assertThat(active(id)).isZero();
        assertThat(operations(id,"VOID")).isOne();
        assertThat(operations(id,"CAPTURE")).isZero();
        driver.client().call("GET","/drivers/me/active-booking",null,404);
        driver.client().call("POST",path(id)+"/start",null,404);
        driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,409);
        var status=driver.client().call("GET",path(id)+"/arrival-start-status",null,200);
        assertThat(status.get("releasedBy").asString()).isEqualTo("CUSTOMER");
        assertThat(status.get("arrivalConfirmed").asBoolean()).isEqualTo(arrived);
        worker().runBatch();worker().runBatch();
        assertThat(payment(id)).isEqualTo("VOIDED");
        // The driver is free again.
        UUID next=booking();assign(next,driver);
        assertThat(booking(next,"status")).isEqualTo("ASSIGNED");
    }

    @Test void driverReleaseKeepsTheBookingAndItsHoldForOneReplacementAcrossARestart() throws Exception {
        UUID id=booking();assign(id,driver);
        driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        env.sql.update("INSERT INTO taxido.ride_evidence(booking_id,pickup_proximity_meters) VALUES (?,1) "
                +"ON CONFLICT(booking_id) DO UPDATE SET pickup_proximity_meters=1",id);
        var receipt=driver.client().call("POST",path(id)+"/abort",driver.release("CUSTOMER_NO_SHOW"),200);
        assertThat(count(id,"ride_evidence")).as("evidence of the released driver").isZero();
        assertThat(receipt.get("status").asString()).isEqualTo("ABORTED");
        assertThat(driver.client().call("POST",path(id)+"/abort",driver.release("CUSTOMER_NO_SHOW"),200)).isEqualTo(receipt);
        assertThat(driver.client().call("GET",path(id)+"/abort",null,200)).isEqualTo(receipt);
        driver.client().call("POST",path(id)+"/abort",driver.release("OTHER"),409);
        var waiting=customer.call("GET","/bookings/"+id,null,200);
        assertThat(waiting.get("status").asString()).isEqualTo("SEARCHING");
        assertThat(waiting.get("recovery").get("replacementPending").asBoolean()).isTrue();
        assertThat(waiting.get("recovery").get("releaseReason").asString()).isEqualTo("CUSTOMER_NO_SHOW");
        assertThat(waiting.get("recovery").has("decisionDeadline")).isTrue();
        // Nobody is searched for without the customer's decision.
        Driver second=driver();
        assertThatThrownBy(()->AutomaticOfferFixture.offer(env.app,id,second.id())).isInstanceOf(RuntimeException.class);
        assertThat(operations(id,"VOID")).isZero();
        restart();
        var resumed=customer.call("POST","/bookings/"+id+"/replacement",null,200);
        assertThat(resumed.get("recovery").get("replacementPending").asBoolean()).isFalse();
        customer.call("POST","/bookings/"+id+"/replacement",null,200);
        assertThat(events(id,"RESUME")).isOne();
        assign(id,second);
        assertThat(booking(id,"status")).isEqualTo("ASSIGNED");
        assertThat(customer.call("GET","/bookings/"+id,null,200).has("recovery")).isFalse();
        // The first driver's late retry still returns their own receipt and does not touch the new assignment.
        assertThat(driver.client().call("POST",path(id)+"/abort",driver.release("CUSTOMER_NO_SHOW"),200)).isEqualTo(receipt);
        driver.client().call("POST",path(id)+"/start",null,404);
        RideDriveFixture.toPickup(env.sql,id);
        second.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        second.client().call("POST",path(id)+"/start",null,200);
        RideDriveFixture.toDestination(env.sql,id);
        second.client().call("POST",path(id)+"/complete",null,200);
        second.client().call("POST",path(id)+"/complete",null,200);
        worker().runBatch();worker().runBatch();
        assertThat(payment(id)).isEqualTo("CAPTURED");
        assertThat(operations(id,"CAPTURE")).isOne();
        assertThat(operations(id,"VOID")).isZero();
        assertThat(count(id,"payment_intent")).isOne();
        assertThat(env.sql.queryForObject("SELECT driver_id FROM taxido.sandbox_driver_earning WHERE booking_id=?",UUID.class,id)).isEqualTo(second.id());
        assertThat(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,id)).isNull();
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void anUndecidedOrDeclinedReplacementReleasesTheHold(boolean decline) throws Exception {
        UUID id=booking();assign(id,driver);
        driver.client().call("POST",path(id)+"/abort",driver.release("VEHICLE_BREAKDOWN"),200);
        assertThat(online(driver)).isFalse();
        if(decline) customer.call("POST","/bookings/"+id+"/cancel",null,200);
        else {
            env.sql.update("UPDATE taxido.booking SET search_deadline=clock_timestamp() WHERE id=?",id);
            env.app.getBean(BookingService.class).expireDueBatch();
            customer.call("POST","/bookings/"+id+"/replacement",null,409);
        }
        assertThat(booking(id,"status")).isEqualTo(decline?"CANCELLED":"EXPIRED");
        assertThat(operations(id,"VOID")).isOne();
        worker().runBatch();
        assertThat(payment(id)).isEqualTo("VOIDED");
    }

    @ParameterizedTest @ValueSource(strings={"accept","start","release"})
    void cancellationRacingADriverCommandHasOneConsistentWinner(String command) throws Exception {
        for(int round=0;round<4;round++) {
            env.sql.update("DELETE FROM taxido.identity_rate_limit");
            if(round>0) setup();
            UUID id=booking();UUID offer=offer(id,driver);
            if(!command.equals("accept")) driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,200);
            if(command.equals("start")) driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
            var second=env.client();second.login(driver.email());
            Callable<HttpResponse<String>> competing=switch(command) {
                case "accept"->()->second.send("POST","/drivers/me/offers/"+offer+"/accept",null,null,false);
                case "start"->()->second.send("POST",path(id)+"/start",null,null,false);
                default->()->second.send("POST",path(id)+"/abort",driver.release("OTHER"),null,false);
            };
            var codes=race(()->customer.send("POST","/bookings/"+id+"/cancel",null,null,false),competing);
            // A lost race for the lock is reported as a conflict; the customer's retry settles it.
            if(codes.getFirst()==409 && !booking(id,"status").equals("IN_PROGRESS")) customer.call("POST","/bookings/"+id+"/cancel",null,200);
            if(booking(id,"status").equals("IN_PROGRESS")) {
                assertThat(codes).containsExactly(409,200);
                assertThat(active(id)).isOne();
                assertThat(operations(id,"VOID")).isZero();
            } else {
                assertThat(booking(id,"status")).isEqualTo("CANCELLED");
                assertThat(active(id)).isZero();
                assertThat(operations(id,"VOID")).isOne();
            }
            assertThat(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,id)).isNull();
        }
    }

    @Test void aSilentDriverIsFirstFlaggedThenReleasedAndAShortGapChangesNothing() throws Exception {
        UUID id=booking();assign(id,driver);
        var watch=freshWatch();
        watch.scan();
        assertThat(booking(id,"status")).isEqualTo("ASSIGNED");
        assertThat(incidents(id)).isEmpty();
        Thread.sleep(2500);watch.scan();watch.scan();
        assertThat(booking(id,"status")).isEqualTo("ASSIGNED");
        assertThat(incidents(id)).containsExactly("DRIVER_UNREACHABLE:OPEN");
        assertThat(customer.call("GET","/bookings/"+id,null,200).get("recovery").get("driverUnreachable").asBoolean()).isTrue();
        Thread.sleep(2500);watch.scan();
        assertThat(booking(id,"status")).isEqualTo("SEARCHING");
        assertThat(customer.call("GET","/bookings/"+id,null,200).get("recovery").get("releaseReason").asString()).isEqualTo("DRIVER_CONNECTION_LOST");
        assertThat(operations(id,"VOID")).isZero();
        watch.scan();
        assertThat(incidents(id)).containsExactly("DRIVER_UNREACHABLE:RESOLVED");
        assertThat(driver.client().call("GET",path(id)+"/arrival-start-status",null,200).get("releasedBy").asString()).isEqualTo("SYSTEM");
        driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,404);
    }

    @Test void theCustomerCanReplaceAnUnreachableDriverButNotAConnectedOne() throws Exception {
        UUID id=booking();assign(id,driver);
        assertThat(customer.call("POST","/bookings/"+id+"/replacement",null,409).get("code").asString()).isEqualTo("REPLACEMENT_NOT_AVAILABLE");
        var watch=freshWatch();
        Thread.sleep(2500);watch.scan();
        var replaced=customer.call("POST","/bookings/"+id+"/replacement",null,200);
        assertThat(replaced.get("status").asString()).isEqualTo("SEARCHING");
        assertThat(replaced.get("recovery").get("replacementPending").asBoolean()).isFalse();
        assertThat(active(id)).isZero();
    }

    @Test void aSuspendedDriverIsReleasedAtOnce() throws Exception {
        UUID id=booking();assign(id,driver);
        admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Synthetic suspension"),200);
        freshWatch().scan();
        assertThat(booking(id,"status")).isEqualTo("SEARCHING");
        assertThat(customer.call("GET","/bookings/"+id,null,200).get("recovery").get("releaseReason").asString()).isEqualTo("DRIVER_SUSPENDED");
    }

    @Test void aStartedRideIsOnlyFlaggedAndCanStillBeEndedEarlyByItsDriver() throws Exception {
        UUID id=started();
        customer.call("POST","/bookings/"+id+"/cancel",null,409);
        var requested=customer.call("POST","/bookings/"+id+"/end-request",null,200);
        assertThat(requested.get("recovery").get("endRequested").asBoolean()).isTrue();
        customer.call("POST","/bookings/"+id+"/end-request",null,200);
        customer.call("POST","/bookings/"+id+"/problem",Map.of("category","ROUTE","note","Synthetic"),200);
        assertThat(driver.client().call("GET","/drivers/me/active-booking",null,200).get("endRequested").asBoolean()).isTrue();
        var watch=freshWatch();
        Thread.sleep(3500);watch.scan();watch.scan();
        assertThat(booking(id,"status")).isEqualTo("IN_PROGRESS");
        assertThat(active(id)).isOne();
        assertThat(operations(id,"VOID")+operations(id,"CAPTURE")).isZero();
        assertThat(incidents(id)).containsExactlyInAnyOrder("CUSTOMER_END_REQUESTED:OPEN","CUSTOMER_PROBLEM:OPEN","DRIVER_SIGNAL_LOST:OPEN","RIDE_OVERDUE:OPEN");
        driver.client().call("POST",path(id)+"/complete",null,200);
        watch.scan();
        assertThat(incidents(id)).containsExactlyInAnyOrder("CUSTOMER_END_REQUESTED:RESOLVED","CUSTOMER_PROBLEM:OPEN","DRIVER_SIGNAL_LOST:RESOLVED","RIDE_OVERDUE:RESOLVED");
        worker().runBatch();
        assertThat(payment(id)).isEqualTo("CAPTURED");
        var stranger=env.client();stranger.register("stranger-"+UUID.randomUUID().toString().substring(0,8)+"@example.test");
        stranger.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Other","phoneNumber","+421900000003"),201);
        stranger.call("POST","/bookings/"+id+"/end-request",null,404);
        stranger.call("POST","/bookings/"+id+"/cancel",null,404);
    }

    @Test void aHeldPaymentWaitingForReviewIsNotReportedAsAMismatch() throws Exception {
        UUID id=booking();assign(id,driver);
        driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("POST",path(id)+"/start",null,200);
        driver.client().call("POST",path(id)+"/complete",null,200);
        assertThat(count(id,"payment_hold")).isOne();
        freshWatch().scan();
        assertThat(incidents(id)).isEmpty();
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void anEarlyEndedRideIsHeldUntilSupportDecidesExactlyOnce(boolean capture) throws Exception {
        UUID id=endedEarly();
        assertThat(env.sql.queryForObject("SELECT reason FROM taxido.payment_hold WHERE booking_id=?",String.class,id)).isEqualTo("EARLY_END_REQUESTED");
        worker().runBatch();worker().runBatch();
        assertThat(operations(id,"CAPTURE")+operations(id,"VOID")).isZero();
        assertThat(count(id,"sandbox_driver_earning")).isZero();
        var pending=customer.call("GET","/bookings/"+id+"/payment",null,200);
        assertThat(pending.get("review").asString()).isEqualTo("PENDING");
        assertThat(pending.get("status").asString()).isEqualTo("AUTHORIZED");
        assertThat(driver.client().call("GET","/drivers/me/bookings/history/"+id,null,200).get("payment").get("review").asString()).isEqualTo("PENDING");

        env.client().call("GET","/admin/operations/holds",null,401);
        customer.call("GET","/admin/operations/holds",null,403);
        driver.client().call("GET","/admin/operations/holds",null,403);
        admin.call("GET","/admin/operations/holds?state=BOGUS",null,400);
        var row=row(admin.call("GET","/admin/operations/holds",null,200),id);
        assertThat(row.get("reason").asString()).isEqualTo("EARLY_END_REQUESTED");
        assertThat(row.get("endRequested").asBoolean()).isTrue();
        assertThat(row.get("providerState").asString()).isNotBlank();
        assertThat(row.has("reviewDeadline")).isTrue();
        assertThat(row.get("destinationProximityMeters").asDouble()).isGreaterThan(500);
        assertThat(row.get("stuck").asBoolean()).isFalse();
        assertThat(admin.call("GET","/admin/operations/overview",null,200).get("heldPayments").asInt()).isPositive();

        String target="/admin/operations/rides/"+id+"/actions",key=UUID.randomUUID().toString();
        String action=capture?"CAPTURE_HELD":"RELEASE_HELD",opposite=capture?"RELEASE_HELD":"CAPTURE_HELD";
        var decision=Map.of("action",action,"reason","Synthetic support decision");
        customer.call("POST",target,decision,403,key);
        driver.client().call("POST",target,decision,403,key);
        admin.call("POST",target,Map.of("action",action,"reason"," "),400,key);
        admin.call("POST",target,decision,200,key);
        assertThat(admin.call("POST",target,decision,200,key).get("replayed").asBoolean()).isTrue();
        assertThat(admin.call("POST",target,Map.of("action",opposite,"reason","Changed my mind"),409,UUID.randomUUID().toString())
                .get("code").asString()).isEqualTo("PAYMENT_HOLD_DECIDED");
        worker().runBatch();worker().runBatch();
        assertThat(payment(id)).isEqualTo(capture?"CAPTURED":"VOIDED");
        assertThat(operations(id,"CAPTURE")).isEqualTo(capture?1:0);
        assertThat(operations(id,"VOID")).isEqualTo(capture?0:1);
        assertThat(count(id,"sandbox_driver_earning")).isEqualTo(capture?1:0);
        assertThat(customer.call("GET","/bookings/"+id+"/payment",null,200).get("review").asString()).isEqualTo(capture?"CHARGED":"RELEASED");
        var decided=row(admin.call("GET","/admin/operations/holds?state=DECIDED",null,200),id);
        assertThat(decided.get("decidedBy").asString()).isEqualTo(env.adminEmail);
        assertThat(decided.get("note").asString()).isEqualTo("Synthetic support decision");
        assertThat(admin.call("GET","/admin/operations/rides/"+id,null,200).get("audit").size()).isEqualTo(2);
    }

    @Test void oppositeSupportDecisionsCannotBothWin() throws Exception {
        UUID id=endedEarly();
        var other=env.client();other.login(env.adminEmail);
        String target="/admin/operations/rides/"+id+"/actions";
        var codes=race(()->admin.send("POST",target,Map.of("action","CAPTURE_HELD","reason","Synthetic charge"),UUID.randomUUID().toString(),false),
                ()->other.send("POST",target,Map.of("action","RELEASE_HELD","reason","Synthetic release"),UUID.randomUUID().toString(),false));
        assertThat(codes).containsExactlyInAnyOrder(200,409);
        assertThat(operations(id,"CAPTURE")+operations(id,"VOID")).isOne();
        assertThat(count(id,"sandbox_driver_earning")).isEqualTo(operations(id,"CAPTURE"));
        // Neither side is blocked by a held or decided payment: the same two can ride again.
        UUID next=booking();assign(next,driver);
        assertThat(booking(next,"status")).isEqualTo("ASSIGNED");
    }

    @ParameterizedTest @ValueSource(strings={"CAPTURE_HELD","RELEASE_HELD"})
    void anExpiredHoldRacingItsAutomaticReleaseIsNeverCharged(String action) throws Exception {
        UUID id=endedEarly();
        env.sql.update("UPDATE taxido.payment_hold SET held_at=now()-interval '2 days',review_deadline=now()-interval '1 hour' WHERE booking_id=?",id);
        assertThat(row(admin.call("GET","/admin/operations/holds",null,200),id).get("stuck").asBoolean()).isTrue();
        assertThat(admin.call("GET","/admin/operations/overview",null,200).get("stuckHolds").asInt()).isPositive();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var released=pool.submit(()->{worker().runBatch();return null;});
            var decided=pool.submit(()->admin.send("POST","/admin/operations/rides/"+id+"/actions",
                    Map.of("action",action,"reason","Synthetic late decision"),UUID.randomUUID().toString(),false));
            released.get(25,TimeUnit.SECONDS);
            assertThat(decided.get(25,TimeUnit.SECONDS).statusCode()).isIn(action.equals("CAPTURE_HELD")?new Integer[]{409}:new Integer[]{200});
        }
        worker().runBatch();worker().runBatch();
        assertThat(operations(id,"CAPTURE")).isZero();
        assertThat(operations(id,"VOID")).isOne();
        assertThat(payment(id)).isEqualTo("VOIDED");
        assertThat(count(id,"sandbox_driver_earning")).isZero();
    }

    @Test void operationsAreForAdministratorsOnlyAndEveryActionIsAudited() throws Exception {
        UUID id=booking();assign(id,driver);
        env.client().call("GET","/admin/operations/overview",null,401);
        customer.call("GET","/admin/operations/overview",null,403);
        driver.client().call("GET","/admin/operations/rides",null,403);
        var cancel=Map.of("action","CANCEL","expectedStatus","ASSIGNED","reason","Synthetic operator reason");
        String target="/admin/operations/rides/"+id+"/actions",key=UUID.randomUUID().toString();
        customer.call("POST",target,cancel,403,key);
        driver.client().call("POST",target,cancel,403,key);
        assertThat(admin.send("POST",target,cancel,key,true).statusCode()).isEqualTo(403);
        admin.call("POST",target,cancel,400);
        admin.call("POST",target,Map.of("action","CANCEL","expectedStatus","ASSIGNED","reason"," "),400,key);
        assertThat(admin.call("GET","/admin/operations/overview",null,200).get("activeRides").asInt()).isPositive();
        assertThat(admin.call("GET","/admin/operations/rides?q="+driver.id(),null,200).get(0).get("bookingId").asString()).isEqualTo(id.toString());
        var listed=admin.call("GET","/admin/operations/rides?status=ASSIGNED&q="+id,null,200).get(0);
        assertThat(listed.get("customerPhone").asString()).isEqualTo("***002");

        var done=admin.call("POST",target,cancel,200,key);
        assertThat(done.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(admin.call("POST",target,cancel,200,key).get("replayed").asBoolean()).isTrue();
        assertThat(admin.call("POST",target,cancel,409,UUID.randomUUID().toString()).get("code").asString()).isEqualTo("BOOKING_STATE_CONFLICT");
        assertThat(operations(id,"VOID")).isOne();
        assertThat(events(id,"CANCEL")).isOne();
        var detail=admin.call("GET","/admin/operations/rides/"+id,null,200);
        assertThat(detail.get("timeline").size()).isGreaterThan(4);
        var audit=detail.get("audit");
        assertThat(audit.size()).isEqualTo(2);
        for(var row:audit) {
            assertThat(row.get("actorEmail").asString()).isEqualTo(env.adminEmail);
            assertThat(row.get("reason").asString()).isEqualTo("Synthetic operator reason");
            assertThat(row.get("previousState").asString()).isNotBlank();
            assertThat(row.has("correlationId")).isTrue();
        }
        var runtime=env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.operations_audit SET reason='forged'")).hasStackTraceContaining("permission denied");
        assertThatThrownBy(()->runtime.update("DELETE FROM taxido.operations_audit")).hasStackTraceContaining("permission denied");
        for(String view:List.of("incidents","payments?filter=VOIDED","audit")) admin.call("GET","/admin/operations/"+view,null,200);
    }

    @Test void twoOperatorActionsAndADriverCommandCannotBothWin() throws Exception {
        UUID id=started();
        String target="/admin/operations/rides/"+id+"/actions";
        var end=Map.of("action","END_STUCK_RIDE","expectedStatus","IN_PROGRESS","reason","Synthetic evidence","abortReason","OPERATIONAL_FAILURE");
        assertThat(admin.call("POST",target,end,409,UUID.randomUUID().toString()).get("code").asString()).isEqualTo("EVIDENCE_REQUIRED");
        admin.call("POST",target,Map.of("action","MARK_REVIEW","reason","Customer phoned support"),200,UUID.randomUUID().toString());
        var other=env.client();other.login(env.adminEmail);var second=env.client();second.login(driver.email());
        var codes=race(()->other.send("POST",target,end,UUID.randomUUID().toString(),false),
                ()->second.send("POST",path(id)+"/complete",null,null,false));
        assertThat(codes).containsExactlyInAnyOrder(200,409);
        assertThat(booking(id,"status")).isIn("ABORTED","COMPLETED");
        assertThat(events(id,"ABORT")+events(id,"COMPLETE")).isOne();
        assertThat(operations(id,"CAPTURE")+operations(id,"VOID")).isOne();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.operations_audit WHERE booking_id=? AND action='END_STUCK_RIDE'",Integer.class,id)).isEqualTo(2);
    }

    /** The server ignores silence it could not have heard, so each scenario watches from "now". */
    private RideWatch freshWatch() {
        return new RideWatch(env.app.getBean(eu.taxido.backend.operations.repository.OperationsRepository.class),
                env.app.getBean(eu.taxido.backend.operations.application.RideCommands.class),
                env.app.getBean(eu.taxido.backend.operations.application.RecoveryPolicy.class),java.time.Clock.systemUTC());
    }
    private List<String> incidents(UUID id) {return env.sql.queryForList("SELECT kind||':'||status FROM taxido.ride_incident WHERE booking_id=? ORDER BY kind",String.class,id);}
    private UUID started() throws Exception {
        UUID id=booking();assign(id,driver);
        RideDriveFixture.toPickup(env.sql,id);
        driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("POST",path(id)+"/start",null,200);
        RideDriveFixture.toDestination(env.sql,id);
        return id;
    }
    /** Started, asked to end early and completed half way: moved, but not where the ride was ordered to. */
    private UUID endedEarly() throws Exception {
        UUID id=booking();assign(id,driver);
        RideDriveFixture.toPickup(env.sql,id);
        driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("POST",path(id)+"/start",null,200);
        assertThat(env.sql.update("UPDATE taxido.driver_current_location SET latitude=48.1734,longitude=17.1734,"
                +"observed_at=(SELECT started_at+interval '1 millisecond' FROM taxido.booking WHERE id=?),"
                +"received_at=(SELECT started_at+interval '1 millisecond' FROM taxido.booking WHERE id=?) WHERE driver_id=?",id,id,driver.id())).isOne();
        customer.call("POST","/bookings/"+id+"/end-request",null,200);
        driver.client().call("POST",path(id)+"/complete",null,200);
        return id;
    }
    private static JsonNode row(JsonNode rows,UUID id) {
        for(var row:rows) if(row.get("bookingId").asString().equals(id.toString())) return row;
        throw new AssertionError("Hold not listed");
    }
    private Driver driver() throws Exception {
        var client=env.client();String key=UUID.randomUUID().toString().substring(0,8);
        String email="recovery-driver-"+key+"@example.test";UUID account=client.register(email);
        UUID id=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber",key.toUpperCase(java.util.Locale.ROOT),
                "brand","Synthetic","model","Recovery","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);
        admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);
        client.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        return new Driver(client,id,vehicle,email);
    }
    private UUID booking() throws Exception {
        var quote=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                "pickup",Map.of("latitude",48.1234,"longitude",17.1234),"dropoff",Map.of("latitude",48.2234,"longitude",17.2234)),201);
        return UUID.fromString(customer.cardBooking(quote.get("quoteId").asString(),UUID.randomUUID().toString()).get("bookingId").asString());
    }
    private UUID offer(UUID booking,Driver to) {return AutomaticOfferFixture.offer(env.app,booking,to.id()).offerId();}
    private UUID assign(UUID booking,Driver to) throws Exception {
        UUID offer=offer(booking,to);
        to.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,200);
        return offer;
    }
    private static String path(UUID id) {return "/drivers/me/bookings/"+id;}
    private GoPayLifecycle worker() {return env.app.getBean(GoPayLifecycle.class);}
    private String booking(UUID id,String column) {return env.sql.queryForObject("SELECT "+column+" FROM taxido.booking WHERE id=?",String.class,id);}
    private boolean online(Driver value) {return env.sql.queryForObject("SELECT online FROM taxido.driver_profile WHERE id=?",Boolean.class,value.id());}
    private int active(UUID id) {return env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id);}
    private String payment(UUID id) throws Exception {return customer.call("GET","/bookings/"+id+"/payment",null,200).get("status").asString();}
    private int count(UUID id,String table) {return env.sql.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE booking_id=?",Integer.class,id);}
    private int events(UUID id,String kind) {return env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation=?",Integer.class,id,kind);}
    private int operations(UUID id,String kind) {
        return env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=(SELECT payment_intent_id FROM taxido.booking WHERE id=?) AND kind=?",Integer.class,id,kind);
    }
    private void restart() {
        env.app.close();
        env.app=new SpringApplicationBuilder(TaxidoApplication.class).sources(GoPayTestConfiguration.class).profiles("local","test").run(env.runtimeArguments);
        env.origin="http://127.0.0.1:"+((WebServerApplicationContext)env.app).getWebServer().getPort();
    }
    private List<Integer> race(Callable<HttpResponse<String>> a,Callable<HttpResponse<String>> b) throws Exception {
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var ready=new CountDownLatch(2);
            var first=pool.submit(()->{ready.countDown();assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();return a.call().statusCode();});
            var second=pool.submit(()->{ready.countDown();assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();return b.call().statusCode();});
            return List.of(first.get(25,TimeUnit.SECONDS),second.get(25,TimeUnit.SECONDS));
        }
    }
}
