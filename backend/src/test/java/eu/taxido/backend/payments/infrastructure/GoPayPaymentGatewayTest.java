package eu.taxido.backend.payments.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import eu.taxido.backend.payments.application.PaymentException;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class GoPayPaymentGatewayTest {
    private static final UUID ORDER=UUID.fromString("529f6052-33cc-449b-a608-20a5b7e45b07");
    private static final String TOKEN="{\"access_token\":\"contract-test-token\",\"token_type\":\"bearer\",\"expires_in\":1800}";
    private final ObjectMapper json=new ObjectMapper();
    private final List<HttpRequest> requests=new ArrayList<>();
    private final ArrayDeque<Object> replies=new ArrayDeque<>();
    MockEnvironment configured() {
        return new MockEnvironment().withProperty("taxido.payments.gopay.enabled","true")
                .withProperty("taxido.payments.gopay.v3-preauthorization-confirmed","true")
                .withProperty("taxido.payments.gopay.sandbox.goid","1234567890")
                .withProperty("taxido.payments.gopay.sandbox.client-id","contract-test-client")
                .withProperty("taxido.payments.gopay.sandbox.client-secret","contract-test-secret")
                .withProperty("taxido.payments.gopay.return-url","https://taxido.example/payment-return")
                .withProperty("taxido.payments.gopay.notification-url","https://callback.taxido.example/gopay");
    }
    @Test void scenarioBHasAnExclusiveClosedJournalAdmissionWithoutChangingScenarioA() {
        String journal=java.nio.file.Path.of("target/scenario-b-intent.json").toAbsolutePath().normalize().toString();
        var env=configured().withProperty("taxido.payments.gopay.checkout-enabled","true")
                .withProperty("taxido.payments.gopay.worker-enabled","true").withProperty("taxido.payments.gopay.verification-reference","isolated-test")
                .withProperty("taxido.payments.gopay.scenario-b-journal",journal);
        assertThat(new GoPayConfiguration(env).scenarioAJournal()).isEqualTo(java.nio.file.Path.of(journal));
        assertThatThrownBy(()->new GoPayConfiguration(env.withProperty("taxido.payments.gopay.scenario-a-journal",journal))).isInstanceOf(IllegalArgumentException.class);
    }
    GoPayPaymentGateway gateway(MockEnvironment env) {
        return new GoPayPaymentGateway(new GoPayConfiguration(env),json,request->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(request.timeout()).hasValue(java.time.Duration.ofSeconds(8));
            requests.add(request);Object reply=replies.remove();
            if(reply instanceof IOException failure)throw failure;
            return (GoPayPaymentGateway.Response)reply;
        });
    }
    void reply(int status,String body) {replies.add(new GoPayPaymentGateway.Response(status,body));}
    String payment(String state) {return """
            {"id":3000000001,"order_number":"%s","amount":738,"currency":"EUR","state":"%s",
             "target":{"type":"ACCOUNT","goid":1234567890},"gw_url":"https://gw.sandbox.gopay.com/gw/v3/checkout?token=opaque"}
            """.formatted(ORDER,state);}
    @Test void disabledByDefaultAndCannotPerformAnyHttp() {
        var gateway=gateway(new MockEnvironment());
        assertThatThrownBy(()->gateway.create(ORDER,738,"payer@example.test")).isInstanceOfSatisfying(PaymentException.class,e->assertThat(e.code()).isEqualTo("GOPAY_DISABLED"));
        assertThatThrownBy(()->gateway.status("3000000001",ORDER,738)).isInstanceOf(PaymentException.class);
        assertThatThrownBy(()->gateway.capture("3000000001")).isInstanceOf(PaymentException.class);
        assertThatThrownBy(()->gateway.voidAuthorization("3000000001")).isInstanceOf(PaymentException.class);
        assertThatThrownBy(()->gateway.refund("3000000001",738)).isInstanceOf(PaymentException.class);
        assertThat(requests).isEmpty();
    }
    @Test void checkoutNeedsExplicitVerifiedSandboxAndTheDurableWorker() {
        assertThat(new GoPayConfiguration(configured()).checkoutEnabled()).isFalse();
        var env=configured().withProperty("taxido.payments.gopay.checkout-enabled","true");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setProperty("taxido.payments.gopay.worker-enabled","true");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setProperty("taxido.payments.gopay.verification-reference","DETERMINISTIC_CONTRACT_TEST");
        assertThat(new GoPayConfiguration(env).checkoutEnabled()).isTrue();
        env.setProperty("taxido.payments.gopay.environment","PRODUCTION");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void approvedQuoteRequiresCanonicalUuidInSandbox() {
        String property="taxido.payments.gopay.approved-quote-id";
        assertThat(new GoPayConfiguration(configured()).approvedQuoteId()).isNull();
        var env=configured().withProperty(property,ORDER.toString());
        assertThat(new GoPayConfiguration(env).approvedQuoteId()).isEqualTo(ORDER);
        env.setProperty(property,"1-1-1-1-1");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setProperty(property,ORDER.toString());
        env.setProperty("taxido.payments.gopay.environment","PRODUCTION");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void responseBodyIsBoundedBeforeAllocatingProviderPayloads() {
        var body=GoPayPaymentGateway.boundedBody();var subscription=org.mockito.Mockito.mock(Flow.Subscription.class);
        body.onSubscribe(subscription);body.onNext(List.of(ByteBuffer.wrap(new byte[65537])));
        assertThatThrownBy(()->body.getBody().toCompletableFuture().join()).hasCauseInstanceOf(IOException.class);
        org.mockito.Mockito.verify(subscription).cancel();
        var small=GoPayPaymentGateway.boundedBody();small.onSubscribe(org.mockito.Mockito.mock(Flow.Subscription.class));
        small.onNext(List.of(ByteBuffer.wrap("{}".getBytes(StandardCharsets.UTF_8))));small.onComplete();
        assertThat(small.getBody().toCompletableFuture().join()).isEqualTo("{}");
    }
    @Test void responseBodyMustFinishWithinTheRequestTimeout() throws Exception {
        var partialBody = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 8);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                partialBody.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        try (var transport = GoPayPaymentGateway.liveTransport();
                var caller = Executors.newSingleThreadExecutor()) {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(1)).build();
            var exchange = caller.submit(() -> transport.send(request));
            assertThat(partialBody.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> exchange.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(HttpTimeoutException.class);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
    @Test void createsOnlyCardPreauthorizationAtTheFixedV3SandboxWithExactCents() {
        reply(200,TOKEN);reply(200,payment("CREATED"));
        var result=gateway(configured()).create(ORDER,738,"payer@example.test");
        assertThat(result.id()).isEqualTo("3000000001");assertThat(result.state()).isEqualTo(GoPayPaymentGateway.State.CREATED);
        assertThat(result.checkoutUrl().getHost()).isEqualTo("gw.sandbox.gopay.com");
        assertThat(requests).hasSize(2);
        assertThat(requests.getFirst().uri().toString()).isEqualTo("https://gw.sandbox.gopay.com/api/oauth2/token");
        assertThat(body(requests.getFirst())).isEqualTo("grant_type=client_credentials&scope=payment-all");
        assertThat(requests.getLast().uri().toString()).isEqualTo("https://gw.sandbox.gopay.com/api/payments/payment");
        var payload=json.readTree(body(requests.getLast()));
        assertThat(payload.get("preauthorization").asBoolean()).isTrue();assertThat(payload.get("amount").asLong()).isEqualTo(738);
        assertThat(payload.get("currency").asString()).isEqualTo("EUR");
        assertThat(payload.path("payer").path("contact").path("email").asString()).isEqualTo("payer@example.test");
        assertThat(payload.get("payer").get("allowed_payment_instruments").toString()).isEqualTo("[\"PAYMENT_CARD\"]");
        assertThat(payload.get("order_number").asString()).isEqualTo(ORDER.toString());
        assertThat(payload.get("target").get("goid").asLong()).isEqualTo(1234567890L);
        assertThat(payload.get("callback").get("notification_url").asString()).isEqualTo("https://callback.taxido.example/gopay");
        assertThat(result.toString()).doesNotContain("opaque",ORDER.toString());
    }
    @ParameterizedTest @ValueSource(strings={"CREATED","PAYMENT_METHOD_CHOSEN","AUTHORIZED","PAID","CANCELED","TIMEOUTED","REFUNDED","PARTIALLY_REFUNDED"})
    void preservesProviderStateWithoutTreatingPaidAsAuthorization(String state) {
        reply(200,TOKEN);reply(200,payment(state));
        assertThat(gateway(configured()).status("3000000001",ORDER,738).state().name()).isEqualTo(state);
    }
    @ParameterizedTest @ValueSource(strings={"capture","void-authorization","refund"})
    void financialPostsUseV3ShapesAndReturnReceiptsRatherThanSettlement(String operation) {
        reply(200,TOKEN);reply(200,"{\"id\":3000000001,\"result\":\"ACCEPTED\"}");
        var gateway=gateway(configured());
        var receipt=switch(operation) {case "capture"->gateway.capture("3000000001");case "refund"->gateway.refund("3000000001",738);default->gateway.voidAuthorization("3000000001");};
        assertThat(receipt.result()).isEqualTo(GoPayPaymentGateway.Result.ACCEPTED);
        var request=requests.getLast();assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().toString()).isEqualTo("https://gw.sandbox.gopay.com/api/payments/payment/3000000001/"+operation);
        assertThat(request.headers().firstValue("Content-Type")).hasValue("application/x-www-form-urlencoded");
        assertThat(body(request)).isEqualTo(operation.equals("refund")?"amount=738":"");
    }
    @ParameterizedTest @ValueSource(ints={401,403,429,500,503})
    void neverRetriesFinancialPostsOrLeaksProviderErrors(int status) {
        reply(200,TOKEN);reply(status,"contract-test-secret private provider error");
        assertThatThrownBy(()->gateway(configured()).create(ORDER,738,"payer@example.test"))
                .isInstanceOfSatisfying(GoPayPaymentGateway.BoundaryFailure.class,e->{
                    assertThat(e.boundary()).isEqualTo(GoPayPaymentGateway.Boundary.PROVIDER_CREATE);
                    assertThat(e.providerHttpStatus()).isEqualTo(status);
                    assertThat(e.toString()).doesNotContain("contract-test-secret","private provider error");
                });
        assertThat(requests).hasSize(2);
    }
    @Test void tokenFailureStopsBeforeCreateAndIdentifiesTheTokenBoundary() {
        reply(401,"private response");
        assertThatThrownBy(()->gateway(configured()).create(ORDER,738,"payer@example.test"))
                .isInstanceOfSatisfying(GoPayPaymentGateway.BoundaryFailure.class,e->{
                    assertThat(e.boundary()).isEqualTo(GoPayPaymentGateway.Boundary.PROVIDER_TOKEN);
                    assertThat(e.providerHttpStatus()).isEqualTo(401);
                    assertThat(e.code()).isEqualTo("GOPAY_CREDENTIALS_REJECTED");
                    assertThat(e.getMessage()).doesNotContain("private response");
                });
        assertThat(requests).hasSize(1);
    }
    @Test void timeoutAfterSendIsUnknownAndIsNeverReissued() {
        reply(200,TOKEN);replies.add(new java.net.http.HttpTimeoutException("secret response"));
        assertThatThrownBy(()->gateway(configured()).capture("3000000001")).isInstanceOfSatisfying(PaymentException.class,e->assertThat(e.code()).isEqualTo("GOPAY_OUTCOME_UNKNOWN"));
        assertThat(requests).hasSize(2);
    }
    @Test void retriesOnlySafeStatusReadsOnceAndNeverRefreshesAndReplaysAMutation() {
        reply(200,TOKEN);reply(503,"");reply(200,payment("AUTHORIZED"));
        assertThat(gateway(configured()).status("3000000001",ORDER,738).state()).isEqualTo(GoPayPaymentGateway.State.AUTHORIZED);
        assertThat(requests.stream().map(HttpRequest::method)).containsExactly("POST","GET","GET");
    }
    @Test void readTimeoutRetriesAreBoundedAndRemainUnknown() {
        reply(200,TOKEN);replies.add(new IOException("private"));replies.add(new IOException("private"));
        assertThatThrownBy(()->gateway(configured()).status("3000000001",ORDER,738))
                .isInstanceOfSatisfying(GoPayPaymentGateway.BoundaryFailure.class,e->{
                    assertThat(e.boundary()).isEqualTo(GoPayPaymentGateway.Boundary.PROVIDER_STATUS);
                    assertThat(e.providerHttpStatus()).isNull();
                    assertThat(e.code()).isEqualTo("GOPAY_OUTCOME_UNKNOWN");
                });
        assertThat(requests).hasSize(3);
    }
    @Test void rejectsEveryForeignFinancialBindingAndMalformedOrCrossEnvironmentUrl() {
        for(String wrong:List.of(payment("AUTHORIZED").replace("3000000001","3000000002"),payment("AUTHORIZED").replace("1234567890","1234567891"),
                payment("AUTHORIZED").replace("738","739"),payment("AUTHORIZED").replace("EUR","CZK"),payment("AUTHORIZED").replace(ORDER.toString(),UUID.randomUUID().toString()),
                payment("INVENTED"),payment("AUTHORIZED").replace("gw.sandbox.gopay.com","evil.example"),
                payment("AUTHORIZED").replace("gw.sandbox.gopay.com","gate.gopay.cz"),"{}","null","invalid JSON")) {
            reply(200,TOKEN);reply(200,wrong);
            assertThatThrownBy(()->gateway(configured()).status("3000000001",ORDER,738)).isInstanceOf(PaymentException.class);
        }
    }
    @Test void rejectsHttpInsideTransactionsBeforeAnyRequest() {
        var gateway=gateway(configured());TransactionSynchronizationManager.setActualTransactionActive(true);
        try {assertThatThrownBy(()->gateway.create(ORDER,738,"payer@example.test")).isInstanceOf(IllegalStateException.class);}
        finally {TransactionSynchronizationManager.setActualTransactionActive(false);}
        assertThat(requests).isEmpty();
    }
    @Test void refusesNonNumericOrOverflowingPaymentIdsBeforeAnyRequest() {
        var gateway=gateway(configured());
        for(String id:List.of("../oauth2/token","0","-1",UUID.randomUUID().toString(),"9999999999999999999","1?x=2"))
            assertThatThrownBy(()->gateway.status(id,ORDER,738)).isInstanceOf(IllegalArgumentException.class);
        assertThat(requests).isEmpty();
    }
    @Test void missingConfirmationSecretsAndPublicCallbackFailClosedWithoutPrintingValues() {
        for(String key:List.of("v3-preauthorization-confirmed","sandbox.goid","sandbox.client-id","sandbox.client-secret","notification-url","return-url")) {
            var env=configured();((java.util.Map<?,?>)env.getPropertySources().get("mockProperties").getSource()).remove("taxido.payments.gopay."+key);
            assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("contract-test-secret");
        }
        for(String url:List.of("http://callback.example/gopay","https://localhost/gopay","https://127.0.0.1/gopay","https://192.168.1.1/gopay","https://user:password@callback.example/gopay","https://callback.example:8443/gopay","https://callback.example/gopay?secret=x"))
            assertThatThrownBy(()->new GoPayConfiguration(configured().withProperty("taxido.payments.gopay.notification-url",url))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void productionNeedsSeparateSecretsExclusiveProductionProfileAndApproval() {
        var env=configured().withProperty("taxido.payments.gopay.environment","PRODUCTION");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setActiveProfiles("production");env.setProperty("taxido.payments.gopay.production-approved","true");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        for(String key:List.of("goid","client-id","client-secret"))env.setProperty("taxido.payments.gopay.production."+key,env.getProperty("taxido.payments.gopay.sandbox."+key));
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setProperty("taxido.payments.gopay.production.client-id","production-contract-test-client");
        env.setProperty("taxido.payments.gopay.production.client-secret","production-contract-test-secret");
        reply(200,TOKEN);reply(200,payment("CREATED").replace("gw.sandbox.gopay.com","gate.gopay.cz"));
        gateway(env).create(ORDER,738,"payer@example.test");
        assertThat(requests.getFirst().uri().toString()).isEqualTo("https://gate.gopay.cz/api/oauth2/token");
        env.setActiveProfiles("production","demo");assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setActiveProfiles("production");env.setProperty("taxido.payments.gopay.environment","SANDBOX");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
    }
    private static String body(HttpRequest request) {
        var bytes=new java.io.ByteArrayOutputStream();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription subscription) {subscription.request(Long.MAX_VALUE);}
            public void onNext(ByteBuffer item) {byte[] chunk=new byte[item.remaining()];item.get(chunk);bytes.writeBytes(chunk);}
            public void onError(Throwable failure) {throw new AssertionError(failure);}
            public void onComplete() { }
        });
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
