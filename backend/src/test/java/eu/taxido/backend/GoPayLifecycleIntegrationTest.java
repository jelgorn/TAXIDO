package eu.taxido.backend;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.application.PaymentException;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GoPayLifecycleIntegrationTest {
    static FullRideTestEnvironment env;static FullRideTestEnvironment.Client customer,other,admin;
    static GoPayLifecycle worker;static final MutableClock CLOCK=new MutableClock();
    static final Map<String,GoPayPaymentGateway.Payment> PAYMENTS=new ConcurrentHashMap<>();
    static final AtomicLong IDS=new AtomicLong(3000000000L);
    static volatile GoPayPaymentGateway.State state;static volatile boolean loseCreate,deferCapture;
    static volatile String loseMutation;
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {
        @Bean @Primary Clock paymentClock() {return CLOCK;}
        @Bean @Primary eu.taxido.backend.bookings.repository.BookingRepository bindingRepository(org.springframework.jdbc.core.JdbcTemplate jdbc,tools.jackson.databind.ObjectMapper mapper) {return spy(new eu.taxido.backend.bookings.repository.BookingRepository(jdbc,mapper));}
        @Bean @Primary GoPayConfiguration paymentConfiguration() {
            var config=mock(GoPayConfiguration.class);when(config.enabled()).thenReturn(true);when(config.environment()).thenReturn("SANDBOX");when(config.merchantGoId()).thenReturn(1234567890L);return config;
        }
        @Bean @Primary PaymentService enabledTestPayments(eu.taxido.backend.payments.repository.PaymentRepository repository,eu.taxido.backend.bookings.application.BookingPaymentAccess bookings,eu.taxido.backend.identity.application.IdentityAccountAccess accounts,eu.taxido.backend.payments.repository.GoPayOperationRepository operations,GoPayConfiguration config) {
            var service=spy(new PaymentService(repository,bookings,accounts,operations,config));doReturn(true).when(service).cardEnabled();return service;
        }
        @Bean @Primary GoPayPaymentGateway controlledProvider() {
            var gateway=mock(GoPayPaymentGateway.class);
            when(gateway.create(any(),anyLong(),anyString())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                String id=Long.toString(IDS.incrementAndGet());UUID order=call.getArgument(0);long cents=call.getArgument(1);
                var payment=new GoPayPaymentGateway.Payment(id,order,cents,"EUR",GoPayPaymentGateway.State.CREATED,URI.create("https://gw.sandbox.gopay.com/gw/v3/checkout?token=contract-test"));
                PAYMENTS.put(id,payment);
                if(loseCreate)throw new PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_OUTCOME_UNKNOWN","Test-only lost create response");
                return payment;
            });
            when(gateway.status(anyString(),any(),anyLong())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                var created=PAYMENTS.get((String)call.getArgument(0));assertThat(created).isNotNull();
                assertThat((UUID)call.getArgument(1)).isEqualTo(created.order());assertThat((Long)call.getArgument(2)).isEqualTo(created.amountCents());
                return new GoPayPaymentGateway.Payment(created.id(),created.order(),created.amountCents(),"EUR",state,created.checkoutUrl());
            });
            when(gateway.capture(anyString())).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();if(!deferCapture)state=GoPayPaymentGateway.State.PAID;return mutationReceipt("CAPTURE",call.getArgument(0));});
            when(gateway.voidAuthorization(anyString())).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();state=GoPayPaymentGateway.State.CANCELED;return mutationReceipt("VOID",call.getArgument(0));});
            when(gateway.refund(anyString(),anyLong())).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();state=GoPayPaymentGateway.State.REFUNDED;return mutationReceipt("REFUND",call.getArgument(0));});return gateway;
        }
    }
    static GoPayPaymentGateway.Receipt mutationReceipt(String kind,String id) {
        if(kind.equals(loseMutation))throw new PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_OUTCOME_UNKNOWN","Test-only lost mutation response");
        return new GoPayPaymentGateway.Receipt(id,GoPayPaymentGateway.Result.ACCEPTED);
    }
    static class MutableClock extends Clock {
        Instant time=Instant.now();public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return time;}
    }
    @BeforeAll static void start() throws Exception {
        env=new FullRideTestEnvironment("ad01",Configuration.class,"--taxido.test.gopay.fixture=false","--taxido.pricing.quote-ttl=PT90S","--taxido.earnings.demo.enabled=false");
        worker=env.app.getBean(GoPayLifecycle.class);customer=env.client();customer.register("gopay-customer-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","GoPay","lastName","Fixture","phoneNumber","+421900000001"),201);
        other=env.client();other.register("gopay-other-"+env.suffix+"@example.test");
        // Reuse an authenticated session without weakening the production login rate limit.
        admin=env.client();admin.login(env.adminEmail);
    }
    @AfterAll static void close() {if(env!=null)env.close();}
    @BeforeEach void resetFixture() {
        env.sql.execute("TRUNCATE taxido.payment_intent CASCADE");CLOCK.time=Instant.now();state=GoPayPaymentGateway.State.AUTHORIZED;loseCreate=false;deferCapture=false;loseMutation=null;PAYMENTS.clear();
        clearInvocations(env.app.getBean(GoPayPaymentGateway.class));
        reset(env.app.getBean(eu.taxido.backend.bookings.repository.BookingRepository.class));
    }
    UUID quote() throws Exception {
        return UUID.fromString(customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.123456,"longitude",17.123456),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201).get("quoteId").asString());
    }
    UUID create(UUID quote,String key) throws Exception {
        UUID id=UUID.randomUUID();var result=customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);
        assertThat(result.get("status").asString()).isEqualTo("PENDING_AUTHORIZATION");assertThat(result.get("bookingId").isNull()).isTrue();return id;
    }
    String status(UUID id) {return env.sql.queryForObject("SELECT status FROM taxido.payment_intent WHERE id=?",String.class,id);}
    @Test void approvedSandboxQuoteAdmitsOnlyOneNewIntentAndReplaysItsOriginalIdentity() throws Exception {
        UUID approved=quote(),otherQuote=quote(),id=UUID.randomUUID();String key=UUID.randomUUID().toString();
        var config=env.app.getBean(GoPayConfiguration.class);
        when(config.approvedQuoteId()).thenReturn(approved);
        try {
            customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",otherQuote),503,key);
            customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",approved),200,key);
            customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",approved),409,UUID.randomUUID().toString());
            customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",approved),200,key);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isEqualTo(1);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='CREATE'",Integer.class)).isEqualTo(1);
        } finally {when(config.approvedQuoteId()).thenReturn(null);}
    }
    @Test void privateJournalKeepsCheckoutClosedAndPermitsOnlyTheAuthorizedIdentity(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        var journal=directory.resolve("scenario-a-intent.json");
        var config=env.app.getBean(GoPayConfiguration.class);
        UUID quote=quote(),id=UUID.randomUUID();String key=UUID.randomUUID().toString();
        var body=Map.of("intentId",id,"quoteId",quote);
        when(config.scenarioAJournal()).thenReturn(journal);
        try {
            assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
            customer.call("POST","/payment-intents",body,503,key);
            java.nio.file.Files.writeString(journal,"{");
            customer.call("POST","/payment-intents",body,503,key);
            java.nio.file.Files.writeString(journal,"{\"intentId\":\"%s\",\"quoteId\":\"%s\",\"idempotencyKey\":\"%s\"}".formatted(id,quote,key));
            customer.call("POST","/payment-intents",body,503,UUID.randomUUID().toString());
            customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote),503,key);
            customer.call("POST","/payment-intents",body,200,key);
            customer.call("POST","/payment-intents",body,200,key);
            worker.runBatch();worker.runBatch();
            assertThat(status(id)).isEqualTo("BOOKING_CREATED");
            verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
        } finally {when(config.scenarioAJournal()).thenReturn(null);}
    }
    @Test void noBookingBeforeVerifiedAuthorizationAndExactlyOneBindingAfterIt() throws Exception {
        UUID quote=quote();String key=UUID.randomUUID().toString();UUID id=create(quote,key);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        worker.runBatch();assertThat(status(id)).isEqualTo("UNKNOWN");
        var hosted=customer.call("GET","/payment-intents/"+id,null,200);assertThat(hosted.get("gwUrl").asString()).startsWith("https://gw.sandbox.gopay.com/");
        worker.runBatch();assertThat(status(id)).isEqualTo("BOOKING_CREATED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE payment_intent_id=?",Integer.class,id)).isEqualTo(1);
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE intent_id=? AND mode='GOPAY' AND status='AUTHORIZED'",Integer.class,id)).isEqualTo(1);
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
    }
    @Test void lostCreateRemainsUnknownAcrossReplayAndApplicationRestartWithoutAnotherPost() throws Exception {
        loseCreate=true;UUID quote=quote();String key=UUID.randomUUID().toString();UUID id=create(quote,key);worker.runBatch();
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);worker.runBatch();worker.runBatch();
        assertThat(status(id)).isEqualTo("UNKNOWN");assertThat(env.sql.queryForObject("SELECT provider_payment_id IS NULL FROM taxido.gopay_payment WHERE intent_id=?",Boolean.class,id)).isTrue();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,id)).isEqualTo("UNKNOWN");
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
        restartApplication();worker.runBatch();
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);worker.runBatch();
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).create(any(),anyLong(),anyString());assertThat(status(id)).isEqualTo("UNKNOWN");
    }
    @Test void duplicateAndForgedCallbacksOnlyScheduleVerifiedStatusReads() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();String payment=PAYMENTS.keySet().iterator().next();
        for(int n=0;n<2;n++)assertThat(env.http.send(java.net.http.HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/payments/gopay/notifications?id="+payment)).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_notification",Integer.class)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        assertThat(env.http.send(java.net.http.HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/payments/gopay/notifications?id="+payment+"&state=PAID")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
        worker.runBatch();assertThat(status(id)).isEqualTo("BOOKING_CREATED");
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
    }
    @Test void failedBookingCommitRetainsAuthorizationAndRetriesOnlyBinding() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();
        var repository=env.app.getBean(eu.taxido.backend.bookings.repository.BookingRepository.class);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("Test-only commit boundary outage")).when(repository).insert(any(),any());
        assertThatThrownBy(()->worker.runBatch()).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(status(id)).isEqualTo("AUTHORIZED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        reset(repository);worker.runBatch();assertThat(status(id)).isEqualTo("BOOKING_CREATED");
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
    }
    @Test void lateAuthorizationQueuesDurableVoidAndNeverConsumesTheExpiredQuote() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();CLOCK.time=CLOCK.time.plusSeconds(91);worker.runBatch();
        assertThat(status(id)).isEqualTo("EXPIRED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='VOID'",String.class,id)).isEqualTo("READY");
        worker.runBatch();assertThat(env.sql.queryForObject("SELECT voided_at IS NOT NULL FROM taxido.gopay_payment WHERE intent_id=?",Boolean.class,id)).isTrue();
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).voidAuthorization(anyString());
    }
    @Test void declinedPaymentNeverCreatesABooking() throws Exception {
        state=GoPayPaymentGateway.State.CANCELED;UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();worker.runBatch();
        assertThat(status(id)).isEqualTo("REJECTED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
    }
    @Test void cashIsRejectedAndPaymentIntentsRemainOwnedAndCsrfProtected() throws Exception {
        UUID quote=quote();
        assertThat(customer.send("POST","/bookings",Map.of("quoteId",quote,"paymentMethod","CASH"),UUID.randomUUID().toString(),false).statusCode()).isEqualTo(409);
        UUID id=create(quote,UUID.randomUUID().toString());
        customer.call("GET","/admin/payments/gopay/intents/"+id,null,403);
        var evidence=admin.call("GET","/admin/payments/gopay/intents/"+id,null,200);assertThat(evidence.get("environment").asString()).isEqualTo("SANDBOX");assertThat(evidence.has("gwUrl")).isFalse();
        other.call("GET","/payment-intents/"+id,null,404);
        assertThat(customer.send("POST","/payment-intents/"+id+"/reconcile",Map.of(),UUID.randomUUID().toString(),true).statusCode()).isEqualTo(403);
    }
    UUID authorizedBooking() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();worker.runBatch();
        return env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,id);
    }
    @Test void approvedCancellationDurablyVoidsOnceWithoutCapture() throws Exception {
        UUID booking=authorizedBooking();String path="/bookings/"+booking+"/cancel";
        other.call("POST",path,Map.of(),404);
        assertThat(customer.send("POST",path,Map.of(),null,true).statusCode()).isEqualTo(403);
        assertThat(customer.call("POST",path,Map.of(),200).get("status").asString()).isEqualTo("CANCELLED");
        customer.call("POST",path,Map.of(),200);
        worker.runBatch();worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("VOIDED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='CANCEL'",Integer.class,booking)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='EXPIRE'",Integer.class,booking)).isZero();
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).voidAuthorization(anyString());verify(env.app.getBean(GoPayPaymentGateway.class),never()).capture(anyString());
    }
    @Test void bearerCancellationReproduces415AndAcceptsTheRunnersEmptyJsonWithoutCsrf() throws Exception {
        UUID booking=authorizedBooking();String path="/bookings/"+booking+"/cancel";
        String ownerToken=env.client().call("POST","/auth/login",Map.of("email","gopay-customer-"+env.suffix+"@example.test","password",env.password),200).get("accessToken").asString();
        String otherToken=env.client().call("POST","/auth/login",Map.of("email","gopay-other-"+env.suffix+"@example.test","password",env.password),200).get("accessToken").asString();
        var uri=URI.create(env.origin+"/api/v1"+path);
        var unauthenticated=env.http.send(java.net.http.HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/bookings/"+booking)).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(unauthenticated.statusCode()).isEqualTo(401);
        var form=cancelRequest(uri,ownerToken,"application/x-www-form-urlencoded","");
        assertThat(form.statusCode()).isEqualTo(415);
        assertThat(env.mapper.readTree(form.body()).get("code").asString()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        var malformed=cancelRequest(uri,ownerToken,"application/json","{");
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(env.mapper.readTree(malformed.body()).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(cancelRequest(uri,otherToken,"application/json","{}").statusCode()).isEqualTo(404);
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo("SEARCHING");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='VOID'",Integer.class)).isZero();
        var first=cancelRequest(uri,ownerToken,"application/json","{}");
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("content-type").orElseThrow()).startsWith("application/json");
        assertThat(first.headers().firstValue("cache-control").orElseThrow()).contains("no-store");
        assertThat(env.mapper.readTree(first.body()).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelRequest(uri,ownerToken,"application/json","{}").statusCode()).isEqualTo(200);
        worker.runBatch();worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='CANCEL'",Integer.class,booking)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='EXPIRE'",Integer.class,booking)).isZero();
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("VOIDED");
        var gateway=env.app.getBean(GoPayPaymentGateway.class);
        verify(gateway,times(1)).voidAuthorization(anyString());verify(gateway,never()).capture(anyString());verify(gateway,never()).refund(anyString(),anyLong());
    }
    java.net.http.HttpResponse<String> cancelRequest(URI uri,String token,String contentType,String body) throws Exception {
        var request=java.net.http.HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(10))
                .header("Authorization","Bearer "+token).header("Content-Type",contentType)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build();
        return env.http.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    FullRideTestEnvironment.Client completeRide(UUID booking) throws Exception {
        var driver=env.client();UUID account=driver.register("gopay-driver-"+UUID.randomUUID()+"@example.test");
        UUID driverId=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+driverId+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber","GP"+UUID.randomUUID().toString().substring(0,8),"brand","Fixture","model","Fixture","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);driver.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        UUID offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(env.app,booking,driverId).offerId();
        driver.call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),200);
        for(String step:new String[]{"arrive","start","complete"}) {CLOCK.time=Instant.now();driver.call("POST","/drivers/me/bookings/"+booking+"/"+step,null,200);}
        return admin;
    }
    void restartApplication() {
        env.app.close();
        env.app=new org.springframework.boot.builder.SpringApplicationBuilder(TaxidoApplication.class).sources(Configuration.class).profiles("local","test").run(env.runtimeArguments);
        env.origin="http://127.0.0.1:"+((org.springframework.boot.web.server.context.WebServerApplicationContext)env.app).getWebServer().getPort();
        worker=env.app.getBean(GoPayLifecycle.class);
    }
    @ParameterizedTest @ValueSource(strings={"CAPTURE","VOID","REFUND"})
    void lostFinancialResponseRecoversAfterRestartUsingStatusWithoutRepeatingTheMutation(String kind) throws Exception {
        UUID booking=authorizedBooking();FullRideTestEnvironment.Client admin=null;
        String refundKey=UUID.randomUUID().toString();var approval=Map.of("approvalReference","TEST_LOST_RESPONSE_REFUND");
        if(kind.equals("VOID"))customer.call("POST","/bookings/"+booking+"/cancel",null,200);
        else {
            admin=completeRide(booking);
            if(kind.equals("REFUND")) {worker.runBatch();admin.call("POST","/admin/bookings/"+booking+"/refund",approval,202,refundKey);}
        }
        var originalGateway=env.app.getBean(GoPayPaymentGateway.class);clearInvocations(originalGateway);
        UUID intent=env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,booking);
        long cents=env.sql.queryForObject("SELECT amount_cents FROM taxido.gopay_payment WHERE intent_id=?",Long.class,intent);
        loseMutation=kind;worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind=?",String.class,intent,kind)).isEqualTo("UNKNOWN");
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("RECONCILIATION_REQUIRED");
        restartApplication();
        String expected=kind.equals("CAPTURE")?"CAPTURED":kind.equals("VOID")?"VOIDED":"REFUNDED";
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(()->{
            worker.runBatch();return env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking).equals(expected);
        });
        worker.runBatch();worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind=?",String.class,intent,kind)).isEqualTo("FINISHED");
        assertThat(env.sql.queryForObject("SELECT attempts FROM taxido.gopay_operation WHERE intent_id=? AND kind=?",Integer.class,intent,kind)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id WHERE p.booking_id=? AND e.status=?",Integer.class,booking,expected)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE payment_intent_id=?",Integer.class,intent)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.driver_earning WHERE booking_id=?",Integer.class,booking)).isZero();
        if(kind.equals("CAPTURE"))verify(originalGateway,times(1)).capture(anyString());
        else if(kind.equals("VOID"))verify(originalGateway,times(1)).voidAuthorization(anyString());
        else {
            verify(originalGateway,times(1)).refund(anyString(),eq(cents));
            assertThat(env.sql.queryForObject("SELECT refunded_cents FROM taxido.gopay_payment WHERE intent_id=?",Long.class,intent)).isEqualTo(cents);
            admin.call("POST","/admin/bookings/"+booking+"/refund",approval,202,refundKey);
            admin.call("POST","/admin/bookings/"+booking+"/refund",approval,409,UUID.randomUUID().toString());
        }
        var recoveredGateway=env.app.getBean(GoPayPaymentGateway.class);
        verify(recoveredGateway,atLeastOnce()).status(anyString(),any(),anyLong());
        verify(recoveredGateway,never()).create(any(),anyLong(),anyString());verify(recoveredGateway,never()).capture(anyString());
        verify(recoveredGateway,never()).voidAuthorization(anyString());verify(recoveredGateway,never()).refund(anyString(),anyLong());
    }
    @Test void acceptedCaptureDoesNotSettleUntilStatusConfirmsPaidAndNeverRepeatsPost() throws Exception {
        UUID booking=authorizedBooking();completeRide(booking);
        var gateway=env.app.getBean(GoPayPaymentGateway.class);
        deferCapture=true;
        worker.runBatch();var before=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(before.get("settledAt").isNull()).isTrue();assertThat(before.get("status").asString()).isNotEqualTo("CAPTURED");
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE kind='CAPTURE'",String.class)).isEqualTo("UNKNOWN");
        state=GoPayPaymentGateway.State.PAID;
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(()->{worker.runBatch();return env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE booking_id=? AND status='CAPTURED'",Integer.class,booking)==1;});
        verify(gateway,times(1)).capture(anyString());

    }
    @Test void currentNonAuthorizedStatusPreventsBindingAfterACommitFailure() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();
        var repository=env.app.getBean(eu.taxido.backend.bookings.repository.BookingRepository.class);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("Controlled rollback")).when(repository).insert(any(),any());
        assertThatThrownBy(()->worker.runBatch()).isInstanceOf(org.springframework.dao.DataAccessException.class);reset(repository);
        state=GoPayPaymentGateway.State.CREATED;worker.runBatch();
        assertThat(status(id)).isEqualTo("AUTHORIZED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        assertThat(env.app.getBean(eu.taxido.backend.payments.repository.PaymentIntentRepository.class).verifiedAuthorization(id)).isFalse();
        state=GoPayPaymentGateway.State.AUTHORIZED;
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(8)).until(()->{worker.runBatch();return status(id).equals("BOOKING_CREATED");});
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
    }
    @Test void expiredCreateLeaseBeforeSendIsUncertainAndNeverPostsAfterRecovery() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
        tx.executeWithoutResult(ignored->{
            var intents=new eu.taxido.backend.payments.repository.PaymentIntentRepository(env.sql);var i=intents.byId(id).orElseThrow();
            intents.change(i,"UNKNOWN",null,null,null,null);intents.event(i,"AUTHORIZE_STARTED",null,i.key(),CLOCK.instant());
            env.sql.update("UPDATE taxido.gopay_operation SET state='IN_FLIGHT',lease_token=?,lease_until=clock_timestamp()+interval '20 milliseconds',attempts=attempts+1,revision=revision+1 WHERE intent_id=? AND kind='CREATE'",UUID.randomUUID(),id);
        });
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(2)).until(()->{worker.runBatch();return env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,id).equals("UNKNOWN");});
        assertThat(status(id)).isEqualTo("UNKNOWN");assertThat(env.sql.queryForObject("SELECT disposition FROM taxido.gopay_payment WHERE intent_id=?",String.class,id)).isEqualTo("REVIEW");
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).create(any(),anyLong(),anyString());
    }
    @Test void completedRideCapturesOnlyVerifiedPaidAndAdminFullRefundIsAuditedAndIdempotent() throws Exception {
        UUID booking=authorizedBooking();var admin=completeRide(booking);
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("AUTHORIZED");
        worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.driver_earning WHERE booking_id=?",Integer.class,booking)).isZero();
        String key=UUID.randomUUID().toString();var body=Map.of("approvalReference","TEST_REFUND_APPROVAL");
        customer.call("POST","/admin/bookings/"+booking+"/refund",body,403,key);
        var first=admin.call("POST","/admin/bookings/"+booking+"/refund",body,202,key);
        assertThat(admin.call("POST","/admin/bookings/"+booking+"/refund",body,202,key).get("operationId").asString()).isEqualTo(first.get("operationId").asString());
        worker.runBatch();worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("REFUNDED");
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).capture(anyString());verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).refund(anyString(),anyLong());
    }
}
