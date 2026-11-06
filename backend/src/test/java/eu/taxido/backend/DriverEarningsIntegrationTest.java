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
    final Map<String,Object> outcomes=new java.util.concurrent.ConcurrentHashMap<>();
    record Driver(FullRideTestEnvironment.Client client,UUID id,UUID account,UUID vehicle,String email) { }
    @BeforeAll void start() throws Exception {
        env=new FullRideTestEnvironment("earn01","--taxido.identity.web.development-http=false","--taxido.payments.demo.enabled=true","--taxido.earnings.demo.enabled=true",
                "--taxido.earnings.demo.policy-version=SYNTHETIC_TEST_V1","--taxido.earnings.demo.commission-rate=0.12345678");
        outcomeSource();admin=env.client();admin.login(env.adminEmail);
        customer=env.client();customer.register("earn-customer-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Earnings","phoneNumber","+421900000001"),201);
        driver=driver("one");foreign=driver("two");
    }
    @AfterAll void stop() {if(env!=null)env.close();}
    @BeforeEach void restore() throws Exception {
        outcomes.clear();
        for(var d:List.of(driver,foreign)) admin.call("POST","/admin/drivers/"+d.id()+"/approve",null,200);
    }
    void outcomeSource() {env.app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("earn01-outcomes",outcomes));}

    @Test void cashAndCardCompleteThenConfirmExactlyOnceThroughHttp() throws Exception {
        for(String method:List.of("CASH","CARD")) {
            UUID booking=booking(method);settle(booking,409,key());
            start(booking,driver);
            assertThat(count(booking,"driver_earning")).isZero();
            var completed=complete(booking,driver,200);assertThat(complete(booking,driver,200)).isEqualTo(completed);
            assertThat(count(booking,"driver_earning")).isEqualTo(1);
            var before=earning(booking);assertThat(before.get("status").asString()).isEqualTo("EARNING_RECORDED");
            var gross=new BigDecimal(before.get("grossAmount").asText());
            var commission=gross.multiply(new BigDecimal("0.12345678")).setScale(2,java.math.RoundingMode.HALF_UP);
            assertThat(new BigDecimal(before.get("platformCommission").asText())).isEqualByComparingTo(commission);
            assertThat(new BigDecimal(before.get("driverEarning").asText())).isEqualByComparingTo(gross.subtract(commission));
            assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo(method.equals("CASH")?"UNSETTLED":"DEMO_AUTHORIZED");
            String key=key();var paid=settle(booking,200,key);assertThat(paid.get("status").asString()).isEqualTo("DEMO_SUCCEEDED");
            assertThat(settle(booking,200,key)).isEqualTo(paid);settle(booking,409,key());
            assertThat(earning(booking).get("status").asString()).isEqualTo("PAYMENT_CONFIRMED_DEMO");
            assertThat(events(booking)).isEqualTo(2);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.earning_event v JOIN taxido.driver_earning e ON e.id=v.earning_id JOIN taxido.payment_event p ON p.id=v.payment_event_id WHERE e.booking_id=? AND v.sequence=2 AND p.status='DEMO_SUCCEEDED'",Integer.class,booking)).isEqualTo(1);
            assertThat(env.sql.queryForObject("SELECT driver_id=? AND vehicle_id=? AND policy_version='SYNTHETIC_TEST_V1' FROM taxido.driver_earning WHERE booking_id=?",Boolean.class,driver.id(),driver.vehicle(),booking)).isTrue();
        }
        var response=driver.client().send("GET","/drivers/me/earnings/summary",null,null,false);
        assertThat(response.headers().firstValue("cache-control")).hasValue("no-store");
        var summary=env.mapper.readTree(response.body());
        assertThat(new BigDecimal(summary.get("totalDriverEarnings").asText())).isEqualByComparingTo(new BigDecimal(summary.get("pendingDemoConfirmation").asText()).add(new BigDecimal(summary.get("confirmedDemoEarnings").asText())));
    }
    @Test void failedUnauthorizedCancelledAndAbortedCompletionNeverCredits() throws Exception {
        UUID booking=booking("CASH");complete(booking,driver,404);
        customer.call("POST","/bookings/"+booking+"/cancel",Map.of(),200,key());complete(booking,driver,404);
        assertThat(count(booking,"driver_earning")).isZero();
        booking=booking("CASH");assign(booking,driver);complete(booking,driver,409);complete(booking,foreign,404);
        driver.client().call("POST",path(booking)+"/arrive",null,200);complete(booking,driver,409);
        admin.call("POST","/admin/bookings/"+booking+"/abort",Map.of("reasonCode","DRIVER_UNAVAILABLE"),200,key());
        complete(booking,driver,409);assertThat(count(booking,"driver_earning")).isZero();
    }
    @Test void unknownAndRejectedStayPendingAndReconciliationConfirmsOnlySuccess() throws Exception {
        for(String outcome:List.of("REJECTED","UNKNOWN")) {
            UUID booking=booking("CASH");start(booking,driver);complete(booking,driver,200);
            outcomes.put("taxido.payments.demo.settle-outcome",outcome);
            var payment=settle(booking,200,key());assertThat(payment.get("status").asString()).isEqualTo(outcome.equals("REJECTED")?"DEMO_REJECTED":"UNKNOWN");
            assertThat(earning(booking).get("status").asString()).isEqualTo("EARNING_RECORDED");assertThat(events(booking)).isEqualTo(1);
            outcomes.clear();String retry=key();
            var succeeded=outcome.equals("UNKNOWN")?admin.call("POST","/admin/demo-payments/"+booking+"/reconcile",Map.of(),200,retry):settle(booking,200,retry);
            assertThat(succeeded.get("status").asString()).isEqualTo("DEMO_SUCCEEDED");assertThat(events(booking)).isEqualTo(2);
        }
    }
    @Test void concurrentCompleteAndSettlementSerializeWithoutDuplicateEvents() throws Exception {
        UUID booking=booking("CARD");start(booking,driver);
        var second=env.client();second.login(driver.email());
        race(()->driver.client().send("POST",path(booking)+"/complete",null,null,false),()->second.send("POST",path(booking)+"/complete",null,null,false),List.of(200,200));
        assertThat(count(booking,"driver_earning")).isEqualTo(1);
        String settlementKey=key();var otherAdmin=env.client();otherAdmin.login(env.adminEmail);
        race(()->admin.send("POST","/admin/demo-payments/"+booking+"/settle",Map.of(),settlementKey,false),()->otherAdmin.send("POST","/admin/demo-payments/"+booking+"/settle",Map.of(),settlementKey,false),List.of(200,200));
        assertThat(events(booking)).isEqualTo(2);
        UUID simultaneous=booking("CASH");start(simultaneous,driver);
        var statuses=race(()->driver.client().send("POST",path(simultaneous)+"/complete",null,null,false),()->admin.send("POST","/admin/demo-payments/"+simultaneous+"/settle",Map.of(),key(),false),null);
        assertThat(statuses.getFirst()).isEqualTo(200);assertThat(statuses.getLast()).isIn(200,409);
        if(statuses.getLast()==409)settle(simultaneous,200,key());assertThat(events(simultaneous)).isEqualTo(2);
    }
    @Test void ownerOnlyEmptyPaginationSuspensionAndRevokedSessions() throws Exception {
        var empty=foreign.client().call("GET","/drivers/me/earnings/summary",null,200);
        assertThat(empty.get("totalCompletedRides").asLong()).isZero();assertThat(new BigDecimal(empty.get("grossRideValue").asText())).isEqualByComparingTo("0");
        assertThat(foreign.client().call("GET","/drivers/me/earnings",null,200).get("items").size()).isZero();
        for(int i=0;i<2;i++){UUID b=booking("CASH");start(b,driver);complete(b,driver,200);}
        var page=driver.client().send("GET","/drivers/me/earnings?size=1&page=0",null,null,false);
        assertThat(page.headers().firstValue("cache-control")).hasValue("no-store");
        var first=env.mapper.readTree(page.body());assertThat(first.get("items").size()).isEqualTo(1);assertThat(first.get("hasMore").asBoolean()).isTrue();
        var next=driver.client().call("GET","/drivers/me/earnings?size=1&page=1",null,200);assertThat(next.get("items").get(0).get("earningId")).isNotEqualTo(first.get("items").get(0).get("earningId"));
        assertThat(driver.client().call("GET","/drivers/me/earnings?size=1&page=10000",null,200).get("items").size()).isZero();
        for(String invalid:List.of("size=0","size=101","page=-1","page=10001","size=abc","page=2147483648")) driver.client().call("GET","/drivers/me/earnings?"+invalid,null,400);
        assertThat(foreign.client().call("GET","/drivers/me/earnings?driverId="+driver.id(),null,200).get("items").size()).isZero();
        UUID foreignBooking=booking("CASH");start(foreignBooking,foreign);complete(foreignBooking,foreign,200);
        assertThat(foreign.client().call("GET","/drivers/me/earnings",null,200).get("items").size()).isEqualTo(1);
        assertThat(driver.client().call("GET","/drivers/me/earnings?driverId="+foreign.id(),null,200).toString()).doesNotContain(foreignBooking.toString());
        assertThat(env.sql.queryForObject("SELECT driver_id=? FROM taxido.driver_earning WHERE booking_id=?",Boolean.class,foreign.id(),foreignBooking)).isTrue();
        assertThat(first.toString()).doesNotContain("phone","customer","accountId","contact");
        for(var c:List.of(customer,admin))c.call("GET","/drivers/me/earnings",null,403);
        env.client().call("GET","/drivers/me/earnings",null,401);
        driver.client().call("POST","/drivers/me/earnings",Map.of(),403);
        admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Synthetic earnings eligibility test"),200);
        driver.client().call("GET","/drivers/me/earnings/summary",null,403);admin.call("POST","/admin/drivers/"+driver.id()+"/approve",null,200);
        var revoked=env.client();revoked.login(driver.email());revoked.call("POST","/web/auth/logout",null,204);revoked.call("GET","/drivers/me/earnings",null,401);
    }
    @Test void enabledLedgerFailureRollsBackCompletionReleaseAndSettlement() throws Exception {
        UUID booking=booking("CASH");start(booking,driver);
        installFailure("driver_earning");
        try {complete(booking,driver,409);} finally {removeFailure("driver_earning");}
        assertThat(customer.call("GET","/bookings/"+booking,null,200).get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,booking)).isEqualTo("ACTIVE");
        assertThat(count(booking,"driver_earning")).isZero();assertThat(count(booking,"dispatch_capacity_release_audit")).isZero();
        complete(booking,driver,200);installFailure("earning_event");String key=key();
        try {settle(booking,409,key);} finally {removeFailure("earning_event");}
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,booking)).isEqualTo("UNSETTLED");
        assertThat(events(booking)).isEqualTo(1);assertThat(earning(booking).get("status").asString()).isEqualTo("EARNING_RECORDED");
        settle(booking,200,key);assertThat(events(booking)).isEqualTo(2);
    }
    @Test void runtimeAndOwnerCannotRewriteFinancialHistoryOrForgeConfirmation() throws Exception {
        UUID booking=booking("CASH");start(booking,driver);complete(booking,driver,200);
        var datasource=env.app.getBean(javax.sql.DataSource.class);
        for(String table:List.of("earning_account","earning_commission_policy","driver_earning","earning_event")) {
            for(String sql:List.of("DELETE FROM taxido."+table,"TRUNCATE taxido."+table,"UPDATE taxido."+table+" SET "+(table.equals("earning_commission_policy")?"rate=rate":"id=id"))) {
                try(var connection=datasource.getConnection()) {assertSqlRejected(connection,sql,"42501");}
            }
            assertThatThrownBy(()->env.sql.execute("DELETE FROM taxido."+table)).hasMessageContaining("immutable");
        }
        try(var connection=datasource.getConnection()) {
            UUID id=UUID.fromString(earning(booking).get("earningId").asString());
            String sql="INSERT INTO taxido.earning_event(id,earning_id,sequence,type,occurred_at,payment_id,payment_event_id) SELECT '"+UUID.randomUUID()+"','"+id+"',2,'PAYMENT_CONFIRMED_DEMO',p.created_at,p.id,v.id FROM taxido.payment_record p JOIN taxido.payment_event v ON v.payment_id=p.id WHERE p.booking_id='"+booking+"'";
            assertSqlRejected(connection,sql,"23514");
        }
        settle(booking,200,key());
        try(var connection=datasource.getConnection()) {
            assertSqlRejected(connection,"INSERT INTO taxido.earning_event SELECT '"+UUID.randomUUID()+"',earning_id,sequence,type,occurred_at,payment_id,payment_event_id FROM taxido.earning_event WHERE sequence=2 LIMIT 1","23505");
        }
        assertThat(env.sql.queryForObject("SELECT count(*) FROM pg_proc p CROSS JOIN LATERAL aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a WHERE p.pronamespace='taxido'::regnamespace AND p.proname IN ('guard_earning_history','check_earning_receipts') AND a.grantee=0 AND a.privilege_type='EXECUTE'",Integer.class)).isZero();
    }
    @Test void restartPolicyChangesAndDisabledCompletionPreserveHistoricalSnapshots() throws Exception {
        UUID original=booking("CASH");start(original,driver);complete(original,driver,200);var before=earning(original);
        UUID pending=booking("CASH");start(pending,driver);complete(pending,driver,200);String pendingKey=key();
        try {
            restart(Map.of("taxido.earnings.demo.policy-version","SYNTHETIC_TEST_V2","taxido.earnings.demo.commission-rate","0.03125"));
            assertThat(earning(original)).isEqualTo(before);settle(original,200,key());
            UUID next=booking("CASH");start(next,driver);complete(next,driver,200);
            assertThat(env.sql.queryForObject("SELECT commission_rate FROM taxido.driver_earning WHERE booking_id=?",BigDecimal.class,next)).isEqualByComparingTo("0.03125");
            restart(Map.of("taxido.earnings.demo.commission-rate","0.04"));
            UUID conflict=booking("CASH");start(conflict,driver);complete(conflict,driver,409);
            assertThat(count(conflict,"driver_earning")).isZero();
            restart(Map.of("taxido.earnings.demo.commission-rate","0.03125","taxido.earnings.demo.enabled","false"));
            settle(pending,200,pendingKey);assertThat(events(pending)).isEqualTo(1);
            complete(conflict,driver,200);settle(conflict,200,key());assertThat(count(conflict,"driver_earning")).isZero();
            assertThat(complete(conflict,driver,200).get("completed").asBoolean()).isTrue();
        } finally {restart(Map.of("taxido.earnings.demo.policy-version","SYNTHETIC_TEST_V1","taxido.earnings.demo.commission-rate","0.12345678","taxido.earnings.demo.enabled","true"));}
        settle(pending,200,pendingKey);settle(pending,200,pendingKey);assertThat(events(pending)).isEqualTo(2);
        assertThat(env.sql.queryForObject("SELECT commission_rate FROM taxido.driver_earning WHERE booking_id=?",BigDecimal.class,original)).isEqualByComparingTo("0.12345678");
        var ds=env.sql.getDataSource();assertThat(ds).isInstanceOf(org.springframework.jdbc.datasource.DriverManagerDataSource.class);
        var configured=(org.springframework.jdbc.datasource.DriverManagerDataSource)ds;
        var flyway=Flyway.configure().dataSource(configured).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("31");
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
        if(method.equals("CARD")) return UUID.fromString(customer.call("POST","/payment-intents",Map.of("intentId",key(),"quoteId",quote.get("quoteId").asString()),200,key()).get("bookingId").asString());
        return UUID.fromString(customer.call("POST","/bookings",Map.of("quoteId",quote.get("quoteId").asString(),"paymentMethod",method),201,key()).get("bookingId").asString());
    }
    void assign(UUID booking,Driver d) throws Exception {
        var offer=env.app.getBean(DispatchService.class).offer(booking,d.id());
        d.client().call("POST","/drivers/me/offers/"+offer.offerId()+"/accept",null,200);
    }
    void start(UUID booking,Driver d) throws Exception {assign(booking,d);d.client().call("POST",path(booking)+"/arrive",null,200);d.client().call("POST",path(booking)+"/start",null,200);}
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
        env.app=new SpringApplicationBuilder(TaxidoApplication.class).profiles("demo","test").run(env.runtimeArguments);outcomeSource();
        env.origin="http://127.0.0.1:"+((WebServerApplicationContext)env.app).getWebServer().getPort();
    }
}
