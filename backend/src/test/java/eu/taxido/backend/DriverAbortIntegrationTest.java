package eu.taxido.backend;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.dispatch.application.AutomaticOfferFixture;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DriverAbortIntegrationTest {
    private FullRideTestEnvironment env;
    private FullRideTestEnvironment.Client admin,customer;
    private Driver driver;
    private record Driver(FullRideTestEnvironment.Client client,UUID id,UUID vehicle,String email) {
        Map<String,?> request() {return Map.of("driverId",id,"vehicleId",vehicle,"reason","VEHICLE_BREAKDOWN");}
    }

    @BeforeAll void start() throws Exception {
        env=new FullRideTestEnvironment("i19",GoPayTestConfiguration.class,"--taxido.earnings.sandbox.enabled=true",
                "--taxido.earnings.sandbox.activation-at=2026-01-01T00:00:00Z","--taxido.earnings.sandbox.policy-version=1","--taxido.earnings.sandbox.activation-reference=CONTROLLED_ABORT_ONLY");
        admin=env.client();admin.login(env.adminEmail);
    }
    @AfterAll void stop() {if(env!=null)env.close();}
    @BeforeEach void setup() throws Exception {
        forgetLoginAttempts();driver=driver();
        // A fresh Customer per test: checkout admission is limited per account.
        customer=env.client();customer.register("abort-customer-"+UUID.randomUUID().toString().substring(0,8)+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Abort","phoneNumber","+421900000001"),201);
    }
    private void forgetLoginAttempts() {env.sql.update("DELETE FROM taxido.identity_rate_limit");}

    @ParameterizedTest @ValueSource(booleans={false,true})
    void originalReceiptReplaysWithoutTouchingTheNextRide(boolean arrived) throws Exception {
        UUID first=booking();var offer=assign(first);
        if(arrived) driver.client().call("POST",path(first)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("GET",path(first)+"/arrival-start-status",null,404);
        var receipt=abort(first,200);
        assertThat(receipt.get("bookingId").asString()).isEqualTo(first.toString());
        assertThat(receipt.get("driverId").asString()).isEqualTo(driver.id().toString());
        assertThat(receipt.get("vehicleId").asString()).isEqualTo(driver.vehicle().toString());
        assertThat(receipt.get("reason").asString()).isEqualTo("VEHICLE_BREAKDOWN");
        assertThat(receipt.get("status").asString()).isEqualTo("ABORTED");
        assertAborted(first,true);
        var owner=customer.call("GET","/bookings/"+first,null,200);
        assertThat(owner.get("abortedByDriver").asBoolean()).isTrue();
        assertThat(owner.get("abortedAt")).isEqualTo(receipt.get("abortedAt"));
        assertThat(owner.get("payment").get("status").asString()).isEqualTo("AUTHORIZED");
        driver.client().call("GET","/drivers/me/active-booking",null,404);
        driver.client().call("GET","/drivers/me/active-booking/customer-contact",null,404);
        driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,409);
        driver.client().call("POST",path(first)+"/start",null,404);
        driver.client().call("POST",path(first)+"/complete",null,409);
        var peer=driver();
        peer.client().call("POST",path(first)+"/abort",peer.request(),404);
        peer.client().call("GET",path(first)+"/abort",null,404);
        peer.client().call("GET",path(first)+"/arrival-start-status",null,404);
        customer.call("GET",path(first)+"/arrival-start-status",null,403);
        env.client().call("GET",path(first)+"/arrival-start-status",null,401);
        customer.call("GET",path(first)+"/abort",null,403);
        driver.client().call("POST",path(first)+"/abort",
                Map.of("driverId",driver.id(),"vehicleId",driver.vehicle(),"reason","SAFETY_INCIDENT"),409);
        if(arrived) restart();
        UUID second=booking();assign(second);
        assertArrivalStartStatus(first,"ABORTED",arrived,false);
        assertThat(events(first,"ARRIVE")).isEqualTo(arrived?1:0);
        assertThat(events(first,"START")).isZero();
        assertThat(driver.client().call("GET","/drivers/me/active-booking",null,200).get("bookingId").asString())
                .isEqualTo(second.toString());
        assertThat(driver.client().call("GET",path(first)+"/abort",null,200)).isEqualTo(receipt);
        assertThat(abort(first,200)).isEqualTo(receipt);
        assertAborted(first,true);
        assertThat(status(second)).isEqualTo("ASSIGNED");
        driver.client().call("POST",path(second)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("POST",path(second)+"/start",null,200);
        abort(second,409);
        ArrivalFixture.atDropoff(env.sql,second,java.time.Instant.now());
        driver.client().call("POST",path(second)+"/complete",null,200);
        abort(second,409);
        admin.call("POST","/admin/drivers/"+peer.id()+"/vehicle-assignments/current/end",null,204);
        admin.call("POST","/admin/drivers/"+driver.id()+"/vehicle-assignments/current/end",null,204);
        admin.call("POST","/admin/drivers/"+driver.id()+"/vehicle-assignments",Map.of("vehicleId",peer.vehicle()),201);
        UUID third=booking();assign(third);
        var active=driver.client().call("GET","/drivers/me/active-booking",null,200);
        assertThat(active.get("bookingId").asString()).isEqualTo(third.toString());
        assertThat(active.get("vehicleId").asString()).isEqualTo(peer.vehicle().toString());
        assertArrivalStartStatus(second,"COMPLETED",true,true);
        assertThat(events(second,"ARRIVE")).isEqualTo(1);
        assertThat(events(second,"START")).isEqualTo(1);
        assertThat(status(third)).isEqualTo("ASSIGNED");
        worker().runBatch();
        assertThat(payment(first)).isEqualTo("VOIDED");
        assertThat(payment(second)).isEqualTo("CAPTURED");
        assertThat(count(second,"sandbox_driver_earning")).isEqualTo(1);
        assertThat(operations(second,"REFUND")).isZero();
        assertThat(operations(second,"VOID")).isZero();
        assertThat(operations(first,"VOID")).isEqualTo(1);
        assertThat(count(first,"sandbox_driver_earning")).isZero();
    }

    private void assertArrivalStartStatus(UUID booking,String status,boolean arrival,boolean start) throws Exception {
        var result=driver.client().call("GET",path(booking)+"/arrival-start-status",null,200);
        assertThat(result.get("bookingId").asString()).isEqualTo(booking.toString());
        assertThat(result.get("driverId").asString()).isEqualTo(driver.id().toString());
        assertThat(result.get("vehicleId").asString()).isEqualTo(driver.vehicle().toString());
        assertThat(result.get("status").asString()).isEqualTo(status);
        assertThat(result.get("arrivalConfirmed").asBoolean()).isEqualTo(arrival);
        assertThat(result.get("startConfirmed").asBoolean()).isEqualTo(start);
    }

    @Test void originalCancelWinsAgainstLateAcceptAndHasOneVoid() throws Exception {
        UUID id=booking();UUID offer=offer(id);
        var cancel=customer.call("POST","/bookings/"+id+"/cancel",null,200);
        assertThat(cancel.get("status").asString()).isEqualTo("CANCELLED");
        driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,409);
        customer.call("POST","/bookings/"+id+"/cancel",null,200);
        assertThat(events(id,"CANCEL")).isEqualTo(1);
        assertThat(count(id,"dispatch_capacity_reservation")).isZero();
        assertThat(operations(id,"VOID")).isEqualTo(1);
        worker().runBatch();
        assertThat(payment(id)).isEqualTo("VOIDED");
        assertThat(count(id,"sandbox_driver_earning")).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"arrive","start","abort"})
    void competingCommandsObserveTheLockedWinner(String action) throws Exception {
        UUID id=booking();assign(id);
        if(action.equals("start"))driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        var second=env.client();second.login(driver.email());
        var codes=race(()->driver.client().send("POST",path(id)+"/abort",driver.request(),null,false),
                ()->second.send("POST",path(id)+"/"+action,action.equals("abort")?driver.request():ArrivalFixture.body(action,null),null,false));
        if(action.equals("abort"))assertThat(codes).containsExactly(200,200);
        if(status(id).equals("ABORTED")) {
            assertThat(codes.getFirst()).isEqualTo(200);
            assertAborted(id,true);
            if(action.equals("start"))assertThat(codes.getLast()).isEqualTo(404);
        } else {
            assertThat(action).isEqualTo("start");
            assertThat(codes).containsExactly(409,200);
            assertThat(status(id)).isEqualTo("IN_PROGRESS");
            assertThat(events(id,"ABORT")).isZero();
            assertThat(count(id,"dispatch_capacity_release_audit")).isZero();
            assertThat(operations(id,"VOID")).isZero();
        }
    }

    @Test void invalidIdentityAndFailedReleaseAuditRollBackBookingAndPayment() throws Exception {
        UUID id=booking();assign(id);
        driver.client().call("POST",path(id)+"/abort",Map.of("driverId",driver.id(),"vehicleId",UUID.randomUUID(),"reason","VEHICLE_BREAKDOWN"),409);
        driver.client().call("POST",path(id)+"/abort",Map.of("driverId",driver.id(),"vehicleId",driver.vehicle(),"reason","OTHER"),400);
        env.sql.execute("""
                CREATE FUNCTION taxido.test_reject_abort_release() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'isolated release fault'; END $$;
                CREATE TRIGGER test_abort_release_failure BEFORE INSERT ON taxido.dispatch_capacity_release_audit
                FOR EACH ROW WHEN (NEW.reason_code='RIDE_ABORTED') EXECUTE FUNCTION taxido.test_reject_abort_release()
                """);
        try {abort(id,503);}
        finally {env.sql.execute("DROP TRIGGER test_abort_release_failure ON taxido.dispatch_capacity_release_audit; DROP FUNCTION taxido.test_reject_abort_release()");}
        assertThat(status(id)).isEqualTo("ASSIGNED");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,id)).isEqualTo("ACTIVE");
        assertThat(events(id,"ABORT")).isZero();
        assertThat(operations(id,"VOID")).isZero();
        driver.client().call("GET",path(id)+"/abort",null,404);
        abort(id,200);assertAborted(id,true);
    }

    @Test void uncertainCaptureBlocksCompetingVoidOrRefundAndKeepsReview() throws Exception {
        UUID id=booking();assign(id);
        UUID intent=env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,id);
        var operations=env.app.getBean(GoPayOperationRepository.class);
        var runtime=env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        byte[] key=MessageDigest.getInstance("SHA-256").digest(("CAPTURE:"+intent).getBytes(StandardCharsets.UTF_8));
        new TransactionTemplate(env.app.getBean(PlatformTransactionManager.class)).executeWithoutResult(tx->{
            operations.enqueue(intent,"CAPTURE",operations.provider(intent,true).cents(),null,key,null);
            UUID operation=runtime.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",UUID.class,intent);
            operations.finish(operations.claim(operations.operation(operation,true).orElseThrow()),"UNKNOWN");
        });
        var provider=env.app.getBean(GoPayPaymentGateway.class);clearInvocations(provider);
        abort(id,200);assertAborted(id,false);
        assertThat(customer.call("GET","/bookings/"+id+"/payment",null,200).get("reconciliation").asString()).isEqualTo("REVIEW");
        worker().runBatch();
        verify(provider,never()).voidAuthorization(anyString());
        verify(provider,never()).capture(anyString());
        verify(provider,never()).refund(anyString(),anyLong());
        assertThat(operations(id,"CAPTURE")).isEqualTo(1);
        assertThat(operations(id,"REFUND")).isZero();
    }

    @Test void startedRideEndsOnlyAsConfirmedIncidentAndReleasesTheCardHoldWithoutCapture() throws Exception {
        env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
        UUID id=started();
        abort(id,409);
        assertThat(status(id)).isEqualTo("IN_PROGRESS");
        var receipt=driver.client().call("POST",path(id)+"/abort",incident(),200);
        assertIncident(id,"DRIVER");
        var owner=customer.call("GET","/bookings/"+id,null,200);
        assertThat(owner.get("status").asString()).isEqualTo("ABORTED");
        assertThat(owner.get("startedAt")).isNotNull();
        assertThat(owner.has("abortedByDriver")).isFalse();
        assertThat(owner.get("payment").get("status").asString()).isEqualTo("AUTHORIZED");
        for(String type:List.of("booking.changed","ride.changed"))
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.realtime_event WHERE aggregate_id=? AND event_type=? AND occurred_at=(SELECT aborted_at FROM taxido.booking WHERE id=?)",
                    Integer.class,id,type,id)).isEqualTo(1);
        driver.client().call("POST",path(id)+"/complete",null,409);
        driver.client().call("GET","/drivers/me/active-booking",null,404);
        worker().runBatch();worker().runBatch();
        assertIncident(id,"DRIVER");
        assertThat(payment(id)).isEqualTo("VOIDED");
        // The replay is the original receipt and never touches availability the Driver has since chosen.
        driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        assertThat(driver.client().call("POST",path(id)+"/abort",incident(),200)).isEqualTo(receipt);
        assertThat(online(driver)).isTrue();
        UUID next=booking();assign(next);
        assertThat(status(next)).isEqualTo("ASSIGNED");
    }

    @Test void failedIncidentReleaseRollsEverythingBack() throws Exception {
        UUID id=started();
        env.sql.execute("""
                CREATE FUNCTION taxido.test_reject_abort_release() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'isolated release fault'; END $$;
                CREATE TRIGGER test_abort_release_failure BEFORE INSERT ON taxido.dispatch_capacity_release_audit
                FOR EACH ROW WHEN (NEW.reason_code='RIDE_ABORTED') EXECUTE FUNCTION taxido.test_reject_abort_release()
                """);
        try {
            driver.client().call("POST",path(id)+"/abort",incident(),503);
            operatorAbort(id,"IN_PROGRESS",key(),503);
        } finally {env.sql.execute("DROP TRIGGER test_abort_release_failure ON taxido.dispatch_capacity_release_audit; DROP FUNCTION taxido.test_reject_abort_release()");}
        assertUntouched(id);
    }

    @Test void reallyPaidStartedRideStaysBlocked() throws Exception {
        UUID id=started();
        try(var connection=java.sql.DriverManager.getConnection(env.postgres.getJdbcUrl(),env.postgres.getUsername(),env.postgres.getPassword());
                var statement=connection.createStatement()) {
            statement.execute("SET session_replication_role=replica");
            statement.execute("UPDATE taxido.gopay_payment SET environment='PRODUCTION',checkout_url='https://gate.gopay.cz/isolated' "
                    +"WHERE intent_id=(SELECT payment_intent_id FROM taxido.booking WHERE id='"+id+"')");
        }
        assertThat(driver.client().call("POST",path(id)+"/abort",incident(),409).get("code").asString()).isEqualTo("INCIDENT_SETTLEMENT_UNAVAILABLE");
        assertThat(operatorAbort(id,"IN_PROGRESS",key(),409).get("code").asString()).isEqualTo("INCIDENT_SETTLEMENT_UNAVAILABLE");
        assertThat(status(id)).isEqualTo("IN_PROGRESS");
        assertThat(events(id,"ABORT")).isZero();
        assertThat(online(driver)).isTrue();
    }

    @Test void operatorEndsTheRideOfASuspendedDriverExactlyOnce() throws Exception {
        UUID id=started();String key=key();
        Map<String,?> body=Map.of("expectedStatus","IN_PROGRESS","reason","OPERATIONAL_FAILURE","note","Synthetic operator note");
        String target="/admin/bookings/"+id+"/incident-abort";
        env.client().call("POST",target,body,403,key);
        customer.call("POST",target,body,403,key);
        driver.client().call("POST",target,body,403,key);
        admin.call("POST",target,body,400);
        admin.call("POST",target,Map.of("expectedStatus","IN_PROGRESS","reason","OTHER","note"," "),400,key);
        assertThat(admin.send("POST",target,body,key,true).statusCode()).isEqualTo(403);
        operatorAbort(id,"ARRIVED",key,409);
        assertUntouched(id);
        admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Synthetic suspension"),200);
        driver.client().call("POST",path(id)+"/abort",incident(),409);
        var receipt=admin.call("POST",target,body,200,key);
        assertIncident(id,"ADMIN");
        assertThat(env.sql.queryForObject("SELECT note FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ABORT'",String.class,id))
                .isEqualTo("Synthetic operator note");
        assertThat(admin.call("POST",target,body,200,key)).isEqualTo(receipt);
        assertThat(admin.call("POST",target,body,409,key()).get("code").asString()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(events(id,"ABORT")).isEqualTo(1);
        assertThat(customer.call("GET","/bookings/"+id,null,200).has("abortedByDriver")).isFalse();
    }

    @Test void operatorReleasesAnUnstartedRideWithTheUsualVoidAndOneKeyPerRide() throws Exception {
        UUID id=booking();assign(id);String key=key();
        operatorAbort(id,"ASSIGNED",key,200);
        assertAbortedBy(id,"ADMIN");
        assertThat(operations(id,"VOID")).isEqualTo(1);
        assertThat(online(driver)).isFalse();
        driver.client().call("POST",path(id)+"/abort",driver.request(),409);
        driver.client().call("GET",path(id)+"/abort",null,404);
        driver=driver();
        UUID other=booking();assign(other);
        assertThat(operatorAbort(other,"ASSIGNED",key,409).get("code").asString()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(status(other)).isEqualTo("ASSIGNED");
    }

    @Test void runtimeRoleCannotForgeAnOperatorAbort() {
        var runtime=env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        UUID stranger=env.sql.queryForObject("SELECT account_id FROM taxido.driver_profile WHERE id=?",UUID.class,driver.id());
        assertThatThrownBy(()->runtime.update("""
                INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code,note)
                VALUES (?,?,'ABORT','IN_PROGRESS','ABORTED',?,now(),'ADMIN','OTHER','forged')
                """,UUID.randomUUID(),UUID.randomUUID(),stranger)).hasStackTraceContaining("active administrator");
    }

    @ParameterizedTest @ValueSource(strings={"driver","operator","operator-twice"})
    void completionAndIncidentRaceHasOneWinner(String path) throws Exception {
        for(int round=0;round<4;round++) {
            forgetLoginAttempts();if(round>0)driver=driver();
            UUID id=started();var second=env.client();second.login(driver.email());
            var operator=env.client();operator.login(env.adminEmail);String key=key();
            Map<String,?> body=Map.of("expectedStatus","IN_PROGRESS","reason","OTHER","note","Synthetic race");
            Callable<HttpResponse<String>> admin=()->operator.send("POST","/admin/bookings/"+id+"/incident-abort",body,key,false);
            Callable<HttpResponse<String>> first=path.equals("driver")
                    ?()->driver.client().send("POST",path(id)+"/abort",incident(),null,false):admin;
            var other=env.client();other.login(env.adminEmail);
            Callable<HttpResponse<String>> competing=path.equals("operator-twice")
                    ?()->other.send("POST","/admin/bookings/"+id+"/incident-abort",body,key,false)
                    :()->second.send("POST",path(id)+"/complete",null,null,false);
            var codes=race(first,competing);
            if(path.equals("operator-twice")) {
                assertThat(codes).containsExactly(200,200);
                assertIncident(id,"ADMIN");
            } else if(status(id).equals("ABORTED")) {
                assertThat(codes).containsExactly(200,409);
                assertIncident(id,path.equals("driver")?"DRIVER":"ADMIN");
            } else {
                assertThat(codes).containsExactly(409,200);
                assertThat(status(id)).isEqualTo("COMPLETED");
                assertThat(events(id,"ABORT")).isZero();
                assertThat(count(id,"dispatch_capacity_release_audit")).isEqualTo(1);
                assertThat(operations(id,"CAPTURE")).isEqualTo(1);
                assertThat(online(driver)).isTrue();
            }
        }
    }

    private UUID started() throws Exception {
        UUID id=booking();assign(id);
        driver.client().call("POST",path(id)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("POST",path(id)+"/start",null,200);
        ArrivalFixture.atDropoff(env.sql,id,java.time.Instant.now());
        return id;
    }
    private Map<String,?> incident() {return Map.of("driverId",driver.id(),"vehicleId",driver.vehicle(),"reason","SAFETY_INCIDENT","confirmIncident",true);}
    private JsonNode operatorAbort(UUID id,String expected,String key,int code) throws Exception {
        return admin.call("POST","/admin/bookings/"+id+"/incident-abort",
                Map.of("expectedStatus",expected,"reason","DRIVER_UNAVAILABLE","note","Synthetic operator note"),code,key);
    }
    private static String key() {return UUID.randomUUID().toString();}
    private boolean online(Driver value) {return env.sql.queryForObject("SELECT online FROM taxido.driver_profile WHERE id=?",Boolean.class,value.id());}
    private void assertUntouched(UUID id) {
        assertThat(status(id)).isEqualTo("IN_PROGRESS");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,id)).isEqualTo("ACTIVE");
        assertThat(events(id,"ABORT")).isZero();
        assertThat(count(id,"dispatch_capacity_release_audit")).isZero();
        assertThat(disposition(id)).isEqualTo("OPEN");
        assertThat(online(driver)).isTrue();
    }
    private String disposition(UUID id) {
        return env.sql.queryForObject("SELECT disposition FROM taxido.gopay_payment WHERE intent_id=(SELECT payment_intent_id FROM taxido.booking WHERE id=?)",String.class,id);
    }
    private void assertAbortedBy(UUID id,String actor) {
        assertThat(status(id)).isEqualTo("ABORTED");
        assertThat(events(id,"ABORT")).isEqualTo(1);
        assertThat(count(id,"dispatch_capacity_release_audit")).isEqualTo(1);
        assertThat(env.sql.queryForObject("""
                SELECT r.status='RELEASED' AND r.release_reason='RIDE_ABORTED' AND r.released_at=b.aborted_at
                    AND a.actor_type=? AND a.occurred_at=b.aborted_at AND b.completed_at IS NULL
                FROM taxido.booking b JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id
                    JOIN taxido.dispatch_capacity_release_audit a ON a.reservation_id=r.id WHERE b.id=?
                """,Boolean.class,actor,id)).isTrue();
        assertThat(count(id,"sandbox_driver_earning")).isZero();
        assertThat(count(id,"driver_earning")).isZero();
    }
    private void assertIncident(UUID id,String actor) {
        assertAbortedBy(id,actor);
        for(String kind:List.of("CAPTURE","REFUND"))assertThat(operations(id,kind)).isZero();
        assertThat(operations(id,"VOID")).isOne();
        assertThat(disposition(id)).isIn("VOID_REQUIRED","OPEN");
        assertThat(online(driver)).isFalse();
    }

    private void assertAborted(UUID id,boolean voidExpected) {
        assertThat(status(id)).isEqualTo("ABORTED");
        assertThat(events(id,"ABORT")).isEqualTo(1);
        assertThat(count(id,"dispatch_capacity_release_audit")).isEqualTo(1);
        assertThat(env.sql.queryForObject("""
                SELECT r.status='RELEASED' AND r.release_reason='RIDE_ABORTED'
                    AND r.released_at=b.aborted_at AND a.actor_type='DRIVER' AND a.occurred_at=b.aborted_at
                FROM taxido.booking b JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id
                    JOIN taxido.dispatch_capacity_release_audit a ON a.reservation_id=r.id WHERE b.id=?
                """,Boolean.class,id)).isTrue();
        assertThat(operations(id,"VOID")).isEqualTo(voidExpected?1:0);
        assertThat(count(id,"sandbox_driver_earning")).isZero();
        assertThat(count(id,"driver_earning")).isZero();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void rideEvidenceSurvivesABackendRestartDuringTheRide(boolean moved) throws Exception {
        UUID ride=booking();assign(ride);
        driver.client().call("POST",path(ride)+"/arrive",ArrivalFixture.MANUAL,200);
        driver.client().call("POST",path(ride)+"/start",null,200);
        restart();
        // Without movement the position recorded before the restart still shows the Driver at the pickup.
        if(moved) env.sql.update("DELETE FROM taxido.driver_current_location WHERE driver_id=?",driver.id());
        driver.client().call("POST",path(ride)+"/complete",null,200);
        worker().runBatch();worker().runBatch();
        assertThat(payment(ride)).isEqualTo(moved?"CAPTURED":"AUTHORIZED");
        assertThat(count(ride,"payment_capture_hold")).isEqualTo(moved?0:1);
        assertThat(count(ride,"sandbox_driver_earning")).isEqualTo(1);
    }
    private Driver driver() throws Exception {
        var client=env.client();String key=UUID.randomUUID().toString().substring(0,8);
        String email="abort-driver-"+key+"@example.test";UUID account=client.register(email);
        UUID id=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber",key.toUpperCase(java.util.Locale.ROOT),
                "brand","Synthetic","model","Abort","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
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
    private UUID offer(UUID booking) {return AutomaticOfferFixture.offer(env.app,booking,driver.id()).offerId();}
    private UUID assign(UUID booking) throws Exception {
        UUID offer=offer(booking);
        driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,200);
        return offer;
    }
    private static String path(UUID id) {return "/drivers/me/bookings/"+id;}
    private JsonNode abort(UUID id,int code) throws Exception {return driver.client().call("POST",path(id)+"/abort",driver.request(),code);}
    private GoPayLifecycle worker() {return env.app.getBean(GoPayLifecycle.class);}
    private String status(UUID id) {return env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,id);}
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
