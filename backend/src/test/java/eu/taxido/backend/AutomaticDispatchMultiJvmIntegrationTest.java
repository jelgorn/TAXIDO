package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.bookings.application.BookingService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AutomaticDispatchMultiJvmIntegrationTest {
    @Test void matrixReceivesFiveEligibleOriginsAndOneDriverReceivesAnOffer() throws Exception {
        try(var fixture=new Ad03TestEnvironment(false)) {
            var env=fixture.env;
            var extra=new java.util.ArrayList<Ad03TestEnvironment.Driver>();
            for(int i=0;i<5;i++) {
                env.sql.update("DELETE FROM taxido.identity_rate_limit");
                extra.add(fixture.driver("S"+i));
            }
            for(int i=0;i<extra.size();i++) fixture.gps(extra.get(i),48.124+i*.001,17.124);
            fixture.b.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
            UUID booking=fixture.booking();
            var pickup=env.app.getBean(BookingService.class).pickupForDispatch(booking).orElseThrow();
            var candidates=env.app.getBean(GeographicDriverDiscovery.class).nearest(pickup,5000,List.of());
            assertThat(candidates).hasSize(5).noneMatch(candidate->candidate.driverId().equals(fixture.b.id()));
            var coordination=env.app.getBean(AutomaticDispatchCoordination.class);
            var claim=coordination.claim(booking).orElseThrow();
            assertThat(env.app.getBean(DispatchService.class).prepareAutomatic(claim)).isTrue();
            var result=env.app.getBean(AutomaticDispatchEvaluation.class).evaluate(claim);
            assertThat(result.status()).isEqualTo(AutomaticDispatchEvaluation.Status.CREATED);
            assertThat(fixture.matrix.calls.get()).isOne();
            assertThat(fixture.matrix.requests.getFirst().path("origins").size()).isEqualTo(5);
            assertThat(fixture.matrix.requests.getFirst().path("destinations").size()).isOne();
            assertThat(env.sql.queryForObject("SELECT eta_elements FROM taxido.automatic_dispatch_state WHERE booking_id=?",
                    Integer.class,booking)).isEqualTo(5);
            assertThat(fixture.offers(booking)).isOne();
        }
    }
    @Test void accountRateLimitIsSharedAcrossTwoJvmQuoteEndpoints() throws Exception {
        try(var env=new FullRideTestEnvironment("ad03",TaxidoApplication.class,
                "--taxido.google.usage.owned-quote.max-requests=5")) {
            String email="finops-quote-"+env.suffix+"@example.test";
            var local=env.client();
            local.register(email);
            local.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","FinOps","phoneNumber","+421900000001"),201);
            try(var peer=new Ad03Peer(env);var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var remote=env.new Client("http://127.0.0.1:"+Files.readString(peer.ready).trim());
                remote.login(email);
                var start=new CountDownLatch(1);
                var a=pool.submit(()->quoteBurst(local,start,env));
                var b=pool.submit(()->quoteBurst(remote,start,env));
                start.countDown();
                var statuses=new ArrayList<>(a.get(20,TimeUnit.SECONDS));
                statuses.addAll(b.get(20,TimeUnit.SECONDS));
                assertThat(statuses).containsExactlyInAnyOrder(201,201,201,201,201,429);
                assertThat(env.routing.calls.get()).isEqualTo(5);
                assertThat(env.sql.queryForObject("SELECT attempts FROM taxido.identity_rate_limit WHERE scope='GOOGLE_QUOTE_ACCOUNT'",Integer.class)).isEqualTo(6);
                assertThat(env.sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter ORDER BY period_kind",Long.class))
                        .containsExactly(5L,5L);
            }
        }
    }

    private List<Integer> quoteBurst(FullRideTestEnvironment.Client client,CountDownLatch start,FullRideTestEnvironment env) throws Exception {
        var body=Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                "pickup",Map.of("latitude",48.1,"longitude",17.1),"dropoff",Map.of("latitude",48.4,"longitude",17.4));
        start.await();
        var statuses=new ArrayList<Integer>();
        for(int i=0;i<3;i++) {
            var response=client.send("POST","/quotes",body,null,false);
            statuses.add(response.statusCode());
            if(response.statusCode()==429) assertThat(env.mapper.readTree(response.body()).get("code").asString()).isEqualTo("ROUTING_RATE_LIMITED");
        }
        return statuses;
    }

    @Test void routesLastUnitIsSharedAcrossActualJvmsAndSurvivesRestart() throws Exception {
        try(var env=new FullRideTestEnvironment("ad03",TaxidoApplication.class,
                "--taxido.google.usage.routes.daily-limit=1","--taxido.google.usage.routes.monthly-limit=1",
                "--taxido.google.usage.routes.daily-owned-reserve=0","--taxido.google.usage.routes.monthly-owned-reserve=0")) {
            var routing=env.app.getBean(RoutingProvider.class);
            try(var peer=new Ad03Peer(env);var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var start=new CountDownLatch(1);
                var local=pool.submit(()->{start.await();return Ad03PeerProcess.demoRoute(routing);});
                var remote=pool.submit(()->{start.await();return peer.invoke(Map.of("operation","ROUTES_DEMO")).get("status").asInt();});
                start.countDown();
                assertThat(List.of(local.get(10,TimeUnit.SECONDS),remote.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,429);
                assertThat(env.routing.calls.get()).isEqualTo(1);
                peer.crash();
            }
            try(var restarted=new Ad03Peer(env)) {
                assertThat(restarted.invoke(Map.of("operation","ROUTES_DEMO")).get("status").asInt()).isEqualTo(429);
            }
            try(var drifted=new Ad03Peer(env,"--taxido.google.usage.routes.monthly-limit=2");
                var disabled=new Ad03Peer(env,"--taxido.google.usage.paid-calls-enabled=false");
                var wrongScope=new Ad03Peer(env,"--taxido.google.usage.billing-scope=other-scope")) {
                assertThat(drifted.invoke(Map.of("operation","ROUTES_DEMO")).get("status").asInt()).isEqualTo(503);
                assertThat(disabled.invoke(Map.of("operation","ROUTES_DEMO")).get("status").asInt()).isEqualTo(503);
                assertThat(wrongScope.invoke(Map.of("operation","ROUTES_DEMO")).get("status").asInt()).isEqualTo(503);
                assertThat(env.sql.queryForList("SELECT DISTINCT billing_scope FROM taxido.google_usage_counter",String.class))
                        .containsExactly("taxido-test");
                assertThat(env.routing.calls.get()).isEqualTo(1);
                assertThat(env.sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter ORDER BY period_kind",Long.class))
                        .containsExactly(1L,1L);
            }
        }
    }

    @Test void rejectedMatrixBatchRollsBackV25AndBothPeriodsBeforeHttp() throws Exception {
        try(var f=new Ad03TestEnvironment(false,"--taxido.google.usage.matrix.daily-element-limit=1",
                "--taxido.google.usage.matrix.monthly-element-limit=3")) {
            var provider=f.env.app.getBean(DriverPickupEtaProvider.class);
            var coordination=f.env.app.getBean(AutomaticDispatchCoordination.class);
            UUID id=f.booking();
            var claim=coordination.claim(id).orElseThrow();
            var pickup=f.env.app.getBean(eu.taxido.backend.bookings.application.BookingService.class).pickupForDispatch(id).orElseThrow();
            var candidates=f.env.app.getBean(GeographicDriverDiscovery.class).nearest(pickup,5000,List.of());
            var deadline=java.time.Instant.now().plusSeconds(4);
            assertThat(candidates).hasSize(2);
            assertThat(provider.estimate(pickup,candidates,deadline).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);
            assertThat(provider.estimate(pickup,candidates,deadline,(n,r)->true).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);
            assertThat(provider.estimateClaimed(pickup,candidates,deadline,claim,coordination).outcome())
                    .isEqualTo(DriverPickupEtaProvider.Outcome.BUDGET_EXHAUSTED);
            assertThat(f.matrix.calls.get()).isZero();
            var meters=f.env.app.getBean(io.micrometer.core.instrument.MeterRegistry.class);
            assertThat(meters.find("taxido.google.usage.reservation.units").tag("unit","MATRIX_ELEMENT").counter()).isNull();
            assertThat(meters.find("taxido.dispatch.orchestration").tag("outcome","BUDGET_RESERVED").counter()).isNull();
            assertThat(meters.get("taxido.google.usage.rejected").tags("unit","MATRIX_ELEMENT","reason","usage_limit").counter().count()).isEqualTo(1);
            assertThat(f.env.sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT'",Long.class)).isEmpty();
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_quota_slot WHERE used_at IS NOT NULL",Long.class)).isZero();
            assertThat(f.env.sql.queryForMap("SELECT eta_rounds,eta_requests,eta_elements FROM taxido.automatic_dispatch_state WHERE booking_id=?",id))
                    .containsEntry("eta_rounds",0).containsEntry("eta_requests",0).containsEntry("eta_elements",0);
            assertThat(provider.estimateClaimed(pickup,candidates.subList(0,1),deadline,claim,coordination).outcome())
                    .isEqualTo(DriverPickupEtaProvider.Outcome.SUCCESS);
            assertThat(f.matrix.calls.get()).isEqualTo(1);
            assertThat(meters.get("taxido.dispatch.orchestration").tag("outcome","BUDGET_RESERVED").counter().count()).isEqualTo(1);
            assertThat(meters.get("taxido.google.usage.reservation.units").tag("unit","MATRIX_ELEMENT").counter().count()).isEqualTo(1);
            assertThat(meters.get("taxido.google.provider.dispatched.units").tags("unit","MATRIX_ELEMENT","attempt","initial").counter().count()).isEqualTo(1);
            assertThat(meters.get("taxido.google.provider.latency").tag("unit","MATRIX_ELEMENT").timer().count()).isEqualTo(1);
            assertThat(f.env.sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT' ORDER BY period_kind",Long.class))
                    .containsExactly(1L,1L);
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void matrixChecksTheClaimAfterCommitAndTreatsCommitFailureAsNoSend(boolean failCommit) throws Exception {
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.round-deadline=PT3S",
                "--taxido.dispatch.automatic.lease-duration=PT5S")) {
            var provider=f.env.app.getBean(DriverPickupEtaProvider.class);
            var coordination=f.env.app.getBean(AutomaticDispatchCoordination.class);
            UUID id=f.booking();
            var claim=coordination.claim(id).orElseThrow();
            var pickup=f.env.app.getBean(eu.taxido.backend.bookings.application.BookingService.class).pickupForDispatch(id).orElseThrow();
            var candidates=f.env.app.getBean(GeographicDriverDiscovery.class).nearest(pickup,5000,List.of());
            assertThat(candidates).hasSize(2);
            var sql=f.env.sql;
            sql.execute("""
                    CREATE FUNCTION taxido.test_matrix_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        %s
                        RETURN NULL;
                    END
                    $$
                    """.formatted(failCommit ? "RAISE EXCEPTION 'synthetic commit failure';"
                            : "PERFORM pg_sleep(greatest(0,extract(epoch FROM NEW.lease_until-clock_timestamp()))+0.05);"));
            sql.execute("""
                    CREATE CONSTRAINT TRIGGER test_matrix_commit AFTER UPDATE ON taxido.automatic_dispatch_state
                    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.eta_requests > OLD.eta_requests)
                    EXECUTE FUNCTION taxido.test_matrix_commit()
                    """);
            sql.update("UPDATE taxido.automatic_dispatch_state SET lease_until=clock_timestamp()+interval '1 second' WHERE booking_id=?",id);
            var result=provider.estimateClaimed(pickup,candidates,java.time.Instant.now().plusSeconds(3),claim,coordination);
            assertThat(result.outcome()).isEqualTo(failCommit ? DriverPickupEtaProvider.Outcome.PROVIDER_FAILURE
                    : DriverPickupEtaProvider.Outcome.STALE_SNAPSHOT);
            assertThat(f.matrix.calls.get()).isZero();
            assertThat(f.offers(id)).isZero();
            assertThat(sql.queryForObject("SELECT eta_requests FROM taxido.automatic_dispatch_state WHERE booking_id=?",Integer.class,id))
                    .isEqualTo(failCommit ? 0 : 1);
            assertThat(sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_quota_slot WHERE used_at IS NOT NULL",Long.class))
                    .isEqualTo(failCommit ? 0L : 1L);
            var reserved=sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT'",Long.class);
            var meters=f.env.app.getBean(io.micrometer.core.instrument.MeterRegistry.class);
            var v25=meters.find("taxido.dispatch.orchestration").tag("outcome","BUDGET_RESERVED").counter();
            var google=meters.find("taxido.google.usage.reservation.units").tag("unit","MATRIX_ELEMENT").counter();
            if(failCommit) {
                assertThat(reserved).isEmpty();
                assertThat(v25).isNull();
                assertThat(google).isNull();
            } else {
                assertThat(reserved).containsExactly(2L,2L);
                assertThat(v25.count()).isEqualTo(1);
                assertThat(google.count()).isEqualTo(2);
                assertThat(meters.get("taxido.google.usage.rejected").tags("unit","MATRIX_ELEMENT","reason","dispatch_fence").counter().count())
                        .isEqualTo(1);
            }
        }
    }

    @Test void cancellationAfterReservationCommitFencesMatrixWithoutRefundingUsage() throws Exception {
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.round-deadline=PT4S",
                "--taxido.dispatch.automatic.lease-duration=PT10S")) {
            UUID id=f.booking();
            var app=f.env.app;
            var coordination=app.getBean(AutomaticDispatchCoordination.class);
            var claim=coordination.claim(id).orElseThrow();
            var pickup=app.getBean(BookingService.class).pickupForDispatch(id).orElseThrow();
            var candidates=app.getBean(GeographicDriverDiscovery.class).nearest(pickup,5000,List.of());
            assertThat(candidates).hasSize(2);
            var cancellations=new java.util.concurrent.atomic.AtomicInteger();
            var guard=org.mockito.Mockito.mock(AutomaticDispatchCoordination.class,
                    org.mockito.AdditionalAnswers.delegatesTo(coordination));
            org.mockito.Mockito.doAnswer(invocation->{
                assertCommittedMatrixUsage(f,id);
                f.customer.call("POST","/bookings/"+id+"/cancel",null,200);
                cancellations.incrementAndGet();
                return coordination.canSendGoogle(claim,invocation.getArgument(1));
            }).when(guard).canSendGoogle(org.mockito.ArgumentMatchers.eq(claim),org.mockito.ArgumentMatchers.any());
            var result=app.getBean(DriverPickupEtaProvider.class).estimateClaimed(pickup,candidates,
                    java.time.Instant.now().plusSeconds(4),claim,guard);
            assertThat(cancellations.get()).isEqualTo(1);
            assertThat(result.outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.STALE_SNAPSHOT);
            assertThat(f.matrix.calls.get()).isZero();
            assertThat(f.offers(id)).isZero();
            assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,id)).isEqualTo("CANCELLED");
            assertThat(f.env.sql.queryForObject("SELECT claim_owner=? AND generation=? AND lease_until>clock_timestamp() FROM taxido.automatic_dispatch_state WHERE booking_id=?",
                    Boolean.class,claim.owner(),claim.generation(),id)).isTrue();
            assertCommittedMatrixUsage(f,id);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void metricFailurePreservesTheCommitAndTheOtherCallback(boolean failGoogleMetric) throws Exception {
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.round-deadline=PT4S",
                "--taxido.dispatch.automatic.lease-duration=PT10S")) {
            UUID id=f.booking();
            var app=f.env.app;
            var coordination=app.getBean(AutomaticDispatchCoordination.class);
            var claim=coordination.claim(id).orElseThrow();
            var pickup=app.getBean(BookingService.class).pickupForDispatch(id).orElseThrow();
            var candidates=app.getBean(GeographicDriverDiscovery.class).nearest(pickup,5000,List.of());
            assertThat(candidates).hasSize(2);
            var meters=app.getBean(MeterRegistry.class);
            var failures=new java.util.concurrent.atomic.AtomicInteger();
            meters.config().onMeterAdded(meter->{
                var metric=meter.getId();
                boolean google=metric.getName().equals("taxido.google.usage.reservation.units")
                        && "MATRIX_ELEMENT".equals(metric.getTag("unit"));
                boolean v25=metric.getName().equals("taxido.dispatch.orchestration")
                        && "BUDGET_RESERVED".equals(metric.getTag("outcome"));
                if(failGoogleMetric ? google : v25) {
                    failures.incrementAndGet();
                    throw new IllegalStateException("Synthetic meter registration failure");
                }
            });
            var result=app.getBean(DriverPickupEtaProvider.class).estimateClaimed(pickup,candidates,
                    java.time.Instant.now().plusSeconds(4),claim,coordination);
            assertThat(failures.get()).isEqualTo(1);
            assertThat(result.outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.SUCCESS);
            assertThat(f.matrix.calls.get()).isEqualTo(1);
            assertCommittedMatrixUsage(f,id);
            if(failGoogleMetric) {
                assertThat(meters.get("taxido.dispatch.orchestration").tag("outcome","BUDGET_RESERVED").counter().count()).isEqualTo(1);
            } else {
                assertThat(meters.get("taxido.google.usage.reservation.units").tag("unit","MATRIX_ELEMENT").counter().count()).isEqualTo(2);
            }
        }
    }

    private static void assertCommittedMatrixUsage(Ad03TestEnvironment f,UUID booking) {
        var sql=f.env.sql;
        assertThat(sql.queryForMap("SELECT eta_rounds,eta_requests,eta_elements FROM taxido.automatic_dispatch_state WHERE booking_id=?",booking))
                .containsEntry("eta_rounds",1).containsEntry("eta_requests",1).containsEntry("eta_elements",2);
        assertThat(sql.queryForList("SELECT elements FROM taxido.automatic_dispatch_quota_slot WHERE used_at IS NOT NULL",Integer.class))
                .containsExactly(2);
        assertThat(sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT'",Long.class))
                .containsExactly(2L,2L);
    }

    @Test void disabledGoogleWorkerPreservesAttemptsAndRecoveryOnlyProcessesValidBookings() throws Exception {
        try(var f=new Ad03TestEnvironment(false)) {
            UUID valid=f.booking(), expired=f.booking();
            f.env.sql.update("UPDATE taxido.booking SET search_deadline=created_at+interval '1 second' WHERE id=?",expired);
            try(var disabled=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true",
                    "--taxido.google.usage.paid-calls-enabled=false")) {
                AutomaticOrchestrationIntegrationTest.until(()->!"SEARCHING".equals(f.env.sql.queryForObject(
                        "SELECT status FROM taxido.booking WHERE id=?",String.class,expired)));
                f.gps(f.a,48.13,17.13);
                f.gps(f.b,48.1235,17.1235);
                assertThat(disabled.invoke(Map.of("operation","PROCESS","bookingId",valid)).get("done").asBoolean()).isTrue();
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_state WHERE booking_id IN (?,?)",Long.class,valid,expired)).isZero();
                assertThat(f.offers(valid)).isZero();
                assertThat(f.matrix.calls.get()).isZero();
            }
            // Exercise recovery even when the GPS samples from the disabled phase have expired.
            AutomaticOrchestrationIntegrationTest.until(35, () -> !f.env.hasMatchableLocation(f.a.id()) && !f.env.hasMatchableLocation(f.b.id()));
            try(var enabled=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true")) {
                f.gps(f.a,48.13,17.13);
                f.gps(f.b,48.1235,17.1235);
                try {
                    AutomaticOrchestrationIntegrationTest.until(()->f.offers(valid)==1);
                } catch (AssertionError failure) {
                    var state=f.env.sql.queryForMap("""
                            SELECT b.status,b.search_deadline>clock_timestamp() AS deadline_open,
                                   s.mode,s.generation,s.claim_owner IS NOT NULL AS claimed,
                                   s.lease_until>clock_timestamp() AS live_lease,s.evaluations,s.eta_rounds,
                                   s.eta_requests,s.eta_elements,s.last_outcome
                            FROM taxido.booking b LEFT JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id
                            WHERE b.id=?
                            """,valid);
                    throw new AssertionError("GOOGLE loopback recovery: "+state+", fresh="+
                            f.env.hasMatchableLocation(f.a.id())+"/"+f.env.hasMatchableLocation(f.b.id())+
                            ", matrixCalls="+f.matrix.calls.get()+", validOffers="+f.offers(valid)+", expiredOffers="+f.offers(expired),failure);
                }
                assertThat(f.matrix.calls.get()).isPositive();
                assertThat(f.offers(expired)).isZero();
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,expired)).isZero();
            }
            int googleCalls=f.matrix.calls.get();
            UUID nextBooking=f.booking();
            try(var peer=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true")) {
                f.gps(f.a,48.13,17.13);
                f.gps(f.b,48.1235,17.1235);
                AutomaticOrchestrationIntegrationTest.until(()->f.offers(nextBooking)==1);
                assertThat(f.matrix.calls.get()).isGreaterThan(googleCalls);
            }
        }
    }

    @Test void twoActualJvmSchedulersCreateOneOfferAndDeclineContinuesToOtherDriver() throws Exception {
        try(var f=new Ad03TestEnvironment(true);var peer=new Ad03Peer(f.env,"--taxido.dispatch.automatic.worker-enabled=true")) {
            UUID id=f.booking();AutomaticOrchestrationIntegrationTest.until(()->f.offers(id)==1);
            UUID first=f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=?",UUID.class,id);
            UUID driver=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,first);assertThat(driver).isEqualTo(f.a.id());
            Thread.sleep(300);assertThat(f.offers(id)).isEqualTo(1);assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isEqualTo(first);
            f.a.client().call("POST","/drivers/me/offers/"+first+"/decline",null,200);
            AutomaticOrchestrationIntegrationTest.until(()->f.offers(id)==2);
            UUID second=f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,id);
            f.b.client().call("POST","/drivers/me/offers/"+second+"/accept",null,200);
            AutomaticOrchestrationIntegrationTest.until(()->f.env.sql.queryForObject("SELECT mode FROM taxido.automatic_dispatch_state WHERE booking_id=?",String.class,id).equals("TERMINAL"));
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id)).isEqualTo(1);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.actor_type='ADMIN'",Integer.class,id)).isZero();
        }
    }
    @Test void persistentRollingBudgetCannotBeBypassedBySecondJvmOrRestart() throws Exception {
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.elements-per-minute=4","--taxido.dispatch.automatic.calls-per-minute=2")) {
            var coordination=f.env.app.getBean(AutomaticDispatchCoordination.class);UUID one=f.booking(),two=f.booking();
            try(var peer=new Ad03Peer(f.env)) {
                var a=coordination.claim(one).orElseThrow();var b=peer.claim(two);assertThat(b).isNotNull();
                assertThat(coordination.reserveEta(a,2,true).allowed()).isTrue();
                assertThat(peer.invoke(Map.of("operation","RESERVE","claim",b,"elements",2,"round",true)).get("allowed").asBoolean()).isTrue();
                assertThat(coordination.reserveEta(a,1,true).allowed()).isFalse();
                peer.crash(); // Reserved units survive an ungraceful process death before network I/O.
            }
            try(var restarted=new Ad03Peer(f.env)) {
                var claim=coordination.claim(f.booking()).orElseThrow();
                assertThat(restarted.invoke(Map.of("operation","RESERVE","claim",claim,"elements",1,"round",true)).get("allowed").asBoolean()).isFalse();
                assertThat(f.env.sql.queryForObject("SELECT sum(elements) FROM taxido.automatic_dispatch_quota_slot WHERE used_at>clock_timestamp()-interval '60 seconds'",Integer.class)).isEqualTo(4);
                assertThat(f.env.sql.queryForObject("SELECT sum(eta_elements) FROM taxido.automatic_dispatch_state",Integer.class)).isEqualTo(4);
            }
        }
    }
    @Test void hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer() throws Exception {
        // Readiness is fixture setup, not part of the fixed 15-second offer response window.
        try(var f=new Ad03TestEnvironment(false);var peer=new Ad03Peer(f.env);var restarted=new Ad03Peer(f.env)) {
            f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
            UUID id=f.booking();
            trace(f,id,"booking-created",ProcessHandle.current().pid());
            trace(f,id,"recovery-peer-already-ready",restarted.process.pid());
            peer.invoke(Map.of("operation","CRASH_AFTER_COMMIT","bookingId",id));assertThat(peer.process.isAlive()).isFalse();
            trace(f,id,"after-hard-crash",peer.process.pid());
            assertThat(f.offers(id)).isEqualTo(1);UUID original=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(original).isNotNull();
            AutomaticOrchestrationIntegrationTest.until(()->f.env.sql.queryForObject("SELECT next_attempt_at<=clock_timestamp() FROM taxido.automatic_dispatch_state WHERE booking_id=?",Boolean.class,id));
            assertThat(f.env.sql.queryForObject("SELECT expires_at=created_at+interval '15 seconds' AND expires_at>clock_timestamp() FROM taxido.dispatch_offer WHERE id=?",Boolean.class,original)).isTrue();
            restarted.invoke(Map.of("operation","PROCESS","bookingId",id));
            trace(f,id,"after-valid-recovery",restarted.process.pid());
            assertThat(f.offers(id)).isEqualTo(1);
            assertThat(f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id)).isEqualTo(original);
            assertThat(f.env.sql.queryForObject("SELECT status='OFFERED' AND expires_at>clock_timestamp() FROM taxido.dispatch_offer WHERE id=?",Boolean.class,original)).isTrue();
            assertThat(f.env.sql.queryForObject("SELECT generation FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,id)).isEqualTo(2);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND previous_state IS NULL",Integer.class,original)).isEqualTo(1);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,id)).isZero();
            UUID driver=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,original);
            var client=driver.equals(f.a.id())?f.a.client():f.b.client();
            client.call("POST","/drivers/me/offers/"+original+"/accept",null,200);
            client.call("POST","/drivers/me/offers/"+original+"/accept",null,200);
            assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id)).isEqualTo(1);
        }
    }
    @Test void hardProcessCrashAfterOfferCommitDoesNotRecoverExpiredOffer() throws Exception {
        try(var f=new Ad03TestEnvironment(false);var peer=new Ad03Peer(f.env)) {
            f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
            UUID id=f.booking();
            trace(f,id,"expiry-booking-created",ProcessHandle.current().pid());
            peer.invoke(Map.of("operation","CRASH_AFTER_COMMIT","bookingId",id));assertThat(peer.process.isAlive()).isFalse();
            UUID original=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(original).isNotNull();
            trace(f,id,"expiry-after-hard-crash",peer.process.pid());
            // Keep the cold restart and real expiration worker; wait on the authoritative deadline, not a guessed sleep.
            try(var restarted=new Ad03Peer(f.env)) {
                trace(f,id,"expiry-cold-restart-ready",restarted.process.pid());
                AutomaticOrchestrationIntegrationTest.until(20,()->f.env.sql.queryForObject("SELECT status='EXPIRED' AND clock_timestamp()>=expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,original));
                trace(f,id,"before-expired-recovery",restarted.process.pid());
                assertThat(f.env.sql.queryForObject("SELECT reason_code FROM taxido.dispatch_offer WHERE id=?",String.class,original)).isEqualTo("OFFER_TTL_ELAPSED");
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",Integer.class,id)).isZero();
                f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
                restarted.invoke(Map.of("operation","PROCESS","bookingId",id));
                trace(f,id,"after-expired-recovery",restarted.process.pid());
                assertThat(f.offers(id)).isEqualTo(2);
                UUID next=f.env.sql.queryForObject("SELECT active_offer_id FROM taxido.automatic_dispatch_state WHERE booking_id=?",UUID.class,id);assertThat(next).isNotNull().isNotEqualTo(original);
                assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,original)).isEqualTo("EXPIRED");
                assertThat(f.env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,id)).isEqualTo("SEARCHING");
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",Integer.class,id)).isEqualTo(1);
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND new_state='EXPIRED'",Integer.class,original)).isEqualTo(1);
                UUID driver=f.env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,next);
                (driver.equals(f.a.id())?f.a.client():f.b.client()).call("POST","/drivers/me/offers/"+next+"/accept",null,200);
                assertThat(f.env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,id)).isEqualTo(1);
            }
        }
    }
    private static void trace(Ad03TestEnvironment f,UUID id,String phase,long pid) {
        System.out.println("DEMO10 "+phase+" pid="+pid+" "+f.env.sql.queryForMap("SELECT clock_timestamp() AS db_now,b.created_at AS booking_created,b.status AS booking_status,s.active_offer_id,s.claim_owner,s.generation,s.lease_until,s.next_attempt_at,s.last_outcome,s.updated_at AS workflow_updated FROM taxido.booking b LEFT JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id WHERE b.id=?",id));
        System.out.println("DEMO10 "+phase+" offers="+f.env.sql.queryForList("SELECT id,status,created_at,expires_at,closed_at,reason_code,last_checked_at FROM taxido.dispatch_offer WHERE booking_id=? ORDER BY created_at",id)+" reservations="+f.env.sql.queryForList("SELECT status,created_at,released_at FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",id));
    }
    @Test void suspendedOldJvmCannotCommitAfterLeaseTakenByNewJvm() throws Exception {
        Path gate=Path.of("target/ad03-fence-"+UUID.randomUUID());
        try(var f=new Ad03TestEnvironment(false,"--taxido.dispatch.automatic.lease-duration=PT2S");var old=new Ad03Peer(f.env,gate)) {
            UUID id=f.booking();
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var pending=pool.submit(()->old.invoke(Map.of("operation","PROCESS","bookingId",id)));
                AutomaticOrchestrationIntegrationTest.until(()->Files.exists(Path.of(gate+".entered")));
                trace(f,id,"old-generation-paused",old.process.pid());Thread.sleep(2100);
                try(var next=new Ad03Peer(f.env)) {
                    f.gps(f.a,48.13,17.13);f.gps(f.b,48.1235,17.1235);
                    next.invoke(Map.of("operation","PROCESS","bookingId",id));assertThat(f.offers(id)).isEqualTo(1);
                    trace(f,id,"new-generation-committed",next.process.pid());
                    Files.writeString(Path.of(gate+".release"),"release");pending.get(10,TimeUnit.SECONDS);
                    assertThat(f.offers(id)).isEqualTo(1);assertThat(f.env.sql.queryForObject("SELECT generation FROM taxido.automatic_dispatch_state WHERE booking_id=?",Long.class,id)).isGreaterThanOrEqualTo(2);
                    trace(f,id,"old-generation-fenced",old.process.pid());
                }
            }
        } finally {Files.deleteIfExists(Path.of(gate+".entered"));Files.deleteIfExists(Path.of(gate+".release"));}
    }
}
