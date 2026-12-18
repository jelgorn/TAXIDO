package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import eu.taxido.backend.notifications.application.*;
import eu.taxido.backend.notifications.repository.PushRepository;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import org.junit.jupiter.api.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** Real AD03, booking/payment writes and V45 fan-out. Only the HTTP v1 endpoint is synthetic. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MobilePushCustomerIntegrationTest {
    private static final String CUSTOMER_APP="eu.taxido.customer.debug", DRIVER_APP="eu.taxido.mobile.debug";
    private static final String CUSTOMER_FID="c"+"f".repeat(21), DRIVER_FID="d"+"f".repeat(21);
    private final UUID installation=UUID.randomUUID(), customerContext=UUID.randomUUID(), driverContext=UUID.randomUUID();
    private final String proof=Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.SecureRandom.getSeed(32));
    private FcmHttpStub provider;
    private Ad03TestEnvironment fixture;
    private FullRideTestEnvironment env;
    private PushDelivery delivery;
    private UUID customerId,customerRegistration,driverRegistration;
    private String owner,driver,ownerEmail;

    @BeforeAll void configure() throws Exception {
        provider=new FcmHttpStub();
        fixture=new Ad03TestEnvironment(true,Md01ProviderConfiguration.class,
                "--taxido.notifications.push.enabled=true","--taxido.notifications.push.registration-enabled=true",
                "--taxido.notifications.push.driver-updates-enabled=true","--taxido.notifications.push.customer-registration-enabled=true",
                "--taxido.notifications.push.project-id="+FcmHttpStub.DRIVER_PROJECT,"--taxido.notifications.push.customer-project-id="+FcmHttpStub.CUSTOMER_PROJECT,
                "--taxido.notifications.push.encryption-key="+Base64.getEncoder().encodeToString(java.security.SecureRandom.getSeed(32)),
                "--taxido.notifications.push.poll-delay=PT1H","--md01.provider.endpoint="+provider.endpoint(),"--md01.provider.customer-endpoint="+provider.customerEndpoint(),
                "--taxido.bookings.search.timeout=PT24S","--taxido.dispatch.automatic.max-booking-attempts=1");
        env=fixture.env;
        delivery=env.app.getBean(PushDelivery.class);
        ownerEmail="ad03-customer-"+env.suffix+"@example.test";
        owner=login(ownerEmail).get("accessToken").asString();
        driver=login(fixture.b.email()).get("accessToken").asString();
        customerId=UUID.fromString(json(call("GET","/auth/me",null,owner)).get("accountId").asString());
        fixture.a.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
    }

    @AfterAll void close() {if(fixture!=null) fixture.close();if(provider!=null) provider.close();}

    @Test @Order(1) void rolesAppsCompaniesAndLiveFamiliesAreFenced() throws Exception {
        var customerPath="/customers/me/devices/"+installation;
        var driverPath="/drivers/me/devices/"+installation;
        var body=body(CUSTOMER_APP,CUSTOMER_FID,customerContext,true);
        fixture.customer.call("PUT",customerPath,body,403);
        assertThat(call("PUT",driverPath,body,owner).statusCode()).isEqualTo(403);
        assertThat(call("PUT",customerPath,body,login(env.adminEmail).get("accessToken").asString()).statusCode()).isEqualTo(403);
        assertThat(call("PUT",customerPath,body(DRIVER_APP,DRIVER_FID,customerContext,true),driver).statusCode()).isEqualTo(400);
        var dualRole=call("PUT",driverPath,body(DRIVER_APP,DRIVER_FID,driverContext,true),driver);
        assertThat(dualRole.statusCode()).isEqualTo(200);
        driverRegistration=uuid(json(dualRole),"registrationId");
        assertThat(call("PUT",customerPath,body(CUSTOMER_APP,DRIVER_FID,customerContext,true),driver).statusCode()).isEqualTo(409);
        var both=call("PUT",customerPath,body(CUSTOMER_APP,CUSTOMER_FID,UUID.randomUUID(),true),driver);
        assertThat(both.statusCode()).isEqualTo(200);
        assertThat(call("DELETE",customerPath,null,owner).statusCode()).isEqualTo(404);
        var rebound=call("PUT",customerPath,body,owner);
        assertThat(rebound.statusCode()).isEqualTo(200);
        assertThat(rebound.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(rebound.body()).doesNotContain(CUSTOMER_FID,proof,"accountId","driverId");
        customerRegistration=uuid(json(rebound),"registrationId");
        assertThat(json(rebound).propertyNames()).containsExactlyInAnyOrder("registrationId","generation","active");
        assertThat(customerRegistration).isEqualTo(uuid(json(both),"registrationId")).isNotEqualTo(driverRegistration);
        assertThat(json(rebound).get("generation").asLong()).isEqualTo(json(both).get("generation").asLong()+1);
        var registry=env.app.getBean(PushRepository.class);
        assertThat(registry.device(customerRegistration).orElseThrow().driver()).isNull();
        assertThat(registry.device(driverRegistration).orElseThrow().driver()).isEqualTo(fixture.b.id());
        try(var connection=env.app.getBean(javax.sql.DataSource.class).getConnection()) {
            assertThat(connection.getMetaData().getUserName()).isEqualTo("taxido_app");
        }
    }

    @Test @Order(2) void confirmedTransitionsAndPaymentDeliverOnlyTheirScopedHints() throws Exception {
        UUID booking=newBooking(),offer=offer(booking);
        expect(offer,"OFFER_AVAILABLE",driverRegistration,"ACCEPTED");
        command("POST","/drivers/me/offers/"+offer+"/accept",null,driver,200);
        expect(booking,"ASSIGNED",customerRegistration,"ACCEPTED");
        command("POST","/drivers/me/bookings/"+booking+"/arrive",ArrivalFixture.MANUAL,driver,200);
        expect(booking,"ARRIVED",customerRegistration,"ACCEPTED");
        command("POST","/drivers/me/bookings/"+booking+"/start",null,driver,200);
        expect(booking,"IN_PROGRESS",customerRegistration,"ACCEPTED");
        command("POST","/drivers/me/bookings/"+booking+"/complete",null,driver,200);
        command("POST","/drivers/me/bookings/"+booking+"/complete",null,driver,200);
        expect(booking,"COMPLETED",customerRegistration,"ACCEPTED");
        expect(booking,"DRIVER_RIDE_COMPLETED",driverRegistration,"ACCEPTED");
        verifyPayment(booking,"CAPTURED");
        expect(booking,"CAPTURED",customerRegistration,"ACCEPTED");
        assertThat(events(booking,"COMPLETED")).isOne();
        assertThat(events(booking,"CAPTURED")).isOne();
        assertThat(env.sql.queryForObject("""
                SELECT count(*) FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id
                WHERE e.booking_id=? AND ((e.driver_id IS NULL AND d.registration_id<>?) OR (e.driver_id IS NOT NULL AND d.registration_id<>?))
                """,Integer.class,booking,customerRegistration,driverRegistration)).isZero();
        command("GET","/bookings/"+booking,null,driver,404);
        command("GET","/drivers/me/offers/"+offer,null,owner,403);
    }

    @Test @Order(3) void terminalAndSupersededEventsAreFencedAndTransactional() throws Exception {
        UUID cancelled=newBooking(),withdrawn=offer(cancelled);
        command("POST","/bookings/"+cancelled+"/cancel",null,owner,200);
        expect(withdrawn,"OFFER_AVAILABLE",driverRegistration,"STALE");
        expect(withdrawn,"OFFER_UNAVAILABLE",driverRegistration,"ACCEPTED");
        expect(cancelled,"CANCELLED",customerRegistration,"ACCEPTED");
        verifyPayment(cancelled,"VOIDED");
        expect(cancelled,"VOIDED",customerRegistration,"ACCEPTED");

        UUID abort=newBooking(),selected=offer(abort);
        command("POST","/drivers/me/offers/"+selected+"/accept",null,driver,200);
        command("POST","/drivers/me/bookings/"+abort+"/abort",Map.of(
                "driverId",fixture.b.id(),"vehicleId",fixture.b.vehicle(),"reason","DRIVER_UNAVAILABLE"),driver,200);
        expect(abort,"ASSIGNED",customerRegistration,"STALE");
        expect(abort,"ABORTED",customerRegistration,"ACCEPTED");
        expect(abort,"DRIVER_RIDE_ABORTED",driverRegistration,"ACCEPTED");
        verifyPayment(abort,"VOIDED");
        expect(abort,"VOIDED",customerRegistration,"ACCEPTED");
        assertThat(events(abort,"VOIDED")).isOne();

        UUID expiring=newBooking(),expiredOffer=offer(expiring);
        var queues=env.app.getBean(PushEvents.class);
        var tx=new TransactionTemplate(env.app.getBean(PlatformTransactionManager.class));
        assertThatThrownBy(()->tx.executeWithoutResult(status->{
            queues.customerRide(PushEventType.ASSIGNED,expiring,customerId,Instant.now());
            throw new IllegalStateException("test rollback");
        })).hasMessage("test rollback");
        assertThat(events(expiring,"ASSIGNED")).isZero();
        await(()->"EXPIRED".equals(env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,expiredOffer)));
        expect(expiredOffer,"OFFER_AVAILABLE",driverRegistration,"EXPIRED");
        expect(expiredOffer,"OFFER_UNAVAILABLE",driverRegistration,"ACCEPTED");
        await(()->events(expiring,"EXPIRED")==1);
        expect(expiring,"EXPIRED",customerRegistration,"ACCEPTED");
    }

    @Test @Order(4) void generationChangesAndLogoutDiscardPendingCustomerDelivery() throws Exception {
        UUID id=newBooking(),offer=offer(id);
        command("POST","/drivers/me/offers/"+offer+"/accept",null,driver,200);
        var path="/customers/me/devices/"+installation;
        var old=env.app.getBean(PushRepository.class).device(customerRegistration).orElseThrow();
        var fid="e"+"f".repeat(21);var newContext=UUID.randomUUID();
        var rotated=command("PUT",path,body(CUSTOMER_APP,fid,newContext,true),owner,200);
        assertThat(rotated.get("generation").asLong()).isEqualTo(old.generation()+1);
        expect(id,"ASSIGNED",customerRegistration,"STALE");
        command("POST","/drivers/me/bookings/"+id+"/arrive",ArrivalFixture.MANUAL,driver,200);
        command("PUT",path,body(CUSTOMER_APP,fid,UUID.randomUUID(),false),owner,200);
        expect(id,"ARRIVED",customerRegistration,"STALE");
        var successor=login(ownerEmail);
        var current=successor.get("accessToken").asString();
        command("PUT",path,body(CUSTOMER_APP,fid,UUID.randomUUID(),true),current,200);
        assertThat(call("DELETE",path,null,owner).statusCode()).isEqualTo(404);
        command("POST","/drivers/me/bookings/"+id+"/abort",Map.of(
                "driverId",fixture.b.id(),"vehicleId",fixture.b.vehicle(),"reason","DRIVER_UNAVAILABLE"),driver,200);
        command("POST","/auth/logout",Map.of("refreshToken",successor.get("refreshToken").asString()),null,204);
        expect(id,"ABORTED",customerRegistration,"STALE");
        assertThat(call("PUT",path,body(CUSTOMER_APP,fid,newContext,true),current).statusCode()).isEqualTo(401);
    }

    private int events(UUID booking,String type) {
        return env.sql.queryForObject("SELECT count(*) FROM taxido.push_event WHERE booking_id=? AND event_type=?",Integer.class,booking,type);
    }
    private void expect(UUID subject,String type,UUID registration,String terminal) throws Exception {
        String subjectColumn=type.startsWith("OFFER_")?"e.offer_id":"e.booking_id";
        await(()->{
            delivery.processOne();
            return env.sql.queryForList("""
                    SELECT d.status FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id
                    WHERE %s=? AND e.event_type=? AND d.registration_id=?
                    """.formatted(subjectColumn),String.class,subject,type,registration).equals(List.of(terminal));
        });
        if(terminal.equals("ACCEPTED")) {
            boolean customer=registration.equals(customerRegistration);
            var matches=provider.requests.stream().map(r->r.get("message"))
                    .filter(m->m.get("data").get("eventType").asString().equals(type) && m.get("data")
                            .path(type.startsWith("OFFER_")?"offerId":"bookingId").asString().equals(subject.toString())).toList();
            assertThat(matches).hasSize(1);
            assertThat(matches.getFirst().get("fid").asString()).isEqualTo(customer?CUSTOMER_FID:DRIVER_FID);
            assertThat(matches.getFirst().get("data").get("contextId").asString()).isEqualTo((customer?customerContext:driverContext).toString());
        }
    }
    private void verifyPayment(UUID booking,String outcome) throws Exception {
        var worker=env.app.getBean(GoPayLifecycle.class);
        await(()->{worker.runBatch();return outcome.equals(env.sql.queryForObject(
                "SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking));});
        var providerId=env.sql.queryForObject("""
                SELECT p.provider_payment_id FROM taxido.gopay_payment p JOIN taxido.payment_intent i ON i.id=p.intent_id
                WHERE i.booking_id=?
                """,String.class,booking);
        for(int repeat=0;repeat<2;repeat++)
            assertThat(call("GET","/payments/gopay/notifications?id="+providerId,null,null).statusCode()).isEqualTo(200);
        worker.runBatch();
    }
    private UUID newBooking() throws Exception {
        var received=env.sql.queryForObject("SELECT received_at FROM taxido.driver_current_location WHERE driver_id=?",
                java.sql.Timestamp.class,fixture.b.id());
        if(received.toInstant().isBefore(Instant.now().minusSeconds(5))) fixture.gps(fixture.b,48.1235,17.1235);
        return fixture.booking();
    }
    private UUID offer(UUID booking) throws Exception {
        await(()->fixture.offers(booking)==1);
        return env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=?",UUID.class,booking);
    }
    private void await(java.util.function.BooleanSupplier ready) throws Exception {
        long end=System.nanoTime()+Duration.ofSeconds(35).toNanos();
        do {if(ready.getAsBoolean()) return;Thread.sleep(40);} while(System.nanoTime()<end);
        fail("Controlled push condition did not complete");
    }
    private Map<String,Object> body(String app,String fid,UUID context,boolean enabled) {
        return Map.of("applicationId",app,"environment","test","contextId",context,"firebaseInstallationId",fid,
                "notificationsEnabled",enabled,"installationSecret",proof);
    }
    private JsonNode login(String email) throws Exception {
        return command("POST","/auth/login",Map.of("email",email,"password",env.password),null,200);
    }
    private JsonNode command(String verb,String path,Object body,String bearer,int status) throws Exception {
        var response=call(verb,path,body,bearer);
        assertThat(response.statusCode()).as("%s %s",verb,path.replaceAll("[a-f0-9-]{36}","{id}")).isEqualTo(status);
        return status==204?null:json(response);
    }
    private HttpResponse<String> call(String verb,String path,Object body,String bearer) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(env.origin+"/api/v1"+path)).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json");
        if(bearer!=null) request.header("Authorization","Bearer "+bearer);
        return env.http.send(request.method(verb,body==null?HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode json(HttpResponse<String> response) {return env.mapper.readTree(response.body());}
    private UUID uuid(JsonNode json,String key) {return UUID.fromString(json.get(key).asString());}
}
