package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.dispatch.application.DispatchService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** Disposable PostgreSQL 17, runtime SQL role and real HTTP; only SYSTEM offer creation uses its trusted application boundary. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DriverEarningsIntegrationTest {
    FullRideTestEnvironment env;
    FullRideTestEnvironment.Client admin,customer;
    Driver driver,foreign;
    final HistoricalEarningsFixture historical=new HistoricalEarningsFixture();
    FullRideTestEnvironment.Client historicalCustomer;
    record Driver(FullRideTestEnvironment.Client client,UUID id,UUID account,UUID vehicle,String email) { }
    @BeforeAll void start() throws Exception {
        env=new FullRideTestEnvironment("earn01",GoPayTestConfiguration.class,historical::seed,"--taxido.identity.web.development-http=false","--taxido.payments.demo.enabled=true","--taxido.earnings.demo.enabled=true",
                "--taxido.earnings.demo.policy-version=SYNTHETIC_TEST_V1","--taxido.earnings.demo.commission-rate=0.12345678");
        assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);admin=env.client();admin.login(env.adminEmail);
        customer=env.client();customer.register("earn-customer-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Earnings","phoneNumber","+421900000001"),201);
        driver=historicalDriver(historical.driver);foreign=historicalDriver(historical.foreign);
        var hash=env.app.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(env.password);
        env.sql.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id=?",hash,historical.customer);
        historicalCustomer=env.client();historicalCustomer.login("historical-customer-"+historical.customer+"@example.test");
    }
    @AfterAll void stop() {if(env!=null)env.close();}
    @BeforeEach void restore() throws Exception {
        for(var d:List.of(driver,foreign)) admin.call("POST","/admin/drivers/"+d.id()+"/approve",null,200);
    }

    @Test void historicalCashAndDemoRemainAccurateWhileNewCardCaptureNeverAccruesSyntheticEarnings() throws Exception {
        assertThat(historical.entries.stream().map(HistoricalEarningsFixture.Entry::method)).contains("CASH","CARD");
        for(var entry:historical.entries) {
            var owner=entry.driver().equals(driver.id())?driver:foreign;
            var rows=owner.client().call("GET","/drivers/me/earnings?size=100",null,200).get("items");
            assertThat(rows.toString()).contains(entry.booking().toString());
            var payment=historicalCustomer.call("GET","/bookings/"+entry.booking()+"/payment",null,200);
            assertThat(payment.get("mode").asString()).isEqualTo("DEMO");assertThat(payment.get("method").asString()).isEqualTo(entry.method());assertThat(payment.get("status").asString()).isEqualTo(entry.paymentStatus());
        }
        UUID booking=booking("CARD");start(booking,driver);var completed=complete(booking,driver,200);assertThat(complete(booking,driver,200)).isEqualTo(completed);
        assertThat(count(booking,"driver_earning")).isZero();worker().runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(count(booking,"driver_earning")).isZero();assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
        var summary=driver.client().send("GET","/drivers/me/earnings/summary",null,null,false);assertThat(summary.headers().firstValue("cache-control")).hasValue("no-store");
        var earningsSummary=env.mapper.readTree(summary.body());
        assertThat(earningsSummary.propertyNames()).containsExactlyInAnyOrder("currency","totalCompletedRides",
                "grossRideValue","totalPlatformCommission","totalDriverEarnings","pendingDemoConfirmation","confirmedDemoEarnings");
        assertThat(earningsSummary.get("totalCompletedRides").asLong()).isEqualTo(5);
        for(var row:env.sql.queryForList("SELECT gross_amount,platform_commission,driver_earning,commission_rate FROM taxido.driver_earning")) {
            var gross=(BigDecimal)row.get("gross_amount");var commission=gross.multiply((BigDecimal)row.get("commission_rate")).setScale(2,java.math.RoundingMode.HALF_UP);
            assertThat((BigDecimal)row.get("platform_commission")).isEqualByComparingTo(commission);assertThat((BigDecimal)row.get("driver_earning")).isEqualByComparingTo(gross.subtract(commission));
        }
    }
    @Test void failedUnauthorizedCancelledAndHistoricalAbortedCompletionNeverCredits() throws Exception {
        UUID booking=booking("CARD");complete(booking,driver,404);customer.call("POST","/bookings/"+booking+"/cancel",Map.of(),200,key());complete(booking,driver,404);assertThat(count(booking,"driver_earning")).isZero();
        booking=booking("CARD");assign(booking,driver);complete(booking,driver,409);complete(booking,foreign,404);
        driver.client().call("POST",path(booking)+"/arrive",ArrivalFixture.MANUAL,200);complete(booking,driver,409);HistoricalRideFixture.abort(env.sql,booking,env.adminId);
        complete(booking,driver,409);assertThat(count(booking,"driver_earning")).isZero();assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
    }
    @Test void historicalUnknownAndRejectedReceiptsRemainPendingAndRetiredReconciliationCannotRewriteThem() throws Exception {
        for(String status:List.of("DEMO_REJECTED","UNKNOWN")) {
            var entry=historical.entries.stream().filter(e->e.paymentStatus().equals(status)).findFirst().orElseThrow();
            assertThat(earning(entry.booking()).get("status").asString()).isEqualTo("EARNING_RECORDED");assertThat(events(entry.booking())).isEqualTo(1);
            for(String operation:List.of("settle","reconcile"))admin.call("POST","/admin/demo-payments/"+entry.booking()+"/"+operation,Map.of(),404,key());
            assertThat(historicalCustomer.call("GET","/bookings/"+entry.booking()+"/payment",null,200).get("status").asString()).isEqualTo(status);
        }
        assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
    }
    @Test void concurrentCompletionAndCaptureSerializeWithoutDuplicateFinancialOrEarningEvents() throws Exception {
        UUID booking=booking("CARD");start(booking,driver);var second=env.client();second.login(driver.email());
        race(()->driver.client().send("POST",path(booking)+"/complete",null,null,false),()->second.send("POST",path(booking)+"/complete",null,null,false),List.of(200,200));
        try(var pool=Executors.newFixedThreadPool(2)){var one=pool.submit(()->worker().runBatch());var two=pool.submit(()->worker().runBatch());one.get();two.get();}
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id WHERE p.booking_id=? AND e.status='CAPTURED'",Integer.class,booking)).isEqualTo(1);
        assertThat(count(booking,"driver_earning")).isZero();assertThat(events(booking)).isZero();assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
    }
    @Test void ownerOnlyEmptyPaginationSuspensionAndRevokedSessions() throws Exception {
        var empty=driver("empty");assertThat(empty.client().call("GET","/drivers/me/earnings/summary",null,200).get("totalCompletedRides").asLong()).isZero();assertThat(empty.client().call("GET","/drivers/me/earnings",null,200).get("items").size()).isZero();
        var response=driver.client().send("GET","/drivers/me/earnings?size=1&page=0",null,null,false);assertThat(response.headers().firstValue("cache-control")).hasValue("no-store");var first=env.mapper.readTree(response.body());
        assertThat(first.propertyNames()).containsExactlyInAnyOrder("items","page","size","hasMore");
        assertThat(first.get("items").size()).isEqualTo(1);assertThat(first.get("hasMore").asBoolean()).isTrue();
        assertThat(first.get("items").get(0).propertyNames()).containsExactlyInAnyOrder("earningId","bookingId","completedAt",
                "paymentMethod","currency","grossAmount","platformCommission","driverEarning","status");
        var next=driver.client().call("GET","/drivers/me/earnings?size=1&page=1",null,200);assertThat(next.get("items").get(0).get("earningId")).isNotEqualTo(first.get("items").get(0).get("earningId"));
        assertThat(driver.client().call("GET","/drivers/me/earnings?size=1&page=10000",null,200).get("items").size()).isZero();
        for(String invalid:List.of("size=0","size=101","page=-1","page=10001","size=abc","page=2147483648"))driver.client().call("GET","/drivers/me/earnings?"+invalid,null,400);
        var foreignOnly=foreign.client().call("GET","/drivers/me/earnings?driverId="+driver.id(),null,200).get("items");assertThat(foreignOnly.size()).isEqualTo(1);
        var foreignBooking=historical.entries.stream().filter(e->e.driver().equals(foreign.id())).findFirst().orElseThrow().booking();assertThat(foreignOnly.toString()).contains(foreignBooking.toString());
        assertThat(driver.client().call("GET","/drivers/me/earnings?driverId="+foreign.id(),null,200).toString()).doesNotContain(foreignBooking.toString());assertThat(first.toString()).doesNotContain("phone","customer","accountId","contact");
        for(var c:List.of(customer,admin))c.call("GET","/drivers/me/earnings",null,403);env.client().call("GET","/drivers/me/earnings",null,401);driver.client().call("POST","/drivers/me/earnings",Map.of(),403);
        admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Synthetic eligibility test"),200);driver.client().call("GET","/drivers/me/earnings/summary",null,403);admin.call("POST","/admin/drivers/"+driver.id()+"/approve",null,200);
        var revoked=env.client();revoked.login(driver.email());revoked.call("POST","/web/auth/logout",null,204);revoked.call("GET","/drivers/me/earnings",null,401);
    }
    @Test void retiredLedgerCannotBlockCompletionAndFinancialReceiptFailureRecoversWithoutAnotherCapture() throws Exception {
        UUID booking=booking("CARD");start(booking,driver);installFailure("driver_earning");try{complete(booking,driver,200);}finally{removeFailure("driver_earning");}
        assertThat(count(booking,"driver_earning")).isZero();assertThat(count(booking,"dispatch_capacity_release_audit")).isEqualTo(1);
        var provider=env.app.getBean(eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.class);org.mockito.Mockito.clearInvocations(provider);
        installFailure("payment_event");try{assertThatThrownBy(()->worker().runBatch()).isInstanceOf(org.springframework.dao.DataAccessException.class);}finally{removeFailure("payment_event");}
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("AUTHORIZED");
        UUID intent=env.sql.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,booking);customer.call("POST","/payment-intents/"+intent+"/reconcile",Map.of(),200,key());worker().runBatch();
        assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).capture(org.mockito.ArgumentMatchers.anyString());
        assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
    }
    @Test void runtimeAndOwnerCannotRewriteFinancialHistoryOrForgeConfirmation() throws Exception {
        var datasource=env.app.getBean(javax.sql.DataSource.class);
        for(String table:List.of("earning_account","earning_commission_policy","driver_earning","earning_event")) {
            for(String sql:List.of("DELETE FROM taxido."+table,"TRUNCATE taxido."+table,"UPDATE taxido."+table+" SET "+(table.equals("earning_commission_policy")?"rate=rate":"id=id")))try(var connection=datasource.getConnection()){assertSqlRejected(connection,sql,"42501");}
            assertThatThrownBy(()->env.sql.execute("DELETE FROM taxido."+table)).hasMessageContaining("immutable");
        }
        var pending=historical.entries.stream().filter(e->e.paymentStatus().equals("UNSETTLED")).findFirst().orElseThrow();UUID id=UUID.fromString(earning(pending.booking()).get("earningId").asString());
        try(var connection=datasource.getConnection()) {
            assertSqlRejected(connection,"INSERT INTO taxido.earning_event(id,earning_id,sequence,type,occurred_at,payment_id,payment_event_id) SELECT '"+UUID.randomUUID()+"','"+id+"',2,'PAYMENT_CONFIRMED_DEMO',p.created_at,p.id,v.id FROM taxido.payment_record p JOIN taxido.payment_event v ON v.payment_id=p.id WHERE p.booking_id='"+pending.booking()+"'","23514");
            assertSqlRejected(connection,"INSERT INTO taxido.earning_event SELECT '"+UUID.randomUUID()+"',earning_id,sequence,type,occurred_at,payment_id,payment_event_id FROM taxido.earning_event WHERE sequence=2 LIMIT 1","23505");
        }
        assertThat(env.sql.queryForObject("SELECT count(*) FROM pg_proc p CROSS JOIN LATERAL aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a WHERE p.pronamespace='taxido'::regnamespace AND p.proname IN ('guard_earning_history','check_earning_receipts') AND a.grantee=0 AND a.privilege_type='EXECUTE'",Integer.class)).isZero();assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
    }
    @Test void restartAndLegacyPolicyChangesPreserveHistoricalTermsWithoutAccruingNewSyntheticEarnings() throws Exception {
        var original=historical.entries.stream().filter(e->e.driver().equals(driver.id())).findFirst().orElseThrow();var before=earning(original.booking());
        try {
            for(String enabled:List.of("true","false")) {
                restart(Map.of("taxido.earnings.demo.policy-version","SYNTHETIC_TEST_V2","taxido.earnings.demo.commission-rate","0.03125","taxido.earnings.demo.enabled",enabled));
                assertThat(earning(original.booking())).isEqualTo(before);UUID next=booking("CARD");start(next,driver);complete(next,driver,200);worker().runBatch();assertThat(count(next,"driver_earning")).isZero();
            }
        }finally{restart(Map.of("taxido.earnings.demo.policy-version","SYNTHETIC_TEST_V1","taxido.earnings.demo.commission-rate","0.12345678","taxido.earnings.demo.enabled","true"));}
        assertThat(historical.fingerprint(env.sql)).isEqualTo(historical.beforeUpgrade);
        var flyway=Flyway.configure().dataSource(env.sql.getDataSource()).defaultSchema("taxido").createSchemas(false).load();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.info().current().getVersion().toString()).isEqualTo("70");
    }
    private eu.taxido.backend.payments.application.GoPayLifecycle worker(){return env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class);}
    private Driver historicalDriver(HistoricalEarningsFixture.Driver d) throws Exception {
        env.sql.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id=?",env.app.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(env.password),d.account());var client=env.client();client.login(d.email());return new Driver(client,d.id(),d.account(),d.vehicle(),d.email());
    }
    Driver driver(String name) throws Exception {
        var client=env.client();String email="earn-driver-"+name+"-"+env.suffix+"@example.test";UUID account=client.register(email);
        UUID id=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber","EARN"+name.toUpperCase(),"brand","Synthetic","model","EARN","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);client.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        return new Driver(client,id,account,vehicle,email);
    }
    UUID booking(String method) throws Exception {
        var quote=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.123456,"longitude",17.123456),"dropoff",Map.of("latitude",48.423456,"longitude",17.423456)),201);
        if(!method.equals("CARD"))throw new IllegalArgumentException("New earnings fixtures require CARD");
        return UUID.fromString(customer.cardBooking(quote.get("quoteId").asString(),key()).get("bookingId").asString());
    }
    void assign(UUID booking,Driver d) throws Exception {
        var offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(env.app,booking,d.id());
        d.client().call("POST","/drivers/me/offers/"+offer.offerId()+"/accept",null,200);
    }
    void start(UUID booking,Driver d) throws Exception {assign(booking,d);d.client().call("POST",path(booking)+"/arrive",ArrivalFixture.MANUAL,200);d.client().call("POST",path(booking)+"/start",null,200);}
    String path(UUID booking) {return "/drivers/me/bookings/"+booking;}
    JsonNode complete(UUID booking,Driver d,int status) throws Exception {return d.client().call("POST",path(booking)+"/complete",null,status);}
    JsonNode settle(UUID booking,int status,String key) throws Exception {return admin.call("POST","/admin/demo-payments/"+booking+"/settle",Map.of(),status,key);}
    JsonNode earning(UUID booking) throws Exception {
        var items=driver.client().call("GET","/drivers/me/earnings?size=100",null,200).get("items");
        for(var item:items)if(item.get("bookingId").asString().equals(booking.toString()))return item;
        throw new AssertionError("Expected earning not returned");
    }
    int count(UUID booking,String table) {return env.sql.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE booking_id=?",Integer.class,booking);}
    int events(UUID booking) {return env.sql.queryForObject("SELECT count(*) FROM taxido.earning_event v JOIN taxido.driver_earning e ON e.id=v.earning_id WHERE e.booking_id=?",Integer.class,booking);}
    String key() {return UUID.randomUUID().toString();}
    List<Integer> race(java.util.concurrent.Callable<HttpResponse<String>> first,java.util.concurrent.Callable<HttpResponse<String>> second,List<Integer> expected) throws Exception {
        var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=executor.submit(()->{ready.countDown();assertThat(go.await(10,TimeUnit.SECONDS)).isTrue();return first.call().statusCode();});
            var b=executor.submit(()->{ready.countDown();assertThat(go.await(10,TimeUnit.SECONDS)).isTrue();return second.call().statusCode();});
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();go.countDown();var result=List.of(a.get(30,TimeUnit.SECONDS),b.get(30,TimeUnit.SECONDS));
            if(expected!=null)assertThat(result).containsExactlyElementsOf(expected);return result;
        }
    }
    void installFailure(String table) {
        env.sql.execute("CREATE OR REPLACE FUNCTION taxido.earn01_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Synthetic ledger failure' USING ERRCODE='23514'; END $$");
        env.sql.execute("CREATE TRIGGER earn01_fail BEFORE INSERT ON taxido."+table+" FOR EACH ROW EXECUTE FUNCTION taxido.earn01_fail()");
    }
    void removeFailure(String table) {env.sql.execute("DROP TRIGGER earn01_fail ON taxido."+table);env.sql.execute("DROP FUNCTION taxido.earn01_fail()");}
    void assertSqlRejected(Connection connection,String sql,String state) throws Exception {
        connection.setAutoCommit(false);
        try {try(var statement=connection.createStatement()){statement.execute(sql);}connection.commit();fail("Forbidden financial mutation committed");}
        catch(java.sql.SQLException rejected){assertThat(rejected.getSQLState()).isEqualTo(state);connection.rollback();}
    }
    void restart(Map<String,String> changes) {
        env.app.close();var args=new LinkedHashMap<String,String>();
        for(String argument:env.runtimeArguments) {int split=argument.indexOf('=');args.put(argument.substring(0,split),argument.substring(split+1));}
        changes.forEach((key,value)->args.put("--"+key,value));env.runtimeArguments=args.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).toArray(String[]::new);
        env.app=new SpringApplicationBuilder(TaxidoApplication.class).sources(GoPayTestConfiguration.class).profiles("demo","test").run(env.runtimeArguments);
        env.origin="http://127.0.0.1:"+((WebServerApplicationContext)env.app).getWebServer().getPort();
    }
}
