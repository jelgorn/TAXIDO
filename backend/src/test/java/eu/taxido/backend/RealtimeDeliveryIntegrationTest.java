package eu.taxido.backend;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import eu.taxido.backend.dispatch.application.AutomaticOfferFixture;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import tools.jackson.databind.JsonNode;

import static eu.taxido.backend.CustomerDispatchDriverHttpLifecycleIntegrationTest.driver;
import static eu.taxido.backend.CustomerDispatchDriverHttpLifecycleIntegrationTest.quote;
import static org.assertj.core.api.Assertions.assertThat;

class RealtimeDeliveryIntegrationTest {
    private static final String CUSTOMER="/realtime/customer";
    private static final String DRIVER="/realtime/driver";

    @Test
    void cookieAndBearerDeliverScopedEventsAndKeepOfferReceiptSeparateFromAccept() throws Exception {
        try (var env=environment()) {
            var admin=env.client();
            admin.login(env.adminEmail);
            var customer=env.client();
            String email="rt02-customer-"+env.suffix+"@example.test";
            customer.register(email);
            customer.call("POST","/customers/me",Map.of(
                    "firstName","Synthetic","lastName","Realtime","phoneNumber","+421900000000"),201);
            var device=env.client();
            device.login(email);
            var foreign=env.client();
            String foreignEmail="rt02-foreign-"+env.suffix+"@example.test";
            foreign.register(foreignEmail);
            var driver=driver(env,admin,"sse");
            var tokens=AndroidAuthenticationHttpIntegrationTest.login(env,"i19-driver-sse-"+env.suffix+"@example.test");
            String bearer=tokens.get("accessToken").asString();

            assertThat(env.client().call("GET",CUSTOMER+"/snapshot",null,401).get("code").asString()).isEqualTo("UNAUTHENTICATED");
            customer.call("GET",DRIVER+"/snapshot",null,403);
            assertThat(customer.call("GET",CUSTOMER+"/snapshot",null,503).get("code").asString()).isEqualTo("REALTIME_DISABLED");
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            String customerCursor=snapshot(env,CUSTOMER,cookie(customer)).get("watermark").asString();
            String deviceCursor=snapshot(env,CUSTOMER,cookie(device)).get("watermark").asString();
            String driverCursor=snapshot(env,DRIVER,bearer(bearer)).get("watermark").asString();
            status(env,CUSTOMER+"/stream",cookie(foreign),"Last-Event-ID",customerCursor,409);
            status(env,CUSTOMER+"/stream",cookie(device),"Last-Event-ID",customerCursor,409);
            status(env,CUSTOMER+"/stream",cookie(customer),"Last-Event-ID","forged",409);
            status(env,DRIVER+"/stream",bearer(bearer),"Last-Event-ID",customerCursor,409);

            try(var customerStream=stream(env,CUSTOMER,cookie(customer),customerCursor);
                var secondStream=stream(env,CUSTOMER,cookie(device),deviceCursor);
                var driverStream=stream(env,DRIVER,bearer(bearer),driverCursor)) {
                var booking=customer.cardBooking(quote(customer).get("quoteId").asString(),UUID.randomUUID().toString());
                String bookingId=booking.get("bookingId").asString();
                var customerTypes=new HashSet<String>();
                JsonNode bookingEvent=null;
                for (int i=0;i<24 && !customerTypes.containsAll(Set.of("booking.changed","payment-intent.changed","payment.changed"));i++) {
                    var event=customerStream.event();
                    String type=event.get("eventType").asString();
                    customerTypes.add(type);
                    if (type.equals("booking.changed")) bookingEvent=event;
                    assertThat(event.get("payload").toString()).doesNotContain("checkout","phone","latitude","provider");
                }
                assertThat(customerTypes).contains("booking.changed","payment-intent.changed","payment.changed");
                assertThat(bookingEvent).isNotNull();
                String eventPath=CUSTOMER+"/events/"+bookingEvent.get("eventId").asString();
                String eventCursor=bookingEvent.get("cursor").asString();
                var resolution=env.mapper.readTree(status(env,eventPath,cookie(customer),"X-Realtime-Cursor",eventCursor,200).body());
                assertThat(resolution.get("aggregateRevision").asLong()).isGreaterThanOrEqualTo(1);
                assertThat(resolution.get("value").get("present").asBoolean()).isTrue();
                status(env,eventPath,cookie(foreign),"X-Realtime-Cursor",eventCursor,409);
                status(env,eventPath,cookie(device),"X-Realtime-Cursor",eventCursor,409);

                var offer=AutomaticOfferFixture.offer(env.app,UUID.fromString(bookingId),UUID.fromString(driver.id()));
                JsonNode offerEvent=driverStream.event("offer.changed");
                String receipt=DRIVER+"/offers/"+offer.offerId()+"/receipts/"+offerEvent.get("eventId").asString();
                String offerCursor=offerEvent.get("cursor").asString();
                String bookingStatus=env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,
                        UUID.fromString(bookingId));
                var withoutCsrf=env.http.send(request(env,receipt,cookie(driver.client())).header("X-Realtime-Cursor",offerCursor)
                        .POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
                assertThat(withoutCsrf.statusCode()).isEqualTo(403);
                try (var workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                    var first=workers.submit(()->receipt(env,receipt,bearer,offerCursor));
                    var second=workers.submit(()->receipt(env,receipt,bearer,offerCursor));
                    assertThat(first.get(8,TimeUnit.SECONDS)).isEqualTo(204);
                    assertThat(second.get(8,TimeUnit.SECONDS)).isEqualTo(204);
                }
                assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.realtime_offer_receipt",Integer.class)).isEqualTo(1);
                assertThat(env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,
                        UUID.fromString(bookingId))).isEqualTo(bookingStatus);
                String offerRest="/drivers/me/offers/"+offer.offerId();
                var open=driver.client().call("GET",offerRest,null,200);
                assertThat(open.get("status").asString()).isEqualTo("OFFERED");
                assertThat(open.get("expiresAt").asString()).isEqualTo(offer.expiresAt().toString());
                assertThat(driver.client().call("POST",offerRest+"/accept",null,200).get("bookingId").asString()).isEqualTo(bookingId);
                assertThat(driverStream.event("ride.changed").get("aggregateId").asString()).isEqualTo(bookingId);
                assertThat(snapshot(env,DRIVER,bearer(bearer)).get("value").get("activePayment").isObject()).isTrue();

                String tracking="/stream?trackingBooking="+bookingId;
                String foreignCursor=snapshot(env,CUSTOMER,cookie(foreign)).get("watermark").asString();
                status(env,CUSTOMER+tracking,cookie(foreign),"Last-Event-ID",foreignCursor,404);
                String trackingCursor=snapshot(env,CUSTOMER,cookie(device)).get("watermark").asString();
                try(var track=streamAt(env,CUSTOMER+tracking,cookie(device),trackingCursor)) {
                    driver.client().call("PUT","/drivers/me/bookings/"+bookingId+"/location",Map.of(
                            "latitude",48.1,"longitude",17.1,"accuracyMeters",5,"observedAt",Instant.now()),200);
                    assertThat(track.location().get("latitude").asDouble()).isEqualTo(48.1);
                }

                var secondBooking=secondStream.event("booking.changed");
                assertThat(secondBooking.get("eventId").asString()).isEqualTo(bookingEvent.get("eventId").asString());
                assertThat(secondBooking.get("cursor").asString()).isNotEqualTo(eventCursor);
                customer.call("POST","/web/auth/logout",null,204);
                customerStream.untilClosed();
                driver.client().call("POST","/drivers/me/bookings/"+bookingId+"/arrive",null,200);
                assertThat(secondStream.event("booking.changed").get("aggregateId").asString()).isEqualTo(bookingId);
                var rotated=AndroidAuthenticationHttpIntegrationTest.call(env,"POST","/refresh",
                        Map.of("refreshToken",tokens.get("refreshToken").asString()),null,200);
                driverStream.untilClosed();
                String successor=rotated.get("accessToken").asString();
                status(env,DRIVER+"/stream",bearer(successor),"Last-Event-ID",offerCursor,409);
                String successorCursor=snapshot(env,DRIVER,bearer(successor)).get("watermark").asString();
                try(var refreshed=stream(env,DRIVER,bearer(successor),successorCursor)) {
                    AndroidAuthenticationHttpIntegrationTest.call(env,"POST","/logout",null,successor,204);
                    refreshed.untilClosed();
                }
                device.login(foreignEmail);
                secondStream.untilClosed();
                String newAccount=snapshot(env,CUSTOMER,cookie(device)).get("watermark").asString();
                status(env,CUSTOMER+"/stream",cookie(device),"Last-Event-ID",deviceCursor,409);
                try(var switched=stream(env,CUSTOMER,cookie(device),newAccount)) {
                    env.sql.update("UPDATE taxido.realtime_policy SET enabled=false");
                    switched.untilClosed();
                }
            }
        }
    }

    @Test
    void commitsBeforeSubscriptionAndAcrossRuntimeRestartReplayFromTheSnapshot() throws Exception {
        try (var env=environment()) {
            var admin=env.client();
            admin.login(env.adminEmail);
            var driver=driver(env,admin,"rec");
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            String credentials=cookie(driver.client());
            String watermark=snapshot(env,DRIVER,credentials).get("watermark").asString();
            UUID profile=UUID.fromString(driver.id());
            env.sql.update("UPDATE taxido.driver_profile SET display_name=?,updated_at=clock_timestamp() WHERE id=?",
                    "First after snapshot",profile);
            String cursor;
            try (var stream=stream(env,DRIVER,credentials,watermark)) {
                var event=stream.event("readiness.changed");
                assertThat(event.get("aggregateId").asString()).isEqualTo(profile.toString());
                cursor=event.get("cursor").asString();
            }
            env.app.close();
            env.sql.update("UPDATE taxido.driver_profile SET display_name=?,updated_at=clock_timestamp() WHERE id=?",
                    "During restart",profile);
            env.app=new SpringApplicationBuilder(TaxidoApplication.class).sources(GoPayTestConfiguration.class)
                    .profiles("local","test").run(env.runtimeArguments);
            env.origin="http://127.0.0.1:"+((WebServerApplicationContext)env.app).getWebServer().getPort();
            try (var stream=stream(env,DRIVER,credentials,cursor)) {
                assertThat(stream.event("readiness.changed").get("aggregateRevision").asLong()).isEqualTo(2);
                var tx=new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
                tx.executeWithoutResult(ignored->{
                    env.sql.update("UPDATE taxido.driver_profile SET display_name=?,updated_at=clock_timestamp() WHERE id=?",
                            "After gap",profile);
                    env.sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
                    env.sql.update("DELETE FROM taxido.realtime_event WHERE account_id=? AND position=3",driver.account());
                });
                stream.resync();
                stream.untilClosed();
            }
            var snapshot=snapshot(env,DRIVER,credentials);
            assertThat(snapshot.get("value").get("profile").get("displayName").asString())
                    .isEqualTo("After gap");
        }
    }

    @Test
    void deliveryContinuesWhileTheDefaultSchedulerIsBlockedBySmtpAndGoPay() throws Exception {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try(var env=new FullRideTestEnvironment("i19",ControlledMail.class,
                "--taxido.realtime.delivery.enabled=true","--taxido.realtime.cursor-key="+key,
                "--spring.datasource.hikari.maximum-pool-size=10",
                "--taxido.payments.gopay.worker-enabled=true")) {
            var admin=env.client();
            admin.login(env.adminEmail);
            var driver=driver(env,admin,"wait");
            var customer=env.client();
            customer.register("rt02-pay-"+env.suffix+"@example.test");
            customer.call("POST","/customers/me",Map.of(
                    "firstName","Synthetic","lastName","Realtime","phoneNumber","+421900000000"),201);
            String quoteId=quote(customer).get("quoteId").asString();
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            String credentials=cookie(driver.client());
            String cursor=snapshot(env,DRIVER,credentials).get("watermark").asString();
            try(var stream=stream(env,DRIVER,credentials,cursor)) {
                var smtp=new Stall();
                ControlledMail.next.set(smtp);
                try {
                    env.client().call("POST","/auth/register",Map.of("email",
                            "rt02-stalled-"+env.suffix+"@example.test","password",env.password),202);
                    assertWhileBlocked(env,stream,UUID.fromString(driver.id()),smtp,1);
                } finally {
                    smtp.release.countDown();
                    ControlledMail.next.set(null);
                }

                var pay=new Stall();
                var gateway=env.app.getBean(eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.class);
                org.mockito.Mockito.doAnswer(invocation->{
                    pay.block();
                    throw new IllegalStateException("Synthetic provider completion");
                }).when(gateway).create(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString());
                try {
                    customer.call("POST","/payment-intents",Map.of("intentId",UUID.randomUUID(),"quoteId",quoteId),
                            200,UUID.randomUUID().toString());
                    assertWhileBlocked(env,stream,UUID.fromString(driver.id()),pay,2);
                } finally {
                    pay.release.countDown();
                }
            }
        }
    }

    private static void assertWhileBlocked(FullRideTestEnvironment env,Stream stream,UUID profile,Stall stall,long revision)
            throws Exception {
        assertThat(stall.entered.await(8,TimeUnit.SECONDS)).isTrue();
        env.sql.update("UPDATE taxido.driver_profile SET display_name=?,updated_at=clock_timestamp() WHERE id=?",
                "Blocked provider fixture "+revision,profile);
        assertThat(stream.event("readiness.changed").get("aggregateRevision").asLong()).isEqualTo(revision);
        assertThat(stall.release.getCount()).isEqualTo(1);
    }

    private static final class Stall {
        private final CountDownLatch entered=new CountDownLatch(1);
        private final CountDownLatch release=new CountDownLatch(1);
        void block() throws InterruptedException {
            entered.countDown();
            if (!release.await(20,TimeUnit.SECONDS)) throw new AssertionError("Synthetic provider was not released");
        }
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class ControlledMail {
        private static final AtomicReference<Stall> next=new AtomicReference<>();

        @org.springframework.context.annotation.Bean
        static org.springframework.beans.factory.config.BeanPostProcessor smtpStall() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean,String name) {
                    if (!(bean instanceof org.springframework.mail.javamail.JavaMailSender sender)) return bean;
                    var spy=org.mockito.Mockito.spy(sender);
                    org.mockito.Mockito.doAnswer(invocation->{
                        var stall=next.getAndSet(null);
                        if (stall!=null) stall.block();
                        return invocation.callRealMethod();
                    }).when(spy).send(org.mockito.ArgumentMatchers.any(jakarta.mail.internet.MimeMessage.class));
                    return spy;
                }
            };
        }
    }

    @Test
    @EnabledIfSystemProperty(named="taxido.rt02.load",matches="true")
    void measuresTwoHundredAndFourHundredConcurrentDriverStreams() throws Exception {
        try(var env=environment();var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var tokens=env.app.getBean(eu.taxido.backend.identity.infrastructure.TokenSecrets.class);
            var replay=env.app.getBean(eu.taxido.backend.realtime.application.RealtimeReplay.class);
            var pool=env.app.getBean(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
            var drivers=new ArrayList<LoadDriver>();
            for (int i=0;i<400;i++) {
                var account=UUID.randomUUID();
                var session=UUID.randomUUID();
                var profile=UUID.randomUUID();
                String token=tokens.generate();
                env.sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",account,account+"@example.test");
                env.sql.update("INSERT INTO taxido.identity_account_role VALUES (?,'DRIVER')",account);
                env.sql.update("""
                        INSERT INTO taxido.driver_profile(id,account_id,approval_status,approved_by,approved_at,created_at,updated_at)
                        VALUES (?,?,'APPROVED',?,now(),now(),now())
                        """,profile,account,env.adminId);
                env.sql.update("""
                        INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at)
                        VALUES (?,?,?,now(),now()+interval '10 minutes')
                        """,session,account,tokens.hash(token));
                drivers.add(new LoadDriver(account,session,profile,token));
            }
            String credentials=bearer(drivers.getFirst().token());
            long baseline=restP95(env,credentials);
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            try(var streams=new LoadStreams()) {
                for (int count:List.of(200,400)) {
                    for (int offset=streams.open.size();offset<count;offset+=32) {
                        var group=drivers.subList(offset,Math.min(count,offset+32));
                        var opens=group.stream().map(subject->tasks.submit(()->{
                            var role=eu.taxido.backend.identity.domain.AccountRole.DRIVER;
                            var actor=new eu.taxido.backend.identity.domain.AuthenticatedIdentity(
                                    subject.account(),subject.session(),"",Set.of(role));
                            var context=org.springframework.security.core.context.SecurityContextHolder.getContext();
                            context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                                    .authenticated(actor,null,List.of()));
                            try {
                                String cursor=replay.snapshot(eu.taxido.backend.realtime.application.RealtimeReplay.Role.DRIVER,()->0).watermark();
                                return stream(env,DRIVER,bearer(subject.token()),cursor);
                            } finally {
                                org.springframework.security.core.context.SecurityContextHolder.clearContext();
                            }
                        })).toList();
                        for (var open:opens) streams.open.add(open.get(20,TimeUnit.SECONDS));
                    }
                    var reads=streams.open.stream().map(stream->tasks.submit(()->{
                        var event=stream.event("readiness.changed");
                        return Duration.between(Instant.parse(event.get("occurredAt").asString()),Instant.now()).toMillis();
                    })).toList();
                    var meters=env.app.getBean(io.micrometer.core.instrument.MeterRegistry.class);
                    assertThat(meters.get("taxido.realtime.connections").gauge().value()).isEqualTo(count);
                    long started=System.nanoTime();
                    env.sql.update("""
                            UPDATE taxido.driver_profile SET display_name=?,updated_at=clock_timestamp()
                            WHERE id=ANY(string_to_array(?,',')::uuid[])
                            ""","Synthetic "+count,drivers.subList(0,count).stream().map(d->d.profile().toString()).collect(Collectors.joining(",")));
                    long commit=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
                    var ages=new ArrayList<Long>();
                    int poolPeak=0;
                    double queuePeak=0;
                    for(var read:reads) {
                        ages.add(read.get(15,TimeUnit.SECONDS));
                        poolPeak=Math.max(poolPeak,pool.getActiveConnections());
                        queuePeak=Math.max(queuePeak,meters.get("taxido.realtime.executor.queue").gauge().value());
                    }
                    ages.sort(Long::compareTo);
                    assertThat(ages).hasSize(count).allMatch(age->age>=0 && age<7500);
                    var threadCount=java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount();
                    long heapMiB=java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()/(1024*1024);
                    System.out.printf("RT02_LOAD drivers=%d age_ms_p50_p95_p99=%d/%d/%d commit_ms=%d "
                                    +"pool_peak_sample=%d pool_idle_sample=%d executor_queue_peak_sample=%.0f "
                                    +"rest_p95_baseline_ms=%d rest_p95_connected_ms=%d jvm_platform_threads=%d heap_mib=%d%n",
                            count,percentile(ages,.50),percentile(ages,.95),percentile(ages,.99),commit,poolPeak,
                            pool.getActiveConnections(),queuePeak,baseline,restP95(env,credentials),threadCount,heapMiB);
                }
            }
            var driver=drivers.getFirst();
            String plan=String.join("\n",env.sql.queryForList("""
                    EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
                    SELECT position,event_id FROM taxido.realtime_event
                    WHERE account_id=? AND recipient_role='DRIVER' AND position>0
                      AND epoch=(SELECT epoch FROM taxido.realtime_policy WHERE singleton)
                    ORDER BY position LIMIT 16
                    """,String.class,driver.account())).replace(driver.account().toString(),"<scope>");
            assertThat(plan).contains("realtime_event_pkey");
            System.out.println("RT02_REPLAY_PLAN\n"+plan);
        }
    }

    private static long restP95(FullRideTestEnvironment env,String credentials) throws Exception {
        var latency=new ArrayList<Long>();
        for (int i=0;i<20;i++) {
            long started=System.nanoTime();
            var response=env.http.send(request(env,"/drivers/me/readiness",credentials).GET().build(),HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(200);
            latency.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        }
        latency.sort(Long::compareTo);
        return percentile(latency,.95);
    }

    private static long percentile(List<Long> sorted,double fraction) {
        return sorted.get((int)Math.ceil(sorted.size()*fraction)-1);
    }

    private record LoadDriver(UUID account,UUID session,UUID profile,String token) { }
    private static final class LoadStreams implements AutoCloseable {
        private final List<Stream> open=new ArrayList<>();
        @Override public void close() {
            for (var stream:open) try {stream.close();} catch (java.io.IOException closed) { }
        }
    }

    private static FullRideTestEnvironment environment() {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        return new FullRideTestEnvironment("i19","--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--taxido.realtime.delivery.reconnect-millis=100",
                "--spring.datasource.hikari.maximum-pool-size=10");
    }

    private static String cookie(FullRideTestEnvironment.Client client) {
        return "Cookie\n"+client.cookies.entrySet().stream().map(entry->entry.getKey()+"="+entry.getValue())
                .collect(Collectors.joining("; "));
    }

    private static String bearer(String token) {return "Authorization\nBearer "+token;}

    private static HttpRequest.Builder request(FullRideTestEnvironment env,String path,String credentials) {
        String[] parts=credentials.split("\n",2);
        return HttpRequest.newBuilder(URI.create(env.origin+"/api/v1"+path)).timeout(Duration.ofSeconds(8))
                .header(parts[0],parts[1]);
    }

    private static JsonNode snapshot(FullRideTestEnvironment env,String scope,String credentials) throws Exception {
        var response=env.http.send(request(env,scope+"/snapshot",credentials).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("snapshot status").isEqualTo(200);
        return env.mapper.readTree(response.body());
    }

    private static HttpResponse<String> status(FullRideTestEnvironment env,String path,String credentials,String header,
                                               String value,int expected) throws Exception {
        var response=env.http.send(request(env,path,credentials).header(header,value).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("realtime status").isEqualTo(expected);
        return response;
    }

    private static int receipt(FullRideTestEnvironment env,String path,String token,String cursor) throws Exception {
        return env.http.send(request(env,path,bearer(token)).header("X-Realtime-Cursor",cursor)
                .POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static Stream stream(FullRideTestEnvironment env,String scope,String credentials,String cursor) throws Exception {
        return streamAt(env,scope+"/stream",credentials,cursor);
    }

    private static Stream streamAt(FullRideTestEnvironment env,String path,String credentials,String cursor) throws Exception {
        var response=env.http.send(request(env,path,credentials).header("Accept","text/event-stream")
                .header("Last-Event-ID",cursor).GET().build(),HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).as("stream status").isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/event-stream");
        assertThat(response.headers().firstValue("X-Accel-Buffering")).contains("no");
        return new Stream(env,response.body());
    }

    private record Stream(FullRideTestEnvironment env,InputStream body,BufferedReader input) implements AutoCloseable {
        Stream(FullRideTestEnvironment env,InputStream body) {
            this(env,body,new BufferedReader(new InputStreamReader(body,StandardCharsets.UTF_8)));
        }

        JsonNode event() throws Exception {return event(null);}

        JsonNode event(String type) throws Exception {
            return read(()->{
                String line;
                String id=null;
                while ((line=input.readLine())!=null) {
                    if (line.startsWith("id: ")) id=line.substring(4);
                    if (!line.startsWith("data: ")) continue;
                    var value=env.mapper.readTree(line.substring(6));
                    assertThat(value.get("cursor")).as("durable frame").isNotNull();
                    assertThat(value.get("cursor").asString()).isEqualTo(id);
                    if (type==null || value.get("eventType").asString().equals(type)) return value;
                }
                throw new AssertionError("Stream closed before the expected event");
            });
        }

        JsonNode location() throws Exception {
            return read(()->{
                String line;
                while ((line=input.readLine())!=null) {
                    assertThat(line).doesNotStartWith("id: ");
                    if (line.equals("event: location.latest")) {
                        assertThat(line=input.readLine()).startsWith("data: ");
                        var value=env.mapper.readTree(line.substring(6));
                        assertThat(value.get("cursor")).isNull();
                        assertThat(value.get("history")).isNull();
                        return value;
                    }
                }
                throw new AssertionError("Stream closed before the latest location");
            });
        }

        void resync() throws Exception {
            read(()->{
                String line;
                while ((line=input.readLine())!=null) {
                    if (line.equals("event: resync-required")) {
                        assertThat(input.readLine()).isEqualTo("data: {\"code\":\"RESYNC_REQUIRED\"}");
                        return null;
                    }
                    assertThat(line).doesNotStartWith("id: ");
                }
                throw new AssertionError("Stream closed before resync");
            });
        }

        void untilClosed() throws Exception {
            read(()->{
                while (input.readLine()!=null) { }
                return null;
            });
        }

        private <T> T read(java.util.concurrent.Callable<T> operation) throws Exception {
            try(var workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var future=workers.submit(operation);
                try {
                    return future.get(8,TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException timeout) {
                    body.close();
                    throw timeout;
                }
            }
        }

        @Override public void close() throws java.io.IOException {body.close();}
    }
}
