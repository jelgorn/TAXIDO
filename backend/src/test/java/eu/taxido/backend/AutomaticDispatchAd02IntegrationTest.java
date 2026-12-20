package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.*;
import eu.taxido.backend.drivers.application.DriverLocationService;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP onboarding/GPS/accept; only AD02 invocation uses a documented test-only in-process bridge. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AutomaticDispatchAd02IntegrationTest {
    MatrixHttpStub matrix;FullRideTestEnvironment env;FullRideTestEnvironment.Client admin,customer;
    Driver near,far;ClockSource clock;AutomaticDispatchEvaluation evaluation;DispatchService dispatch;BookingService bookings;GeographicDriverDiscovery geo;
    Instant refreshAt;
    record Driver(FullRideTestEnvironment.Client client,UUID id,UUID vehicle,UUID account,String email) { }
    @TestConfiguration(proxyBeanMethods=false) static class TimeConfiguration {
        @Bean @Primary ClockSource ad02Clock() {return new ClockSource();}
        @Bean static org.springframework.beans.factory.config.BeanPostProcessor mutationSpies() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                public Object postProcessBeforeInitialization(Object bean,String name) {
                    return bean instanceof eu.taxido.backend.drivers.application.DriverService || bean instanceof DriverLocationService
                            || bean instanceof eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository?org.mockito.Mockito.spy(bean):bean;
                }
            };
        }
    }
    static final class ClockSource extends Clock {
        volatile Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return this;}public Instant instant() {return now;}
    }
    @BeforeAll void start() throws Exception {
        startWith("--taxido.dispatch.automatic.gps-freshness-reserve-seconds="+Integer.getInteger("taxido.test.gps-reserve",-1));
    }
    void startWith(String... extra) throws Exception {
        startWith(TimeConfiguration.class,extra);
    }
    void startWith(Class<?> configuration,String... extra) throws Exception {
        matrix=new MatrixHttpStub();env=new FullRideTestEnvironment("ad02",configuration,
                java.util.stream.Stream.concat(java.util.stream.Stream.of(
                "--taxido.dispatch.automatic.enabled=true","--taxido.dispatch.automatic.api-key=isolated-ad02-no-access-key",
                "--taxido.dispatch.automatic.endpoint="+matrix.endpoint(),"--taxido.dispatch.automatic.isolated-test=true",
                "--taxido.drivers.location.cleanup-enabled=false"),java.util.Arrays.stream(extra)).toArray(String[]::new));
        clock=env.app.getBean(ClockSource.class);evaluation=env.app.getBean(AutomaticDispatchEvaluation.class);dispatch=env.app.getBean(DispatchService.class);
        bookings=env.app.getBean(BookingService.class);geo=env.app.getBean(GeographicDriverDiscovery.class);
        admin=env.client();admin.login(env.adminEmail);customer=env.client();customer.register("ad02-customer-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","AD02","phoneNumber","+421900000001"),201);
        near=driver("near");far=driver("far");
        refreshAt=clock.now.plusSeconds(600);
    }
    @AfterAll void stop() {if(env!=null) env.close();if(matrix!=null) matrix.close();}
    @BeforeEach void restore() throws Exception {
        matrix.response=null;matrix.status=200;matrix.beforeResponse=()->{};
        clock.now=env.sql.queryForObject("SELECT clock_timestamp()",java.sql.Timestamp.class).toInstant();
        if(!clock.now.isBefore(refreshAt)) {
            for(var client:List.of(admin,customer,near.client(),far.client())) client.call("POST","/web/auth/refresh",null,204);
            refreshAt=clock.now.plusSeconds(600);
        }
        for(UUID id:env.sql.queryForList("SELECT booking_id FROM taxido.dispatch_offer WHERE automatic AND status='OFFERED'",UUID.class)) {
            if(bookings.dispatchContext(id).orElseThrow().ready()) customer.call("POST","/bookings/"+id+"/cancel",null,200);
        }
        dispatch.reconcileBatch();
        for(var driver:List.of(near,far)) {admin.call("POST","/admin/drivers/"+driver.id()+"/approve",null,200);
            driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);}
        // The previous scenario's samples can be too recent or ahead of the reset clock.
        env.sql.update("DELETE FROM taxido.driver_current_location WHERE driver_id IN (?,?)",near.id(),far.id());
        gps(near,48.1235,17.1235,10);gps(far,48.13,17.13,10);
    }
    @Test void roadEtaSelectsFartherDriverCreatesSystemOfferThenRealDriverAccepts() throws Exception {
        // The loopback Matrix fixture models a bridge detour for the closer south-bank driver.
        env.sql.update("DELETE FROM taxido.driver_current_location WHERE driver_id IN (?,?)",near.id(),far.id());
        gps(near,48.1362,17.1060,10);gps(far,48.1452,17.1080,10);
        UUID booking=booking(48.1397,17.1049);var pickup=bookings.pickupForDispatch(booking).orElseThrow();
        assertThat(geo.nearest(pickup,5000,List.of()).stream().map(LocationSnapshot::driverId)).containsExactly(near.id(),far.id());
        long before=matrixDailyUnits();
        int calls=matrix.calls.get();
        var result=evaluateClaimed(booking);assertThat(result.status()).isEqualTo(AutomaticDispatchEvaluation.Status.CREATED);
        assertThat(matrix.calls.get()).isEqualTo(calls+1);
        assertThat(matrixDailyUnits()).isEqualTo(before+2);
        var origins=matrix.requests.getLast().get("origins");
        assertThat(origins.get(0).at("/waypoint/location/latLng/latitude").asDouble()).isEqualTo(48.1362);
        assertThat(origins.get(1).at("/waypoint/location/latLng/latitude").asDouble()).isEqualTo(48.1452);
        var receipt=result.receipt();assertThat(receipt.driverId()).isEqualTo(far.id());assertThat(receipt.vehicleId()).isEqualTo(far.vehicle());
        assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND actor_type='SYSTEM' AND actor_account_id IS NULL AND actor_driver_id IS NULL AND reason_code='OFFER_CREATED'",Integer.class,receipt.offerId())).isEqualTo(1);
        String path="/drivers/me/offers/"+receipt.offerId();
        assertThat(far.client().call("GET","/drivers/me/offers",null,200).toString()).contains(receipt.offerId().toString());
        var accepted=far.client().call("POST",path+"/accept",null,200);assertThat(accepted.get("status").asString()).isEqualTo("ASSIGNED");
        far.client().call("POST",path+"/accept",null,200);assertThat(count("dispatch_capacity_reservation",booking,"status='ACTIVE'")).isEqualTo(1);
        assertThat(customer.call("GET","/bookings/"+booking,null,200).get("status").asString()).isEqualTo("ASSIGNED");
        assertThat(env.sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success",Integer.class)).isEqualTo(69);
        complete(far,booking);
    }
    private long matrixDailyUnits() {
        return env.sql.queryForObject("""
                SELECT coalesce(sum(reserved_units),0) FROM taxido.google_usage_counter
                WHERE unit_kind='MATRIX_ELEMENT' AND period_kind='DAY'
                """,Long.class);
    }
    @Test void changedGpsDuringProviderCallRejectsEveryOldDecision() throws Exception {
        UUID booking=booking();matrix.beforeResponse=()->{try {clock.now=clock.now.plusSeconds(3);gps(near,48.124,17.124,10);gps(far,48.131,17.131,10);} catch(Exception failure) {throw new IllegalStateException(failure);}};
        var result=evaluateClaimed(booking);assertThat(result.status()).isEqualTo(AutomaticDispatchEvaluation.Status.STALE_SNAPSHOT);
        assertThat(count("dispatch_offer",booking,"true")).isZero();assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
    }
    @Test void gpsCanPassDiscoveryAndLoseReserveWhileWaitingForLocationLock() throws Exception {
        int reserve=env.app.getBean(AutomaticDispatchSettings.class).gpsFreshnessReserveSeconds();
        var time=useFixtureOfferClock();
        var locations=org.springframework.test.util.AopTestUtils.<DriverLocationService>getUltimateTargetObject(env.app.getBean(DriverLocationService.class));
        try {
            UUID booking=booking();
            clock.now=clock.now.plusSeconds(14-Math.max(reserve,0));
            var decision=decision(booking,near);
            org.mockito.Mockito.doAnswer(invocation->{
                Object locked=invocation.callRealMethod();
                clock.now=clock.now.plusSeconds(2);
                return locked;
            }).when(locations).lockForDispatch(near.id());
            if(reserve<0) {
                assertThat(dispatch.createAutomaticOffer(decision).created()).isTrue();
                // The offer carries the advanced fixture time, so close it before the database clock returns.
                customer.call("POST","/bookings/"+booking+"/cancel",null,200);
                dispatch.reconcileBatch();
                assertThat(count("dispatch_offer",booking,"status='OFFERED'")).isZero();
            } else {
                assertThatThrownBy(()->dispatch.createAutomaticOffer(decision)).isInstanceOf(DispatchException.class)
                        .extracting(failure->((DispatchException)failure).code()).isEqualTo("STALE_SNAPSHOT");
                assertThat(count("dispatch_offer",booking,"true")).isZero();
            }
        } finally {
            org.mockito.Mockito.doCallRealMethod().when(locations).lockForDispatch(near.id());
            org.mockito.Mockito.doCallRealMethod().when(time).now();
        }
    }
    @ParameterizedTest @ValueSource(strings={"OFFLINE","SUSPEND","VEHICLE","ASSIGNMENT","REASSIGNED","EXPIRED_GPS","EXPIRED_ETA","BOOKING_CANCELLED","SEARCH_DEADLINE"})
    void changedEligibilityCannotCommitOldRanking(String change) throws Exception {
        UUID booking=booking();var decision=decision(booking,near);
        switch(change) {
            case "OFFLINE" -> near.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
            case "SUSPEND" -> admin.call("POST","/admin/drivers/"+near.id()+"/suspend",Map.of("reason","Synthetic AD02"),200);
            case "VEHICLE" -> admin.call("POST","/admin/vehicles/"+near.vehicle()+"/activity",Map.of("active",false),200);
            case "ASSIGNMENT" -> admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments/current/end",null,204);
            case "REASSIGNED" -> {admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments/current/end",null,204);admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments",Map.of("vehicleId",near.vehicle()),201);}
            case "EXPIRED_GPS" -> clock.now=clock.now.plusSeconds(31);
            case "EXPIRED_ETA" -> clock.now=clock.now.plusSeconds(5);
            case "BOOKING_CANCELLED" -> customer.call("POST","/bookings/"+booking+"/cancel",null,200);
            case "SEARCH_DEADLINE" -> clock.now=clock.now.plusSeconds(1801);
        }
        try {assertThatThrownBy(()->dispatch.createAutomaticOffer(decision)).isInstanceOf(RuntimeException.class);
            assertThat(count("dispatch_offer",booking,"true")).isZero();assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();}
        finally {
            if(change.equals("VEHICLE")) admin.call("POST","/admin/vehicles/"+near.vehicle()+"/activity",Map.of("active",true),200);
            if(change.equals("ASSIGNMENT")) admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments",Map.of("vehicleId",near.vehicle()),201);
        }
    }
    @Test void invalidFleetAfterEtaCannotCreateAndGeographicRelationAlsoExcludesIt() throws Exception {
        admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments/current/end",null,204);
        String fleet=admin.call("POST","/admin/fleets",Map.of("name","Synthetic AD02"),201).get("fleetId").asString();
        admin.call("POST","/admin/fleets/"+fleet+"/activity",Map.of("active",true),200);
        String driverAffiliation=admin.call("POST","/admin/fleets/"+fleet+"/drivers",Map.of("driverId",near.id()),201).get("affiliationId").asString();
        String vehicleAffiliation=admin.call("POST","/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",near.vehicle()),201).get("affiliationId").asString();
        admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments",Map.of("vehicleId",near.vehicle()),201);
        UUID booking=booking();var decision=decision(booking,near);
        try {
            admin.call("POST","/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Synthetic outage"),200);
            assertThatThrownBy(()->dispatch.createAutomaticOffer(decision)).isInstanceOf(RuntimeException.class);
            assertThat(geo.nearest(bookings.pickupForDispatch(booking).orElseThrow(),5000,List.of())).noneMatch(c->c.driverId().equals(near.id()));
            assertThat(count("dispatch_offer",booking,"true")).isZero();assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        } finally {
            admin.call("POST","/admin/fleets/"+fleet+"/activity",Map.of("active",true),200);
            admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments/current/end",null,204);
            admin.call("POST","/fleets/"+fleet+"/drivers/"+driverAffiliation+"/end",Map.of("reason","Synthetic cleanup"),204);
            admin.call("POST","/fleets/"+fleet+"/vehicles/"+vehicleAffiliation+"/end",Map.of("reason","Synthetic cleanup"),204);
            admin.call("POST","/admin/drivers/"+near.id()+"/vehicle-assignments",Map.of("vehicleId",near.vehicle()),201);
        }
    }
    @ParameterizedTest @ValueSource(strings={"EXPIRED","REVOKED"})
    void terminalSystemPairCannotBecomeANewOffer(String terminal) throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var first=dispatch.createAutomaticOffer(decision);
        if(terminal.equals("EXPIRED")) AutomaticOrchestrationIntegrationTest.until(18,()->Boolean.TRUE.equals(
                env.sql.queryForObject("SELECT clock_timestamp()>=expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,first.offerId())));
        else near.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
        dispatch.reconcileBatch();assertThat(env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,first.offerId())).isEqualTo(terminal);
        var replay=dispatch.createAutomaticOffer(decision);assertThat(replay.offerId()).isEqualTo(first.offerId());assertThat(replay.created()).isFalse();
        assertThat(env.sql.queryForList("SELECT event_type FROM taxido.push_event WHERE offer_id=?",String.class,first.offerId()))
                .containsExactlyInAnyOrder("OFFER_AVAILABLE","OFFER_UNAVAILABLE");
        assertThat(replay.createdAt()).isEqualTo(first.createdAt());assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
        assertThat(count("dispatch_offer",booking,"true")).isEqualTo(1);assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
    }
    @Test void acceptAgainstNewCreateKeepsCapacityUniqueAcrossBookings() throws Exception {
        var time=useFixtureOfferClock();
        try {
        UUID target=booking();var decision=decision(target,near);UUID busy=booking();
        String offered=dispatch.createAutomaticOffer(decision(busy,near)).offerId().toString();
        var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var create=pool.submit(()->{start.await();try {return dispatch.createAutomaticOffer(decision).created();} catch(DispatchException conflict) {assertThat(conflict.code()).isEqualTo("CAPACITY_UNAVAILABLE");return false;}});
            var accept=pool.submit(()->{start.await();return near.client().call("POST","/drivers/me/offers/"+offered+"/accept",null,200);});start.countDown();
            boolean created=create.get(10,TimeUnit.SECONDS);accept.get(10,TimeUnit.SECONDS);
            assertThat(count("dispatch_offer",target,"true")).isEqualTo(created?1:0);assertThat(count("dispatch_capacity_reservation",target,"true")).isZero();
        }
        assertThat(count("dispatch_capacity_reservation",busy,"status='ACTIVE'")).isEqualTo(1);complete(near,busy);
        } finally {org.mockito.Mockito.doCallRealMethod().when(time).now();}
    }
    @Test void reservedCapacityAfterEtaIsDeniedAndOriginalRideIsUnaffected() throws Exception {
        var time=useFixtureOfferClock();
        try {
        UUID target=booking();var old=decision(target,near);UUID busy=booking();
        var offer=dispatch.createAutomaticOffer(decision(busy,near));
        near.client().call("POST","/drivers/me/offers/"+offer.offerId()+"/accept",null,200);
        assertThatThrownBy(()->dispatch.createAutomaticOffer(old)).isInstanceOf(DispatchException.class).extracting(e->((DispatchException)e).code()).isEqualTo("CAPACITY_UNAVAILABLE");
        assertThat(count("dispatch_offer",target,"true")).isZero();assertThat(count("dispatch_capacity_reservation",busy,"status='ACTIVE'")).isEqualTo(1);complete(near,busy);
        } finally {org.mockito.Mockito.doCallRealMethod().when(time).now();}
    }
    private eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository useFixtureOfferClock() {
        var time=org.springframework.test.util.AopTestUtils.<eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository>getUltimateTargetObject(
                env.app.getBean(eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository.class));
        org.mockito.Mockito.doAnswer(invocation->clock.instant()).when(time).now();
        return time;
    }
    @Test void historicalManualOfferIsReadableButCannotBeCreatedByRuntimeAcceptedOrReenrolled() throws Exception {
        UUID booking=booking();
        var candidate=env.app.getBean(eu.taxido.backend.drivers.application.DriverService.class).dispatchCandidate(near.id());
        var runtime=env.app.getBean(JdbcTemplate.class);
        assertThatThrownBy(()->HistoricalRideFixture.offer(runtime,booking,candidate,clock.now))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .satisfies(failure->assertThat(failure.getCause()).hasMessageContaining("Manual dispatch has been retired"));
        UUID offer=HistoricalRideFixture.offer(env.sql,booking,candidate,clock.now);
        var path="/drivers/me/offers/"+offer;
        assertThat(near.client().call("GET",path,null,200).get("actionable").asBoolean()).isFalse();
        near.client().call("POST",path+"/accept",null,409);
        near.client().call("POST",path+"/decline",null,409);
        assertThat(env.app.getBean(AutomaticDispatchCoordination.class).claim(booking)).isEmpty();
        assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        assertThat(count("dispatch_offer",booking,"NOT automatic")).isEqualTo(1);
    }
    @Test void pendingAutomaticOfferHoldsCapacityUntilDecline() throws Exception {
        UUID first=booking(),next=booking();
        var decision=decision(next,near);
        var held=dispatch.createAutomaticOffer(decision(first,near));
        assertThat(geo.nearest(bookings.pickupForDispatch(next).orElseThrow(),5000,List.of())).extracting(LocationSnapshot::driverId).doesNotContain(near.id());
        assertThatThrownBy(()->dispatch.createAutomaticOffer(decision)).isInstanceOf(DispatchException.class)
                .extracting(e->((DispatchException)e).code()).isEqualTo("CAPACITY_UNAVAILABLE");
        near.client().call("POST","/drivers/me/offers/"+held.offerId()+"/decline",null,200);
        assertThat(dispatch.createAutomaticOffer(decision).created()).isTrue();
        assertThat(count("dispatch_capacity_reservation",next,"true")).isZero();
    }
    @Test void permanentPairReplaySurvivesDeclineAndGpsExpiryWithoutNewAudit() throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var first=dispatch.createAutomaticOffer(decision);
        near.client().call("POST","/drivers/me/offers/"+first.offerId()+"/decline",null,200);clock.now=clock.now.plusSeconds(31);
        near.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
        var replay=dispatch.createAutomaticOffer(decision);assertThat(replay.created()).isFalse();assertThat(replay.offerId()).isEqualTo(first.offerId());
        assertThat(replay.vehicleId()).isEqualTo(first.vehicleId());assertThat(replay.createdAt()).isEqualTo(first.createdAt());assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
        assertThat(count("dispatch_offer",booking,"true")).isEqualTo(1);assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND previous_state IS NULL",Integer.class,first.offerId())).isEqualTo(1);
    }
    @Test void twoSystemCreatesSerializeToOneImmutablePair() throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(()->{start.await();return dispatch.createAutomaticOffer(decision);});var b=pool.submit(()->{start.await();return dispatch.createAutomaticOffer(decision);});start.countDown();
            var first=a.get(10,TimeUnit.SECONDS);var second=b.get(10,TimeUnit.SECONDS);assertThat(first.offerId()).isEqualTo(second.offerId());assertThat(first.created()).isNotEqualTo(second.created());
        }
        assertThat(count("dispatch_offer",booking,"true")).isEqualTo(1);assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
    }
    @Test void removedAdminCreateCannotRaceAutomaticOfferCreation() throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(()->{start.await();return dispatch.createAutomaticOffer(decision);});
            var b=pool.submit(()->{start.await();return admin.send("POST","/admin/dispatch/offers",Map.of("bookingId",booking,"driverId",near.id()),null,false);});start.countDown();
            var first=a.get(10,TimeUnit.SECONDS);var response=b.get(10,TimeUnit.SECONDS);assertThat(response.statusCode()).isEqualTo(404);
            assertThat(first.created()).isTrue();
        }
        assertThat(count("dispatch_offer",booking,"true")).isEqualTo(1);assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.previous_state IS NULL",Integer.class,booking)).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"TIME"})
    void realPostgresLockWaitRevalidatesChanges(String change) throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var locked=new CountDownLatch(1);var release=new CountDownLatch(1);
        var tx=new TransactionTemplate(env.app.getBean(PlatformTransactionManager.class));var runtime=env.app.getBean(JdbcTemplate.class);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var blocker=pool.submit(()->tx.execute(status->{
                runtime.queryForList("SELECT id FROM taxido.identity_account WHERE id=? FOR NO KEY UPDATE",near.account());
                locked.countDown();await(release);return null;
            }));assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            var command=pool.submit(()->dispatch.createAutomaticOffer(decision));waitBlocked();
            if(change.equals("TIME")) clock.now=clock.now.plusSeconds(31);
            release.countDown();blocker.get(10,TimeUnit.SECONDS);
            assertThatThrownBy(()->command.get(10,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
            assertThat(count("dispatch_offer",booking,"true")).isZero();
            assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        } finally {release.countDown();}
    }
    @Test void actualRetentionDeleteSerializesWithSystemSnapshotLock() throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var deleted=new CountDownLatch(1);var release=new CountDownLatch(1);
        var target=org.springframework.test.util.AopTestUtils.<DriverLocationService>getUltimateTargetObject(env.app.getBean(DriverLocationService.class));
        org.mockito.Mockito.doAnswer(invocation->{var result=invocation.callRealMethod();deleted.countDown();await(release);return result;}).when(target).removeExpiredBatch();
        clock.now=clock.now.plusSeconds(301);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var cleanup=pool.submit(()->env.app.getBean(DriverLocationService.class).removeExpiredBatch());assertThat(deleted.await(10,TimeUnit.SECONDS)).isTrue();
            var command=pool.submit(()->dispatch.createAutomaticOffer(decision));waitBlocked();release.countDown();assertThat(cleanup.get(10,TimeUnit.SECONDS)).isEqualTo(2);
            assertThatThrownBy(()->command.get(10,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
            assertThat(count("dispatch_offer",booking,"true")).isZero();assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        } finally {release.countDown();org.mockito.Mockito.reset(target);}
    }
    @ParameterizedTest @ValueSource(strings={"GPS","OFFLINE","SUSPEND"})
    void actualHttpWriterCommitsWhileSystemWaitsAndOldDecisionIsRejected(String change) throws Exception {
        UUID booking=booking();var decision=decision(booking,near);var mutated=new CountDownLatch(1);var release=new CountDownLatch(1);
        var driverTarget=org.springframework.test.util.AopTestUtils.<eu.taxido.backend.drivers.application.DriverService>getUltimateTargetObject(env.app.getBean(eu.taxido.backend.drivers.application.DriverService.class));
        var locationTarget=org.springframework.test.util.AopTestUtils.<DriverLocationService>getUltimateTargetObject(env.app.getBean(DriverLocationService.class));
        org.mockito.stubbing.Answer<Object> hold=invocation->{var result=invocation.callRealMethod();mutated.countDown();await(release);return result;};
        if(change.equals("GPS")) org.mockito.Mockito.doAnswer(hold).when(locationTarget).update(org.mockito.ArgumentMatchers.anyDouble(),org.mockito.ArgumentMatchers.anyDouble(),org.mockito.ArgumentMatchers.anyDouble(),org.mockito.ArgumentMatchers.any());
        if(change.equals("OFFLINE")) org.mockito.Mockito.doAnswer(hold).when(driverTarget).setOwnOnline(false);
        if(change.equals("SUSPEND")) org.mockito.Mockito.doAnswer(hold).when(driverTarget).suspend(org.mockito.ArgumentMatchers.eq(near.id()),org.mockito.ArgumentMatchers.anyString());
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var writer=pool.submit(()->{
                if(change.equals("GPS")) {clock.now=clock.now.plusSeconds(3);gps(near,48.125,17.125,10);}
                if(change.equals("OFFLINE")) near.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
                if(change.equals("SUSPEND")) admin.call("POST","/admin/drivers/"+near.id()+"/suspend",Map.of("reason","Synthetic AD02 race"),200);
                return true;
            });assertThat(mutated.await(10,TimeUnit.SECONDS)).isTrue();
            var command=pool.submit(()->dispatch.createAutomaticOffer(decision));waitBlocked();release.countDown();writer.get(10,TimeUnit.SECONDS);
            assertThatThrownBy(()->command.get(10,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
            assertThat(count("dispatch_offer",booking,"true")).isZero();assertThat(count("dispatch_capacity_reservation",booking,"true")).isZero();
        } finally {release.countDown();org.mockito.Mockito.reset(driverTarget,locationTarget);}
    }
    void waitBlocked() throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(System.nanoTime()<until) {if(env.sql.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND cardinality(pg_blocking_pids(pid))>0",Integer.class)>0) return;Thread.sleep(10);}
        throw new AssertionError("Expected an actual PostgreSQL lock wait");
    }
    static void await(CountDownLatch latch) {try {if(!latch.await(4,TimeUnit.SECONDS)) throw new AssertionError("Test lock release deadline");} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}}
    AutomaticOfferDecision decision(UUID booking,Driver driver) {
        var pickup=bookings.pickupForDispatch(booking).orElseThrow();var origin=geo.nearest(pickup,5000,List.of()).stream().filter(c->c.driverId().equals(driver.id())).findFirst().orElseThrow();
        // These tests exercise legacy offer invariants without creating an orchestrator workflow.
        var eta=new Eta(pickup,origin,"GOOGLE",Outcome.SUCCESS,java.math.BigDecimal.valueOf(90),1000,
                clock.now,clock.now.plusSeconds(5));
        return AutomaticOfferTestBridge.decision(eta);
    }
    Driver driver(String name) throws Exception {
        var client=env.client();UUID account=client.register("ad02-driver-"+name+"-"+env.suffix+"@example.test");
        UUID id=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber","AD02"+name.toUpperCase(),"brand","Synthetic","model","AD02","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);client.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        return new Driver(client,id,vehicle,account,"ad02-driver-"+name+"-"+env.suffix+"@example.test");
    }
    void gps(Driver driver,double lat,double lng,double accuracy) throws Exception {driver.client().call("PUT","/drivers/me/location",Map.of("latitude",lat,"longitude",lng,"accuracyMeters",accuracy,"observedAt",clock.now),200);}
    AutomaticDispatchEvaluation.Result evaluateClaimed(UUID booking) {
        var coordination=env.app.getBean(AutomaticDispatchCoordination.class);
        var claim=coordination.claim(booking).orElseThrow();
        assertThat(dispatch.prepareAutomatic(claim)).isTrue();
        return evaluation.evaluate(claim);
    }
    UUID booking() throws Exception {
        return booking(48.123456,17.123456);
    }
    UUID booking(double latitude,double longitude) throws Exception {
        var quote=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",latitude,"longitude",longitude),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201);
        return UUID.fromString(customer.cardBooking(quote.get("quoteId").asString(),UUID.randomUUID().toString()).get("bookingId").asString());
    }
    void complete(Driver driver,UUID booking) throws Exception {
        Instant acceptedAt=env.sql.queryForObject("SELECT created_at FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",
                java.sql.Timestamp.class,booking).toInstant();
        if(clock.now.isBefore(acceptedAt)) clock.now=acceptedAt;
        for(String action:List.of("arrive","start","complete")) driver.client().call("POST","/drivers/me/bookings/"+booking+"/"+action,ArrivalFixture.body(action,null),200);
    }
    int count(String table,UUID booking,String where) {return env.sql.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE booking_id=? AND "+where,Integer.class,booking);}
}
