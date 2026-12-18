package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import eu.taxido.backend.notifications.application.*;
import eu.taxido.backend.notifications.infrastructure.RoutingCipher;
import eu.taxido.backend.notifications.repository.PushRepository;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** PostgreSQL 17.11/taxido_app + real AD03 scheduler + loopback FCM HTTP v1. No live Firebase. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MobilePushIntegrationTest {
    Ad03TestEnvironment fixture;
    FullRideTestEnvironment env;
    FcmHttpStub provider;
    PushRepository repository;
    PushDelivery delivery;
    TransactionTemplate tx;
    String bearer;
    UUID installation=UUID.randomUUID(),context=UUID.randomUUID(),registration;
    final String fid="c"+"a".repeat(21);
    final String installationSecret=Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.SecureRandom.getSeed(32));
    final List<UUID> searching=new ArrayList<>();
    @BeforeAll void start() throws Exception {
        provider=new FcmHttpStub();
        fixture=new Ad03TestEnvironment(true,Md01ProviderConfiguration.class,
                "--taxido.notifications.push.enabled=true",
                "--taxido.notifications.push.registration-enabled=true","--taxido.notifications.push.project-id=md01-isolated",
                "--taxido.notifications.push.encryption-key="+Base64.getEncoder().encodeToString(java.security.SecureRandom.getSeed(32)),
                "--taxido.notifications.push.poll-delay=PT1H","--md01.provider.endpoint="+provider.endpoint());
        env=fixture.env;repository=env.app.getBean(PushRepository.class);delivery=env.app.getBean(PushDelivery.class);
        tx=new TransactionTemplate(env.app.getBean(PlatformTransactionManager.class));
        fixture.a.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
        bearer=login(fixture.b.email());
        try(var connection=env.app.getBean(javax.sql.DataSource.class).getConnection()) {assertThat(connection.getMetaData().getUserName()).isEqualTo("taxido_app");}
    }
    @AfterAll void close() {if(fixture!=null) fixture.close();if(provider!=null) provider.close();}
    @AfterEach void cancelSearching() throws Exception {
        for(UUID booking:searching) fixture.customer.call("POST","/bookings/"+booking+"/cancel",null,200);
        searching.clear();
        provider.status=200;provider.retryAfter="";
    }
    String login(String email) throws Exception {
        return json(call("POST","/auth/login",Map.of("email",email,"password",env.password),null)).get("accessToken").asString();
    }
    HttpResponse<String> call(String method,String path,Object body,String token) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(env.origin+"/api/v1"+path)).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json");
        if(token!=null) request.header("Authorization","Bearer "+token);
        return env.http.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode json(HttpResponse<String> response) {return env.mapper.readTree(response.body());}
    Map<String,Object> body(String value,UUID ctx,boolean permission) {return Map.of("applicationId","eu.taxido.mobile.debug","environment","test","contextId",ctx,"firebaseInstallationId",value,"notificationsEnabled",permission,"installationSecret",installationSecret);}
    HttpResponse<String> register(UUID install,String value,UUID ctx,String token) throws Exception {return call("PUT","/drivers/me/devices/"+install,body(value,ctx,true),token);}
    @Test @Order(1) void mobileDriverOwnershipRotationLimitsAndRedaction() throws Exception {
        assertThat(register(installation,fid,context,null).statusCode()).isIn(401,403);
        for(String email:List.of(env.adminEmail,"ad03-customer-"+env.suffix+"@example.test")) assertThat(register(installation,fid,context,login(email)).statusCode()).isEqualTo(403);
        fixture.b.client().call("PUT","/drivers/me/devices/"+installation,body(fid,context,true),403);
        var first=register(installation,fid,context,bearer);assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(first.body()).doesNotContain(fid,installationSecret,"firebaseInstallationId","token","accountId");registration=UUID.fromString(json(first).get("registrationId").asString());
        assertThat(json(first).propertyNames()).containsExactlyInAnyOrder("registrationId","generation","active");
        long generation=json(first).get("generation").asLong();
        assertThat(json(register(installation,fid,context,bearer)).get("generation").asLong()).isEqualTo(generation);
        assertThat(register(UUID.randomUUID(),fid,context,bearer).statusCode()).isEqualTo(409);
        var invalid=new HashMap<>(body(fid,context,true));invalid.put("driverId",fixture.a.id());
        assertThat(call("PUT","/drivers/me/devices/"+installation,invalid,bearer).statusCode()).isEqualTo(400);
        assertThat(call("PUT","/drivers/me/devices/not-a-uuid",body(fid,context,true),bearer).statusCode()).isEqualTo(400);
        assertThat(register(installation,"wrong",context,bearer).statusCode()).isEqualTo(400);
        var wrongApp=new HashMap<>(body(fid,context,true));wrongApp.put("applicationId","eu.taxido.mobile");
        assertThat(call("PUT","/drivers/me/devices/"+installation,wrongApp,bearer).statusCode()).isEqualTo(400);
        var wrongEnvironment=new HashMap<>(body(fid,context,true));wrongEnvironment.put("environment","production");
        assertThat(call("PUT","/drivers/me/devices/"+installation,wrongEnvironment,bearer).statusCode()).isEqualTo(400);
        var forged=new HashMap<>(body(fid,context,true));forged.put("installationSecret","x".repeat(43));
        assertThat(call("PUT","/drivers/me/devices/"+installation,forged,login(fixture.a.email())).statusCode()).isEqualTo(409);
        assertThat(call("DELETE","/drivers/me/devices/"+installation,null,login(fixture.a.email())).statusCode()).isEqualTo(404);
        var rotated=register(installation,"d"+"b".repeat(21),context,bearer);assertThat(json(rotated).get("generation").asLong()).isEqualTo(generation+1);
        register(installation,fid,context,bearer);
        var stored=repository.device(registration).orElseThrow();
        assertThat(new String(stored.ciphertext(),java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain(fid);
        assertThat(env.app.getBean(RoutingCipher.class).decrypt(stored.ciphertext(),stored.id()+":"+stored.generation())).isEqualTo(fid);
        var extra=new ArrayList<UUID>();
        for(int i=0;i<4;i++) {UUID id=UUID.randomUUID();extra.add(id);assertThat(register(id,"c"+String.format("%021d",i),UUID.randomUUID(),bearer).statusCode()).isEqualTo(200);}
        assertThat(register(UUID.randomUUID(),"c"+"z".repeat(21),context,bearer).statusCode()).isEqualTo(409);
        for(UUID id:extra) assertThat(call("DELETE","/drivers/me/devices/"+id,null,bearer).statusCode()).isEqualTo(200);
    }
    UUID offer() throws Exception {
        gps();UUID booking=fixture.booking();searching.add(booking);
        await(()->env.sql.queryForObject("SELECT count(*) FROM taxido.push_event e JOIN taxido.dispatch_offer o ON e.offer_id=o.id WHERE o.booking_id=? AND e.event_type='OFFER_AVAILABLE'",Integer.class,booking)==1);
        UUID offer=env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?",UUID.class,booking,fixture.b.id());
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND actor_type='SYSTEM' AND reason_code='OFFER_CREATED'",Integer.class,offer)).isEqualTo(1);
        return offer;
    }
    void gps() throws Exception {
        var received=env.sql.queryForObject("SELECT received_at FROM taxido.driver_current_location WHERE driver_id=?",java.sql.Timestamp.class,fixture.b.id());
        if(received.toInstant().isBefore(Instant.now().minusSeconds(5))) fixture.gps(fixture.b,48.1235,17.1235);
    }
    String status(UUID offer) {return env.sql.queryForObject("SELECT d.status FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id WHERE e.offer_id=? AND e.event_type='OFFER_AVAILABLE' AND d.registration_id=?",String.class,offer,registration);}
    void drain(UUID offer) throws Exception {await(()->{delivery.processOne();return !Set.of("PENDING","CLAIMED").contains(status(offer));});}
    void cancel(UUID offer) throws Exception {
        UUID booking=env.sql.queryForObject("SELECT booking_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,offer);
        fixture.customer.call("POST","/bookings/"+booking+"/cancel",null,200);searching.remove(booking);
    }
    @Test @Order(2) void schedulerCommitsOneDurableEventAndSendingNeverReservesCapacity() throws Exception {
        int before=provider.requests.size();UUID offer=offer();UUID booking=searching.getLast();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,booking)).isZero();
        assertThat(status(offer)).isEqualTo("PENDING");drain(offer);assertThat(status(offer)).isEqualTo("ACCEPTED");
        assertThat(provider.requests.size()).isEqualTo(before+1);
        var data=provider.requests.getLast().get("message").get("data");
        assertThat(data.size()).isEqualTo(8);assertThat(data.get("offerId").asString()).isEqualTo(offer.toString());assertThat(data.get("contextId").asString()).isEqualTo(context.toString());
        assertThat(provider.requests.getLast().toString()).doesNotContain("latitude","longitude","phone","customer","price","Bearer");
        assertThat(call("GET","/drivers/me/offers/"+offer,null,bearer).statusCode()).isEqualTo(200);
        assertThat(call("POST","/drivers/me/offers/"+offer+"/accept",null,bearer).statusCode()).isEqualTo(200);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        for(String step:List.of("arrive","start","complete")) assertThat(call("POST","/drivers/me/bookings/"+booking+"/"+step,ArrivalFixture.body(step,null),bearer).statusCode()).isEqualTo(200);
        searching.remove(booking);
    }
    @Test @Order(3) void cancelledRevokedAndPermissionDeniedTargetsAreNotSent() throws Exception {
        int before=provider.requests.size();UUID offer=offer();UUID booking=searching.removeLast();
        fixture.customer.call("POST","/bookings/"+booking+"/cancel",null,200);drain(offer);assertThat(status(offer)).isEqualTo("STALE");
        UUID revoked=offer();call("DELETE","/drivers/me/devices/"+installation,null,bearer);drain(revoked);assertThat(status(revoked)).isEqualTo("STALE");
        cancel(revoked);
        call("PUT","/drivers/me/devices/"+installation,body(fid,context,false),bearer);
        UUID denied=offer();assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id WHERE e.offer_id=? AND e.event_type='OFFER_AVAILABLE'",Integer.class,denied)).isZero();
        assertThat(provider.requests.size()).isEqualTo(before);register(installation,fid,context,bearer);
    }
    @Test @Order(4) void rollbackAndReplayCannotCreateAnotherBusinessEvent() throws Exception {
        UUID offer=offer();
        assertThatThrownBy(()->tx.executeWithoutResult(transaction->{env.app.getBean(PushEvents.class).offerCreated(offer,fixture.b.id(),Instant.now().plusSeconds(10));throw new IllegalStateException("rollback");})).isInstanceOf(IllegalStateException.class);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",Integer.class,offer)).isEqualTo(1);
        tx.executeWithoutResult(transaction->env.app.getBean(PushEvents.class).offerCreated(offer,fixture.b.id(),Instant.now().plusSeconds(10)));
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",Integer.class,offer)).isEqualTo(1);
        cancel(offer);
        // The scheduler's real Dispatch transaction throws AFTER both INSERTs, before commit.
        Md01ProviderConfiguration.rolledBackOffer=null;Md01ProviderConfiguration.rollbackCreates=true;
        try {
            gps();UUID booking=fixture.booking();searching.add(booking);
            await(()->Md01ProviderConfiguration.rolledBackOffer!=null);
            UUID rolledBack=Md01ProviderConfiguration.rolledBackOffer;
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE id=?",Integer.class,rolledBack)).isZero();
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",Integer.class,rolledBack)).isZero();
        } finally {Md01ProviderConfiguration.rollbackCreates=false;}
    }
    @Test @Order(5) void quotaExpiryInvalidRegistrationAndBoundedCleanup() throws Exception {
        UUID quota=offer();provider.status=429;provider.retryAfter="61";drain(quota);
        assertThat(status(quota)).isEqualTo("EXPIRED");
        assertThat(env.sql.queryForObject("SELECT attempts FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id WHERE e.offer_id=? AND e.event_type='OFFER_AVAILABLE'",Integer.class,quota)).isEqualTo(1);
        cancel(quota);
        env.sql.update("UPDATE taxido.push_pacing SET next_send_at=clock_timestamp()");provider.status=404;
        UUID invalid=offer();drain(invalid);assertThat(status(invalid)).isEqualTo("TERMINAL");assertThat(repository.device(registration).orElseThrow().revoked()).isTrue();
        cancel(invalid);
        register(installation,fid,context,bearer);provider.status=200;
        UUID expired=offer();env.sql.update("UPDATE taxido.push_event SET expires_at=clock_timestamp()-interval '1 second' WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",expired);drain(expired);assertThat(status(expired)).isEqualTo("EXPIRED");
        env.sql.update("UPDATE taxido.push_event SET expires_at=clock_timestamp()-interval '8 days' WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",expired);
        delivery.cleanup();assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",Integer.class,expired)).isZero();
        assertThat(env.sql.queryForObject("SELECT has_table_privilege('taxido_app','taxido.push_event','DELETE')",Boolean.class)).isFalse();
        assertThat(env.sql.queryForObject("SELECT has_schema_privilege('taxido_app','taxido','CREATE')",Boolean.class)).isFalse();
    }
    @Test @Order(6) void twoJvmClaimsFenceOldOwnersAndCrashAfterAcceptanceAllowsOnlyTransportDuplicate() throws Exception {
        try(var peer=new Md01Peer(env,false)) {
            UUID offer=offer();
            var claimed=tx.execute(transaction->repository.claim(UUID.randomUUID(),Duration.ofSeconds(30))).orElseThrow();
            assertThat(peer.invoke("CLAIM").path("claim").isNull()).isTrue();
            env.sql.update("UPDATE taxido.push_delivery SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",claimed.id());
            var takeover=peer.invoke("CLAIM").get("claim");assertThat(takeover.get("generation").asLong()).isGreaterThan(claimed.generation());
            assertThat(repository.owned(claimed)).isFalse();
            tx.executeWithoutResult(transaction->repository.finish(claimed,"ACCEPTED","ACCEPTED",Duration.ZERO));assertThat(status(offer)).isEqualTo("CLAIMED");
            peer.invoke("RELEASE");cancel(offer);drain(offer);
        }
        try(var peer=new Md01Peer(env,true)) {
            UUID offer=offer();int before=provider.requests.size();
            peer.invoke("PROCESS");assertThat(peer.process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(peer.process.exitValue()).isEqualTo(72);
            assertThat(provider.requests.size()).isEqualTo(before+1);assertThat(status(offer)).isEqualTo("CLAIMED");
            env.sql.update("UPDATE taxido.push_delivery SET lease_until=clock_timestamp()-interval '1 second' WHERE event_id=(SELECT id FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE')",offer);
            drain(offer);assertThat(status(offer)).isEqualTo("ACCEPTED");assertThat(provider.requests.size()).isEqualTo(before+2);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE'",Integer.class,offer)).isEqualTo(1);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE id=?",Integer.class,offer)).isEqualTo(1);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=(SELECT booking_id FROM taxido.dispatch_offer WHERE id=?)",Integer.class,offer)).isZero();
        }
    }
    @Test @Order(7) void proofBoundAccountSwitchAndRevokedMobileFamilyStopOldRouting() throws Exception {
        UUID offer=offer();String other=login(fixture.a.email());UUID otherContext=UUID.randomUUID();
        var transferred=register(installation,fid,otherContext,other);
        assertThat(transferred.statusCode()).isEqualTo(200);assertThat(json(transferred).get("registrationId").asString()).isEqualTo(registration.toString());
        assertThat(repository.device(registration).orElseThrow().driver()).isEqualTo(fixture.a.id());drain(offer);assertThat(status(offer)).isEqualTo("STALE");cancel(offer);
        assertThat(call("DELETE","/drivers/me/devices/"+installation,null,bearer).statusCode()).isEqualTo(404);
        var login=json(call("POST","/auth/login",Map.of("email",fixture.b.email(),"password",env.password),null));bearer=login.get("accessToken").asString();
        assertThat(register(installation,fid,context,bearer).statusCode()).isEqualTo(200);
        UUID pending=offer();assertThat(call("POST","/auth/logout",Map.of("refreshToken",login.get("refreshToken").asString()),null).statusCode()).isEqualTo(204);
        drain(pending);assertThat(status(pending)).isEqualTo("STALE");cancel(pending);
        assertThat(register(installation,fid,context,bearer).statusCode()).isEqualTo(401);
        bearer=login(fixture.b.email());register(installation,fid,context,bearer);
        UUID suspended=offer();fixture.admin.call("POST","/admin/drivers/"+fixture.b.id()+"/suspend",Map.of("reason","MD01 isolated eligibility gate"),200);
        drain(suspended);assertThat(status(suspended)).isEqualTo("STALE");cancel(suspended);
        fixture.admin.call("POST","/admin/drivers/"+fixture.b.id()+"/approve",null,200);
        UUID account=repository.device(registration).orElseThrow().account();
        env.sql.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",account);
        try {assertThat(register(installation,fid,context,bearer).statusCode()).isEqualTo(403);}
        finally {env.sql.update("INSERT INTO taxido.identity_account_role(account_id,role) VALUES (?,'DRIVER')",account);}
        env.sql.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",account);
        try {assertThat(register(installation,fid,context,bearer).statusCode()).isEqualTo(401);}
        finally {env.sql.update("UPDATE taxido.identity_account SET state='ACTIVE' WHERE id=?",account);}
        env.sql.update("UPDATE taxido.mobile_device_registration SET last_seen_at=clock_timestamp()-interval '31 days' WHERE id=?",registration);
        delivery.cleanup();assertThat(repository.device(registration).orElseThrow().revoked()).isTrue();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.mobile_device_registration WHERE token_hash=? AND revoked_at IS NULL",Integer.class,env.app.getBean(RoutingCipher.class).hash(fid))).isZero();
    }
    @Test @Order(8) void acceptedOffersCredentialFailureTimeoutAndAttemptExhaustionStayBounded() throws Exception {
        fixture.b.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        register(installation,fid,context,bearer);int before=provider.requests.size();
        UUID accepted=offer();UUID booking=searching.getLast();
        assertThat(call("POST","/drivers/me/offers/"+accepted+"/accept",null,bearer).statusCode()).isEqualTo(200);
        drain(accepted);assertThat(status(accepted)).isEqualTo("STALE");assertThat(provider.requests.size()).isEqualTo(before);
        for(String step:List.of("arrive","start","complete")) call("POST","/drivers/me/bookings/"+booking+"/"+step,ArrivalFixture.body(step,null),bearer);
        searching.remove(booking);
        provider.status=400;UUID badPayload=offer();drain(badPayload);assertThat(status(badPayload)).isEqualTo("TERMINAL");
        assertThat(repository.device(registration).orElseThrow().revoked()).isFalse();
        assertThat(env.sql.queryForObject("SELECT next_send_at<clock_timestamp()+interval '1 second' FROM taxido.push_pacing WHERE id=1",Boolean.class)).isTrue();cancel(badPayload);
        UUID credentials=offer();provider.status=401;drain(credentials);assertThat(status(credentials)).isEqualTo("TERMINAL");
        assertThat(repository.device(registration).orElseThrow().revoked()).isFalse();cancel(credentials);
        UUID queued=offer();delivery.processOne();assertThat(status(queued)).isEqualTo("PENDING");
        assertThat(env.sql.queryForObject("SELECT attempts FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id WHERE e.offer_id=? AND e.event_type='OFFER_AVAILABLE'",Integer.class,queued)).isZero();
        // Fault injection changes queue metadata only, never offer TTL or business state.
        env.sql.update("UPDATE taxido.push_pacing SET next_send_at=clock_timestamp()");provider.status=200;provider.delay=3000;
        env.sql.update("UPDATE taxido.push_delivery SET next_attempt_at=clock_timestamp() WHERE event_id=(SELECT id FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE')",queued);
        assertThat(delivery.processOne()).isTrue();assertThat(status(queued)).isEqualTo("PENDING");
        assertThat(env.sql.queryForObject("SELECT next_attempt_at>clock_timestamp()+interval '8 seconds' FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id WHERE e.offer_id=? AND e.event_type='OFFER_AVAILABLE'",Boolean.class,queued)).isTrue();
        int afterTimeout=provider.requests.size();delivery.processOne();assertThat(provider.requests.size()).isEqualTo(afterTimeout);
        env.sql.update("UPDATE taxido.push_delivery SET attempts=5,next_attempt_at=clock_timestamp() WHERE event_id=(SELECT id FROM taxido.push_event WHERE offer_id=? AND event_type='OFFER_AVAILABLE')",queued);
        delivery.processOne();assertThat(status(queued)).isEqualTo("EXHAUSTED");provider.delay=0;
    }
    @Test @Order(9) void blockedPushSchedulerCannotBlockExistingApplicationJobs() throws Exception {
        var push=env.app.getBean("pushScheduler",org.springframework.scheduling.TaskScheduler.class);
        var application=env.app.getBean("taskScheduler",org.springframework.scheduling.TaskScheduler.class);
        assertThat(push).isNotSameAs(application);
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var ran=new java.util.concurrent.CountDownLatch(1);
        push.schedule(()->{entered.countDown();try {release.await(5,java.util.concurrent.TimeUnit.SECONDS);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}},Instant.now());
        try {
            assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();application.schedule(ran::countDown,Instant.now());
            assertThat(ran.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } finally {release.countDown();}
    }
    static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long end=System.nanoTime()+Duration.ofSeconds(15).toNanos();
        while(System.nanoTime()<end) {if(condition.getAsBoolean()) return;Thread.sleep(30);}
        throw new AssertionError("MD01 bounded condition deadline");
    }
}
