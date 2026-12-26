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
import java.util.Collections;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import tools.jackson.databind.JsonNode;

import static eu.taxido.backend.CustomerDispatchDriverHttpLifecycleIntegrationTest.driver;
import static eu.taxido.backend.CustomerDispatchDriverHttpLifecycleIntegrationTest.quote;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RealtimeDeliveryIntegrationTest {
    private static final String CUSTOMER="/realtime/customer";
    private static final String DRIVER="/realtime/driver";

    static java.util.stream.IntStream historySizes() {
        return Boolean.getBoolean("taxido.test.large-history")?java.util.stream.IntStream.of(0,100,101,1000,10000)
                :java.util.stream.IntStream.of(0,100,101,1000);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("historySizes")
    void settledHistoryDoesNotPreventSessionRecovery(int history) throws Exception {
        var fixture=new HistoricalEarningsFixture();
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try(var env=new FullRideTestEnvironment("i19",GoPayTestConfiguration.class,
                db->fixture.seedSettledRides(db,history),
                db->db.withCommand("postgres","-c","shared_preload_libraries=pg_stat_statements"),
                "--taxido.realtime.delivery.enabled=true","--taxido.realtime.cursor-key="+key,
                "--spring.datasource.hikari.maximum-pool-size=10")) {
            var stats=new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                    env.postgres.getJdbcUrl(),env.postgres.getUsername(),env.postgres.getPassword()));
            stats.execute("CREATE EXTENSION pg_stat_statements");
            var encoder=env.app.getBean(org.springframework.security.crypto.password.PasswordEncoder.class);
            env.sql.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id IN (?,?)",
                    encoder.encode(env.password),fixture.customer,fixture.driver.account());
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            env.sql.execute("ANALYZE taxido.booking");
            if (history>=1000) {
                var plan=env.sql.queryForList("""
                        EXPLAIN (ANALYZE,BUFFERS) SELECT id FROM taxido.booking WHERE owner_account_id=?
                          AND status IN ('SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS')
                        ORDER BY id LIMIT 101
                        """,String.class,fixture.customer);
                System.out.println("RT02A active booking plan "+plan);
            }
            for (String role:List.of(DRIVER,CUSTOMER)) {
                var client=env.client();
                client.login(role.equals(DRIVER)?fixture.driver.email():"historical-customer-"+fixture.customer+"@example.test");
                for(String path:List.of("/snapshot","/active-v2/snapshot")) {
                    stats.execute("SELECT pg_stat_statements_reset()");
                    var meter=env.app.getBean(io.micrometer.core.instrument.MeterRegistry.class);
                    var usage=meter.get("hikaricp.connections.usage").timer();
                    double held=usage.totalTime(TimeUnit.MILLISECONDS);
                    long start=System.nanoTime();
                    var response=env.http.send(request(env,role+path,cookie(client)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
                    long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
                    double holdMillis=usage.totalTime(TimeUnit.MILLISECONDS)-held;
                    var metrics=stats.queryForMap("""
                            SELECT coalesce(sum(calls),0) calls,coalesce(sum(rows),0) rows
                            FROM pg_stat_statements WHERE userid='taxido_app'::regrole AND query ILIKE 'select%'
                            """);
                    System.out.printf("RT02A %s %s history=%d calls=%s rows=%s bytes=%d elapsedMs=%d holdMs=%.1f status=%d%n",
                            role,path,history,metrics.get("calls"),metrics.get("rows"),response.body().length,elapsed,holdMillis,response.statusCode());
                    var body=env.mapper.readTree(response.body());
                    if (path.startsWith("/active")) {
                        assertThat(response.statusCode()).isEqualTo(200);
                        assertThat(body.get("historyAction").asString()).isEqualTo("INVALIDATE_ALL");
                        assertThat(body.get("value").get(role.equals(DRIVER)?"offers":"bookings").isEmpty()).isTrue();
                        assertThat(body.get("value").get(role.equals(DRIVER)?"paymentRecovery":"paymentIntents").isEmpty()).isTrue();
                        try(var recovered=stream(env,role,cookie(client),body.get("watermark").asString())) {
                            if (role.equals(CUSTOMER)) {
                                var quoteId=quote(client,"ECONOMY").get("quoteId").asString();
                                String command=UUID.randomUUID().toString();
                                var intentId=UUID.nameUUIDFromBytes((fixture.customer+":"+command).getBytes(StandardCharsets.UTF_8));
                                client.call("POST","/payment-intents",Map.of("intentId",intentId,"quoteId",quoteId),200,command);
                                var checkout=client.call("GET",role+path,null,200).get("value");
                                assertThat(checkout.get("bookings").isEmpty()).isTrue();
                                assertThat(checkout.get("paymentIntents").get(0).get("intentId").asString()).isEqualTo(intentId.toString());
                                var booking=client.cardBooking(quoteId,command);
                                var id=booking.get("bookingId").asString();
                                var change=recovered.event("booking.changed");
                                var before=client.call("GET",role+path,null,200).get("value");
                                assertThat(before.get("bookings").get(0).get("booking").get("bookingId").asString()).isEqualTo(id);
                                assertThat(before.get("paymentIntents").get(0).get("bookingId").asString()).isEqualTo(id);
                                var offer=AutomaticOfferFixture.offer(env.app,UUID.fromString(id),fixture.driver.id());
                                var driver=env.client();
                                driver.login(fixture.driver.email());
                                var current=driver.call("GET",DRIVER+"/active-v2/snapshot",null,200).get("value").get("offers");
                                assertThat(current.size()).isOne();
                                assertThat(current.get(0).get("offerId").asString()).isEqualTo(offer.offerId().toString());
                                client.call("POST","/bookings/"+id+"/cancel",null,200);
                                var retained=driver.call("GET",DRIVER+"/active-v2/snapshot",null,200).get("value").get("offers").get(0);
                                assertThat(retained.get("status").asString()).isEqualTo("OFFERED");
                                assertThat(retained.get("actionable").asBoolean()).isFalse();
                                var proof=env.http.send(request(env,role+"/active-v2/events/"+change.get("eventId").asString(),cookie(client))
                                        .header("X-Realtime-Cursor",change.get("cursor").asString()).GET().build(),HttpResponse.BodyHandlers.ofString());
                                assertThat(proof.statusCode()).isEqualTo(200);
                                var replacement=env.mapper.readTree(proof.body()).get("value");
                                assertThat(replacement.get("historyAction").asString()).isEqualTo("INVALIDATE_ALL");
                                var active=replacement.get("active");
                                assertThat(active.get("bookings").isEmpty()).isTrue();
                                assertThat(active.get("paymentRecovery").get(0).get("booking").get("status").asString()).isEqualTo("CANCELLED");
                                assertThat(client.call("GET","/bookings?scope=HISTORY&limit=1",null,200)
                                        .get("items").get(0).get("bookingId").asString()).isEqualTo(id);
                            } else {
                                env.sql.update("UPDATE taxido.driver_profile SET display_name='Recovered',updated_at=clock_timestamp() WHERE id=?",fixture.driver.id());
                                var event=recovered.event("readiness.changed");
                                stats.execute("SELECT pg_stat_statements_reset()");
                                var change=env.http.send(request(env,role+"/active-v2/events/"+event.get("eventId").asString(),cookie(client))
                                        .header("X-Realtime-Cursor",event.get("cursor").asString()).GET().build(),HttpResponse.BodyHandlers.ofString());
                                assertThat(change.statusCode()).isEqualTo(200);
                                System.out.printf("RT02A driver reconciliation history=%d selectCalls=%d%n",history,
                                        stats.queryForObject("SELECT sum(calls) FROM pg_stat_statements WHERE userid='taxido_app'::regrole AND query ILIKE 'select%'",Long.class));
                                var proof=env.mapper.readTree(change.body());
                                assertThat(proof.get("aggregateRevision").asLong()).isGreaterThanOrEqualTo(event.get("aggregateRevision").asLong());
                                assertThat(proof.get("value").get("active").get("profile").get("displayName").asString()).isEqualTo("Recovered");
                            }
                        }
                    } else if (history>100) {
                        assertThat(body.get("code").asString()).isEqualTo("REALTIME_SNAPSHOT_LIMIT");
                        assertThat(body.has("watermark")).isFalse();
                    } else {
                        assertThat(response.statusCode()).isEqualTo(200);
                        assertThat(body.get("value").get(role.equals(DRIVER)?"rides":"bookings").size()).isEqualTo(history);
                    }
                }
            }
        }
    }

    /** Two unrelated customers with interleaved activity: neither may ever learn the other's events or object ids. */
    @Test
    void twoCustomersNeverReceiveEachOthersEventsLiveOnReconnectOrOnResync() throws Exception {
        try (var env=environment("--taxido.realtime.delivery.heartbeat-millis=1000")) {
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var first=rider(env,"first");
            var second=rider(env,"second");
            Ride firstRide,secondRide;
            List<JsonNode> firstLive,secondLive;
            try(var firstStream=stream(env,CUSTOMER,cookie(first.client()),first.cursor());
                var secondStream=stream(env,CUSTOMER,cookie(second.client()),second.cursor())) {
                secondRide=ride(env,second.client());
                firstRide=ride(env,first.client());
                second.client().call("POST","/bookings/"+secondRide.booking()+"/cancel",null,200);
                first.client().call("POST","/bookings/"+firstRide.booking()+"/cancel",null,200);
                firstLive=read(firstStream,history(env,first).size());
                secondLive=read(secondStream,history(env,second).size());
            }
            assertOwnEventsOnly(env,first,firstRide,secondRide,firstLive);
            assertOwnEventsOnly(env,second,secondRide,firstRide,secondLive);

            // Reconnect replays the stored history, from the start and from the middle.
            awaitReleasedStreams(env);
            try(var again=stream(env,CUSTOMER,cookie(first.client()),first.cursor())) {
                assertOwnEventsOnly(env,first,firstRide,secondRide,read(again,firstLive.size()));
            }
            awaitReleasedStreams(env);
            try(var resumed=stream(env,CUSTOMER,cookie(first.client()),firstLive.getFirst().get("cursor").asString())) {
                assertThat(read(resumed,firstLive.size()-1)).extracting(event->event.get("eventId").asString())
                        .containsExactlyElementsOf(firstLive.stream().skip(1).map(event->event.get("eventId").asString()).toList());
            }

            // The other customer's cursor and event are useless, and the resync snapshot holds nothing of theirs.
            var theirs=secondLive.getLast();
            awaitReleasedStreams(env);
            status(env,CUSTOMER+"/stream",cookie(first.client()),"Last-Event-ID",theirs.get("cursor").asString(),409);
            for(String cursor:List.of(theirs.get("cursor").asString(),firstLive.getLast().get("cursor").asString())) {
                var refused=status(env,CUSTOMER+"/events/"+theirs.get("eventId").asString(),cookie(first.client()),"X-Realtime-Cursor",cursor,409);
                assertThat(refused.body()).doesNotContain(secondRide.booking().toString(),secondRide.intent().toString());
            }
            assertThat(snapshot(env,CUSTOMER,cookie(first.client())).toString())
                    .doesNotContain(secondRide.booking().toString(),secondRide.intent().toString());
        }
    }

    /** A closed stream keeps its per-session slot until the server notices it, at the latest on the next heartbeat. */
    private static void awaitReleasedStreams(FullRideTestEnvironment env) throws InterruptedException {
        var open=env.app.getBean(io.micrometer.core.instrument.MeterRegistry.class).get("taxido.realtime.connections").gauge();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
        Thread.sleep(200); // past the 100 ms reconnect delay of this environment
        while(open.value()>0 && System.nanoTime()<deadline) Thread.sleep(100);
        assertThat(open.value()).as("streams still counted as open").isZero();
    }

    private record Rider(FullRideTestEnvironment.Client client,UUID account,String cursor) { }
    private record Ride(UUID booking,UUID intent) { }

    private static Rider rider(FullRideTestEnvironment env,String name) throws Exception {
        var client=env.client();
        UUID account=client.register("rt-isolation-"+name+"-"+env.suffix+"@example.test");
        client.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName",name,"phoneNumber","+421900000000"),201);
        return new Rider(client,account,snapshot(env,CUSTOMER,cookie(client)).get("watermark").asString());
    }

    private static Ride ride(FullRideTestEnvironment env,FullRideTestEnvironment.Client client) throws Exception {
        UUID booking=UUID.fromString(client.cardBooking(quote(client,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString())
                .get("bookingId").asString());
        return new Ride(booking,env.sql.queryForObject("SELECT id FROM taxido.payment_intent WHERE booking_id=?",UUID.class,booking));
    }

    private static List<String> history(FullRideTestEnvironment env,Rider rider) {
        return env.sql.queryForList("SELECT event_id::text FROM taxido.realtime_event WHERE account_id=? AND recipient_role='CUSTOMER' ORDER BY position",
                String.class,rider.account());
    }

    private static List<JsonNode> read(Stream stream,int count) throws Exception {
        var events=new ArrayList<JsonNode>();
        while(events.size()<count) events.add(stream.event());
        return events;
    }

    private static void assertOwnEventsOnly(FullRideTestEnvironment env,Rider rider,Ride own,Ride other,List<JsonNode> events) {
        assertThat(events).extracting(event->event.get("eventType").asString()).contains("booking.changed","payment-intent.changed");
        assertThat(events).extracting(event->event.get("eventId").asString())
                .containsExactlyElementsOf(history(env,rider).subList(0,events.size()));
        assertThat(events.toString()).contains(own.booking().toString())
                .doesNotContain(other.booking().toString(),other.intent().toString());
    }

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
            var driver=driver(env,admin,"sse","ECONOMY",4);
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
                var booking=customer.cardBooking(quote(customer,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString());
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
                long committed=System.nanoTime();
                JsonNode offerEvent=driverStream.event("offer.changed");
                long received=System.nanoTime();
                String offerCursor=offerEvent.get("cursor").asString();
                String proofPath=DRIVER+"/active-v2/events/"+offerEvent.get("eventId").asString();
                var offerProof=env.mapper.readTree(status(env,proofPath,bearer(bearer),"X-Realtime-Cursor",offerCursor,200).body());
                long proved=System.nanoTime();
                assertThat(offerProof.get("value").get("present").asBoolean()).isTrue();
                var provedOffer=offerProof.get("value").get("active").get("offers").get(0);
                assertThat(provedOffer.get("offerId").asString()).isEqualTo(offer.offerId().toString());
                assertThat(provedOffer.get("expiresAt").asString()).isEqualTo(offer.expiresAt().toString());
                String receipt=DRIVER+"/offers/"+offer.offerId()+"/receipts/"+offerEvent.get("eventId").asString();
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
                var offered=driver.client().call("GET",DRIVER+"/active-v2/snapshot",null,200).get("value").get("offers").get(0);
                assertThat(offered.get("offerId").asString()).isEqualTo(offer.offerId().toString());
                assertThat(offered.get("status").asString()).isEqualTo("OFFERED");
                long acceptedRequest=System.nanoTime();
                assertThat(driver.client().call("POST",offerRest+"/accept",null,200).get("bookingId").asString()).isEqualTo(bookingId);
                long acceptedResponse=System.nanoTime();
                System.out.printf("RT03 loopback ms commit-return-to-event=%d event-to-proof=%d proof-to-accept-request=%d accept-response=%d%n",
                        TimeUnit.NANOSECONDS.toMillis(received-committed),TimeUnit.NANOSECONDS.toMillis(proved-received),
                        TimeUnit.NANOSECONDS.toMillis(acceptedRequest-proved),TimeUnit.NANOSECONDS.toMillis(acceptedResponse-acceptedRequest));
                var rideEvent=driverStream.event("ride.changed");
                assertThat(rideEvent.get("aggregateId").asString()).isEqualTo(bookingId);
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
                RideDriveFixture.toPickup(env.sql,UUID.fromString(bookingId));
                driver.client().call("POST","/drivers/me/bookings/"+bookingId+"/arrive",ArrivalFixture.MANUAL,200);
                assertThat(secondStream.event("booking.changed").get("aggregateId").asString()).isEqualTo(bookingId);
                driver.client().call("POST","/drivers/me/bookings/"+bookingId+"/start",null,200);
                var driving=driver.client().call("GET",DRIVER+"/active-v2/snapshot",null,200).get("value");
                assertThat(driving.get("offers").get(0).get("status").asString()).isEqualTo("ACCEPTED");
                assertThat(driving.get("readiness").get("activeBooking").get("status").asString()).isEqualTo("IN_PROGRESS");
                assertThat(driving.get("activePayment").isObject()).isTrue();
                driver.client().call("POST","/drivers/me/bookings/"+bookingId+"/complete",null,200);
                var ended=driver.client().call("GET",DRIVER+"/active-v2/snapshot",null,200).get("value");
                assertThat(ended.get("offers").isEmpty()).isTrue();
                assertThat(ended.get("readiness").get("activeBooking").isNull()).isTrue();
                assertThat(ended.get("paymentRecovery").get(0).get("ride").get("bookingId").asString()).isEqualTo(bookingId);
                assertThat(driver.client().call("GET","/drivers/me/bookings/history/"+bookingId,null,200)
                        .get("ride").get("bookingId").asString()).isEqualTo(bookingId);
                admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Synthetic attribution check"),200);
                var absent=env.http.send(request(env,DRIVER+"/active-v2/events/"+rideEvent.get("eventId").asString(),bearer(bearer))
                        .header("X-Realtime-Cursor",rideEvent.get("cursor").asString()).GET().build(),HttpResponse.BodyHandlers.ofString());
                assertThat(absent.statusCode()).isEqualTo(200);
                var proof=env.mapper.readTree(absent.body());
                assertThat(proof.get("value").get("present").asBoolean()).isFalse();
                assertThat(proof.get("value").get("active").get("paymentRecovery").isEmpty()).isTrue();
                assertThat(proof.get("aggregateRevision").asLong()).isGreaterThanOrEqualTo(rideEvent.get("aggregateRevision").asLong());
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
    void overflowOfRealActiveWorkRequiresRestWithoutIssuingAWatermark() throws Exception {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try(var env=new FullRideTestEnvironment("i19","--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--taxido.realtime.delivery.snapshot-limit=1",
                "--spring.datasource.hikari.maximum-pool-size=10")) {
            var customer=env.client();
            customer.register("rt02a-limit-"+env.suffix+"@example.test");
            customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Limit","phoneNumber","+421900000000"),201);
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var url=CUSTOMER+"/active-v2/snapshot";
            var first=customer.cardBooking(quote(customer,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString());
            var exact=customer.call("GET",url,null,200);
            assertThat(exact.get("value").get("bookings").get(0).get("booking").get("bookingId")).isEqualTo(first.get("bookingId"));
            assertThat(exact.get("watermark").asString()).isNotBlank();
            customer.cardBooking(quote(customer,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString());
            var overflow=customer.call("GET",url,null,503);
            assertThat(overflow.get("code").asString()).isEqualTo("REALTIME_SNAPSHOT_LIMIT");
            assertThat(overflow.has("watermark")).isFalse();
            assertThat(customer.call("GET","/bookings?scope=ACTIVE",null,200).get("items").size()).isEqualTo(2);
        }
    }

    @Test
    void activeSnapshotSlotAndWatermarkCoverTheSameReadDuringCommit() throws Exception {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try(var env=new FullRideTestEnvironment("i19","--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--taxido.realtime.delivery.snapshot-concurrency=1",
                "--spring.datasource.hikari.maximum-pool-size=10")) {
            var admin=env.client();
            admin.login(env.adminEmail);
            var driver=driver(env,admin,"slot","ECONOMY",4);
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var url=DRIVER+"/active-v2/snapshot";
            var credentials=cookie(driver.client());
            var request=request(env,url,credentials).GET().build();
            try(var lock=env.sql.getDataSource().getConnection();var statement=lock.createStatement()) {
                lock.setAutoCommit(false);
                statement.execute("LOCK TABLE taxido.driver_profile IN ACCESS EXCLUSIVE MODE");
                var first=env.http.sendAsync(request,HttpResponse.BodyHandlers.ofString());
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while (!env.sql.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_locks WHERE relation='taxido.driver_profile'::regclass AND NOT granted)",Boolean.class)) {
                    if (System.nanoTime()>=deadline) throw new AssertionError("Reader did not reach the locked projection");
                    Thread.sleep(10);
                }
                var busy=env.http.send(request,HttpResponse.BodyHandlers.ofString());
                assertThat(busy.statusCode()).isEqualTo(429);
                assertThat(env.mapper.readTree(busy.body()).get("code").asString()).isEqualTo("REALTIME_SNAPSHOT_BUSY");
                try(var change=lock.prepareStatement("UPDATE taxido.driver_profile SET display_name='Concurrent',updated_at=clock_timestamp() WHERE id=?")) {
                    change.setObject(1,UUID.fromString(driver.id()));
                    change.executeUpdate();
                }
                lock.commit();
                var response=first.get(5,TimeUnit.SECONDS);
                assertThat(response.statusCode()).isEqualTo(200);
                var snapshot=env.mapper.readTree(response.body());
                assertThat(snapshot.get("value").get("profile").toString()).doesNotContain("Concurrent");
                try(var stream=stream(env,DRIVER,credentials,snapshot.get("watermark").asString())) {
                    assertThat(stream.event("readiness.changed").get("aggregateId").asString()).isEqualTo(driver.id());
                }
            }
        }
    }

    @Test
    void commitsBeforeSubscriptionAndAcrossRuntimeRestartReplayFromTheSnapshot() throws Exception {
        try (var env=environment()) {
            var admin=env.client();
            admin.login(env.adminEmail);
            var driver=driver(env,admin,"rec","ECONOMY",4);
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
            var driver=driver(env,admin,"wait","ECONOMY",4);
            var customer=env.client();
            customer.register("rt02-pay-"+env.suffix+"@example.test");
            customer.call("POST","/customers/me",Map.of(
                    "firstName","Synthetic","lastName","Realtime","phoneNumber","+421900000000"),201);
            String quoteId=quote(customer,"ECONOMY").get("quoteId").asString();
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

    @Test
    void protectedTrackingFencesStopRetryRollbackAndRegrantAcrossBackendNodes() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var ride=protectedRide(env);
            var app=env.app;
            String primary=env.origin;
            try (var replica=new SpringApplicationBuilder(TaxidoApplication.class).sources(GoPayTestConfiguration.class)
                    .profiles("local","test").run(env.runtimeArguments)) {
                String secondary="http://127.0.0.1:"+((WebServerApplicationContext)replica).getWebServer().getPort();
                String tracking=CUSTOMER+"/stream?trackingBooking="+ride.booking();
                String read="/bookings/"+ride.booking()+"/driver-location";
                String cursor=snapshot(env,CUSTOMER,ride.customer()).get("watermark").asString();
                status(env,tracking,ride.customer(),"Last-Event-ID",cursor,409);
                String pending=prepare(env,ride);
                grantCommand(env,ride,"/revoke",Map.of("ticket",pending),204);
                assertThat(grantCommand(env,ride,"/confirm",Map.of("ticket",pending),409).get("code").asString())
                        .isEqualTo("RIDE_TRACKING_INACTIVE");
                String ticket=prepare(env,ride);
                var lease=grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
                assertThat(grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200).get("expiresAt"))
                        .isEqualTo(lease.get("expiresAt"));
                long generation=generation(env,ride);

                env.origin=secondary;
                try (var stream=streamAt(env,tracking,ride.customer(),cursor)) {
                    var empty=status(env,read,ride.customer(),"Accept","application/json",204);
                    assertThat(empty.headers().firstValue("X-Tracking-Authorization")).contains("lease-v1");
                    env.origin=primary;
                    Map<String,Object> sample=Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                            "observedAt",Instant.now(),"trackingGrant",ticket);
                    locationPut(env,ride,sample,200);
                    locationPut(env,ride,sample,200);
                    assertThat(stream.location().get("expiresAt").asString()).isEqualTo(lease.get("expiresAt").asString());
                    var tx=new org.springframework.transaction.support.TransactionTemplate(
                            new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
                    tx.executeWithoutResult(status->{
                        env.sql.update("UPDATE taxido.identity_session SET revoked_at=clock_timestamp() WHERE id=(SELECT session_id FROM taxido.tracking_authority WHERE booking_id=?)",ride.booking());
                        assertThat(generation(env,ride)).isGreaterThan(generation);
                        status.setRollbackOnly();
                    });
                    assertThat(generation(env,ride)).isEqualTo(generation);
                    assertThat(env.sql.update("DELETE FROM taxido.tracking_current_location WHERE booking_id=?",ride.booking())).isOne();
                    status(env,read,ride.customer(),"Accept","application/json",204);
                    locationPut(env,ride,sample,200);
                    long revokeAt=System.nanoTime();
                    grantCommand(env,ride,"/revoke",Map.of("ticket",ticket),204);
                    long revoked=System.nanoTime();
                    grantCommand(env,ride,"/revoke",Map.of("ticket",ticket),204);
                    String second=prepare(env,ride);
                    grantCommand(env,ride,"/confirm",Map.of("ticket",second),200);
                    grantCommand(env,ride,"/revoke",Map.of("ticket",ticket),204);
                    locationPut(env,ride,sample,409);
                    grantCommand(env,ride,"/renew",Map.of("ticket",ticket,"expiresAt",lease.get("expiresAt").asString()),409);
                    status(env,read,ride.customer(),"Accept","application/json",204);
                    assertThat(generation(env,ride)).isGreaterThan(generation);
                    assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.ride_current_location WHERE booking_id=?",Integer.class,ride.booking())).isZero();
                    stream.resync();
                    stream.untilClosed();
                    var meters=replica.getBean(io.micrometer.core.instrument.MeterRegistry.class);
                    System.out.printf(java.util.Locale.ROOT,
                            "RT02B loopback revokeHttpMs=%d afterRevokeResponseUntilEofMs=%d detectionToCloseMs=%.3f trackingBatchCount=%d%n",
                            TimeUnit.NANOSECONDS.toMillis(revoked-revokeAt),TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-revoked),
                            meters.get("taxido.realtime.tracking.close").tag("reason","RESYNC").timer().max(TimeUnit.MILLISECONDS),
                            meters.get("taxido.realtime.tracking.batch").summary().count());
                    assertThat(env.app).isSameAs(app);
                }
            } finally {env.origin=primary;}
        }
    }

    @Test
    void pendingAndActiveLeasesExpireWithoutCleanupAndDuplicateRenewalCannotExtendThem() throws Exception {
        try (var env=trackingEnvironment("PT8S","PT2S")) {
            var ride=protectedRide(env);
            var attempt=Map.of("attemptId",UUID.randomUUID());
            var pending=grantCommand(env,ride,"",attempt,200).get("ticket").asString();
            assertThat(grantCommand(env,ride,"",attempt,200).get("ticket").asString()).isEqualTo(pending);
            Thread.sleep(2100);
            assertThat(grantCommand(env,ride,"/confirm",Map.of("ticket",pending),409).get("code").asString())
                    .isEqualTo("RIDE_TRACKING_GRANT_EXPIRED");
            assertThat(grantCommand(env,ride,"/confirm",Map.of("ticket",UUID.randomUUID()),409).get("code").asString())
                    .isEqualTo("RIDE_TRACKING_INACTIVE");
            var ticket=grantCommand(env,ride,"",attempt,200).get("ticket").asString();
            assertThat(ticket).isNotEqualTo(pending);
            assertThat(grantCommand(env,ride,"/confirm",Map.of("ticket",pending),409).get("code").asString())
                    .isEqualTo("RIDE_TRACKING_INACTIVE");
            var initial=grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            var renewal=Map.of("ticket",ticket,"expiresAt",initial.get("expiresAt").asString());
            Thread.sleep(2100);
            var renewed=grantCommand(env,ride,"/renew",renewal,200);
            Instant expires=Instant.parse(renewed.get("expiresAt").asString());
            assertThat(expires).isEqualTo(Instant.parse(initial.get("expiresAt").asString()).plusSeconds(2));
            assertThat(grantCommand(env,ride,"/renew",renewal,200).get("expiresAt")).isEqualTo(renewed.get("expiresAt"));
            String cursor=snapshot(env,CUSTOMER,ride.customer()).get("watermark").asString();
            String path=CUSTOMER+"/stream?trackingBooking="+ride.booking();
            try (var stream=streamAt(env,path,ride.customer(),cursor)) {
                Thread.sleep(Math.max(0,Duration.between(Instant.now(),expires).toMillis()+100));
                stream.resync();
                stream.untilClosed();
                assertThat(grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),409).get("code").asString())
                        .isEqualTo("RIDE_TRACKING_GRANT_EXPIRED");
                assertThat(grantCommand(env,ride,"/renew",Map.of("ticket",ticket,"expiresAt",expires.toString()),409).get("code").asString())
                        .isEqualTo("RIDE_TRACKING_GRANT_EXPIRED");
                assertThat(locationPut(env,ride,Map.of("latitude",48.15,"longitude",17.1,"accuracyMeters",5,
                        "observedAt",Instant.now(),"trackingGrant",ticket),409).get("code").asString())
                        .isEqualTo("RIDE_TRACKING_GRANT_EXPIRED");
                status(env,path,ride.customer(),"Last-Event-ID",cursor,409);
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void protectedPutWaitingForWriteLockRollsBackAtGrantExpiry(boolean update) throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S");
             var connection=env.sql.getDataSource().getConnection()) {
            var ride=protectedRide(env);
            var ticket=prepare(env,ride);
            grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            if (update) {
                // Seed a point outside the minimum upload interval so the next PUT reaches the UPDATE branch.
                assertThat(env.sql.update("""
                        INSERT INTO taxido.tracking_current_location(booking_id,reservation_id,driver_id,
                            source_session_id,generation,latitude,longitude,accuracy_meters,observed_at,received_at)
                        SELECT booking_id,reservation_id,driver_id,session_id,generation,48.15,17.1,5,
                            clock_timestamp()-interval '11 seconds',clock_timestamp()-interval '11 seconds'
                        FROM taxido.tracking_authority WHERE booking_id=?
                        """,ride.booking())).isOne();
            }
            String point="SELECT * FROM taxido.tracking_current_location WHERE booking_id=?";
            var original=env.sql.queryForList(point,ride.booking());
            connection.setAutoCommit(false);
            try (var statement=connection.createStatement()) {
                int pid;
                try (var rows=statement.executeQuery("SELECT pg_backend_pid()")) {rows.next();pid=rows.getInt(1);}
                if (update) {
                    try (var lock=connection.prepareStatement(
                            "SELECT booking_id FROM taxido.tracking_current_location WHERE booking_id=? FOR NO KEY UPDATE")) {
                        lock.setObject(1,ride.booking());
                        try (var rows=lock.executeQuery()) {assertThat(rows.next()).isTrue();}
                    }
                } else {
                    // This permits the service's initial SELECT and blocks the INSERT's RowExclusiveLock.
                    statement.execute("LOCK TABLE taxido.tracking_current_location IN SHARE MODE");
                }
                var expires=env.sql.queryForObject("""
                        UPDATE taxido.tracking_authority SET expires_at=clock_timestamp()+interval '3 seconds'
                        WHERE booking_id=? RETURNING expires_at
                        """,java.sql.Timestamp.class,ride.booking());
                var body=Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                        "observedAt",Instant.now(),"trackingGrant",ticket);
                var put=env.http.sendAsync(request(env,"/drivers/me/bookings/"+ride.booking()+"/location",ride.driver())
                        .header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers
                                .ofString(env.mapper.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2)).until(()->env.sql.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                            WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid)))
                        """,Boolean.class,pid));
                assertThat(env.sql.queryForObject("SELECT clock_timestamp()<?",Boolean.class,expires)).isTrue();
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).until(()->env.sql.queryForObject(
                        "SELECT clock_timestamp()>=?",Boolean.class,expires));
                connection.commit();
                var response=put.get(8,TimeUnit.SECONDS);
                var result=env.mapper.readTree(response.body());
                var stored=env.sql.queryForList(point,ride.booking());
                org.assertj.core.api.SoftAssertions.assertSoftly(check->{
                    check.assertThat(response.statusCode()).isEqualTo(409);
                    check.assertThat(result.path("code").asString()).isEqualTo("RIDE_TRACKING_GRANT_EXPIRED");
                    check.assertThat(result.has("receivedAt")).isFalse();
                    check.assertThat(stored).isEqualTo(original);
                });
            } finally {connection.rollback();}
        }
    }

    @Test
    void sourceLossAndRestorationNeverRepublishOrReopenThePreviousGeneration() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var ride=protectedRide(env);
            String read="/bookings/"+ride.booking()+"/driver-location";
            for (String source:List.of("role","approval","session","abort")) {
                String ticket=prepare(env,ride);
                grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
                long generation=generation(env,ride);
                locationPut(env,ride,Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                        "observedAt",Instant.now(),"trackingGrant",ticket),200);
                var binding=env.sql.queryForMap("SELECT account_id,driver_id,session_id FROM taxido.tracking_authority WHERE booking_id=?",ride.booking());
                switch (source) {
                    case "role" -> {
                        env.sql.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",binding.get("account_id"));
                        env.sql.update("INSERT INTO taxido.identity_account_role(account_id,role) VALUES (?,'DRIVER')",binding.get("account_id"));
                    }
                    case "approval" -> {
                        var admin=env.client();
                        admin.login(env.adminEmail);
                        admin.call("POST","/admin/drivers/"+binding.get("driver_id")+"/suspend",Map.of("reason","Synthetic tracking lifecycle"),200);
                        admin.call("POST","/admin/drivers/"+binding.get("driver_id")+"/approve",null,200);
                        grantCommand(env,ride,"",Map.of("attemptId",UUID.randomUUID()),409);
                        // Restore the synthetic source so the old ticket is tested against a live ONLINE source.
                        env.sql.update("UPDATE taxido.driver_profile SET online=true WHERE id=?",binding.get("driver_id"));
                    }
                    case "session" -> {
                        var expiry=env.sql.queryForObject("SELECT expires_at FROM taxido.identity_session WHERE id=?",java.sql.Timestamp.class,binding.get("session_id"));
                        env.sql.update("UPDATE taxido.identity_session SET expires_at=clock_timestamp()-interval '1 millisecond' WHERE id=?",binding.get("session_id"));
                        env.sql.update("UPDATE taxido.identity_session SET expires_at=? WHERE id=?",expiry,binding.get("session_id"));
                    }
                    case "abort" -> HistoricalRideFixture.abort(env.sql,ride.booking(),env.adminId);
                    default -> throw new AssertionError(source);
                }
                assertThat(generation(env,ride)).as(source).isGreaterThan(generation);
                assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.tracking_current_location WHERE booking_id=?",Integer.class,ride.booking())).isZero();
                status(env,read,ride.customer(),"Accept","application/json",source.equals("abort")?409:204);
                grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),409);
            }

            var finishing=protectedRide(env,"finish");
            String ticket=prepare(env,finishing);
            grantCommand(env,finishing,"/confirm",Map.of("ticket",ticket),200);
            locationPut(env,finishing,Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                    "observedAt",Instant.now(),"trackingGrant",ticket),200);
            long previous=generation(env,finishing);
            RideDriveFixture.toPickup(env.sql,finishing.booking());
            for (String operation:List.of("arrive","start","complete")) {
                var command=request(env,"/drivers/me/bookings/"+finishing.booking()+"/"+operation,finishing.driver());
                var body="arrive".equals(operation)
                        ? HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(ArrivalFixture.MANUAL))
                        : HttpRequest.BodyPublishers.noBody();
                if("arrive".equals(operation)) command.header("Content-Type","application/json");
                var response=env.http.send(command.POST(body).build(),HttpResponse.BodyHandlers.discarding());
                assertThat(response.statusCode()).as(operation).isEqualTo(200);
                if (!operation.equals("complete")) assertThat(generation(env,finishing)).isEqualTo(previous);
            }
            assertThat(generation(env,finishing)).isGreaterThan(previous);
            status(env,"/bookings/"+finishing.booking()+"/driver-location",finishing.customer(),"Accept","application/json",409);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.tracking_current_location WHERE booking_id=?",
                    Integer.class,finishing.booking())).isZero();
        }
    }

    @Test
    void disabledBackendAndLegacySqlCannotPublishProtectedLocationDuringRollback() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var ride=protectedRide(env);
            var ticket=prepare(env,ride);
            grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            var sample=Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,"observedAt",Instant.now());
            locationPut(env,ride,sample,409);
            locationPut(env,ride,Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                    "observedAt",Instant.now(),"trackingGrant",ticket),200);
            String primary=env.origin;
            String[] disabled=java.util.Arrays.stream(env.runtimeArguments)
                    .map(arg->arg.equals("--taxido.tracking.grant.enabled=true")?"--taxido.tracking.grant.enabled=false":arg)
                    .toArray(String[]::new);
            try (var replica=new SpringApplicationBuilder(TaxidoApplication.class).sources(GoPayTestConfiguration.class)
                    .profiles("local","test").run(disabled)) {
                env.origin="http://127.0.0.1:"+((WebServerApplicationContext)replica).getWebServer().getPort();
                var result=status(env,"/bookings/"+ride.booking()+"/driver-location",ride.customer(),"Accept","application/json",204);
                assertThat(result.headers().firstValue("X-Tracking-Authorization")).isEmpty();
                locationPut(env,ride,sample,409);
                var oldRuntime=new org.springframework.jdbc.core.JdbcTemplate(replica.getBean(javax.sql.DataSource.class));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->oldRuntime.update("""
                        INSERT INTO taxido.ride_current_location(booking_id,reservation_id,driver_id,source_session_id,
                            latitude,longitude,accuracy_meters,observed_at,received_at)
                        SELECT booking_id,reservation_id,driver_id,source_session_id,latitude,longitude,accuracy_meters,
                            observed_at,received_at FROM taxido.tracking_current_location WHERE booking_id=?
                        """,ride.booking())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
                grantCommand(env,ride,"/revoke",Map.of("ticket",ticket),204);
            } finally {env.origin=primary;}
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.tracking_current_location WHERE booking_id=?",Integer.class,ride.booking())).isZero();
            status(env,"/bookings/"+ride.booking()+"/driver-location",ride.customer(),"Accept","application/json",204);
        }
    }

    @Test
    @EnabledIfSystemProperty(named="taxido.rt02b.legacy.jar",matches=".+")
    void historicalBackendCannotReadOrOverwriteProtectedLocation() throws Exception {
        java.nio.file.Path artifact=java.nio.file.Path.of(System.getProperty("taxido.rt02b.legacy.jar")).toAbsolutePath();
        try (var jar=new java.util.jar.JarFile(artifact.toFile())) {
            assertThat(jar.getEntry("BOOT-INF/classes/db/migration/V56__active_realtime_reads.sql")).isNotNull();
            assertThat(jar.getEntry("BOOT-INF/classes/db/migration/V57__tracking_authorization.sql")).isNull();
        }
        try (var env=trackingEnvironment("PT120S","PT15S")) {
            var ride=protectedRide(env);
            String ticket=prepare(env,ride);

            String primary=env.origin;
            String read="/bookings/"+ride.booking()+"/driver-location";


            int port;
            try (var socket=new java.net.ServerSocket(0,0,java.net.InetAddress.getByName("127.0.0.1"))) {
                port=socket.getLocalPort();
            }
            String legacy="http://127.0.0.1:"+port;
            var arguments=new ArrayList<>(List.of(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-jar",artifact.toString(),"--spring.profiles.active=local,test"));
            java.util.Arrays.stream(env.runtimeArguments).filter(arg->!arg.startsWith("--server.port=")
                    && !arg.startsWith("--taxido.tracking.grant.")).forEach(arguments::add);
            arguments.add("--server.port="+port);
            var process=new ProcessBuilder(arguments).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try {
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(()->{
                    assertThat(process.isAlive()).as("historical runtime started").isTrue();
                    try {
                        return env.http.send(HttpRequest.newBuilder(URI.create(legacy+"/actuator/health")).GET().build(),
                                HttpResponse.BodyHandlers.discarding()).statusCode()==200;
                    } catch (java.io.IOException starting) {return false;}
                });
                env.origin=legacy;
                locationPut(env,ride,Map.of("latitude",48.1,"longitude",17.1,"accuracyMeters",5,
                        "observedAt",Instant.now()),200);
                status(env,read,ride.customer(),"Accept","application/json",200);

                env.origin=primary;
                status(env,read,ride.customer(),"Accept","application/json",204);
                grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
                locationPut(env,ride,Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                        "observedAt",Instant.now(),"trackingGrant",ticket),200);
                status(env,read,ride.customer(),"Accept","application/json",200);

                env.origin=legacy;
                var denied=status(env,read,ride.customer(),"Accept","application/json",204);
                assertThat(denied.headers().firstValue("X-Tracking-Authorization")).isEmpty();
                var legacyUpload=env.http.send(request(env,"/drivers/me/bookings/"+ride.booking()+"/location",ride.driver())
                        .header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(
                                Map.of("latitude",48.3,"longitude",17.3,"accuracyMeters",5,"observedAt",Instant.now()))))
                        .build(),HttpResponse.BodyHandlers.discarding());
                assertThat(legacyUpload.statusCode()).isIn(409,503);

                env.origin=primary;
                status(env,read,ride.customer(),"Accept","application/json",200);
                grantCommand(env,ride,"/revoke",Map.of("ticket",ticket),204);
                String pending=prepare(env,ride);
                long tombstone=generation(env,ride);
                var tx=new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
                tx.executeWithoutResult(status->{
                    assertThat(env.sql.update("""
                            UPDATE taxido.tracking_authority
                            SET generation=generation+(started_at IS NOT NULL)::int,
                                ticket=NULL,attempt_id=NULL,reservation_id=NULL,driver_id=NULL,account_id=NULL,session_id=NULL,
                                expires_at=NULL,started_at=NULL WHERE booking_id=? AND ticket IS NOT NULL
                            """,ride.booking())).isOne();
                    env.sql.update("DELETE FROM taxido.tracking_current_location WHERE booking_id=?",ride.booking());
                });
                assertThat(generation(env,ride)).isEqualTo(tombstone);
                grantCommand(env,ride,"/confirm",Map.of("ticket",pending),409);

                env.origin=legacy;
                status(env,read,ride.customer(),"Accept","application/json",204);
            } finally {
                env.origin=primary;
                process.destroy();
                if (!process.waitFor(5,TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(5,TimeUnit.SECONDS);
                }
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named="taxido.rt02b.load",matches="true")
    void measuresIdleTrackingOverheadAgainstAccountOnly() throws Exception {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try (var env=new FullRideTestEnvironment("i19",GoPayTestConfiguration.class,null,
                db->db.withCommand("postgres","-c","shared_preload_libraries=pg_stat_statements"),
                "--taxido.realtime.delivery.enabled=true","--taxido.realtime.cursor-key="+key,
                "--taxido.realtime.delivery.reconnect-millis=100","--taxido.realtime.delivery.heartbeat-millis=1000",
                "--spring.datasource.hikari.maximum-pool-size=10",
                "--taxido.tracking.grant.enabled=true","--taxido.tracking.grant.lease=PT120S")) {
            int limit=env.app.getBean(eu.taxido.backend.realtime.application.RealtimeSettings.class).connections();
            int requested=Integer.getInteger("taxido.rt02b.load.connections",20);
            assertThat(requested).isBetween(2,limit);
            var stats=new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                    env.postgres.getJdbcUrl(),env.postgres.getUsername(),env.postgres.getPassword()));
            stats.execute("CREATE EXTENSION pg_stat_statements");
            var rides=new ArrayList<ProtectedRide>();
            for (int i=0;i<requested;i++) {
                env.sql.update("DELETE FROM taxido.identity_rate_limit");
                rides.add(protectedRide(env,"load"+i));
            }
            for (var ride:rides) {
                String ticket=prepare(env,ride);
                grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            }
            for (int count:List.of(1,requested)) {
                measureIdle(env,stats,rides.subList(0,count),false);
                measureIdle(env,stats,rides.subList(0,count),true);
            }
        }
    }

    private static void measureIdle(FullRideTestEnvironment env,org.springframework.jdbc.core.JdbcTemplate stats,
                                    List<ProtectedRide> rides,boolean tracking) throws Exception {
        var metrics=env.app.getBean(io.micrometer.core.instrument.MeterRegistry.class);
        var acquire=metrics.get("hikaricp.connections.acquire").timer();
        var queue=metrics.get("taxido.realtime.executor.queue").gauge();
        var pool=env.app.getBean(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
        var process=(com.sun.management.OperatingSystemMXBean)java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        var memory=java.lang.management.ManagementFactory.getMemoryMXBean();
        try (var streams=new LoadStreams()) {
            for (var ride:rides) {
                String cursor=snapshot(env,CUSTOMER,ride.customer()).get("watermark").asString();
                String path=CUSTOMER+"/stream"+(tracking?"?trackingBooking="+ride.booking():"");
                streams.open.add(streamAt(env,path,ride.customer(),cursor));
            }
            assertThat(metrics.get("taxido.realtime.connections").gauge().value()).isEqualTo(rides.size());
            stats.execute("SELECT pg_stat_statements_reset()");
            var acquireStart=acquire.totalTime(TimeUnit.MILLISECONDS);
            var acquires=acquire.count();
            var lag=metrics.find("taxido.realtime.outbox.lag").summary();
            double lagBefore=lag==null?0:lag.max();
            long cpu=process.getProcessCpuTime();
            long heap=memory.getHeapMemoryUsage().getUsed();
            long began=System.nanoTime();
            double queuePeak=0;
            int pendingPeak=0;
            while (System.nanoTime()-began<TimeUnit.SECONDS.toNanos(6)) {
                queuePeak=Math.max(queuePeak,queue.value());
                pendingPeak=Math.max(pendingPeak,pool.getThreadsAwaitingConnection());
                Thread.sleep(50);
            }
            long elapsed=System.nanoTime()-began;
            double processTimeMs=(process.getProcessCpuTime()-cpu)/1_000_000.0;
            long heapDelta=memory.getHeapMemoryUsage().getUsed()-heap;
            var reads=stats.queryForMap("""
                    SELECT coalesce(sum(calls),0)::bigint AS reads,
                        coalesce(sum(calls) FILTER (WHERE query ILIKE '%tracking_authority g%'),0)::bigint AS batches,
                        coalesce(sum(rows) FILTER (WHERE query ILIKE '%tracking_authority g%'),0)::bigint AS bindings,
                        coalesce(sum(calls) FILTER (WHERE query ILIKE '%tracking_current_location%'
                            AND query NOT ILIKE '%tracking_authority g%'),0)::bigint AS full_reads
                    FROM pg_stat_statements WHERE userid='taxido_app'::regrole AND query ILIKE 'select%'
                    """);
            long batches=(long)reads.get("batches");
            long bindings=(long)reads.get("bindings");
            assertThat(reads.get("full_reads")).isEqualTo(0L);
            if (tracking) {
                assertThat(batches).isPositive();
                assertThat(bindings).isPositive();
            } else assertThat(batches).isZero();
            System.out.printf(java.util.Locale.ROOT,
                    "RT02B_IDLE connections=%d tracking=%s selectsPerSecond=%.1f batches=%d bindings=%d "
                            +"acquireMeanMs=%.3f pendingPeak=%d queuePeak=%.0f durableLagBefore/After=%.0f/%.0f "
                            +"processCpuMs=%.1f usedHeapDeltaMiB=%.2f%n",
                    rides.size(),tracking,(long)reads.get("reads")/(elapsed/1e9),batches,bindings,
                    (acquire.totalTime(TimeUnit.MILLISECONDS)-acquireStart)/Math.max(1,acquire.count()-acquires),
                    pendingPeak,queuePeak,lagBefore,metrics.get("taxido.realtime.outbox.lag").summary().max(),
                    processTimeMs,heapDelta/1048576.0);
        }
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4))
                .until(()->metrics.get("taxido.realtime.connections").gauge().value()==0);
    }

    @Test
    void consecutiveAssignmentsIsolateTrackingAndPresenceRequiresReleasedCapacity() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var admin=env.client();
            admin.login(env.adminEmail);
            var driver=driver(env,admin,"seq","ECONOMY",4);
            var tokens=AndroidAuthenticationHttpIntegrationTest.login(env,"i19-driver-seq-"+env.suffix+"@example.test");
            var bearer=bearer(tokens.get("accessToken").asString());
            var customerA=env.client();
            customerA.register("first-"+env.suffix+"@example.test");
            customerA.call("POST","/customers/me",Map.of("firstName","First","lastName","Rider","phoneNumber","+421900000000"),201);
            var customerB=env.client();
            customerB.register("second-"+env.suffix+"@example.test");
            customerB.call("POST","/customers/me",Map.of("firstName","Second","lastName","Rider","phoneNumber","+421900000001"),201);
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");

            var bookingA=UUID.fromString(customerA.cardBooking(quote(customerA,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString()).get("bookingId").asString());
            var rideA=new ProtectedRide(bookingA,bearer,cookie(customerA));
            grantCommand(env,rideA,"",Map.of("attemptId",UUID.randomUUID()),404);
            var offerA=AutomaticOfferFixture.offer(env.app,bookingA,UUID.fromString(driver.id()));
            driver.client().call("POST","/drivers/me/offers/"+offerA.offerId()+"/accept",null,200);
            var ticketA=prepare(env,rideA);
            var driverId=UUID.fromString(driver.id());
            env.sql.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",driverId);
            grantCommand(env,rideA,"",Map.of("attemptId",UUID.randomUUID()),409);
            grantCommand(env,rideA,"/confirm",Map.of("ticket",ticketA),409);
            assertThat(env.sql.queryForObject("SELECT started_at IS NULL FROM taxido.tracking_authority WHERE booking_id=?",
                    Boolean.class,bookingA)).isTrue();
            driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),409);
            env.sql.update("UPDATE taxido.driver_profile SET online=true WHERE id=?",driverId);
            grantCommand(env,rideA,"/confirm",Map.of("ticket",ticketA),200);

            driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),409);
            locationPut(env,rideA,Map.of("latitude",48.1,"longitude",17.1,"accuracyMeters",5,
                    "observedAt",Instant.now(),"trackingGrant",ticketA),200);
            String readA="/bookings/"+bookingA+"/driver-location";
            status(env,readA,rideA.customer(),"Accept","application/json",200);
            RideDriveFixture.toPickup(env.sql,bookingA);
            for (String action : List.of("arrive","start","complete")) {
                driver.client().call("POST","/drivers/me/bookings/"+bookingA+"/"+action,ArrivalFixture.body(action,null),200);
            }
            assertThat(env.sql.queryForObject("SELECT ticket IS NULL FROM taxido.tracking_authority WHERE booking_id=?",
                    Boolean.class,bookingA)).isTrue();
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.tracking_current_location WHERE booking_id=?",
                    Integer.class,bookingA)).isZero();

            driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
            driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
            var bookingB=UUID.fromString(customerB.cardBooking(quote(customerB,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString()).get("bookingId").asString());
            var offerB=AutomaticOfferFixture.offer(env.app,bookingB,UUID.fromString(driver.id()));
            driver.client().call("POST","/drivers/me/offers/"+offerB.offerId()+"/accept",null,200);
            var rideB=new ProtectedRide(bookingB,bearer,cookie(customerB));
            var ticketB=prepare(env,rideB);
            assertThat(ticketB).isNotEqualTo(ticketA);
            grantCommand(env,rideB,"/confirm",Map.of("ticket",ticketB),200);
            String readB="/bookings/"+bookingB+"/driver-location";
            status(env,readB,rideB.customer(),"Accept","application/json",204);
            locationPut(env,rideB,Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                    "observedAt",Instant.now(),"trackingGrant",ticketA),409);
            locationPut(env,rideB,Map.of("latitude",48.3,"longitude",17.3,"accuracyMeters",5,
                    "observedAt",Instant.now(),"trackingGrant",ticketB),200);
            status(env,readB,rideB.customer(),"Accept","application/json",200);
            status(env,readA,rideA.customer(),"Accept","application/json",409);
            status(env,readB,rideA.customer(),"Accept","application/json",404);
            String cursorA=snapshot(env,CUSTOMER,rideA.customer()).get("watermark").asString();
            status(env,CUSTOMER+"/stream?trackingBooking="+bookingB,rideA.customer(),"Last-Event-ID",cursorA,404);
        }
    }

    private record ProtectedRide(UUID booking,String driver,String customer) { }


    @Test
    void independentOffStateChangeRetainsTheExistingDbRolePermission() throws Exception {
        try (var env=new FullRideTestEnvironment("i19");
             var connection=java.sql.DriverManager.getConnection(env.postgres.getJdbcUrl(),
                     env.postgres.getUsername(),env.postgres.getPassword())) {
            assertThat(env.app.getEnvironment().getProperty("taxido.tracking.grant.enabled",Boolean.class)).isFalse();
            assertThat(env.app.getEnvironment().getProperty("taxido.realtime.delivery.enabled",Boolean.class)).isFalse();
            connection.setAutoCommit(false);
            try (var statement=connection.createStatement()) {
                statement.execute("SET LOCAL ROLE taxido_role_writer");
                try (var disable=connection.prepareStatement("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?")) {
                    disable.setObject(1,env.adminId);
                    assertThat(disable.executeUpdate()).isOne();
                }
            } finally {connection.rollback();}
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void roleWriterDisablesDriverAndInvalidatesTrackingInTheSameTransaction(boolean withPoint) throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var ride=protectedRide(env);
            var ticket=prepare(env,ride);
            grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            if (withPoint) {
                locationPut(env,ride,Map.of("latitude",48.15,"longitude",17.1,"accuracyMeters",12,
                        "observedAt",Instant.now(),"trackingGrant",ticket),200);
            }
            var account=env.sql.queryForObject("SELECT account_id FROM taxido.tracking_authority WHERE booking_id=?",
                    UUID.class,ride.booking());
            long issued=generation(env,ride);
            String pointCount="SELECT count(*) FROM taxido.tracking_current_location WHERE booking_id=?";
            int points=withPoint?1:0;
            assertThat(env.sql.queryForObject(pointCount,Integer.class,ride.booking())).isEqualTo(points);
            try (var connection=env.sql.getDataSource().getConnection()) {
                connection.setAutoCommit(false);
                var sql=new org.springframework.jdbc.core.JdbcTemplate(
                        new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
                sql.execute("SET LOCAL ROLE taxido_role_writer");
                assertThat(sql.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_role_writer");
                for (String table : List.of("taxido.tracking_authority","taxido.tracking_current_location")) {
                    for (String privilege : List.of("SELECT","INSERT","UPDATE")) {
                        assertThat(sql.queryForObject("SELECT has_any_column_privilege(current_user,?,?)",
                                Boolean.class,table,privilege)).isFalse();
                    }
                    assertThat(sql.queryForObject("SELECT has_table_privilege(current_user,?,'DELETE')",
                            Boolean.class,table)).isFalse();
                }
                for (String forbidden : List.of("SELECT * FROM taxido.tracking_authority",
                        "SELECT taxido.invalidate_tracking_source()")) {
                    var savepoint=connection.setSavepoint();
                    try (var statement=connection.createStatement()) {
                        assertThatThrownBy(()->statement.execute(forbidden)).isInstanceOfSatisfying(
                                java.sql.SQLException.class,error->assertThat(error.getSQLState()).isEqualTo("42501"));
                    } finally { connection.rollback(savepoint); }
                }
                String disable="UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?";
                assertThat(sql.update(disable,account)).isOne();
                sql.execute("RESET ROLE");
                assertThat(sql.queryForObject("SELECT ticket IS NULL AND generation=? FROM taxido.tracking_authority WHERE booking_id=?",
                        Boolean.class,issued+1,ride.booking())).isTrue();
                assertThat(sql.queryForObject(pointCount,Integer.class,ride.booking())).isZero();
                assertThat(generation(env,ride)).isEqualTo(issued);
                assertThat(env.sql.queryForObject(pointCount,Integer.class,ride.booking())).isEqualTo(points);
                connection.rollback();
                assertThat(env.sql.queryForObject("SELECT state FROM taxido.identity_account WHERE id=?",String.class,account)).isEqualTo("ACTIVE");
                assertThat(env.sql.queryForObject("SELECT ticket::text FROM taxido.tracking_authority WHERE booking_id=?",
                        String.class,ride.booking())).isEqualTo(ticket);
                assertThat(generation(env,ride)).isEqualTo(issued);
                assertThat(env.sql.queryForObject(pointCount,Integer.class,ride.booking())).isEqualTo(points);

                sql.execute("SET LOCAL ROLE taxido_role_writer");
                assertThat(sql.update(disable,account)).isOne();
                connection.commit();
                assertThat(env.sql.queryForObject("SELECT state FROM taxido.identity_account WHERE id=?",String.class,account)).isEqualTo("DISABLED");
                assertThat(env.sql.queryForObject(pointCount,Integer.class,ride.booking())).isZero();
                assertThat(generation(env,ride)).isEqualTo(issued+1);
                sql.execute("SET LOCAL ROLE taxido_role_writer");
                assertThat(sql.update("UPDATE taxido.identity_account SET state='ACTIVE' WHERE id=?",account)).isOne();
                connection.commit();
            }
            assertThat(env.sql.queryForObject("SELECT ticket IS NULL FROM taxido.tracking_authority WHERE booking_id=?",
                    Boolean.class,ride.booking())).isTrue();
            assertThat(generation(env,ride)).isEqualTo(issued+1);
            grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),409);
        }
    }

    @Test
    void independentReservationLossAndMvccSnapshotPreserveTheGenerationBoundary() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var ride=protectedRide(env);
            var baseline=prepare(env,ride);
            var lease=grantCommand(env,ride,"/confirm",Map.of("ticket",baseline),200);
            // Use the grant's database clock for the fixture sample, independent of host clock skew.
            var sample=Map.of("latitude",48.2,"longitude",17.2,"accuracyMeters",5,
                    "observedAt",Instant.parse(lease.get("serverNow").asString()),"trackingGrant",baseline);
            locationPut(env,ride,sample,200);
            long previous=generation(env,ride);
            var reservation=env.sql.queryForObject("SELECT reservation_id FROM taxido.tracking_authority WHERE booking_id=?",
                    UUID.class,ride.booking());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->env.sql.update(
                    "UPDATE taxido.dispatch_capacity_reservation SET id=? WHERE id=?",UUID.randomUUID(),reservation))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(generation(env,ride)).isEqualTo(previous);

            try (var connection=env.sql.getDataSource().getConnection()) {
                connection.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
                connection.setAutoCommit(false);
                try (var statement=connection.prepareStatement("SELECT generation FROM taxido.tracking_current_location WHERE booking_id=?")) {
                    statement.setObject(1,ride.booking());
                    try (var rows=statement.executeQuery()) {assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).isEqualTo(previous);}
                    assertThat(env.sql.update("DELETE FROM taxido.tracking_current_location WHERE booking_id=?",ride.booking())).isOne();
                    assertThat(generation(env,ride)).isEqualTo(previous);
                    grantCommand(env,ride,"/revoke",Map.of("ticket",baseline),204);
                    var current=prepare(env,ride);
                    grantCommand(env,ride,"/confirm",Map.of("ticket",current),200);
                    try (var rows=statement.executeQuery()) {assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).isEqualTo(previous);}
                    status(env,"/bookings/"+ride.booking()+"/driver-location",ride.customer(),"Accept","application/json",204);
                    locationPut(env,ride,sample,409);
                    assertThat(generation(env,ride)).isGreaterThan(previous);
                    HistoricalRideFixture.abort(env.sql,ride.booking(),env.adminId);
                    assertThat(generation(env,ride)).isGreaterThan(previous+1);
                    status(env,"/bookings/"+ride.booking()+"/driver-location",ride.customer(),"Accept","application/json",409);
                } finally {connection.rollback();}
            }
        }
    }

    @Test
    void independentTwoConcurrentNormalRenewalsAdvanceExactlyOnePeriod() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S");
             var callers=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var ride=protectedRide(env);
            var ticket=prepare(env,ride);
            var lease=grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            var expected=Instant.parse(lease.get("expiresAt").asString());
            var readyAt=java.sql.Timestamp.from(Instant.parse(lease.get("renewAfter").asString()));
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(18)).until(()->
                    env.sql.queryForObject("SELECT clock_timestamp()>=?",Boolean.class,readyAt));
            var gate=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Instant> renew=()->{
                assertThat(gate.await(3,TimeUnit.SECONDS)).isTrue();
                return Instant.parse(grantCommand(env,ride,"/renew",Map.of("ticket",ticket,"expiresAt",expected.toString()),200)
                        .get("expiresAt").asString());
            };
            var first=callers.submit(renew);
            var second=callers.submit(renew);
            gate.countDown();
            assertThat(first.get(8,TimeUnit.SECONDS)).isEqualTo(expected.plusSeconds(15));
            assertThat(second.get(8,TimeUnit.SECONDS)).isEqualTo(expected.plusSeconds(15));
            grantCommand(env,ride,"/revoke",Map.of("ticket",ticket),204);
            grantCommand(env,ride,"/renew",Map.of("ticket",ticket,"expiresAt",expected.plusSeconds(15).toString()),409);
        }
    }

    @Test
    void independentSourceSessionCommitOrdersBeforePendingConfirmation() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S");
             var connection=env.sql.getDataSource().getConnection();
             var worker=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var ride=protectedRide(env);
            var ticket=prepare(env,ride);
            connection.setAutoCommit(false);
            int pid;
            try (var statement=connection.createStatement();
                 var rows=statement.executeQuery("SELECT pg_backend_pid()")) {rows.next();pid=rows.getInt(1);}
            try (var revoke=connection.prepareStatement("""
                    UPDATE taxido.identity_session SET revoked_at=clock_timestamp()
                    WHERE id=(SELECT session_id FROM taxido.tracking_authority WHERE booking_id=?)
                    """)) {
                revoke.setObject(1,ride.booking());
                assertThat(revoke.executeUpdate()).isOne();
                var confirm=worker.submit(()->grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),403));
                try {
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).until(()->
                            env.sql.queryForObject("""
                                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                                        WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid)))
                                    """,Boolean.class,pid));
                    connection.commit();
                    confirm.get(8,TimeUnit.SECONDS);
                    assertThat(generation(env,ride)).isZero();
                } finally {connection.rollback();}
            }
        }
    }



    @Test
    void independentRenewWaitingForAuthorityLockCannotExtendAnExpiredLease() throws Exception {
        try (var env=trackingEnvironment("PT8S","PT2S");
             var connection=env.sql.getDataSource().getConnection();
             var worker=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var ride=protectedRide(env);
            var ticket=prepare(env,ride);
            var lease=grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            var deadline=java.sql.Timestamp.from(Instant.parse(lease.get("expiresAt").asString()));
            var renewWindow=java.sql.Timestamp.from(deadline.toInstant().minusSeconds(1));
            connection.setAutoCommit(false);
            int pid;
            try (var who=connection.createStatement();var rows=who.executeQuery("SELECT pg_backend_pid()")) {rows.next();pid=rows.getInt(1);}
            try (var hold=connection.prepareStatement("SELECT booking_id FROM taxido.tracking_authority WHERE booking_id=? FOR UPDATE")) {
                hold.setObject(1,ride.booking());
                try (var rows=hold.executeQuery()) {assertThat(rows.next()).isTrue();}
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(9)).until(()->
                        env.sql.queryForObject("SELECT clock_timestamp()>=?",Boolean.class,renewWindow));
                var renew=worker.submit(()->grantCommand(env,ride,"/renew",Map.of("ticket",ticket,"expiresAt",deadline.toInstant().toString()),409));
                try {
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).until(()->
                            env.sql.queryForObject("""
                                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                                        WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid)))
                                    """,Boolean.class,pid));
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).until(()->
                            env.sql.queryForObject("SELECT clock_timestamp()>=?",Boolean.class,deadline));
                    connection.commit();
                    renew.get(8,TimeUnit.SECONDS);
                    assertThat(env.sql.queryForObject("SELECT expires_at FROM taxido.tracking_authority WHERE booking_id=?",
                            java.sql.Timestamp.class,ride.booking())).isEqualTo(deadline);
                } finally {connection.rollback();}
            }
        }
    }


    @Test
    void independentSessionExpiryCapsTheGrantAndTheObservationUsesIndexedKeys() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var ride=protectedRide(env);
            var sessionExpiry=env.sql.queryForObject("SELECT clock_timestamp()+interval '20 seconds'",java.sql.Timestamp.class);
            env.sql.update("""
                    UPDATE taxido.identity_session SET expires_at=?
                    WHERE account_id=(SELECT d.account_id FROM taxido.driver_profile d
                      JOIN taxido.dispatch_capacity_reservation r ON r.driver_id=d.id WHERE r.booking_id=?)
                    """,sessionExpiry,ride.booking());
            var ticket=prepare(env,ride);
            var lease=grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            assertThat(Instant.parse(lease.get("expiresAt").asString())).isEqualTo(sessionExpiry.toInstant());
            grantCommand(env,ride,"/renew",Map.of("ticket",ticket,"expiresAt",sessionExpiry.toInstant().toString()),409);

            String query="""
                    EXPLAIN (COSTS OFF)
                    SELECT g.booking_id,g.generation,g.expires_at,
                        CASE WHEN LEAST(p.observed_at,p.received_at)+(45000000 * interval '1 microsecond')>statement_timestamp()
                            THEN p.observed_at END AS sample_at
                    FROM unnest(ARRAY[?]::uuid[]) AS due(booking_id)
                    JOIN taxido.tracking_authority g USING (booking_id)
                    LEFT JOIN taxido.tracking_current_location p ON p.booking_id=g.booking_id AND p.generation=g.generation
                    WHERE g.started_at IS NOT NULL AND g.expires_at>statement_timestamp()
                    """;
            System.out.println("RT02B_OBSERVE_DEFAULT "+env.sql.queryForList(query,String.class,ride.booking()));
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(env.sql.getDataSource()));
            tx.executeWithoutResult(status->{
                env.sql.execute("SET LOCAL enable_seqscan=off");
                var plan=String.join(" ",env.sql.queryForList(query,String.class,ride.booking()));
                assertThat(plan).contains("tracking_authority_pkey","tracking_current_location_pkey");
                System.out.println("RT02B_OBSERVE_INDEX_ELIGIBILITY "+plan);
                status.setRollbackOnly();
            });
        }
    }

    private static FullRideTestEnvironment trackingEnvironment(String lease,String interval) {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        return new FullRideTestEnvironment("i19","--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--spring.datasource.hikari.maximum-pool-size=10",
                "--taxido.tracking.grant.enabled=true","--taxido.tracking.grant.lease="+lease,
                "--taxido.tracking.grant.renewal="+interval,"--taxido.tracking.location.cleanup-enabled=false");
    }

    @Test
    void protectedPointCleanupCannotDeleteFreshOrUnrelatedRows() throws Exception {
        try (var env=trackingEnvironment("PT45S","PT15S")) {
            var old=protectedRide(env,"cold");
            var recent=protectedRide(env,"fresh");
            for (var ride:List.of(old,recent)) {
                var ticket=prepare(env,ride);
                grantCommand(env,ride,"/confirm",Map.of("ticket",ticket),200);
            }
            env.sql.update("""
                    INSERT INTO taxido.tracking_current_location(booking_id,reservation_id,driver_id,
                        source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at,generation)
                    SELECT booking_id,reservation_id,driver_id,session_id,48.2,17.2,5,
                        clock_timestamp()-interval '10 minutes',clock_timestamp()-interval '10 minutes',generation
                    FROM taxido.tracking_authority WHERE booking_id=?
                    """,old.booking());
            var runtime=new org.springframework.jdbc.core.JdbcTemplate(env.app.getBean(javax.sql.DataSource.class));
            assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
            for (String forbidden:List.of("DELETE FROM taxido.tracking_current_location",
                    "TRUNCATE taxido.tracking_current_location","SELECT taxido.clear_tracking_point()")) {
                assertThatThrownBy(()->runtime.execute(forbidden))
                    .hasRootCauseInstanceOf(java.sql.SQLException.class)
                    .rootCause().extracting(error->((java.sql.SQLException)error).getSQLState()).isEqualTo("42501");
            }
            assertThat(env.app.getBean(eu.taxido.backend.dispatch.application.RideLocationService.class)
                    .removeExpiredBatch()).isOne();
            // Write the fresh fixture and try an unbounded caller-supplied cutoff in one SQL statement.
            int removed=runtime.queryForObject("""
                    WITH inserted AS (
                        INSERT INTO taxido.tracking_current_location(booking_id,reservation_id,driver_id,
                            source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at,generation)
                        SELECT booking_id,reservation_id,driver_id,session_id,48.2,17.2,5,
                            statement_timestamp(),statement_timestamp(),generation
                        FROM taxido.tracking_authority WHERE booking_id=?
                        RETURNING booking_id
                    )
                    SELECT taxido.remove_expired_tracking_points('infinity') FROM inserted
                    """,Integer.class,recent.booking());
            assertThat(removed).isZero();
            assertThat(env.app.getBean(eu.taxido.backend.dispatch.application.RideLocationService.class)
                    .removeExpiredBatch()).isZero();
            assertThat(env.sql.queryForList("SELECT booking_id FROM taxido.tracking_current_location",UUID.class))
                    .containsExactly(recent.booking());
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.tracking_authority WHERE ticket IS NOT NULL",Integer.class))
                    .isEqualTo(2);
        }
    }

    private static ProtectedRide protectedRide(FullRideTestEnvironment env) throws Exception {
        return protectedRide(env,"grant");
    }

    private static ProtectedRide protectedRide(FullRideTestEnvironment env,String name) throws Exception {
        var admin=env.client();
        admin.login(env.adminEmail);
        var customer=env.client();
        customer.register("tracking-owner-"+name+"-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Tracking","phoneNumber","+421900000000"),201);
        var driver=driver(env,admin,name,"ECONOMY",4);
        var tokens=AndroidAuthenticationHttpIntegrationTest.login(env,"i19-driver-"+name+"-"+env.suffix+"@example.test");
        env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
        UUID booking=UUID.fromString(customer.cardBooking(quote(customer,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString())
                .get("bookingId").asString());
        var offer=AutomaticOfferFixture.offer(env.app,booking,UUID.fromString(driver.id()));
        driver.client().call("POST","/drivers/me/offers/"+offer.offerId()+"/accept",null,200);
        return new ProtectedRide(booking,bearer(tokens.get("accessToken").asString()),cookie(customer));
    }

    private static long generation(FullRideTestEnvironment env,ProtectedRide ride) {
        return env.sql.queryForObject("SELECT generation FROM taxido.tracking_authority WHERE booking_id=?",Long.class,ride.booking());
    }

    private static String prepare(FullRideTestEnvironment env,ProtectedRide ride) throws Exception {
        return grantCommand(env,ride,"",Map.of("attemptId",UUID.randomUUID()),200).get("ticket").asString();
    }

    private static JsonNode grantCommand(FullRideTestEnvironment env,ProtectedRide ride,String operation,Map<String,?> body,int expected) throws Exception {
        var response=env.http.send(request(env,"/drivers/me/bookings/"+ride.booking()+"/tracking-grant"+operation,ride.driver())
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(body)))
                .build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("tracking grant %s",operation).isEqualTo(expected);
        return expected==204?null:env.mapper.readTree(response.body());
    }

    private static JsonNode locationPut(FullRideTestEnvironment env,ProtectedRide ride,Map<String,?> body,int expected) throws Exception {
        var response=env.http.send(request(env,"/drivers/me/bookings/"+ride.booking()+"/location",ride.driver())
                .header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(body)))
                .build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(expected);
        return env.mapper.readTree(response.body());
    }

    private static FullRideTestEnvironment environment(String... extra) {
        String key=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        var arguments=new ArrayList<>(List.of("--taxido.realtime.delivery.enabled=true",
                "--taxido.realtime.cursor-key="+key,"--taxido.realtime.delivery.reconnect-millis=100",
                "--spring.datasource.hikari.maximum-pool-size=10"));
        Collections.addAll(arguments,extra);
        return new FullRideTestEnvironment("i19",arguments.toArray(String[]::new));
    }

    static String cookie(FullRideTestEnvironment.Client client) {
        return "Cookie\n"+client.cookies.entrySet().stream().map(entry->entry.getKey()+"="+entry.getValue())
                .collect(Collectors.joining("; "));
    }

    static String bearer(String token) {return "Authorization\nBearer "+token;}

    static HttpRequest.Builder request(FullRideTestEnvironment env,String path,String credentials) {
        String[] parts=credentials.split("\n",2);
        return HttpRequest.newBuilder(URI.create(env.origin+"/api/v1"+path)).timeout(Duration.ofSeconds(8))
                .header(parts[0],parts[1]);
    }

    static JsonNode snapshot(FullRideTestEnvironment env,String scope,String credentials) throws Exception {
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

    static Stream stream(FullRideTestEnvironment env,String scope,String credentials,String cursor) throws Exception {
        return streamAt(env,scope+"/stream",credentials,cursor);
    }

    private static Stream streamAt(FullRideTestEnvironment env,String path,String credentials,String cursor) throws Exception {
        var response=env.http.send(request(env,path,credentials).header("Accept","text/event-stream")
                .header("Last-Event-ID",cursor).GET().build(),HttpResponse.BodyHandlers.ofInputStream());
        try {
            assertThat(response.statusCode()).as("stream status").isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/event-stream");
            assertThat(response.headers().firstValue("X-Accel-Buffering")).contains("no");
        } catch (AssertionError refused) {
            response.body().close(); // an unread body would keep HttpClient.close() waiting and hide the failure
            throw refused;
        }
        return new Stream(env,response.body());
    }

    record Stream(FullRideTestEnvironment env,InputStream body,BufferedReader input) implements AutoCloseable {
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
