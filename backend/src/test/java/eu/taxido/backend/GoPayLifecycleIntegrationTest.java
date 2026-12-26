package eu.taxido.backend;

import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.application.PaymentException;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.payments.application.NativeCheckoutAdmission;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import eu.taxido.backend.payments.infrastructure.GoPayRecoveryHttpFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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
    static volatile GoPayPaymentGateway.State state;static volatile boolean deferCapture,providerDown;
    static volatile CapturePause capturePause;
    static GoPayRecoveryHttpFixture providerHttp;
    static java.nio.file.Path approvalFile;
    UUID budget;
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {
        @Bean @Primary Clock paymentClock() {return CLOCK;}
        @Bean @Primary eu.taxido.backend.bookings.repository.BookingRepository bindingRepository(org.springframework.jdbc.core.JdbcTemplate jdbc,tools.jackson.databind.ObjectMapper mapper) {return spy(new eu.taxido.backend.bookings.repository.BookingRepository(jdbc,mapper));}
        @Bean @Primary GoPayConfiguration paymentConfiguration(org.springframework.core.env.Environment properties) {
            var config=mock(GoPayConfiguration.class);when(config.enabled()).thenReturn(true);when(config.checkoutEnabled()).thenReturn(true);when(config.environment()).thenReturn("SANDBOX");when(config.merchantGoId()).thenReturn(1234567890L);
            when(config.strictStagingSandbox()).thenReturn(properties.getProperty("taxido.test.gopay.strict-staging-sandbox",Boolean.class,false));
            var file=properties.getProperty("taxido.test.gopay.admission-file");
            if(file!=null)when(config.nativeAdmissionFile()).thenReturn(java.nio.file.Path.of(file));
            return config;
        }
        @Bean @Primary PaymentService enabledTestPayments(eu.taxido.backend.payments.repository.PaymentRepository repository,eu.taxido.backend.bookings.application.BookingPaymentAccess bookings,eu.taxido.backend.identity.application.IdentityAccountAccess accounts,eu.taxido.backend.payments.repository.GoPayOperationRepository operations,GoPayConfiguration config,NativeCheckoutAdmission admission,eu.taxido.backend.payments.repository.PaymentHoldRepository holds) {
            var service=spy(new PaymentService(repository,bookings,accounts,operations,config,admission,holds));doReturn(true).when(service).cardEnabled();return service;
        }
        @Bean @Primary GoPayPaymentGateway controlledProvider() {
            var gateway=mock(GoPayPaymentGateway.class);
            when(gateway.create(any(),anyLong(),anyString())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(providerHttp!=null)return providerHttp.gateway().create(call.getArgument(0),call.getArgument(1),call.getArgument(2));
                String id=Long.toString(IDS.incrementAndGet());UUID order=call.getArgument(0);long cents=call.getArgument(1);
                var payment=new GoPayPaymentGateway.Payment(id,order,cents,"EUR",GoPayPaymentGateway.State.CREATED,URI.create("https://gw.sandbox.gopay.com/gw/v3/checkout?token=contract-test"));
                PAYMENTS.put(id,payment);
                return payment;
            });
            when(gateway.status(anyString(),any(),anyLong())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(providerHttp!=null)return providerHttp.gateway().status(call.getArgument(0),call.getArgument(1),call.getArgument(2));
                if(providerDown)throw new PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_OUTCOME_UNKNOWN","Controlled outage");
                var created=PAYMENTS.get((String)call.getArgument(0));assertThat(created).isNotNull();
                assertThat((UUID)call.getArgument(1)).isEqualTo(created.order());assertThat((Long)call.getArgument(2)).isEqualTo(created.amountCents());
                return new GoPayPaymentGateway.Payment(created.id(),created.order(),created.amountCents(),"EUR",state,created.checkoutUrl());
            });
            when(gateway.capture(anyString())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(providerHttp!=null)return providerHttp.gateway().capture(call.getArgument(0));
                if(!deferCapture)state=GoPayPaymentGateway.State.PAID;
                var pause=capturePause;
                if(pause!=null)pause.awaitShutdown();
                return mutationReceipt(call.getArgument(0));
            });
            when(gateway.voidAuthorization(anyString())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(providerHttp!=null)return providerHttp.gateway().voidAuthorization(call.getArgument(0));
                state=GoPayPaymentGateway.State.CANCELED;return mutationReceipt(call.getArgument(0));
            });
            when(gateway.refund(anyString(),anyLong())).thenAnswer(call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(providerHttp!=null)return providerHttp.gateway().refund(call.getArgument(0),call.getArgument(1));
                state=GoPayPaymentGateway.State.REFUNDED;return mutationReceipt(call.getArgument(0));
            });
            return gateway;
        }
    }
    static GoPayPaymentGateway.Receipt mutationReceipt(String id) {
        return new GoPayPaymentGateway.Receipt(id,GoPayPaymentGateway.Result.ACCEPTED);
    }
    record CapturePause(CountDownLatch entered,CountDownLatch release,CountDownLatch interrupted) {
        void awaitShutdown() {
            entered.countDown();
            try {assertThat(release.await(15,TimeUnit.SECONDS)).isTrue();}
            catch(InterruptedException stopped) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
                throw new PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                        "GOPAY_OUTCOME_UNKNOWN","Test-only interrupted capture response");
            }
        }
    }
    static class MutableClock extends Clock {
        Instant time=Instant.now();public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return time;}
    }
    @BeforeAll static void start() throws Exception {
        env=new FullRideTestEnvironment("ad01",Configuration.class,"--taxido.test.gopay.fixture=false","--taxido.pricing.quote-ttl=PT90S","--taxido.earnings.demo.enabled=false",
                "--taxido.earnings.sandbox.enabled=true",
                "--taxido.earnings.sandbox.activation-at=2026-01-01T00:00:00Z","--taxido.earnings.sandbox.policy-version=2","--taxido.earnings.sandbox.activation-reference=CONTROLLED_LIFECYCLE_TEST");
        worker=env.app.getBean(GoPayLifecycle.class);customer=env.client();customer.register("gopay-customer-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","GoPay","lastName","Fixture","phoneNumber","+421900000001"),201);
        other=env.client();other.register("gopay-other-"+env.suffix+"@example.test");
        other.call("POST","/customers/me",Map.of("firstName","Other","lastName","Fixture","phoneNumber","+421900000024"),201);
        // Reuse an authenticated session without weakening the production login rate limit.
        admin=env.client();admin.login(env.adminEmail);
    }
    @AfterAll static void close() throws Exception {
        if(env!=null)env.close();
        if(approvalFile!=null) {
            java.nio.file.Files.deleteIfExists(approvalFile);
            java.nio.file.Files.deleteIfExists(approvalFile.getParent());
        }
    }
    @BeforeEach void resetFixture() throws Exception {
        env.sql.execute("TRUNCATE taxido.payment_intent CASCADE");env.sql.execute("TRUNCATE taxido.identity_rate_limit");CLOCK.time=Instant.now();state=GoPayPaymentGateway.State.AUTHORIZED;deferCapture=false;providerDown=false;PAYMENTS.clear();
        clearInvocations(env.app.getBean(GoPayPaymentGateway.class));
        reset(env.app.getBean(eu.taxido.backend.bookings.repository.BookingRepository.class));
        when(env.app.getBean(GoPayConfiguration.class).strictStagingSandbox()).thenReturn(false);
        budget=provision(1000000,1000,1000,10000000,owner(customer),owner(other));
    }
    @AfterEach void closeProviderHttp() {
        if(providerHttp!=null) {
            providerHttp.close();
            providerHttp=null;
        }
    }
    UUID owner(FullRideTestEnvironment.Client client) throws Exception {
        return UUID.fromString(client.call("GET","/web/auth/me",null,200).get("accountId").asString());
    }
    UUID provision(long perIntent,int perAccount,int count,long total,UUID... cohort) throws Exception {
        env.sql.execute("TRUNCATE taxido.sandbox_financial_budget CASCADE");
        var id=GoPayTestConfiguration.admit(env,java.util.List.of(cohort),perIntent,perAccount,count,total,"CONTROLLED_FIXTURE_ONLY");
        approvalFile=env.app.getBean(GoPayConfiguration.class).nativeAdmissionFile();
        return id;
    }
    void closeBudget() {
        assertThat(env.sql.update("UPDATE taxido.sandbox_financial_budget SET closed_at=clock_timestamp() WHERE id=?",budget)).isOne();
    }
    void assertReserved(long count,long cents) {
        assertThat(env.sql.queryForObject("SELECT reserved_intents FROM taxido.sandbox_financial_budget WHERE id=?",Long.class,budget)).isEqualTo(count);
        assertThat(env.sql.queryForObject("SELECT reserved_cents FROM taxido.sandbox_financial_budget WHERE id=?",Long.class,budget)).isEqualTo(cents);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_financial_reservation WHERE budget_id=?",Long.class,budget)).isEqualTo(count);
        assertThat(env.sql.queryForObject("SELECT coalesce(sum(amount_cents),0) FROM taxido.sandbox_financial_reservation WHERE budget_id=?",Long.class,budget)).isEqualTo(cents);
    }

    UUID quote() throws Exception {return quote(customer);}
    UUID quote(FullRideTestEnvironment.Client client) throws Exception {
        return UUID.fromString(client.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.123456,"longitude",17.123456),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201).get("quoteId").asString());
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
        providerHttp=new GoPayRecoveryHttpFixture();providerHttp.lostResponse="CREATE";
        UUID quote=quote();String key=UUID.randomUUID().toString();UUID id=create(quote,key);worker.runBatch();
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);worker.runBatch();worker.runBatch();
        assertThat(status(id)).isEqualTo("UNKNOWN");assertThat(env.sql.queryForObject("SELECT provider_payment_id IS NULL FROM taxido.gopay_payment WHERE intent_id=?",Boolean.class,id)).isTrue();
        assertThat(env.sql.queryForObject("SELECT state||':'||send_certainty||':'||review_reason FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,id))
                .isEqualTo("REVIEW:POSSIBLY_SENT:MISSING_PROVIDER_ID");
        assertThat(customer.call("GET","/payment-intents/"+id,null,200).get("checkoutResolved").asBoolean()).isFalse();
        assertThat(hasStagingFinancialWork()).isTrue();
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
        restartApplication();worker.runBatch();
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);worker.runBatch();
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).create(any(),anyLong(),anyString());assertThat(status(id)).isEqualTo("UNKNOWN");
        assertThat(providerHttp.mutations()).isOne();
        assertThat(providerHttp.count("CREATE")).isOne();
        assertThat(providerHttp.count("STATUS")).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE intent_id=?",Integer.class,id)).isZero();
    }
    @Test void oauthFailureKeepsTheOriginalCreateRetryableWithoutSendingAMutation() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();providerHttp.rejectToken=true;
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();
        var operation=env.sql.queryForMap("SELECT id,state,send_certainty,attempts FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",id);
        assertThat(operation).containsEntry("state","READY").containsEntry("send_certainty","NOT_SENT").containsEntry("attempts",1);
        assertThat(providerHttp.mutations()).isZero();
        providerHttp.rejectToken=false;
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(8)).until(()->{worker.runBatch();return status(id).equals("BOOKING_CREATED");});
        assertThat(env.sql.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE' AND state='FINISHED' AND attempts=2",UUID.class,id))
                .isEqualTo(operation.get("id"));
        assertThat(providerHttp.mutations()).isOne();
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE intent_id=?",String.class,id)).isEqualTo("AUTHORIZED");
    }
    @ParameterizedTest @ValueSource(strings={"NOT_SENT_EXHAUSTED","PREFLIGHT_VALIDATION"})
    void provenUnsentCreateClosesWithoutProviderEvidenceAndDrainsAfterBudgetClosure(String reason) throws Exception {
        boolean exhausted=reason.equals("NOT_SENT_EXHAUSTED");
        int claims=exhausted?3:1;
        var config=env.app.getBean(GoPayConfiguration.class);
        when(config.strictStagingSandbox()).thenReturn(true);
        UUID quote=quote(),owner=owner(customer);
        long amount=cents(quote);
        approveStaging(quote,owner,amount,Instant.now().plusSeconds(60),true);
        String key=UUID.randomUUID().toString();
        UUID id=create(quote,key);
        UUID operation=env.sql.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=?",UUID.class,id);
        byte[] operationKey=env.sql.queryForObject("SELECT key_hash FROM taxido.gopay_operation WHERE id=?",byte[].class,operation);
        closeBudget();
        when(config.checkoutEnabled()).thenReturn(false);
        assertThat(hasStagingFinancialWork()).isTrue();

        providerHttp=new GoPayRecoveryHttpFixture();
        providerHttp.rejectToken=exhausted;
        if(!exhausted) {
            // The account column accepts this address, but the actual GoPay gateway rejects it before OAuth.
            env.sql.update("UPDATE taxido.identity_account SET email_normalized=? WHERE id=?",
                    "fixture@"+"a".repeat(62)+"."+"b".repeat(62)+".example.test",owner);
        }
        try {
            assertThat(worker.runBatch()).isOne();
            if(exhausted) {
                for(int attempt=1;attempt<claims;attempt++) {
                    assertThat(env.sql.queryForMap("SELECT state,send_certainty,attempts FROM taxido.gopay_operation WHERE id=?",operation))
                            .containsEntry("state","READY").containsEntry("send_certainty","NOT_SENT").containsEntry("attempts",attempt);
                    assertThat(status(id)).isEqualTo("UNKNOWN");
                    assertThat(providerHttp.mutations()).isZero();
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(8)).until(()->worker.runBatch()==1);
                }
            }
        } finally {
            if(!exhausted)env.sql.update("UPDATE taxido.identity_account SET email_normalized=? WHERE id=?",
                    "gopay-customer-"+env.suffix+"@example.test",owner);
            when(config.checkoutEnabled()).thenReturn(true);
        }

        var view=customer.call("GET","/payment-intents/"+id,null,200);
        assertThat(view.get("status").asString()).isEqualTo("REJECTED");
        assertThat(view.get("checkoutResolved").asBoolean()).isTrue();
        assertThat(view.path("providerState").asString(null)).isNull();
        assertThat(view.path("gwUrl").asString(null)).isNull();
        assertThat(view.path("bookingId").asString(null)).isNull();
        assertThat(env.sql.queryForMap("SELECT state,send_certainty,review_reason,attempts,amount_cents,lease_token FROM taxido.gopay_operation WHERE id=?",operation))
                .containsEntry("state","FAILED").containsEntry("send_certainty","NOT_SENT").containsEntry("review_reason",reason)
                .containsEntry("attempts",claims).containsEntry("amount_cents",amount).containsEntry("lease_token",null);
        assertThat(env.sql.queryForObject("SELECT key_hash FROM taxido.gopay_operation WHERE id=?",byte[].class,operation)).isEqualTo(operationKey);
        assertThat(env.sql.queryForObject("""
                SELECT disposition='OPEN' AND provider_payment_id IS NULL AND provider_state IS NULL AND last_observation_id IS NULL
                    AND authorized_at IS NULL AND captured_at IS NULL AND voided_at IS NULL AND refunded_cents=0
                FROM taxido.gopay_payment WHERE intent_id=?
                """,Boolean.class,id)).isTrue();
        var intentEvents=env.sql.queryForList("""
                SELECT operation||':'||status||':'||coalesce(outcome,'') FROM taxido.payment_intent_event WHERE intent_id=? ORDER BY revision
                """,String.class,id);
        assertThat(intentEvents).containsExactly("CREATE:PENDING_AUTHORIZATION:","AUTHORIZE_STARTED:UNKNOWN:","AUTHORIZE_RESULT:REJECTED:REJECTED");
        assertThat(env.sql.queryForList("SELECT state FROM taxido.gopay_audit WHERE operation_id=? ORDER BY revision",String.class,operation))
                .containsExactlyElementsOf(exhausted
                        ?java.util.List.of("READY","IN_FLIGHT","READY","IN_FLIGHT","READY","IN_FLIGHT","FAILED")
                        :java.util.List.of("READY","IN_FLIGHT","FAILED"));
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_observation WHERE intent_id=?",Integer.class,id)).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE intent_id=?",Integer.class,id)).isZero();
        var backlog=admin.call("GET","/admin/payments/gopay/backlog",null,200).get("operations");
        assertThat(backlog.size()).isOne();
        assertThat(backlog.get(0).get("operation").asString()).isEqualTo("CREATE");
        assertThat(backlog.get(0).get("state").asString()).isEqualTo("FAILED");
        assertThat(hasStagingFinancialWork()).isFalse();
        assertReserved(1,amount);

        restartApplication();
        assertThat(worker.runBatch()).isZero();
        assertThat(customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key)).isEqualTo(view);
        assertThat(customer.call("POST","/payment-intents/"+id+"/reconcile",Map.of(),200,UUID.randomUUID().toString())).isEqualTo(view);
        assertThat(worker.runBatch()).isZero();
        assertThat(env.app.getBean(eu.taxido.backend.payments.repository.PaymentIntentRepository.class).unresolvedCheckout(owner)).isFalse();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=?",Integer.class,id)).isOne();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent_event WHERE intent_id=?",Integer.class,id)).isEqualTo(intentEvents.size());
        assertThat(hasStagingFinancialWork()).isFalse();
        assertReserved(1,amount);
        assertThat(providerHttp.count("TOKEN")).isEqualTo(exhausted?3:0);
        assertThat(providerHttp.count("STATUS")).isZero();
        assertThat(providerHttp.mutations()).isZero();
    }

    private boolean hasStagingFinancialWork() {
        // Same financial predicates as the staging deploy drain.
        return env.sql.queryForObject("""
                SELECT EXISTS (SELECT FROM taxido.gopay_operation WHERE state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW'))
                    OR EXISTS (SELECT FROM taxido.gopay_payment WHERE provider_state IN ('CREATED','PAYMENT_METHOD_CHOSEN','AUTHORIZED'))
                """,Boolean.class);
    }
    @Test void operatorEvidenceResolvesAnUnboundCreateThroughTheOriginalOperation() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();providerHttp.lostResponse="CREATE";
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();
        UUID operation=env.sql.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",UUID.class,id);
        String path="/admin/payments/gopay/operations/"+operation+"/review";
        String key=UUID.randomUUID().toString();
        var wrong=Map.of("reason","LOST_CREATE_RESPONSE","evidenceReference","CASE-FOREIGN-ORDER","providerPaymentId",providerHttp.paymentId()+1);
        var correct=Map.of("reason","LOST_CREATE_RESPONSE","evidenceReference","CASE-ORIGINAL-ORDER","providerPaymentId",providerHttp.paymentId());
        customer.call("POST",path,correct,403,key);
        assertThat(admin.send("POST",path,correct,key,true).statusCode()).isEqualTo(403);
        var pending=admin.call("POST",path,wrong,202,key);
        assertThat(admin.call("POST",path,wrong,202,key)).isEqualTo(pending);
        admin.call("POST",path,correct,409,key);
        assertThat(providerHttp.count("STATUS")).isZero();
        worker.runBatch();
        assertThat(admin.call("POST",path,wrong,200,key).path("outcome").asString()).isEqualTo("UNVERIFIED");
        assertThat(env.sql.queryForObject("SELECT provider_payment_id IS NULL FROM taxido.gopay_payment WHERE intent_id=?",Boolean.class,id)).isTrue();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE intent_id=?",Integer.class,id)).isZero();
        worker.runBatch();assertThat(providerHttp.count("STATUS")).isOne();
        String matchingKey=UUID.randomUUID().toString();
        admin.call("POST",path,correct,202,matchingKey);
        var statusGate=new GoPayRecoveryHttpFixture.StatusGate(new CountDownLatch(1),new CountDownLatch(1));
        providerHttp.statusGate=statusGate;
        try(var caller=Executors.newSingleThreadExecutor()) {
            var running=caller.submit(()->worker.runBatch());
            try {
                assertThat(statusGate.entered().await(3,TimeUnit.SECONDS)).isTrue();
                admin.call("POST",path,correct,202,matchingKey);
                admin.call("POST",path,correct,409,UUID.randomUUID().toString());
            } finally {statusGate.release().countDown();}
            assertThat(running.get(7,TimeUnit.SECONDS)).isOne();
        }
        providerHttp.statusGate=null;
        worker.runBatch();
        var verified=admin.call("POST",path,correct,200,matchingKey);
        assertThat(verified.path("outcome").asString()).isEqualTo("VERIFIED");
        assertThat(env.sql.queryForObject("SELECT actor_account_id FROM taxido.gopay_review_request WHERE observation_id=?",UUID.class,
                UUID.fromString(verified.path("observationId").asString()))).isEqualTo(owner(admin));
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE id=?",String.class,operation)).isEqualTo("FINISHED");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE intent_id=?",String.class,id)).isEqualTo("AUTHORIZED");
        assertThat(providerHttp.count("CREATE")).isOne();
        assertThat(providerHttp.mutations()).isOne();
        assertThat(providerHttp.count("STATUS")).isEqualTo(2);
    }
    @Test void operatorReviewRejectsAnAlreadyBoundIdAndBoundsNewSubmissions() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        authorizedBooking();
        int initialReads=providerHttp.count("STATUS");
        providerHttp.lostResponse="CREATE";
        UUID intent=create(quote(),UUID.randomUUID().toString());
        worker.runBatch();
        UUID operation=env.sql.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",UUID.class,intent);
        String path="/admin/payments/gopay/operations/"+operation+"/review";
        String key=UUID.randomUUID().toString();
        var bound=Map.of("reason","LOST_CREATE_RESPONSE","evidenceReference","CASE-ALREADY-BOUND","providerPaymentId",providerHttp.paymentId());
        var wrong=Map.of("reason","LOST_CREATE_RESPONSE","evidenceReference","CASE-FOREIGN-ORDER","providerPaymentId",providerHttp.paymentId()+1);
        admin.call("POST",path,bound,409,key);
        assertThat(providerHttp.count("STATUS")).isEqualTo(initialReads);
        admin.call("POST",path,wrong,202,key);
        worker.runBatch();
        admin.call("POST",path,wrong,202,UUID.randomUUID().toString());
        worker.runBatch();
        admin.call("POST",path,wrong,429,UUID.randomUUID().toString());
        assertThat(admin.call("POST",path,wrong,200,key).path("outcome").asString()).isEqualTo("UNVERIFIED");
        assertThat(providerHttp.count("STATUS")).isEqualTo(initialReads+2);
        assertThat(providerHttp.mutations()).isEqualTo(2);
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE id=?",String.class,operation)).isEqualTo("REVIEW");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE intent_id=?",Integer.class,intent)).isZero();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void statusBudgetStopsPollingAndLateCallbackSettlesTheOriginalCapture(boolean deadline) throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking();completeRide(booking);
        UUID intent=env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,booking);
        providerHttp.lostResponse="CAPTURE";worker.runBatch();
        providerHttp.state="AUTHORIZED";
        int reads=providerHttp.count("STATUS");
        String due="UPDATE taxido.gopay_operation SET next_attempt_at=clock_timestamp(),revision=revision+1"
                +" WHERE intent_id=? AND kind='STATUS' AND state='READY'";
        if(deadline) {
            env.sql.update("UPDATE taxido.gopay_operation SET recovery_deadline=clock_timestamp()-interval '1 second',revision=revision+1"
                    +" WHERE intent_id=? AND kind='STATUS' AND state='READY'",intent);
        }
        for(int attempt=0;attempt<(deadline?1:6);attempt++) {
            assertThat(env.sql.update(due,intent)).isOne();
            worker.runBatch();
            if(!deadline && attempt==2) {
                String query="SELECT recovery_attempts||':'||recovery_deadline FROM taxido.gopay_operation WHERE intent_id=? AND kind='STATUS'";
                String budgetBefore=env.sql.queryForObject(query,String.class,intent);
                assertThat(budgetBefore).startsWith("3:");
                restartApplication();
                assertThat(env.sql.queryForObject(query,String.class,intent)).isEqualTo(budgetBefore);
            }
        }
        String reason=deadline?"STATUS_DEADLINE":"STATUS_ATTEMPTS";
        assertThat(env.sql.queryForList("SELECT kind||':'||state||':'||review_reason FROM taxido.gopay_operation WHERE intent_id=? AND kind IN ('STATUS','CAPTURE')",String.class,intent))
                .containsExactlyInAnyOrder("STATUS:REVIEW:"+reason,"CAPTURE:REVIEW:"+reason);
        assertThat(providerHttp.count("STATUS")).isEqualTo(reads+(deadline?0:6));
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).path("reconciliation").asString()).isEqualTo("REVIEW");
        worker.runBatch();worker.runBatch();
        assertThat(providerHttp.count("STATUS")).isEqualTo(reads+(deadline?0:6));
        providerHttp.state="PAID";
        var callback=java.net.http.HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/payments/gopay/notifications?id="+providerHttp.paymentId())).GET().build();
        assertThat(env.http.send(callback,java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        assertThat(env.http.send(callback,java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        worker.runBatch();
        assertThat(providerHttp.count("STATUS")).isEqualTo(reads+(deadline?0:6)+1);
        assertThat(providerHttp.count("CAPTURE")).isOne();
        assertThat(providerHttp.mutations()).isEqualTo(2);
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",String.class,intent)).isEqualTo("FINISHED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id WHERE p.booking_id=? AND e.status='CAPTURED'",Integer.class,booking)).isOne();
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("CAPTURED");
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
        // Keep both instants behind the DB scheduler clock while simulating delayed binding.
        CLOCK.time=CLOCK.time.minusSeconds(10);
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();
        var repository=env.app.getBean(eu.taxido.backend.bookings.repository.BookingRepository.class);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("Test-only commit boundary outage")).when(repository).insert(any(),any());
        assertThatThrownBy(()->worker.runBatch()).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(status(id)).isEqualTo("AUTHORIZED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        Instant authorized=env.sql.queryForObject("SELECT authorized_at FROM taxido.payment_intent WHERE id=?",java.sql.Timestamp.class,id).toInstant();
        CLOCK.time=CLOCK.time.plusSeconds(5);
        reset(repository);worker.runBatch();assertThat(status(id)).isEqualTo("BOOKING_CREATED");
        String booking=customer.call("GET","/payment-intents/"+id,null,200).get("bookingId").asString();
        var payment=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(Instant.parse(payment.get("authorizedAt").asString())).isEqualTo(authorized);
        assertThat(Instant.parse(payment.get("createdAt").asString())).isAfter(authorized);
        assertThat(customer.call("GET","/bookings/"+booking,null,200).get("payment")).isEqualTo(payment);
        assertThat(env.sql.queryForObject("SELECT authorized_at=created_at FROM taxido.payment_record WHERE intent_id=?",Boolean.class,id)).isTrue();
        worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200)).isEqualTo(payment);
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
    }
    @Test void lateAuthorizationQueuesDurableVoidAndNeverConsumesTheExpiredQuote() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();CLOCK.time=CLOCK.time.plusSeconds(91);worker.runBatch();
        assertThat(status(id)).isEqualTo("EXPIRED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='VOID'",String.class,id)).isEqualTo("READY");
        assertThat(customer.call("GET","/payment-intents/"+id,null,200).get("checkoutResolved").asBoolean()).isFalse();
        worker.runBatch();assertThat(env.sql.queryForObject("SELECT voided_at IS NOT NULL FROM taxido.gopay_payment WHERE intent_id=?",Boolean.class,id)).isTrue();
        assertThat(customer.call("GET","/payment-intents/"+id,null,200).get("checkoutResolved").asBoolean()).isTrue();
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).voidAuthorization(anyString());
    }
    @Test void declinedPaymentNeverCreatesABooking() throws Exception {
        state=GoPayPaymentGateway.State.CANCELED;UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();worker.runBatch();
        assertThat(status(id)).isEqualTo("REJECTED");assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
    }
    @Test void closingNativeAdmissionRetainsOriginalReplayBindingAndVerifiedCapture() throws Exception {
        var file=env.app.getBean(GoPayConfiguration.class).nativeAdmissionFile();byte[] original=java.nio.file.Files.readAllBytes(file);
        UUID quote=quote();String key=UUID.randomUUID().toString();UUID id=create(quote,key);
        try {
            assertThat(env.sql.queryForObject("SELECT approval_reference FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,id)).isEqualTo("CONTROLLED_FIXTURE_ONLY");
            java.nio.file.Files.delete(file);
            assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
            customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote()),409,UUID.randomUUID().toString());
            customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);
            worker.runBatch();worker.runBatch();assertThat(status(id)).isEqualTo("BOOKING_CREATED");
            UUID booking=env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,id);
            closeBudget();
            completeRide(booking);
            worker.runBatch();assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
            verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).create(eq(id),anyLong(),anyString());
            verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).capture(anyString());
            assertReserved(1,cents(quote));
        } finally {java.nio.file.Files.write(file,original);}
    }
    @Test void nativeAdmissionRejectsForeignAccountAndUnresolvedReplacementWithoutProviderWork() throws Exception {
        budget=provision(1000000,1000,1000,10000000,owner(customer));
        assertThat(other.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
        var otherQuote=other.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.123456,"longitude",17.123456),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201);
        other.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",otherQuote.get("quoteId").asString()),409,UUID.randomUUID().toString());
        create(quote(),UUID.randomUUID().toString());
        var denied=customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote()),409,UUID.randomUUID().toString());
        assertThat(denied.get("code").asString()).isEqualTo("PAYMENT_RECOVERY_REQUIRED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isEqualTo(1);
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }
    @Test void nativeCountSerializesDistinctIntentsAndSurvivesRestartAndSameWindowEdit() throws Exception {
        budget=provision(1000000,1,10,10000000,owner(customer),owner(other));
        var file=approvalFile;
        var original=java.nio.file.Files.readString(file);
        var approval=(tools.jackson.databind.node.ObjectNode)env.mapper.readTree(original);
        try {
            var first=Map.of("intentId",UUID.randomUUID(),"quoteId",quote());
            var second=Map.of("intentId",UUID.randomUUID(),"quoteId",quote());
            var ready=new java.util.concurrent.CountDownLatch(2);
            try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var results=new java.util.ArrayList<java.util.concurrent.Future<java.net.http.HttpResponse<String>>>();
                for(var body:java.util.List.of(first,second)) {
                    var client=env.client();client.cookies.putAll(customer.cookies);
                    results.add(pool.submit(()->{
                        ready.countDown();
                        assertThat(ready.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                        return client.send("POST","/payment-intents",body,UUID.randomUUID().toString(),false);
                    }));
                }
                var replies=new java.util.ArrayList<java.net.http.HttpResponse<String>>();
                for(var result:results)replies.add(result.get(15,java.util.concurrent.TimeUnit.SECONDS));
                assertThat(replies).extracting(java.net.http.HttpResponse::statusCode).containsExactlyInAnyOrder(200,409);
                var rejected=replies.stream().filter(r->r.statusCode()==409).findFirst().orElseThrow();
                assertThat(env.mapper.readTree(rejected.body()).get("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
            }
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='CREATE'",Integer.class)).isEqualTo(1);
            verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
            state=GoPayPaymentGateway.State.CANCELED;
            worker.runBatch();worker.runBatch();
            assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_intent",String.class)).isEqualTo("REJECTED");
            restartApplication();
            assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
            approval.put("approvalReference","CONTROLLED_SAME_WINDOW_REVISION");
            approval.put("opensAt",Instant.now().toString());
            java.nio.file.Files.writeString(env.app.getBean(GoPayConfiguration.class).nativeAdmissionFile(),env.mapper.writeValueAsString(approval));
            assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
            var denied=customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote()),409,UUID.randomUUID().toString());
            assertThat(denied.get("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='CREATE'",Integer.class)).isEqualTo(1);
            verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
        } finally {java.nio.file.Files.writeString(env.app.getBean(GoPayConfiguration.class).nativeAdmissionFile(),original);}
    }
    long cents(UUID quote) {
        return env.sql.queryForObject("SELECT gross_total*100 FROM taxido.pricing_quote WHERE id=?",Long.class,quote);
    }
    private void approveStaging(UUID quote,UUID owner,long amount,Instant deadline,boolean capture) {
        env.sql.update("""
                INSERT INTO taxido.sandbox_quote_approval(quote_id,budget_id,owner_account_id,amount_cents,approval_reference,expires_at,allow_capture)
                VALUES (?,?,?,?,?,?,?)
                """,quote,budget,owner,amount,"QUOTE_FIXTURE:"+quote,java.sql.Timestamp.from(deadline),capture);
    }

    @ParameterizedTest @ValueSource(strings={"NO_APPROVAL","OTHER_QUOTE","OWNER","CENTS","APPROVAL_EXPIRED","QUOTE_EXPIRED"})
    void stagingRejectsUnapprovedExactTermsWithoutReservationOrProviderWork(String reason) throws Exception {
        when(env.app.getBean(GoPayConfiguration.class).strictStagingSandbox()).thenReturn(true);
        UUID quote=quote();long amount=cents(quote);
        if(!reason.equals("NO_APPROVAL"))approveStaging(reason.equals("OTHER_QUOTE")?quote():quote,
                reason.equals("OWNER")?owner(other):owner(customer),reason.equals("CENTS")?amount+1:amount,
                Instant.now().plusSeconds(reason.equals("APPROVAL_EXPIRED")?-5:300),true);
        if(reason.equals("QUOTE_EXPIRED"))CLOCK.time=Instant.now().plusSeconds(100);
        customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote),409,UUID.randomUUID().toString());
        assertReserved(0,0);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation",Integer.class)).isZero();
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @ParameterizedTest @ValueSource(strings={"QUOTE","APPROVAL","BUDGET"})
    void stagingExpiryDuringFinalApprovalWriteRollsBackOnlyTheBlockedCheckout(String expires) throws Exception {
        when(env.app.getBean(GoPayConfiguration.class).strictStagingSandbox()).thenReturn(true);
        UUID goodQuote=quote(other),template=quote(),goodOwner=owner(other),blockedOwner=owner(customer);
        long goodCents=cents(goodQuote);
        Instant deadline=env.sql.queryForObject("SELECT clock_timestamp()+interval '9 seconds'",Timestamp.class).toInstant();
        if(expires.equals("BUDGET")) {
            env.sql.execute("TRUNCATE taxido.sandbox_financial_budget CASCADE");
            budget=GoPayTestConfiguration.admit(env,java.util.List.of(goodOwner,blockedOwner),1000000,1000,1000,10000000,
                    "CONTROLLED_FIXTURE_ONLY",deadline);
        }
        approveStaging(goodQuote,goodOwner,goodCents,Instant.now().plusSeconds(60),false);
        UUID goodIntent=UUID.randomUUID();
        var goodRequest=Map.of("intentId",goodIntent,"quoteId",goodQuote);
        boolean parallel=expires.equals("QUOTE");
        if(!parallel) {
            other.call("POST","/payment-intents",goodRequest,200,UUID.randomUUID().toString());
            assertReserved(1,goodCents);
        }

        UUID blockedQuote=expires.equals("QUOTE")?copyWithQuoteDeadline(template,deadline):template;
        approveStaging(blockedQuote,blockedOwner,cents(blockedQuote),expires.equals("APPROVAL")?deadline:Instant.now().plusSeconds(60),false);
        UUID blockedIntent=UUID.randomUUID();
        env.sql.execute("""
                CREATE FUNCTION taxido.staging_test_final_write_barrier() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN PERFORM pg_advisory_xact_lock(52047); RETURN NEW; END $$;
                CREATE TRIGGER staging_test_final_write_barrier BEFORE UPDATE ON taxido.sandbox_quote_approval
                FOR EACH ROW WHEN (NEW.quote_id='%s') EXECUTE FUNCTION taxido.staging_test_final_write_barrier();
                """.formatted(blockedQuote));
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.concurrent.Future<tools.jackson.databind.JsonNode> checkout;
            java.util.concurrent.Future<tools.jackson.databind.JsonNode> accepted=null;
            try(var lock=env.sql.getDataSource().getConnection();var statement=lock.createStatement()) {
                lock.setAutoCommit(false);
                statement.execute("SELECT pg_advisory_xact_lock(52047)");
                int blocker;
                try(var result=statement.executeQuery("SELECT pg_backend_pid()")) {
                    assertThat(result.next()).isTrue();
                    blocker=result.getInt(1);
                }
                checkout=pool.submit(()->customer.call("POST","/payment-intents",Map.of("intentId",blockedIntent,"quoteId",blockedQuote),
                        409,UUID.randomUUID().toString()));
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(()->waitingBackend(blocker)!=null);
                if(parallel) {
                    int blockedCheckout=waitingBackend(blocker);
                    accepted=pool.submit(()->other.call("POST","/payment-intents",goodRequest,200,UUID.randomUUID().toString()));
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(()->waitingBackend(blockedCheckout)!=null);
                }
                assertThat(env.sql.queryForObject("SELECT clock_timestamp()<?",Boolean.class,Timestamp.from(deadline))).isTrue();
                env.sql.queryForList("SELECT pg_sleep(greatest(0,extract(epoch FROM ?::timestamptz-clock_timestamp())))",Timestamp.from(deadline));
                lock.commit();
            }
            assertThat(checkout.get(5,TimeUnit.SECONDS).path("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
            if(accepted!=null) assertThat(accepted.get(5,TimeUnit.SECONDS).path("status").asString()).isEqualTo("PENDING_AUTHORIZATION");
        } finally {
            env.sql.execute("DROP TRIGGER staging_test_final_write_barrier ON taxido.sandbox_quote_approval; DROP FUNCTION taxido.staging_test_final_write_barrier()");
        }
        assertReserved(1,goodCents);
        assertThat(env.sql.queryForObject("SELECT intent_id FROM taxido.sandbox_quote_approval WHERE quote_id=?",UUID.class,goodQuote)).isEqualTo(goodIntent);
        assertThat(env.sql.queryForObject("SELECT intent_id FROM taxido.sandbox_quote_approval WHERE quote_id=?",UUID.class,blockedQuote)).isNull();
        for(String table:java.util.List.of("payment_intent_event","gopay_operation","gopay_payment","sandbox_financial_reservation")) {
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE intent_id=?",Integer.class,blockedIntent)).isZero();
        }
        assertThat(status(goodIntent)).isEqualTo("PENDING_AUTHORIZATION");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent WHERE id=?",Integer.class,blockedIntent)).isZero();
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    private Integer waitingBackend(int blocker) {
        return env.sql.queryForObject("SELECT min(pid) FROM pg_stat_activity WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid))",
                Integer.class,blocker);
    }

    private UUID copyWithQuoteDeadline(UUID source,Instant deadline) {
        UUID id=UUID.randomUUID();
        assertThat(env.sql.update("""
                INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,
                    net_total,vat_total,gross_total,snapshot,confirmed_inputs)
                SELECT ?,owner_account_id,tariff_version_id,created_at,?,currency,net_total,vat_total,gross_total,
                    jsonb_set(jsonb_set(snapshot,'{quoteId}',to_jsonb(?::text)),'{expiresAt}',to_jsonb(?::text)),
                    confirmed_inputs
                FROM taxido.pricing_quote WHERE id=?
                """,id,Timestamp.from(deadline),id.toString(),deadline.toString(),source)).isOne();
        assertThat(env.sql.update("""
                INSERT INTO taxido.pricing_quote_route(quote_id,provider,route,acquired_at)
                SELECT ?,provider,route,acquired_at
                FROM taxido.pricing_quote_route WHERE quote_id=?
                """,id,source)).isOne();
        return id;
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void acceptedStagingOperationsDrainAfterBudgetClosure(boolean capture) throws Exception {
        var config=env.app.getBean(GoPayConfiguration.class);
        when(config.strictStagingSandbox()).thenReturn(true);
        UUID quote=quote();long amount=cents(quote);
        approveStaging(quote,owner(customer),amount,Instant.now().plusSeconds(60),capture);
        String key=UUID.randomUUID().toString();UUID id=create(quote,key);
        assertThat(env.sql.queryForObject("SELECT intent_id FROM taxido.sandbox_quote_approval WHERE quote_id=?",UUID.class,quote)).isEqualTo(id);
        var runtime=env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.sandbox_quote_approval SET allow_capture=? WHERE quote_id=?",!capture,quote))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->env.sql.update("UPDATE taxido.sandbox_quote_approval SET allow_capture=? WHERE quote_id=?",!capture,quote))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        closeBudget();
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);
        assertReserved(1,amount);
        var service=env.app.getBean(PaymentService.class);
        when(config.checkoutEnabled()).thenReturn(false);
        doCallRealMethod().when(service).cardEnabled();
        try {
            customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote()),503,UUID.randomUUID().toString());
            customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",quote),200,key);
            worker.runBatch();worker.runBatch();
            var gateway=env.app.getBean(GoPayPaymentGateway.class);
            if(capture) {
                assertThat(status(id)).isEqualTo("BOOKING_CREATED");
                UUID booking=env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,id);
                completeRide(booking);worker.runBatch();
                assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
                admin.call("POST","/admin/bookings/"+booking+"/refund",Map.of("approvalReference","CONTROLLED_REFUND"),409,UUID.randomUUID().toString());
                verify(gateway,times(1)).capture(anyString());verify(gateway,never()).voidAuthorization(anyString());
            } else {
                assertThat(status(id)).isEqualTo("EXPIRED");worker.runBatch();
                assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='VOID'",String.class,id)).isEqualTo("FINISHED");
                verify(gateway,times(1)).voidAuthorization(anyString());verify(gateway,never()).capture(anyString());
            }
            verify(gateway,times(1)).create(eq(id),eq(amount),anyString());verify(gateway,never()).refund(anyString(),anyLong());
            assertReserved(1,amount);
        } finally {
            when(config.checkoutEnabled()).thenReturn(true);
            doReturn(true).when(service).cardEnabled();
        }
    }

    @Test void strictWorkerDoesNotDispatchLegacyCreateWithOnlyV46Reservation() throws Exception {
        UUID id=create(quote(),UUID.randomUUID().toString());
        when(env.app.getBean(GoPayConfiguration.class).strictStagingSandbox()).thenReturn(true);
        worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,id)).isEqualTo("REVIEW");
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @Test void concurrentStagingApprovalsStillShareOneV46Budget() throws Exception {
        when(env.app.getBean(GoPayConfiguration.class).strictStagingSandbox()).thenReturn(true);
        UUID first=quote(),second=quote(other);
        long amount=cents(first);
        assertThat(cents(second)).isEqualTo(amount);
        budget=provision(amount,1,2,amount,owner(customer),owner(other));
        approveStaging(first,owner(customer),amount,Instant.now().plusSeconds(60),true);
        approveStaging(second,owner(other),amount,Instant.now().plusSeconds(60),true);
        try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(()->customer.send("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",first),UUID.randomUUID().toString(),false).statusCode());
            var b=pool.submit(()->other.send("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",second),UUID.randomUUID().toString(),false).statusCode());
            assertThat(java.util.List.of(a.get(15,java.util.concurrent.TimeUnit.SECONDS),b.get(15,java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertReserved(1,amount);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_quote_approval WHERE intent_id IS NOT NULL",Integer.class)).isOne();
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @Test void exactTotalAndReplayConsumeOneReservationPerIntent() throws Exception {
        UUID first=quote(),second=quote(other);
        long total=cents(first)+cents(second);
        budget=provision(Math.max(cents(first),cents(second)),2,3,total,owner(customer),owner(other));
        String key=UUID.randomUUID().toString();
        UUID id=create(first,key);
        customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",first),200,key);
        other.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",second),200,UUID.randomUUID().toString());
        assertReserved(2,total);
        assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @Test void oneCentOverTotalRollsBackIntentAndWork() throws Exception {
        UUID first=quote(),second=quote(other);
        long amount=cents(first);
        budget=provision(Math.max(amount,cents(second)),2,3,amount+cents(second)-1,owner(customer),owner(other));
        create(first,UUID.randomUUID().toString());
        var rejected=other.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",second),409,UUID.randomUUID().toString());
        assertThat(rejected.get("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
        assertReserved(1,amount);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isOne();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation",Integer.class)).isOne();
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @Test void dailySandboxLimitIsSharedAcrossCustomersBeforeProviderWork() throws Exception {
        closeBudget();
        UUID first=quote(),second=quote(other);
        long amount=cents(first);
        budget=GoPayTestConfiguration.admit(env,java.util.List.of(owner(customer),owner(other)),
                Math.max(amount,cents(second)),2,3,amount+cents(second),"CONTROLLED_DAILY_LIMIT",null,1);
        create(first,UUID.randomUUID().toString());
        var denied=other.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",second),409,UUID.randomUUID().toString());
        assertThat(denied.path("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
        assertReserved(1,amount);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation",Integer.class)).isOne();
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @Test void accountAndMerchantApprovalAreAuthoritativeAndCannotBeReopened() throws Exception {
        var config=env.app.getBean(GoPayConfiguration.class);
        when(config.merchantGoId()).thenReturn(9876543210L);
        try {
            assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
            var denied=customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote()),409,UUID.randomUUID().toString());
            assertThat(denied.get("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
        } finally {when(config.merchantGoId()).thenReturn(1234567890L);}
        var runtime=env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.sandbox_financial_budget SET closed_at=clock_timestamp() WHERE id=?",budget))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->runtime.update("DELETE FROM taxido.sandbox_financial_reservation"))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->GoPayTestConfiguration.admit(env,java.util.List.of(owner(customer)),10000,1,1,10000,"CONTROLLED_SECOND_OPEN"))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(()->env.sql.update("UPDATE taxido.sandbox_financial_budget SET opens_at=opens_at+interval '1 minute' WHERE id=?",budget))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        closeBudget();
        assertThatThrownBy(()->env.sql.update("UPDATE taxido.sandbox_financial_budget SET closed_at=NULL WHERE id=?",budget))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(customer.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
        assertReserved(0,0);
    }

    @Test void rollbackAfterReservationRestoresAllAvailability() throws Exception {
        UUID quote=quote(),intent=UUID.randomUUID();
        String key=UUID.randomUUID().toString();
        var body=Map.of("intentId",intent,"quoteId",quote);
        env.sql.execute("""
            CREATE FUNCTION taxido.fail_sandbox_reservation_commit() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN RAISE EXCEPTION 'Controlled commit failure'; END;
            $$;
            CREATE CONSTRAINT TRIGGER sandbox_reservation_test_fault AFTER INSERT ON taxido.sandbox_financial_reservation
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.fail_sandbox_reservation_commit()
            """);
        try {
            assertThat(customer.send("POST","/payment-intents",body,key,false).statusCode()).isBetween(500,599);
            assertReserved(0,0);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isZero();
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation",Integer.class)).isZero();
        } finally {
            env.sql.execute("DROP TRIGGER sandbox_reservation_test_fault ON taxido.sandbox_financial_reservation");
            env.sql.execute("DROP FUNCTION taxido.fail_sandbox_reservation_commit()");
        }
        customer.call("POST","/payment-intents",body,200,key);
        assertReserved(1,cents(quote));
        verifyNoInteractions(env.app.getBean(GoPayPaymentGateway.class));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void distinctAccountsAcrossTwoJvmProcessesShareOneIntentSlot(boolean strict) throws Exception {
        when(env.app.getBean(GoPayConfiguration.class).strictStagingSandbox()).thenReturn(strict);
        budget=provision(1000000,2,1,10000000,owner(customer),owner(other));
        try(var peer=new Ad03Peer(env,"--taxido.test.gopay.admission-file="+approvalFile,
                "--taxido.test.gopay.strict-staging-sandbox="+strict)) {
            assertThat(peer.process.pid()).isNotEqualTo(ProcessHandle.current().pid());
            var peerCustomer=env.new Client("http://127.0.0.1:"+java.nio.file.Files.readString(peer.ready).trim());
            peerCustomer.cookies.putAll(other.cookies);
            assertThat(owner(peerCustomer)).isEqualTo(owner(other));
            UUID first=quote(),second=quote(peerCustomer);
            if(strict) {
                approveStaging(first,owner(customer),cents(first),Instant.now().plusSeconds(60),true);
                approveStaging(second,owner(peerCustomer),cents(second),Instant.now().plusSeconds(60),true);
            }
            var ready=new java.util.concurrent.CountDownLatch(2);
            try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var local=pool.submit(()->raceCreate(customer,first,ready));
                var remote=pool.submit(()->raceCreate(peerCustomer,second,ready));
                assertThat(java.util.List.of(local.get(25,java.util.concurrent.TimeUnit.SECONDS),
                        remote.get(25,java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
            }
            assertReserved(1,cents(first));
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isOne();
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation",Integer.class)).isOne();
            if(strict)assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_quote_approval WHERE intent_id IS NOT NULL",Integer.class)).isOne();
            peer.crash();
        }
        restartApplication();
        assertThat(other.call("GET","/payments/methods",null,200).get("card").asBoolean()).isFalse();
        assertReserved(1,env.sql.queryForObject("SELECT amount_cents FROM taxido.gopay_payment",Long.class));
    }

    int raceCreate(FullRideTestEnvironment.Client client,UUID quote,java.util.concurrent.CountDownLatch ready) throws Exception {
        var body=Map.of("intentId",UUID.randomUUID(),"quoteId",quote);
        ready.countDown();
        assertThat(ready.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var result=client.send("POST","/payment-intents",body,UUID.randomUUID().toString(),false);
        if(result.statusCode()==409)assertThat(env.mapper.readTree(result.body()).get("code").asString()).isEqualTo("GOPAY_ADMISSION_DENIED");
        return result.statusCode();
    }

    @Test void paymentIntentsRemainOwnedAndCsrfProtected() throws Exception {
        UUID quote=quote();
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
        UUID booking=authorizedBooking();closeBudget();String path="/bookings/"+booking+"/cancel";
        other.call("POST",path,Map.of(),404);
        assertThat(customer.send("POST",path,Map.of(),null,true).statusCode()).isEqualTo(403);
        assertThat(customer.call("POST",path,Map.of(),200).get("status").asString()).isEqualTo("CANCELLED");
        customer.call("POST",path,Map.of(),200);
        worker.runBatch();worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("VOIDED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning WHERE booking_id=?",Integer.class,booking)).isZero();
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
        completeAsDriver(booking);
        return admin;
    }
    private FullRideTestEnvironment.Client completeAsDriver(UUID booking) throws Exception {
        var driver=startAsDriver(booking);
        driver.call("POST","/drivers/me/bookings/"+booking+"/complete",null,200);
        return driver;
    }
    private FullRideTestEnvironment.Client startAsDriver(UUID booking) throws Exception {
        var driver=acceptAsDriver(booking);
        for(String step:new String[]{"arrive","start"}) {CLOCK.time=Instant.now();driver.call("POST","/drivers/me/bookings/"+booking+"/"+step,ArrivalFixture.body(step,null),200);}
        CLOCK.time=Instant.now();
        RideDriveFixture.toDestination(env.sql,booking);
        return driver;
    }
    private FullRideTestEnvironment.Client acceptAsDriver(UUID booking) throws Exception {
        var driver=env.client();UUID account=driver.register("gopay-driver-"+UUID.randomUUID()+"@example.test");
        UUID driverId=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+driverId+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber","GP"+UUID.randomUUID().toString().substring(0,8),"brand","Fixture","model","Fixture","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);driver.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        UUID offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(env.app,booking,driverId).offerId();
        driver.call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),200);
        CLOCK.time=Instant.now();
        return driver;
    }
    // Ride integrity (RIDE-INTEGRITY-01). The ordered ride goes from PICKUP to DROPOFF, about 36 km.
    private static final double[] PICKUP={48.123456,17.123456},DROPOFF={48.4,17.4},FAR={49.1,18.0},NEARBY={48.126156,17.123456};

    @Test void manualArrivalFromHundredKilometresIsRefusedEvenWhenTheFarPositionIsMinutesOld() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);
        position(booking,FAR,10,CLOCK.time);
        for(int attempt=0;attempt<3;attempt++)
            assertThat(command(driver,booking,"arrive",Map.of("mode","MANUAL"),409).get("code").asString()).isEqualTo("ARRIVAL_TOO_FAR");
        command(driver,booking,"arrive",Map.of("mode","STANDARD"),409);
        position(booking,FAR,10,CLOCK.time.minusSeconds(240));
        assertThat(command(driver,booking,"arrive",Map.of("mode","MANUAL"),409).get("code").asString()).isEqualTo("ARRIVAL_TOO_FAR");
        command(driver,booking,"start",null,409);command(driver,booking,"complete",null,409);
        assertThat(bookingStatus(booking)).isEqualTo("ASSIGNED");
        assertThat(captureOperations(booking)).isZero();
    }

    @Test void manualArrivalNearbyWithImpreciseGpsAndAnEarlyExitIsChargedNormally() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);
        position(booking,NEARBY,100,CLOCK.time);
        command(driver,booking,"arrive",Map.of("mode","MANUAL"),200);command(driver,booking,"start",null,200);
        // The customer gets out after about one kilometre.
        CLOCK.time=CLOCK.time.plusSeconds(120);position(booking,new double[]{48.133,17.123456},10,CLOCK.time);
        command(driver,booking,"complete",null,200);
        assertCharged(booking);
    }

    @Test void standardArrivalAndAVeryShortOrderedRideAreChargedWithoutAnyMinimum() throws Exception {
        UUID quote=UUID.fromString(customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                "pickup",Map.of("latitude",PICKUP[0],"longitude",PICKUP[1]),"dropoff",Map.of("latitude",48.1245,"longitude",17.123456)),201).get("quoteId").asString());
        UUID intent=create(quote,UUID.randomUUID().toString());worker.runBatch();worker.runBatch();
        UUID booking=env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,intent);
        var driver=acceptAsDriver(booking);position(booking,PICKUP,10,CLOCK.time);
        command(driver,booking,"arrive",Map.of("mode","STANDARD"),200);command(driver,booking,"start",null,200);
        command(driver,booking,"complete",null,200);
        assertCharged(booking);
    }

    @Test void gpsAndInternetOutageForTheWholeRideIsChargedOnceTheTripWasPhysicallyPossibleAcrossARestart() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);position(booking,PICKUP,10,CLOCK.time);
        command(driver,booking,"arrive",Map.of("mode","STANDARD"),200);command(driver,booking,"start",null,200);
        restartApplication();
        CLOCK.time=CLOCK.time.plusSeconds(700);
        command(driver,booking,"complete",null,200);command(driver,booking,"complete",null,200);
        assertCharged(booking);
    }

    @Test void instantStartAndCompleteWithoutMovementHoldsTheReservationAndOnlyAnAdministratorCanChargeItOnce() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);position(booking,PICKUP,10,CLOCK.time);
        command(driver,booking,"arrive",Map.of("mode","STANDARD"),200);command(driver,booking,"start",null,200);
        var second=env.client();second.cookies.putAll(driver.cookies);
        try(var tasks=Executors.newFixedThreadPool(2)) {
            var one=tasks.submit(()->command(driver,booking,"complete",null,200));
            var two=tasks.submit(()->command(second,booking,"complete",null,200));
            assertThat(one.get(20,TimeUnit.SECONDS)).isEqualTo(two.get(20,TimeUnit.SECONDS));
        }
        worker.runBatch();worker.runBatch();
        assertHeld(booking,"NO_MOVEMENT");
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("reconciliation").asString()).isEqualTo("REVIEW");
        // The database itself refuses a capture of a held ride.
        UUID intent=boundIntent(booking);
        long cents=env.sql.queryForObject("SELECT amount_cents FROM taxido.gopay_payment WHERE intent_id=?",Long.class,intent);
        var operations=env.app.getBean(eu.taxido.backend.payments.repository.GoPayOperationRepository.class);
        assertThatThrownBy(()->operations.enqueue(intent,"CAPTURE",cents,null,new byte[32],null))
                .rootCause().hasMessageContaining("held ride payment");
        String path="/admin/bookings/"+booking+"/payment-decision";
        var capture=Map.of("decision","CAPTURE","note","Customer confirmed the ride");
        driver.call("POST",path,capture,403);customer.call("POST",path,capture,403);
        admin.call("POST",path,capture,200);admin.call("POST",path,capture,200);
        assertThat(admin.call("POST",path,Map.of("decision","RELEASE","note","Changed mind"),409).get("code").asString()).isEqualTo("PAYMENT_HOLD_DECIDED");
        worker.runBatch();worker.runBatch();
        assertCharged(booking);
    }

    @Test void unverifiedRideIsNeverCapturedAndItsReservationIsReleasedWhenTheReviewWindowEnds() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);
        // Direct API use with no position at all: arrival is possible, charging is not.
        env.sql.update("DELETE FROM taxido.driver_current_location");
        command(driver,booking,"arrive",Map.of("mode","MANUAL"),200);command(driver,booking,"start",null,200);
        CLOCK.time=CLOCK.time.plusSeconds(700);
        command(driver,booking,"complete",null,200);
        worker.runBatch();
        assertHeld(booking,"PICKUP_NOT_CONFIRMED");
        CLOCK.time=CLOCK.time.plus(Duration.ofHours(73));
        worker.runBatch();worker.runBatch();worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("VOIDED");
        assertThat(env.sql.queryForObject("SELECT decision FROM taxido.payment_hold WHERE booking_id=?",String.class,booking)).isEqualTo("RELEASE");
        assertThat(captureOperations(booking)).isZero();
        assertThat(earnings(booking)).isZero();
        var gateway=env.app.getBean(GoPayPaymentGateway.class);
        verify(gateway,never()).capture(anyString());
    }

    /** The Driver's newest server-side position, as the upload endpoint would have stored it. */
    private void position(UUID booking,double[] at,double accuracy,Instant when) {
        env.sql.update("DELETE FROM taxido.driver_current_location WHERE driver_id IN (SELECT driver_id FROM taxido.dispatch_capacity_reservation WHERE booking_id=?)",booking);
        env.sql.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                SELECT driver_id,?,?,?,?,? FROM taxido.dispatch_capacity_reservation WHERE booking_id=?
                """,at[0],at[1],accuracy,Timestamp.from(when),Timestamp.from(when),booking);
    }
    private tools.jackson.databind.JsonNode command(FullRideTestEnvironment.Client driver,UUID booking,String action,Object body,int expected) throws Exception {
        return driver.call("POST","/drivers/me/bookings/"+booking+"/"+action,body,expected);
    }
    private String bookingStatus(UUID booking) {return env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking);}
    private int captureOperations(UUID booking) {
        return env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",Integer.class,boundIntent(booking));
    }
    private int earnings(UUID booking) {return env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning WHERE booking_id=?",Integer.class,booking);}
    private void assertCharged(UUID booking) throws Exception {
        worker.runBatch();worker.runBatch();
        assertThat(bookingStatus(booking)).isEqualTo("COMPLETED");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("CAPTURED");
        assertThat(captureOperations(booking)).isOne();
        assertThat(earnings(booking)).isOne();
    }
    private void assertHeld(UUID booking,String reason) {
        assertThat(bookingStatus(booking)).isEqualTo("COMPLETED");
        assertThat(env.sql.queryForObject("SELECT reason FROM taxido.payment_hold WHERE booking_id=?",String.class,booking)).isEqualTo(reason);
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("AUTHORIZED");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,booking)).isEqualTo("RELEASED");
        assertThat(captureOperations(booking)).isZero();
        assertThat(earnings(booking)).isZero();
    }
    // PAYMENT-INTEGRITY-01: GoPay ends an authorization on its own (QA scenarios S16-S18, BUG-002).
    @ParameterizedTest @ValueSource(strings={"SEARCHING","ASSIGNED","ARRIVED"})
    void reservationCancelledByTheProviderEndsAnUnstartedRide(String phase) throws Exception {
        UUID booking=authorizedBooking();var driver=phase.equals("SEARCHING")?null:acceptAsDriver(booking);
        if(phase.equals("ARRIVED")) {position(booking,PICKUP,10,CLOCK.time);command(driver,booking,"arrive",Map.of("mode","STANDARD"),200);}
        state=GoPayPaymentGateway.State.CANCELED;
        callback(providerPayment(booking));callback(providerPayment(booking));
        worker.runBatch();worker.runBatch();worker.runBatch();
        assertEndedWithoutMoney(booking);
        if(driver!=null) {
            command(driver,booking,"start",null,404);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,booking)).isZero();
        }
        // The customer may order again; nothing was reserved without them.
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isOne();
        state=GoPayPaymentGateway.State.AUTHORIZED;
        assertThat(authorizedBooking()).isNotEqualTo(booking);
    }
    @Test void expiredAuthorizationEndsTheSearchAndSurvivesARestartOfTheWorker() throws Exception {
        UUID booking=authorizedBooking();
        state=GoPayPaymentGateway.State.TIMEOUTED;callback(providerPayment(booking));
        restartApplication();
        worker.runBatch();worker.runBatch();worker.runBatch();
        assertEndedWithoutMoney(booking);
    }
    @Test void reservationCancelledDuringTheRideLetsTheDriverFinishButNeverPaysOrCaptures() throws Exception {
        UUID booking=authorizedBooking();var driver=startAsDriver(booking);
        state=GoPayPaymentGateway.State.CANCELED;callback(providerPayment(booking));
        worker.runBatch();worker.runBatch();
        assertThat(bookingStatus(booking)).isEqualTo("IN_PROGRESS");
        assertThat(recordStatus(booking)).isEqualTo("RECONCILIATION_REQUIRED");
        command(driver,booking,"complete",null,200);command(driver,booking,"complete",null,200);
        worker.runBatch();worker.runBatch();
        assertIncident(booking,driver);
        assertThat(captureOperations(booking)).isZero();
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).capture(anyString());
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).voidAuthorization(anyString());
        // Even a manual insert cannot capture what no longer exists.
        UUID intent=boundIntent(booking);
        var operations=env.app.getBean(eu.taxido.backend.payments.repository.GoPayOperationRepository.class);
        long cents=env.sql.queryForObject("SELECT amount_cents FROM taxido.gopay_payment WHERE intent_id=?",Long.class,intent);
        assertThatThrownBy(()->operations.enqueue(intent,"CAPTURE",cents,null,new byte[32],null))
                .rootCause().hasMessageContaining("lost reservation");
    }
    @Test void cancellationNobodyAnnouncedIsFoundByTheCaptureCheckWithoutACaptureRequest() throws Exception {
        UUID booking=authorizedBooking();var driver=completeAsDriver(booking);
        state=GoPayPaymentGateway.State.CANCELED;
        worker.runBatch();worker.runBatch();
        assertIncident(booking,driver);
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",String.class,boundIntent(booking))).isEqualTo("FAILED");
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).capture(anyString());
    }
    @Test void heldRideWhoseReservationVanishedCannotBeCapturedByAnAdministrator() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);position(booking,PICKUP,10,CLOCK.time);
        command(driver,booking,"arrive",Map.of("mode","STANDARD"),200);command(driver,booking,"start",null,200);
        command(driver,booking,"complete",null,200);
        state=GoPayPaymentGateway.State.CANCELED;callback(providerPayment(booking));
        worker.runBatch();worker.runBatch();
        String path="/admin/bookings/"+booking+"/payment-decision";
        assertThat(admin.call("POST",path,Map.of("decision","CAPTURE","note","Customer confirmed the ride"),409).get("code").asString())
                .isEqualTo("PAYMENT_AUTHORIZATION_INVALID");
        admin.call("POST",path,Map.of("decision","RELEASE","note","Reservation is gone"),200);
        worker.runBatch();worker.runBatch();
        // The release closes the receipt: there is nothing left to void at the provider.
        assertThat(captureOperations(booking)).isZero();assertThat(recordStatus(booking)).isEqualTo("VOIDED");
        var payment=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(payment.get("review").asString()).isEqualTo("RELEASED");assertThat(payment.get("reservationLost").asBoolean()).isTrue();
    }
    @Test void startRacingTheCancellationLeavesExactlyOneConsistentOutcome() throws Exception {
        UUID booking=authorizedBooking();var driver=acceptAsDriver(booking);position(booking,PICKUP,10,CLOCK.time);
        command(driver,booking,"arrive",Map.of("mode","STANDARD"),200);
        state=GoPayPaymentGateway.State.CANCELED;callback(providerPayment(booking));
        try(var tasks=Executors.newFixedThreadPool(2)) {
            var start=tasks.submit(()->driver.send("POST","/drivers/me/bookings/"+booking+"/start",null,null,false).statusCode());
            var recovery=tasks.submit(()->{worker.runBatch();worker.runBatch();return 0;});
            start.get(30,TimeUnit.SECONDS);recovery.get(30,TimeUnit.SECONDS);
        }
        worker.runBatch();worker.runBatch();
        if(bookingStatus(booking).equals("IN_PROGRESS")) assertThat(recordStatus(booking)).isEqualTo("RECONCILIATION_REQUIRED");
        else assertEndedWithoutMoney(booking);
        assertThat(captureOperations(booking)).isZero();
    }
    @Test void unreachableProviderIsNotTreatedAsACancellation() throws Exception {
        UUID booking=authorizedBooking();providerDown=true;
        callback(providerPayment(booking));worker.runBatch();worker.runBatch();
        assertThat(bookingStatus(booking)).isEqualTo("SEARCHING");assertThat(recordStatus(booking)).isEqualTo("AUTHORIZED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.lost_reservation",Integer.class)).isZero();
    }
    private long providerPayment(UUID booking) {
        return env.sql.queryForObject("SELECT provider_payment_id FROM taxido.gopay_payment WHERE intent_id=?",Long.class,boundIntent(booking));
    }
    private String recordStatus(UUID booking) {return env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking);}
    private void assertEndedWithoutMoney(UUID booking) throws Exception {
        assertThat(bookingStatus(booking)).isEqualTo("CANCELLED");
        assertThat(recordStatus(booking)).isEqualTo("VOIDED");
        var payment=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(payment.get("reservationLost").asBoolean()).isTrue();assertThat(payment.has("reconciliation")).isFalse();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND reason_code='PAYMENT_RESERVATION_LOST' AND operation='CANCEL'",Integer.class,booking)).isOne();
        assertThat(captureOperations(booking)).isZero();assertThat(earnings(booking)).isZero();
    }
    private void assertIncident(UUID booking,FullRideTestEnvironment.Client driver) throws Exception {
        assertThat(bookingStatus(booking)).isEqualTo("COMPLETED");
        assertThat(recordStatus(booking)).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(env.sql.queryForObject("SELECT captured_at IS NULL AND disposition='REVIEW' FROM taxido.gopay_payment WHERE intent_id=?",Boolean.class,boundIntent(booking))).isTrue();
        assertThat(earnings(booking)).isOne();
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200).get("status").asString()).isEqualTo("REVIEW");
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/summary",null,200).get("allTime").get("confirmedEarnings").decimalValue()).isZero();
    }

    void restartApplication() {
        env.app.close();
        env.app=new org.springframework.boot.builder.SpringApplicationBuilder(TaxidoApplication.class).sources(Configuration.class).profiles("local","test").run(env.runtimeArguments);
        env.origin="http://127.0.0.1:"+((org.springframework.boot.web.server.context.WebServerApplicationContext)env.app).getWebServer().getPort();
        worker=env.app.getBean(GoPayLifecycle.class);
        when(env.app.getBean(GoPayConfiguration.class).nativeAdmissionFile()).thenReturn(approvalFile);
    }
    private void selectCommissionPolicy(int version) {
        configureCommissionPolicy(version,true);
    }
    private void configureCommissionPolicy(int version,boolean enabled) {
        env.runtimeArguments=java.util.Arrays.stream(env.runtimeArguments)
                .map(argument->{
                    if(argument.startsWith("--taxido.earnings.sandbox.policy-version="))
                        return "--taxido.earnings.sandbox.policy-version="+version;
                    if(argument.startsWith("--taxido.earnings.sandbox.enabled="))
                        return "--taxido.earnings.sandbox.enabled="+enabled;
                    return argument;
                })
                .toArray(String[]::new);
        restartApplication();
    }

    @Test void delayedCaptureFailureAndStatusReplaysKeepOneSettlement() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);
        var driver=completeAsDriver(booking);
        var accepted=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        UUID capture=operationId(intent,"CAPTURE"),status=operationId(intent,"STATUS");
        var gate=new GoPayRecoveryHttpFixture.StatusGate(new CountDownLatch(1),new CountDownLatch(1));
        providerHttp.lostResponse="CAPTURE";
        providerHttp.captureGate=gate;
        try(var executor=Executors.newSingleThreadExecutor()) {
            var old=executor.submit(worker::runBatch);
            try {
                assertThat(gate.entered().await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(operationState(capture)).isEqualTo("IN_FLIGHT");
                assertThat(receiptRevision(booking)).isOne();
                assertThat(financialEvents(booking)).isEmpty();
                callback(providerHttp.paymentId());
                callback(providerHttp.paymentId());
                assertThat(worker.runBatch()).isOne();
                assertThat(operationState(capture)).isEqualTo("IN_FLIGHT");
                assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+capture);
                assertThat(receiptRevision(booking)).isEqualTo(2);
                assertThat(providerHttp.mutations()).isEqualTo(2);
                assertCaptureObservation(status);
            } finally {gate.release().countDown();}
            assertThat(old.get(10,TimeUnit.SECONDS)).isOne();
        }
        assertThat(operationState(capture)).isEqualTo("FINISHED");
        assertThat(receiptRevision(booking)).isEqualTo(2);
        int reads=providerHttp.count("STATUS");
        dueStatus(intent);
        assertThat(worker.runBatch()).isOne();
        for(String observed:new String[]{"PAID","CREATED","AUTHORIZED","PAID"}) {
            providerHttp.state=observed;
            replayStatus(intent);
            var receipt=customer.call("GET","/bookings/"+booking+"/payment",null,200);
            assertThat(receipt.get("status").asString()).isEqualTo("CAPTURED");
            assertThat(receipt.has("reconciliation")).isFalse();
            assertThat(receipt.get("amount")).isEqualTo(accepted.get("amount"));
            assertThat(receipt.get("currency")).isEqualTo(accepted.get("currency"));
            assertThat(receiptRevision(booking)).isEqualTo(2);
            assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+capture);
            assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200).get("status").asString()).isEqualTo("CONFIRMED");
        }
        assertThat(providerHttp.count("STATUS")).isEqualTo(reads+5);
        assertThat(providerHttp.mutations()).isEqualTo(2);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning WHERE booking_id=?",Integer.class,booking)).isOne();
        assertThat(env.sql.queryForObject("""
                SELECT encode(key_hash,'hex') FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id
                WHERE p.booking_id=? AND e.operation='CAPTURE'
                """,String.class,booking)).isEqualTo(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(("CAPTURE:"+capture).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }

    @Test void expiredStatusCannotCommitEvidenceAfterReplacementClaim() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);
        completeRide(booking);
        UUID capture=operationId(intent,"CAPTURE"),status=operationId(intent,"STATUS");
        providerHttp.lostResponse="CAPTURE";
        worker.runBatch();
        providerHttp.state="AUTHORIZED";
        dueStatus(intent);
        var gate=new GoPayRecoveryHttpFixture.StatusGate(new CountDownLatch(1),new CountDownLatch(1));
        providerHttp.statusGate=gate;
        int observations;
        int statusRevision;
        UUID expiredToken;
        try(var executor=Executors.newSingleThreadExecutor()) {
            var old=executor.submit(worker::runBatch);
            try {
                assertThat(gate.entered().await(5,TimeUnit.SECONDS)).isTrue();
                expiredToken=env.sql.queryForObject("SELECT lease_token FROM taxido.gopay_operation WHERE id=?",UUID.class,status);
                expireClaim(status);
                providerHttp.statusGate=null;
                providerHttp.state="PAID";
                assertThat(worker.runBatch()).isZero(); // expired lease schedules bounded retry
                dueStatus(intent);
                assertThat(worker.runBatch()).isOne();
                observations=observationCount(intent);
                statusRevision=env.sql.queryForObject("SELECT revision FROM taxido.gopay_operation WHERE id=?",Integer.class,status);
            } finally {gate.release().countDown();}
            assertThat(old.get(10,TimeUnit.SECONDS)).isOne();
        }
        assertThat(observationCount(intent)).isEqualTo(observations);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_observation WHERE lease_token=?",Integer.class,expiredToken)).isZero();
        assertThat(env.sql.queryForObject("SELECT revision FROM taxido.gopay_operation WHERE id=?",Integer.class,status)).isEqualTo(statusRevision);
        assertThat(operationState(status)).isEqualTo("FINISHED");
        assertThat(operationState(capture)).isEqualTo("FINISHED");
        assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+capture);
        assertThat(receiptRevision(booking)).isEqualTo(3);
        assertThat(providerHttp.mutations()).isEqualTo(2);
    }

    @Test void rejectedFinancialCommitRollsBackEvidenceReceiptAndEarningsTogether() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);
        var driver=completeAsDriver(booking);
        UUID capture=operationId(intent,"CAPTURE");
        int observations=observationCount(intent);
        env.sql.execute("""
                CREATE FUNCTION taxido.test_reject_capture() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fixture financial commit rejected' USING ERRCODE='23514'; END $$;
                CREATE CONSTRAINT TRIGGER test_reject_capture AFTER INSERT ON taxido.payment_event
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.operation='CAPTURE')
                EXECUTE FUNCTION taxido.test_reject_capture()
                """);
        try {
            assertThatThrownBy(()->worker.runBatch()).hasStackTraceContaining("fixture financial commit rejected");
        } finally {
            env.sql.execute("DROP TRIGGER test_reject_capture ON taxido.payment_event; DROP FUNCTION taxido.test_reject_capture()");
        }
        assertThat(operationState(capture)).isEqualTo("IN_FLIGHT");
        assertThat(observationCount(intent)).isEqualTo(observations);
        assertThat(env.sql.queryForObject("SELECT captured_at FROM taxido.gopay_payment WHERE intent_id=?",Timestamp.class,intent)).isNull();
        assertThat(financialEvents(booking)).isEmpty();
        assertThat(receiptRevision(booking)).isOne();
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200).get("status").asString()).isEqualTo("PENDING");
        expireClaim(capture);
        assertThat(worker.runBatch()).isOne();
        assertThat(operationState(capture)).isEqualTo("FINISHED");
        assertThat(observationCount(intent)).isEqualTo(observations+1);
        assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+capture);
        assertThat(receiptRevision(booking)).isEqualTo(2);
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(providerHttp.mutations()).isEqualTo(2);
    }

    @Test void statusRepairsLegacyCaptureProjectionWithoutInsertingAnotherCapture() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);
        var driver=completeAsDriver(booking);
        UUID status=operationId(intent,"STATUS");
        providerHttp.lostResponse="CAPTURE";
        worker.runBatch();
        dueStatus(intent);
        worker.runBatch();
        var original=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        // Model the historical STATUS adapter reference and the old refund-failure projection.
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
        tx.executeWithoutResult(ignored->{
            env.sql.execute("ALTER TABLE taxido.payment_event DISABLE TRIGGER payment_event_immutable");
            env.sql.update("""
                    UPDATE taxido.payment_event e SET adapter_reference=?,key_hash=sha256(convert_to('CAPTURE:'||?,'UTF8'))
                    FROM taxido.payment_record p WHERE e.payment_id=p.id AND p.booking_id=? AND e.operation='CAPTURE'
                    """,status,status.toString(),booking);
            env.sql.execute("ALTER TABLE taxido.payment_event ENABLE TRIGGER payment_event_immutable");
            env.sql.update("UPDATE taxido.payment_record SET status='RECONCILIATION_REQUIRED',revision=revision+1 WHERE booking_id=?",booking);
            env.sql.update("""
                    INSERT INTO taxido.payment_event(id,payment_id,revision,operation,status,actor_account_id,source,key_hash,occurred_at,adapter_reference)
                    SELECT ?,p.id,p.revision,'RECONCILE',p.status,g.owner_account_id,'GOPAY',sha256(convert_to('RECONCILE:'||?,'UTF8')),clock_timestamp(),?
                    FROM taxido.payment_record p JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id WHERE p.booking_id=?
                    """,UUID.randomUUID(),status.toString(),status,booking);
        });
        var oldHistory=env.sql.queryForList("""
                SELECT e.* FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id
                WHERE p.booking_id=? ORDER BY e.revision
                """,booking);
        for(int replay=0;replay<2;replay++) {
            replayStatus(intent);
            assertThat(receiptRevision(booking)).isEqualTo(5);
            var receipt=customer.call("GET","/bookings/"+booking+"/payment",null,200);
            assertThat(receipt.get("status").asString()).isEqualTo("CAPTURED");
            assertThat(receipt.get("settledAt")).isEqualTo(original.get("settledAt"));
            assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+status);
        }
        assertThat(env.sql.queryForList("""
                SELECT e.* FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id
                WHERE p.booking_id=? AND e.revision<5 ORDER BY e.revision
                """,booking)).usingRecursiveComparison().isEqualTo(oldHistory);
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(providerHttp.mutations()).isEqualTo(2);
    }

    private UUID boundIntent(UUID booking) {
        return env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,booking);
    }
    private UUID operationId(UUID intent,String kind) {
        return env.sql.queryForObject("SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind=?",UUID.class,intent,kind);
    }
    private String operationState(UUID operation) {
        return env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE id=?",String.class,operation);
    }
    private int receiptRevision(UUID booking) {
        return env.sql.queryForObject("SELECT revision FROM taxido.payment_record WHERE booking_id=?",Integer.class,booking);
    }
    private int observationCount(UUID intent) {
        return env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_observation WHERE intent_id=?",Integer.class,intent);
    }
    private java.util.List<String> financialEvents(UUID booking) {
        return env.sql.queryForList("""
                SELECT e.operation||':'||e.adapter_reference FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id
                WHERE p.booking_id=? AND e.operation IN ('CAPTURE','VOID','REFUND') ORDER BY e.revision
                """,String.class,booking);
    }
    private void assertCaptureObservation(UUID status) {
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_observation WHERE operation_id=? AND provider_state='PAID'",Integer.class,status)).isOne();
    }
    private void dueStatus(UUID intent) {
        assertThat(env.sql.update("""
                UPDATE taxido.gopay_operation SET next_attempt_at=clock_timestamp(),revision=revision+1
                WHERE intent_id=? AND kind='STATUS' AND state='READY'
                """,intent)).isOne();
    }
    private void replayStatus(UUID intent) throws Exception {
        customer.call("POST","/payment-intents/"+intent+"/reconcile",Map.of(),200,UUID.randomUUID().toString());
        assertThat(worker.runBatch()).isOne();
    }
    private void callback(long payment) throws Exception {
        var request=java.net.http.HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/payments/gopay/notifications?id="+payment)).GET().build();
        assertThat(env.http.send(request,java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
    }
    private void expireClaim(UUID operation) {
        // Advance the deadline in the isolated database while preserving the original state and token.
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
        tx.executeWithoutResult(ignored->{
            env.sql.execute("ALTER TABLE taxido.gopay_operation DISABLE TRIGGER gopay_operation_guard");
            assertThat(env.sql.update("""
                    UPDATE taxido.gopay_operation SET lease_until=clock_timestamp()-interval '1 millisecond',revision=revision+1
                    WHERE id=? AND state='IN_FLIGHT'
                    """,operation)).isOne();
            env.sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            env.sql.execute("ALTER TABLE taxido.gopay_operation ENABLE TRIGGER gopay_operation_guard");
        });
    }

    @Test void databaseRejectsMismatchedVersionAndRateOnAnOtherwiseEligibleBooking() throws Exception {
        try {
            configureCommissionPolicy(2,false);
            UUID booking=authorizedBooking();
            assertThat(booking).isNotNull();
            var runtime=env.app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            assertThatThrownBy(()->runtime.update("""
                    INSERT INTO taxido.sandbox_earning_terms(booking_id,payment_id,booked_at,activated_at,activation_reference,
                        policy_version,commission_rate,commission_basis,rounding,gross_amount,currency,payment_method,environment)
                    SELECT b.id,p.id,b.created_at,b.created_at,'CONTROLLED_MISMATCH',2,0.10,'GROSS_TOTAL','HALF_UP',
                        b.gross_total,b.currency,b.payment_method,'SANDBOX'
                    FROM taxido.booking b JOIN taxido.payment_record p ON p.booking_id=b.id WHERE b.id=?
                    """,booking)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                    .rootCause().hasMessageContaining("sandbox_terms_commission_policy_fk");
            assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.sandbox_earning_terms WHERE booking_id=?",
                    Integer.class,booking)).isZero();
        } finally {selectCommissionPolicy(2);}
    }

    @Test void v59CommissionHistoryStaysExactAndNewBookingsUseTheSelectedPolicy() throws Exception {
        try {
            selectCommissionPolicy(1);
            UUID old=authorizedBooking();
            selectCommissionPolicy(2);
            state=GoPayPaymentGateway.State.AUTHORIZED;
            var oldDriver=completeAsDriver(old);
            worker.runBatch();worker.runBatch();
            String oldEarning="/drivers/me/earnings/sandbox/"+old;
            var historical=oldDriver.call("GET",oldEarning,null,200);
            assertThat(historical.get("policyVersion").asInt()).isEqualTo(1);
            assertThat(historical.get("commissionRate").decimalValue()).isEqualByComparingTo("0.10");
            SandboxCommissionMigrationFixture.verifyUpgrade(env,old);

            state=GoPayPaymentGateway.State.AUTHORIZED;
            UUID next=authorizedBooking();
            var newDriver=completeAsDriver(next);
            var current=newDriver.call("GET","/drivers/me/earnings/sandbox/"+next,null,200);
            assertThat(current.get("policyVersion").asInt()).isEqualTo(2);
            assertThat(current.get("commissionRate").decimalValue()).isEqualByComparingTo("0.05");
            var gross=current.get("grossAmount").decimalValue();
            var commission=current.get("platformCommission").decimalValue();
            assertThat(commission).isEqualByComparingTo(gross.multiply(new java.math.BigDecimal("0.05"))
                    .setScale(2,java.math.RoundingMode.HALF_UP));
            assertThat(commission.add(current.get("driverEarning").decimalValue())).isEqualByComparingTo(gross);
            assertThat(env.sql.queryForObject("""
                    SELECT q.gross_total=b.gross_total AND b.gross_total=p.amount AND p.amount*100=g.amount_cents
                    FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id
                    JOIN taxido.payment_record p ON p.booking_id=b.id JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id
                    WHERE b.id=?
                    """,Boolean.class,next)).isTrue();
            assertThat(oldDriver.call("GET",oldEarning,null,200)).isEqualTo(historical);
        } finally {
            if(java.util.Arrays.asList(env.runtimeArguments).contains("--taxido.earnings.sandbox.policy-version=1"))
                selectCommissionPolicy(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"CAPTURE","VOID","REFUND"})
    void lostFinancialResponseRecoversAfterRestartUsingStatusWithoutRepeatingTheMutation(String kind) throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking();FullRideTestEnvironment.Client admin=null;
        String refundKey=UUID.randomUUID().toString();var approval=Map.of("approvalReference","TEST_LOST_RESPONSE_REFUND");
        if(kind.equals("VOID"))customer.call("POST","/bookings/"+booking+"/cancel",null,200);
        else {
            admin=completeRide(booking);
            if(kind.equals("REFUND")) {worker.runBatch();admin.call("POST","/admin/bookings/"+booking+"/refund",approval,202,refundKey);}
        }
        var originalGateway=env.app.getBean(GoPayPaymentGateway.class);clearInvocations(originalGateway);
        UUID intent=env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,booking);
        UUID mutation=operationId(intent,kind),statusOperation=operationId(intent,"STATUS");
        UUID earlierCapture=kind.equals("REFUND")?operationId(intent,"CAPTURE"):null;
        long cents=env.sql.queryForObject("SELECT amount_cents FROM taxido.gopay_payment WHERE intent_id=?",Long.class,intent);
        int countBeforeLoss=providerHttp.mutations();
        providerHttp.lostResponse=kind;worker.runBatch();
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind=?",String.class,intent,kind)).isEqualTo("UNKNOWN");
        var uncertain=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(uncertain.get("status").asString()).isEqualTo(kind.equals("REFUND")?"CAPTURED":"RECONCILIATION_REQUIRED");
        assertThat(uncertain.get("reconciliation").asString()).isEqualTo("UNKNOWN");
        assertThat(receiptRevision(booking)).isEqualTo(2);
        if(earlierCapture==null)assertThat(financialEvents(booking)).isEmpty();
        else assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+earlierCapture);
        restartApplication();
        String expected=kind.equals("CAPTURE")?"CAPTURED":kind.equals("VOID")?"VOIDED":"REFUNDED";
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(()->{
            worker.runBatch();return env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking).equals(expected);
        });
        replayStatus(intent);
        providerHttp.state=kind.equals("VOID")?"PAID":kind.equals("REFUND")?"PAID":"CREATED";
        replayStatus(intent);
        assertThat(operationId(intent,kind)).isEqualTo(mutation);
        assertThat(operationId(intent,"STATUS")).isEqualTo(statusOperation);
        assertThat(receiptRevision(booking)).isEqualTo(3);
        if(earlierCapture==null)assertThat(financialEvents(booking)).containsExactly(kind+":"+mutation);
        else assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+earlierCapture,"REFUND:"+mutation);
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo(expected);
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
        assertThat(providerHttp.count(kind)).isOne();
        assertThat(providerHttp.mutations()).isEqualTo(countBeforeLoss+1);
    }

    @Test void shutdownDuringScheduledCaptureRecoversFromTheDurableLease() throws Exception {
        UUID booking=authorizedBooking();
        completeRide(booking);
        UUID intent=env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,booking);
        String operation=" FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'";
        var pause=new CapturePause(new CountDownLatch(1),new CountDownLatch(1),new CountDownLatch(1));
        var originalArguments=env.runtimeArguments;
        capturePause=pause;
        try {
            env.runtimeArguments=java.util.stream.Stream.concat(java.util.Arrays.stream(originalArguments),
                    java.util.stream.Stream.of("--taxido.payments.gopay.worker-enabled=true",
                            "--spring.lifecycle.timeout-per-shutdown-phase=200ms")).toArray(String[]::new);
            restartApplication();
            var originalGateway=env.app.getBean(GoPayPaymentGateway.class);
            var scheduler=env.app.getBean("goPayScheduler",org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class);
            assertThat(pause.entered().await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(env.sql.queryForObject("SELECT state"+operation,String.class,intent)).isEqualTo("IN_FLIGHT");
            env.app.close();
            assertThat(pause.interrupted().getCount()).isZero();
            assertThat(scheduler.getScheduledThreadPoolExecutor().isTerminated()).isTrue();
            verify(originalGateway,times(1)).capture(anyString());
            assertThat(env.sql.queryForObject("SELECT state"+operation,String.class,intent)).isEqualTo("IN_FLIGHT");
            assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking))
                    .isEqualTo("AUTHORIZED");

            capturePause=null;
            restartApplication();
            org.awaitility.Awaitility.await().pollInterval(Duration.ofMillis(200)).atMost(Duration.ofSeconds(95))
                    .until(()->"FINISHED".equals(env.sql.queryForObject("SELECT state"+operation,String.class,intent)));
            verify(env.app.getBean(GoPayPaymentGateway.class),never()).capture(anyString());
            assertThat(env.sql.queryForObject("SELECT attempts"+operation,Integer.class,intent)).isOne();
            assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking))
                    .isEqualTo("CAPTURED");
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_event e JOIN taxido.payment_record p"
                    +" ON p.id=e.payment_id WHERE p.booking_id=? AND e.status='CAPTURED'",Integer.class,booking)).isOne();
        } finally {
            pause.release().countDown();
            capturePause=null;
            env.runtimeArguments=originalArguments;
            restartApplication();
        }
    }
    @Test void acceptedCaptureDoesNotSettleUntilStatusConfirmsPaidAndNeverRepeatsPost() throws Exception {
        UUID booking=authorizedBooking();var driver=completeAsDriver(booking);
        String history="/drivers/me/bookings/history/"+booking;
        String earning="/drivers/me/earnings/sandbox/"+booking;
        assertThat(driver.call("GET",history,null,200).get("payment").get("status").asString()).isEqualTo("AUTHORIZED");
        assertThat(driver.call("GET",earning,null,200).get("status").asString()).isEqualTo("PENDING");
        var gateway=env.app.getBean(GoPayPaymentGateway.class);
        deferCapture=true;
        worker.runBatch();var before=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(before.get("settledAt").isNull()).isTrue();assertThat(before.get("status").asString()).isNotEqualTo("CAPTURED");
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE kind='CAPTURE'",String.class)).isEqualTo("UNKNOWN");
        var uncertain=driver.call("GET",history,null,200);
        assertThat(uncertain.get("ride").get("status").asString()).isEqualTo("COMPLETED");
        assertThat(uncertain.get("payment").get("status").asString()).isEqualTo(before.get("status").asString());
        assertThat(uncertain.get("payment").get("reconciliation").asString()).isEqualTo("UNKNOWN");
        assertThat(before.get("reconciliation").asString()).isEqualTo("UNKNOWN");
        assertThat(customer.call("GET","/bookings/"+booking,null,200).get("payment").get("reconciliation").asString()).isEqualTo("UNKNOWN");
        assertThat(driver.call("GET",earning,null,200).get("status").asString()).isEqualTo("UNKNOWN");
        state=GoPayPaymentGateway.State.PAID;
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(()->{worker.runBatch();return env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE booking_id=? AND status='CAPTURED'",Integer.class,booking)==1;});
        verify(gateway,times(1)).capture(anyString());
        var verified=driver.call("GET",history,null,200).get("payment");
        assertThat(verified.get("status").asString()).isEqualTo("CAPTURED");
        assertThat(verified.get("reconciliation").isNull()).isTrue();
        assertThat(driver.call("GET",earning,null,200).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning",Integer.class)).isEqualTo(1);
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
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(2)).until(()->{worker.runBatch();return env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,id).equals("REVIEW");});
        assertThat(status(id)).isEqualTo("UNKNOWN");assertThat(env.sql.queryForObject("SELECT disposition FROM taxido.gopay_payment WHERE intent_id=?",String.class,id)).isEqualTo("REVIEW");
        verify(env.app.getBean(GoPayPaymentGateway.class),never()).create(any(),anyLong(),anyString());
    }
    @Test void completedRideCapturesOnlyVerifiedPaidAndAdminFullRefundIsAuditedAndIdempotent() throws Exception {
        UUID booking=authorizedBooking();var driver=completeAsDriver(booking);
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("AUTHORIZED");
        worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.driver_earning WHERE booking_id=?",Integer.class,booking)).isZero();
        String key=UUID.randomUUID().toString();var body=Map.of("approvalReference","TEST_REFUND_APPROVAL");
        env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
        String recovery="SELECT EXISTS(SELECT 1 FROM ("+eu.taxido.backend.payments.application.PaymentService.recoveryBookingRelation()
                +") work WHERE booking_id=?)";
        assertThat(env.sql.queryForObject(recovery,Boolean.class,booking)).isFalse();
        customer.call("POST","/admin/bookings/"+booking+"/refund",body,403,key);
        var first=admin.call("POST","/admin/bookings/"+booking+"/refund",body,202,key);
        assertThat(env.sql.queryForObject(recovery,Boolean.class,booking)).isTrue();
        assertThat(env.sql.queryForList("""
                SELECT recipient_role FROM taxido.realtime_event
                WHERE event_type='payment.changed' AND aggregate_id=? ORDER BY recipient_role
                """,String.class,booking)).containsExactly("CUSTOMER","DRIVER");
        assertThat(admin.call("POST","/admin/bookings/"+booking+"/refund",body,202,key).get("operationId").asString()).isEqualTo(first.get("operationId").asString());
        worker.runBatch();worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("REFUNDED");
        assertThat(env.sql.queryForObject(recovery,Boolean.class,booking)).isFalse();
        var earning=driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200);
        var earningFields=new String[]{"bookingId","completedAt","grossAmount","platformCommission","driverEarning","adjustment",
                "netDriverEarning","currency","environment","policyVersion","commissionRate","commissionBasis",
                "rounding","paymentStatus","status"};
        assertThat(earning.propertyNames()).containsExactlyInAnyOrder(earningFields);
        var page=driver.call("GET","/drivers/me/earnings/sandbox",null,200);
        assertThat(page.propertyNames()).containsExactlyInAnyOrder("items","page","size","hasMore");
        assertThat(page.get("items").get(0).propertyNames()).containsExactlyInAnyOrder(earningFields);
        assertThat(earning.get("status").asString()).isEqualTo("REFUNDED");
        assertThat(earning.get("netDriverEarning").decimalValue()).isZero();
        assertThat(earning.get("adjustment").decimalValue()).isEqualByComparingTo(earning.get("driverEarning").decimalValue().negate());
        var summaryResponse=driver.call("GET","/drivers/me/earnings/sandbox/summary",null,200);
        assertThat(summaryResponse.propertyNames()).containsExactlyInAnyOrder("currency","timeZone","date","allTime","day");
        var totalsFields=new String[]{"totalCompletedRides","grossRideValue","totalPlatformCommission","totalDriverEarnings",
                "pendingEarnings","confirmedEarnings","reconciliationRequired","refundedRides"};
        var summary=summaryResponse.get("allTime");
        assertThat(summary.propertyNames()).containsExactlyInAnyOrder(totalsFields);
        assertThat(summaryResponse.get("day").propertyNames()).containsExactlyInAnyOrder(totalsFields);
        assertThat(summary.get("totalDriverEarnings").decimalValue()).isZero();
        assertThat(summary.get("refundedRides").asLong()).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning",Integer.class)).isEqualTo(1);
        verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).capture(anyString());verify(env.app.getBean(GoPayPaymentGateway.class),times(1)).refund(anyString(),anyLong());
    }
    @Test void sandboxAccrualRollsBackCompletionAndDuplicatesKeepOneSnapshot() throws Exception {
        UUID booking=authorizedBooking();var driver=startAsDriver(booking);
        var path="/drivers/me/bookings/"+booking+"/complete";
        env.sql.execute("ALTER TABLE taxido.sandbox_driver_earning ADD CONSTRAINT controlled_accrual_failure CHECK(false)");
        try {
            assertThat(driver.call("POST",path,null,409).get("code").asString()).isEqualTo("OFFER_STATE_CONFLICT");
            assertThat(env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo("IN_PROGRESS");
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning",Integer.class)).isZero();
        } finally {env.sql.execute("ALTER TABLE taxido.sandbox_driver_earning DROP CONSTRAINT controlled_accrual_failure");}
        var concurrentDriver=env.client();
        concurrentDriver.cookies.putAll(driver.cookies);
        try(var tasks=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first=tasks.submit(()->driver.call("POST",path,null,200));
            var second=tasks.submit(()->concurrentDriver.call("POST",path,null,200));
            first.get();second.get();
        }
        var detail=driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200);
        assertThat(detail.get("status").asString()).isEqualTo("PENDING");
        assertThat(detail.get("commissionRate").decimalValue()).isEqualByComparingTo("0.05");
        assertThat(detail.get("policyVersion").asInt()).isEqualTo(2);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning",Integer.class)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_earning_terms",Integer.class)).isEqualTo(1);
        restartApplication();
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200)).isEqualTo(detail);
        other.call("GET","/drivers/me/earnings/sandbox/"+booking,null,403);
    }
    @Test void abortedSandboxRideNeverCreatesAnEarning() throws Exception {
        UUID booking=authorizedBooking();var driver=startAsDriver(booking);
        HistoricalRideFixture.abort(env.sql,booking,env.adminId);
        assertThat(driver.call("GET","/drivers/me/bookings/history/"+booking,null,200)
                .get("ride").get("status").asString()).isEqualTo("ABORTED");
        driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,404);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_earning_terms WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.sandbox_driver_earning WHERE booking_id=?",Integer.class,booking)).isZero();
    }
    /** Moves one waiting operation past its delay in the isolated database, without changing anything else. */
    private void elapse(UUID intent,String kind,String age) {
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
        tx.executeWithoutResult(ignored->{
            env.sql.execute("ALTER TABLE taxido.gopay_operation DISABLE TRIGGER gopay_operation_guard");
            assertThat(env.sql.update("UPDATE taxido.gopay_operation SET next_attempt_at=clock_timestamp()-?::interval,revision=revision+1 WHERE intent_id=? AND kind=?",
                    age,intent,kind)).isOne();
            env.sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            env.sql.execute("ALTER TABLE taxido.gopay_operation ENABLE TRIGGER gopay_operation_guard");
        });
    }
    @Test void exhaustedStatusBudgetContinuesWithSlowAutomaticReadsWithoutCallbackOrOperator() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();providerHttp.state="CREATED";
        UUID intent=create(quote(),UUID.randomUUID().toString());worker.runBatch();worker.runBatch();
        for(int n=0;n<8 && !operationState(operationId(intent,"STATUS")).equals("REVIEW");n++) {dueStatus(intent);worker.runBatch();}
        assertThat(operationState(operationId(intent,"STATUS"))).isEqualTo("REVIEW");
        int reads=providerHttp.count("STATUS");
        worker.runBatch();
        assertThat(providerHttp.count("STATUS")).isEqualTo(reads);
        // The customer is still typing the card number: the next slow read changes nothing and stays scheduled.
        elapse(intent,"STATUS","16 seconds");worker.runBatch();
        assertThat(providerHttp.count("STATUS")).isEqualTo(reads+1);
        assertThat(operationState(operationId(intent,"STATUS"))).isEqualTo("REVIEW");
        providerHttp.state="AUTHORIZED";
        restartApplication();
        elapse(intent,"STATUS","16 seconds");worker.runBatch();
        assertThat(status(intent)).isEqualTo("BOOKING_CREATED");
        assertThat(env.sql.queryForObject("SELECT disposition FROM taxido.gopay_payment WHERE intent_id=?",String.class,intent)).isEqualTo("OPEN");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_notification",Integer.class)).isZero();
        assertThat(providerHttp.mutations()).isOne();
    }
    @ParameterizedTest @ValueSource(strings={"CAPTURE","VOID"})
    void unsentMutationWaitsOutALongOutageAcrossRestartAndIsSentOnce(String kind) throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);
        if(kind.equals("CAPTURE"))completeRide(booking);else customer.call("POST","/bookings/"+booking+"/cancel",Map.of(),200);
        UUID operation=operationId(intent,kind);
        providerHttp.outage=true;
        for(int attempt=1;attempt<=8;attempt++) {
            worker.runBatch();
            assertThat(operationState(operation)).isEqualTo("READY");
            assertThat(env.sql.queryForObject("SELECT attempts FROM taxido.gopay_operation WHERE id=?",Integer.class,operation)).isEqualTo(attempt);
            assertThat(env.sql.queryForObject("SELECT next_attempt_at>clock_timestamp() FROM taxido.gopay_operation WHERE id=?",Boolean.class,operation)).isTrue();
            if(attempt==4)restartApplication();
            elapse(intent,kind,"1 second");
        }
        assertThat(providerHttp.count(kind)).isZero();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("AUTHORIZED");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo(kind.equals("CAPTURE")?"COMPLETED":"CANCELLED");
        providerHttp.outage=false;
        worker.runBatch();worker.runBatch();
        assertThat(operationState(operation)).isEqualTo("FINISHED");
        assertThat(providerHttp.count(kind)).isOne();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo(kind.equals("CAPTURE")?"CAPTURED":"VOIDED");
        assertThat(financialEvents(booking)).containsExactly(kind+":"+operation);
    }
    @Test void refundMadeOutsideTaxidoCorrectsReceiptAndEarningWithoutARefundRequest() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);var driver=completeAsDriver(booking);worker.runBatch();
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200).get("status").asString()).isEqualTo("CONFIRMED");
        // An unverified hint changes nothing while the provider still reports PAID.
        callback(providerHttp.paymentId());worker.runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
        // The refund notification was lost: the daily read of captured payments finds it.
        providerHttp.state="REFUNDED";int reads=providerHttp.count("STATUS");
        worker.runBatch();assertThat(providerHttp.count("STATUS")).isEqualTo(reads);
        elapse(intent,"STATUS","25 hours");worker.runBatch();
        UUID evidence=env.sql.queryForObject("SELECT last_observation_id FROM taxido.gopay_payment WHERE intent_id=? AND refunded_cents=amount_cents",UUID.class,intent);
        var receipt=customer.call("GET","/bookings/"+booking+"/payment",null,200);
        assertThat(receipt.get("status").asString()).isEqualTo("REFUNDED");
        assertThat(receipt.has("reconciliation")).isFalse();
        assertThat(financialEvents(booking)).containsExactly("CAPTURE:"+operationId(intent,"CAPTURE"),"REFUND:"+evidence);
        var earning=driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200);
        assertThat(earning.get("status").asString()).isEqualTo("REFUNDED");
        assertThat(earning.get("netDriverEarning").decimalValue()).isZero();
        assertThat(driver.call("GET","/drivers/me/earnings/sandbox/summary",null,200).get("allTime").get("confirmedEarnings").decimalValue()).isZero();
        replayStatus(intent);
        providerHttp.state="PAID";replayStatus(intent);
        assertThat(financialEvents(booking)).hasSize(2);
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("REFUNDED");
        admin.call("POST","/admin/bookings/"+booking+"/refund",Map.of("approvalReference","TEST_AFTER_EXTERNAL_REFUND"),409,UUID.randomUUID().toString());
        assertThat(providerHttp.count("REFUND")).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=? AND kind='REFUND'",Integer.class,intent)).isZero();
    }
    @Test void queuedRefundAcceptsTheRefundAlreadyMadeOutsideTaxido() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();
        UUID booking=authorizedBooking(),intent=boundIntent(booking);completeRide(booking);worker.runBatch();
        admin.call("POST","/admin/bookings/"+booking+"/refund",Map.of("approvalReference","TEST_RACING_REFUND"),202,UUID.randomUUID().toString());
        providerHttp.state="REFUNDED";
        worker.runBatch();
        assertThat(operationState(operationId(intent,"REFUND"))).isEqualTo("FINISHED");
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("REFUNDED");
        assertThat(providerHttp.count("REFUND")).isZero();
    }
    @Test void lostCreateStopsBlockingTheCustomerAfterExpiryAndLateEvidenceReleasesTheHold() throws Exception {
        providerHttp=new GoPayRecoveryHttpFixture();providerHttp.lostResponse="CREATE";
        UUID id=create(quote(),UUID.randomUUID().toString());worker.runBatch();worker.runBatch();
        assertThat(status(id)).isEqualTo("UNKNOWN");
        customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quote()),409,UUID.randomUUID().toString());
        CLOCK.time=CLOCK.time.plusSeconds(91);worker.runBatch();
        assertThat(status(id)).isEqualTo("EXPIRED");
        assertThat(customer.call("GET","/payment-intents/"+id,null,200).get("checkoutResolved").asBoolean()).isTrue();
        UUID operation=operationId(id,"CREATE");
        assertThat(operationState(operation)).isEqualTo("REVIEW");
        assertThat(providerHttp.count("CREATE")).isOne();
        admin.call("POST","/admin/payments/gopay/operations/"+operation+"/review",Map.of("reason","LOST_CREATE_RESPONSE",
                "evidenceReference","CASE-LATE-HOLD","providerPaymentId",providerHttp.paymentId()),202,UUID.randomUUID().toString());
        worker.runBatch();worker.runBatch();
        assertThat(operationState(operationId(id,"VOID"))).isEqualTo("FINISHED");
        assertThat(providerHttp.count("VOID")).isOne();
        assertThat(providerHttp.count("CAPTURE")).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE payment_intent_id=?",Integer.class,id)).isZero();
        assertThat(customer.call("GET","/payment-intents/"+id,null,200).get("checkoutResolved").asBoolean()).isTrue();
        providerHttp.lostResponse=null;
        create(quote(),UUID.randomUUID().toString());
    }
}
