package eu.taxido.backend.realtime.application;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import eu.taxido.backend.identity.application.IdentityAccountAccess;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RealtimeTransportTest {
    private static final String ORIGINAL_LATITUDE = "\"latitude\":48.0,";
    private static final String UPDATED_LATITUDE = "\"latitude\":49.0,";

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"logout","epoch","owner","in-flight","ride-ended","expired","latest","disconnect","protected-before-admission","protected-after-admission"})
    void connectorHandsOffPrefixBeforeEachAdmission(String change,@org.junit.jupiter.api.io.TempDir java.nio.file.Path base)
            throws Exception {
        boolean protectedTracking=change.startsWith("protected-");
        boolean tracking=protectedTracking || Set.of("ride-ended","expired","latest").contains(change);
        boolean disconnect=change.equals("disconnect");
        var connections=new ConcurrentLinkedQueue<String>();
        var firstRequestComplete=new CountDownLatch(1);
        var servletFailure=new AtomicReference<Exception>();
        try(var fixture=new Fixture(10000)) {
            var scope=fixture.scope("wire",tracking?0:2,tracking?RealtimeReplay.Role.CUSTOMER:RealtimeReplay.Role.DRIVER);
            UUID booking=tracking?UUID.randomUUID():null;
            var event=fixture.event(scope);
            when(fixture.replay.read(scope,fixture.epoch,0,2)).thenReturn(new RealtimeReplay.Page(
                    RealtimeReplay.ReplayStatus.OK,List.of(event,event),false));
            var now=Instant.now();
            var sample=new RealtimeDispatchAccess.Location(48,17,5,now,now.plusSeconds(60));
            if (tracking) when(fixture.dispatch.latestTracking(booking)).thenReturn(sample);
            var trackingGeneration=new java.util.concurrent.atomic.AtomicLong(1);
            if (protectedTracking) {
                when(fixture.dispatch.requireTracking(booking)).thenReturn(
                        new RealtimeDispatchAccess.Tracking(1,sample.expiresAt(),null));
                when(fixture.dispatch.trackingStates(List.of(booking))).thenAnswer(call->
                        Map.of(booking,new RealtimeDispatchAccess.TrackingState(trackingGeneration.get(),now,sample.expiresAt())));
                when(fixture.dispatch.tracking(booking)).thenAnswer(call->
                        new RealtimeDispatchAccess.Tracking(trackingGeneration.get(),sample.expiresAt(),sample));
            }
            var release=new CountDownLatch(1);
            var currentEpoch=new AtomicBoolean(true);
            var captureBeforePause=new AtomicBoolean(Set.of("in-flight","protected-after-admission").contains(change));
            var admittedFrame=new CountDownLatch(1);
            doAnswer(call->{
                java.util.function.Supplier<?> payload=call.getArgument(2);
                if (captureBeforePause.compareAndSet(true,false)) {
                    var admitted=new RealtimeReplay.Admission<>(RealtimeReplay.Grant.ALLOWED,payload.get());
                    admittedFrame.countDown();
                    if (!release.await(8,TimeUnit.SECONDS)) throw new AssertionError("In-flight frame not released");
                    return admitted;
                }
                if (!release.await(8,TimeUnit.SECONDS)) throw new AssertionError("Client did not observe prefix");
                if (!currentEpoch.get()) return new RealtimeReplay.Admission<>(RealtimeReplay.Grant.POLICY,null);
                if (!fixture.sessions.contains(scope.identityScope())) return new RealtimeReplay.Admission<>(RealtimeReplay.Grant.SESSION,null);
                return new RealtimeReplay.Admission<>(RealtimeReplay.Grant.ALLOWED,payload.get());
            }).when(fixture.replay).admitFrame(any(),any(),any());
            var tomcat=new org.apache.catalina.startup.Tomcat();
            tomcat.setBaseDir(base.toString());
            tomcat.setPort(0);
            tomcat.getConnector().setProperty("address","127.0.0.1");
            var context=tomcat.addContext("",base.toString());
            var servlet=org.apache.catalina.startup.Tomcat.addServlet(context,"stream",new jakarta.servlet.http.HttpServlet() {
                @Override protected void doGet(HttpServletRequest request,HttpServletResponse response) throws java.io.IOException {
                    if (disconnect) {
                        boolean first=connections.isEmpty();
                        connections.add(request.getServletConnection().getConnectionId());
                        if (first) request=new HttpServletRequestWrapper(request) {
                            @Override public AsyncContext startAsync() {
                                var async=super.startAsync();
                                async.addListener(new AsyncListener() {
                                    @Override public void onComplete(AsyncEvent event) {firstRequestComplete.countDown();}
                                    @Override public void onTimeout(AsyncEvent event) { }
                                    @Override public void onError(AsyncEvent event) { }
                                    @Override public void onStartAsync(AsyncEvent event) { }
                                });
                                return async;
                            }
                        };
                    }
                    try {
                        fixture.delivery.open(scope.role(),request.getHeader("Last-Event-ID"),booking,request,response);
                    } catch (java.io.IOException | RuntimeException error) {
                        servletFailure.set(error);
                        throw error;
                    }
                }
            });
            servlet.setAsyncSupported(true);
            context.addServletMappingDecoded("/stream","stream");
            try {
                tomcat.start();
                var url=java.net.URI.create("http://127.0.0.1:"+tomcat.getConnector().getLocalPort()+"/stream");
                var connection=(java.net.HttpURLConnection)url.toURL().openConnection();
                connection.setRequestProperty("Last-Event-ID","wire");
                // This probe must close the original TCP connection before opening a fresh one.
                if (disconnect) connection.setRequestProperty("Connection","close");
                connection.setReadTimeout(5000);
                try(var body=connection.getInputStream()) {
                    // Heartbeats can precede discovery of the durable head.
                    var reader=new java.io.BufferedReader(new java.io.InputStreamReader(body,StandardCharsets.UTF_8));
                    if (protectedTracking) org.springframework.test.util.ReflectionTestUtils.invokeMethod(fixture.delivery,"recover",true);
                    int initial=reader.read();
                    while (initial==':') {
                        assertThat(reader.readLine()).isEqualTo(" heartbeat");
                        assertThat(reader.readLine()).isEmpty();
                        initial=reader.read();
                    }
                    assertThat(initial).isEqualTo((int)'e');
                    for (char c:"vent:".toCharArray()) assertThat(reader.read()).isEqualTo((int)c);
                    switch (change) {
                        case "logout" -> fixture.sessions.remove(scope.identityScope());
                        case "in-flight" -> {
                            assertThat(admittedFrame.await(2,TimeUnit.SECONDS)).isTrue();
                            fixture.sessions.remove(scope.identityScope());
                        }
                        case "epoch" -> currentEpoch.set(false);
                        case "owner" -> when(fixture.projections.owns(scope.role(),event)).thenReturn(false);
                        case "protected-before-admission","protected-after-admission" -> {
                            if (change.equals("protected-after-admission")) assertThat(admittedFrame.await(2,TimeUnit.SECONDS)).isTrue();
                            trackingGeneration.incrementAndGet();
                            if (change.equals("protected-after-admission")) {
                                org.awaitility.Awaitility.await().atMost(4,TimeUnit.SECONDS).until(()->{
                                    org.springframework.test.util.ReflectionTestUtils.invokeMethod(fixture.delivery,"recover",true);
                                    return fixture.metrics.counter("taxido.realtime.tracking","outcome","invalidated").count()==1;
                                });
                            }
                        }
                        case "ride-ended" -> when(fixture.dispatch.latestTracking(booking)).thenReturn(null);
                        case "expired" -> when(fixture.dispatch.latestTracking(booking)).thenReturn(
                                new RealtimeDispatchAccess.Location(48,17,5,now.minusSeconds(90),now.minusSeconds(1)));
                        case "latest" -> when(fixture.dispatch.latestTracking(booking)).thenReturn(
                                new RealtimeDispatchAccess.Location(49,17,5,now.plusSeconds(1),now.plusSeconds(60)));
                        case "disconnect" -> {
                            long retryAt=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(100);
                            connection.disconnect();
                            release.countDown();
                            assertThat(firstRequestComplete.await(6,TimeUnit.SECONDS))
                                    .as("Tomcat completed the original async request").isTrue();
                            org.awaitility.Awaitility.await().atMost(6,TimeUnit.SECONDS).until(()->
                                    System.nanoTime()>=retryAt && fixture.metrics.get("taxido.realtime.connections").gauge().value()==0);
                            fixture.writers().submit(()->{}).get(5,TimeUnit.SECONDS);
                            var reconnect=(java.net.HttpURLConnection)url.toURL().openConnection();
                            reconnect.setRequestProperty("Last-Event-ID","wire");
                            reconnect.setRequestProperty("Connection","close");
                            reconnect.setReadTimeout(5000);
                            try {
                                int status=reconnect.getResponseCode();
                                if (status!=200) throw new AssertionError("Reconnect returned HTTP "+status,servletFailure.get());
                                try (var resumed=new java.io.BufferedReader(new java.io.InputStreamReader(
                                        reconnect.getInputStream(),StandardCharsets.UTF_8))) {
                                    String line;
                                    do {line=resumed.readLine();} while (line!=null && (line.isEmpty() || line.startsWith(":")));
                                    assertThat(line).isEqualTo("event: readiness.changed");
                                    assertThat(resumed.readLine()).isEqualTo("id: stored-cursor");
                                    assertThat(resumed.readLine()).contains(event.eventId().toString());
                                    assertThat(resumed.readLine()).isEmpty();
                                    assertThat(connections).hasSize(2).doesNotHaveDuplicates();
                                }
                            } finally {
                                reconnect.disconnect();
                            }
                            return;
                        }
                    }
                    release.countDown();
                    switch (change) {
                        case "logout","epoch" -> assertThat(reader.read()).isEqualTo(-1);
                        case "protected-before-admission","protected-after-admission" -> {
                            if (change.equals("protected-after-admission")) {
                                assertThat(reader.readLine()).isEqualTo(" location.latest");
                                assertThat(reader.readLine()).startsWith("data: ").contains(ORIGINAL_LATITUDE);
                                assertThat(reader.readLine()).isEmpty();
                                assertThat(reader.readLine()).isEqualTo("event: resync-required");
                            } else assertThat(reader.readLine()).isEqualTo(" resync-required");
                            assertThat(reader.readLine()).isEqualTo("data: {\"code\":\"RESYNC_REQUIRED\"}");
                            assertThat(reader.readLine()).isEmpty();
                            assertThat(reader.read()).isEqualTo(-1);
                        }
                        case "ride-ended","expired" -> {
                            assertThat(reader.readLine()).isEmpty();
                            assertThat(reader.readLine()).isEmpty();
                        }
                        case "latest" -> {
                            assertThat(reader.readLine()).isEqualTo(" location.latest");
                            assertThat(reader.readLine()).startsWith("data: ").contains(UPDATED_LATITUDE).doesNotContain(ORIGINAL_LATITUDE);
                            assertThat(reader.readLine()).isEmpty();
                        }
                        case "owner" -> {
                            assertThat(reader.readLine()).isEqualTo(" resync-required");
                            assertThat(reader.readLine()).contains("RESYNC_REQUIRED");
                            assertThat(reader.readLine()).isEmpty();
                            assertThat(reader.read()).isEqualTo(-1);
                        }
                        case "in-flight" -> {
                            assertThat(reader.readLine()).isEqualTo(" readiness.changed");
                            assertThat(reader.readLine()).isEqualTo("id: stored-cursor");
                            assertThat(reader.readLine()).startsWith("data: ");
                            assertThat(reader.readLine()).isEmpty();
                            assertThat(reader.readLine()).isEqualTo("event:");
                            assertThat(reader.read()).isEqualTo(-1);
                        }
                    }
                }
            } finally {
                release.countDown();
                try {
                    fixture.delivery.stop();
                    assertThat(fixture.writers().awaitTermination(5,TimeUnit.SECONDS)).isTrue();
                } finally {
                    tomcat.stop();
                    tomcat.destroy();
                }
            }
        }
    }

    @Test
    void revocationBeforeAdmissionPreventsTheQueuedWrite() throws Exception {
        try(var fixture=new Fixture(1000)) {
            var scope=fixture.scope("queued",1);
            fixture.event(scope);
            var stream=fixture.open(scope.role(),"queued",null,new Output(true,true));
            assertThat(stream.output.prefix.await(5,TimeUnit.SECONDS)).isTrue();
            fixture.sessions.remove(scope.identityScope());
            stream.output.resume();
            assertThat(stream.closed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(stream.output.body()).doesNotContain("readiness.changed","id: ");
            assertThat(fixture.metrics.get("taxido.realtime.disconnect").tag("outcome","REVOKED").counter().count()).isEqualTo(1);
        }
    }

    @Test
    void admittedWriteCanFinishButTheNextEventNeedsANewAdmission() throws Exception {
        try(var fixture=new Fixture(5000)) {
            var scope=fixture.scope("in-flight",2);
            var event=fixture.event(scope);
            when(fixture.replay.read(scope,fixture.epoch,0,2)).thenReturn(new RealtimeReplay.Page(
                    RealtimeReplay.ReplayStatus.OK,List.of(event,event),false));
            var output=new Output(true,false);
            output.pausePayload=true;
            var stream=fixture.open(scope.role(),"in-flight",null,output);
            try {
                assertThat(output.writing.await(5,TimeUnit.SECONDS)).isTrue();
                fixture.sessions.remove(scope.identityScope());
            } finally {
                output.finish.countDown();
            }
            assertThat(stream.closed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(output.body().split("id: stored-cursor",-1)).hasSize(2);
        }
    }

    @Test
    void asyncCompletionWaitsForInProgressServletWrite() throws Exception {
        try(var fixture=new Fixture(10000)) {
            var scope=fixture.scope("complete",1);
            fixture.event(scope);
            var output=new Output(true,false);
            output.pausePayload=true;
            var stream=fixture.open(scope.role(),"complete",null,output);
            var listener=org.mockito.ArgumentCaptor.forClass(AsyncListener.class);
            verify(stream.context).addListener(listener.capture());
            var completed=new CountDownLatch(1);
            var callback=Thread.ofPlatform().daemon().unstarted(()->{
                try {
                    listener.getValue().onComplete(new AsyncEvent(stream.context));
                    completed.countDown();
                } catch (java.io.IOException error) {
                    throw new java.io.UncheckedIOException(error);
                }
            });
            try {
                assertThat(output.writing.await(5,TimeUnit.SECONDS)).isTrue();
                callback.start();
                org.awaitility.Awaitility.await().atMost(5,TimeUnit.SECONDS)
                        .until(()->callback.getState()==Thread.State.BLOCKED || completed.getCount()==0);
                assertThat(completed.getCount()).isEqualTo(1);
            } finally {
                output.finish.countDown();
            }
            assertThat(completed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(fixture.metrics.get("taxido.realtime.connections").gauge().value()).isZero();
            verify(stream.context,never()).complete();
        }
    }

    @Test
    void losingOwnershipWhileTheStreamIsNotWritableSendsOnlyResync() throws Exception {
        try(var fixture=new Fixture(5000)) {
            var scope=fixture.scope("owner",1);
            var event=fixture.event(scope);
            var stream=fixture.open(scope.role(),"owner",null,new Output(true,true));
            assertThat(stream.output.prefix.await(5,TimeUnit.SECONDS)).isTrue();
            when(fixture.projections.owns(scope.role(),event)).thenReturn(false);
            stream.output.resume();
            assertThat(stream.closed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(stream.output.body()).contains("event: resync-required").doesNotContain("readiness.changed","id: ");
        }
    }

    @Test
    void repeatedLatestValueDoesNotEmitOrAdvanceDurableCursor() throws Exception {
        try(var fixture=new Fixture(5000)) {
            var scope=fixture.scope("coalesce",0,RealtimeReplay.Role.CUSTOMER);
            var booking=UUID.randomUUID();
            var now=Instant.now();
            var first=new RealtimeDispatchAccess.Location(48,17,5,now,now.plusSeconds(60));
            var later=new RealtimeDispatchAccess.Location(49,17,5,now.plusSeconds(1),now.plusSeconds(60));
            // First poll and admission see the first sample. The next poll sees it again.
            when(fixture.dispatch.latestTracking(booking)).thenReturn(first,first,first,later);
            var stream=fixture.open(scope.role(),"coalesce",booking,new Output(true,false));
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(8))
                    .until(()->stream.output.body().contains(UPDATED_LATITUDE));
            assertThat(stream.output.body().split("event: location.latest",-1)).hasSize(3);
            assertThat(stream.output.body()).doesNotContain("id: ");
            verify(fixture.replay,never()).read(any(),any(),anyLong(),anyInt());
        }
    }

    @Test
    void backlogObservedDuringGpsReadWinsTheNextFrame() throws Exception {
        try(var fixture=new Fixture(5000)) {
            var scope=fixture.scope("priority",0,RealtimeReplay.Role.CUSTOMER);
            var booking=UUID.randomUUID();
            var event=fixture.event(scope);
            var now=Instant.now();
            when(fixture.dispatch.latestTracking(booking)).thenAnswer(invocation->{
                fixture.heads.put(scope.audience(),1L);
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(fixture.delivery,"recover",false);
                return new RealtimeDispatchAccess.Location(48,17,5,now,now.plusSeconds(60));
            });
            var stream=fixture.open(scope.role(),"priority",booking,new Output(true,false));
            assertThat(stream.output.payload.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(stream.output.body()).contains("id: "+event.cursor()).doesNotContain("location.latest");
        }
    }

    @Test
    void trackingRechecksTheAuthorizedLatestSampleAfterBackpressure() throws Exception {
        for (String change:List.of("ride-ended","sample-expired","session-ended","new-sample")) {
            try(var fixture=new Fixture(5000)) {
                String token="tracking";
                var scope=fixture.scope(token,0,RealtimeReplay.Role.CUSTOMER);
                UUID booking=UUID.randomUUID();
                var now=Instant.now();
                var sample=new RealtimeDispatchAccess.Location(48,17,5,now,now.plusSeconds(60));
                when(fixture.dispatch.latestTracking(booking)).thenReturn(sample);
                var stream=fixture.open(scope.role(),token,booking,new Output(true,true));
                assertThat(stream.output.prefix.await(5,TimeUnit.SECONDS)).isTrue();
                switch (change) {
                    case "ride-ended" -> when(fixture.dispatch.latestTracking(booking)).thenReturn(null);
                    case "sample-expired" -> when(fixture.dispatch.latestTracking(booking)).thenReturn(
                            new RealtimeDispatchAccess.Location(48,17,5,now.minusSeconds(90),now.minusSeconds(1)));
                    case "session-ended" -> fixture.sessions.remove(scope.identityScope());
                    case "new-sample" -> when(fixture.dispatch.latestTracking(booking)).thenReturn(
                            new RealtimeDispatchAccess.Location(49,17,5,now.plusSeconds(1),now.plusSeconds(60)));
                }
                stream.output.resume();
                if (change.equals("session-ended")) {
                    assertThat(stream.closed.await(5,TimeUnit.SECONDS)).isTrue();
                } else {
                    assertThat(stream.output.payload.await(5,TimeUnit.SECONDS)).isTrue();
                }
                if (change.equals("new-sample")) {
                    assertThat(stream.output.body()).contains("event: location.latest",UPDATED_LATITUDE)
                            .doesNotContain(ORIGINAL_LATITUDE,"id: ");
                } else {
                    assertThat(stream.output.body()).doesNotContain("location.latest","latitude","id: ");
                }
            }
        }
    }

    @Test
    void protectedTrackingRevocationTakesTheNextFrameBoundaryDespiteBacklog() throws Exception {
        try(var fixture=new Fixture(5000)) {
            var scope=fixture.scope("backlogged",Long.MAX_VALUE,RealtimeReplay.Role.CUSTOMER);
            fixture.event(scope);
            UUID booking=UUID.randomUUID();
            when(fixture.dispatch.requireTracking(booking)).thenReturn(new RealtimeDispatchAccess.Tracking(7,Instant.now().plusSeconds(45),null));
            when(fixture.dispatch.trackingStates(List.of(booking))).thenReturn(Map.of());
            var stream=fixture.open(scope.role(),"backlogged",booking,new Output(true,true));
            assertThat(stream.output.prefix.await(5,TimeUnit.SECONDS)).isTrue();
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(fixture.delivery,"recover",true);
            stream.output.resume();
            assertThat(stream.closed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(stream.output.body().replace(": heartbeat\n\n","")).isEqualTo("event: resync-required\ndata: {\"code\":\"RESYNC_REQUIRED\"}\n\n");
            verify(fixture.dispatch,never()).tracking(any());
        }
    }

    @Test
    void protectedTrackingInvalidationClosesBlockedWriterWithoutASecondFrame() throws Exception {
        try(var fixture=new Fixture(600)) {
            var scope=fixture.scope("blocked-tracking",Long.MAX_VALUE,RealtimeReplay.Role.CUSTOMER);
            fixture.event(scope);
            UUID booking=UUID.randomUUID();
            when(fixture.dispatch.requireTracking(booking)).thenReturn(new RealtimeDispatchAccess.Tracking(7,Instant.now().plusSeconds(45),null));
            when(fixture.dispatch.trackingStates(List.of(booking))).thenReturn(Map.of());
            var stream=fixture.open(scope.role(),"blocked-tracking",booking,new Output(true,true));
            assertThat(stream.output.prefix.await(5,TimeUnit.SECONDS)).isTrue();
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(fixture.delivery,"recover",true);
            assertThat(stream.closed.await(3,TimeUnit.SECONDS)).isTrue();
            assertThat(stream.output.body().replace(": heartbeat\n\n","")).isEqualTo("event:");
            assertThat(fixture.metrics.get("taxido.realtime.tracking.close").tag("reason","SLOW").timer().count()).isOne();
            verify(fixture.dispatch,never()).tracking(any());
        }
    }

    @Test
    void stalledSocketTimesOutAndHeartbeatOnAnotherStreamUsesNoReplayOrSessionGrant() throws Exception {
        try(var fixture=new Fixture(200)) {
            fixture.scope("slow",0);
            fixture.scope("healthy",0);
            var slow=fixture.open("slow",false);
            var healthy=fixture.open("healthy",true);
            assertThat(healthy.output.heartbeats.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(slow.closed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(healthy.closed.getCount()).isEqualTo(1);
            verify(fixture.replay,never()).read(any(),any(),anyLong(),anyInt());
            verify(fixture.replay,never()).admitFrame(any(),any(),any());
            assertThat(fixture.metrics.get("taxido.realtime.disconnect").tag("outcome","SLOW").counter().count()).isEqualTo(1);
        }
    }

    @Test
    void executorOverflowClosesOnlyTheRejectedStreamAndShutdownClosesQueuedWork() throws Exception {
        var rejecting=new CountDownLatch(1);
        var finishRejection=new CountDownLatch(1);
        var firstRejection=new AtomicBoolean(true);
        var metrics=spy(new SimpleMeterRegistry());
        doAnswer(invocation->{
            if (firstRejection.compareAndSet(true,false)) {
                rejecting.countDown();
                assertThat(finishRejection.await(5,TimeUnit.SECONDS)).isTrue();
            }
            return invocation.callRealMethod();
        }).when(metrics).counter("taxido.realtime.queue.overflow","outcome","executor");
        try(var callbacks=Executors.newSingleThreadExecutor();var fixture=new Fixture(10000,1,metrics)) {
            var scope=fixture.scope("in-flight",1);
            fixture.scope("queued",0);
            fixture.scope("overflow",0);
            var event=fixture.event(scope);
            var preparing=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            when(fixture.projections.owns(scope.role(),event)).thenAnswer(invocation->{
                preparing.countDown();
                try {
                    assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();
                    return true;
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            });
            var first=fixture.open("in-flight",true);
            try {
                assertThat(preparing.await(5,TimeUnit.SECONDS)).isTrue();
                var queued=fixture.open("queued",true);
                var overflow=fixture.attach(RealtimeReplay.Role.DRIVER,"overflow",null,new Output(true,false));
                var rejected=callbacks.submit(()->{
                    overflow.output.listener.onWritePossible();
                    return null;
                });
                assertThat(rejecting.await(5,TimeUnit.SECONDS)).isTrue();
                // A second callback arrives before the first rejection finishes closing the stream.
                overflow.output.listener.onWritePossible();
                finishRejection.countDown();
                rejected.get(5,TimeUnit.SECONDS);
                assertThat(overflow.closed.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(first.closed.getCount()).isEqualTo(1);
                assertThat(queued.closed.getCount()).isEqualTo(1);
                assertThat(fixture.metrics.get("taxido.realtime.queue.overflow").counter().count()).isEqualTo(1);
                fixture.delivery.stop();
                assertThat(first.closed.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(queued.closed.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(fixture.writers().awaitTermination(5,TimeUnit.SECONDS)).isTrue();
                assertThat(fixture.writers().getQueue()).isEmpty();
                assertThat(first.output.body()).doesNotContain("id: ");
                verify(overflow.context).complete();
                verify(first.context).complete();
                verify(queued.context).complete();
            } finally {
                finishRejection.countDown();
                release.countDown();
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final RealtimeReplay replay=mock(RealtimeReplay.class);
        private final RealtimeProjections projections=mock(RealtimeProjections.class);
        private final SimpleMeterRegistry metrics;
        private final UUID epoch=UUID.randomUUID();
        private final Map<RealtimeReplay.Audience,Long> heads=new java.util.concurrent.ConcurrentHashMap<>();
        private final Set<IdentityAccountAccess.SessionScope> sessions=java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final RealtimeDispatchAccess dispatch=mock(RealtimeDispatchAccess.class);
        private final RealtimeDelivery delivery;

        Fixture(int writeTimeout) throws SQLException {this(writeTimeout,8,new SimpleMeterRegistry());}

        Fixture(int writeTimeout,int executorQueue,SimpleMeterRegistry metrics) throws SQLException {
            this.metrics=metrics;
            var dataSource=mock(DataSource.class);
            when(dataSource.getConnection()).thenThrow(new SQLException("synthetic dropped signal"));
            var identity=mock(IdentityAccountAccess.class);
            when(identity.liveSessions(anyList())).thenReturn(sessions);
            when(dispatch.requireTracking(any())).thenReturn(new RealtimeDispatchAccess.Tracking(0,null,null));
            when(replay.admitFrame(any(),any(),any())).thenAnswer(invocation->{
                RealtimeReplay.RecipientScope scope=invocation.getArgument(0);
                if (!sessions.contains(scope.identityScope())) return new RealtimeReplay.Admission<>(RealtimeReplay.Grant.SESSION,null);
                java.util.function.Supplier<?> payload=invocation.getArgument(2);
                return new RealtimeReplay.Admission<>(RealtimeReplay.Grant.ALLOWED,payload.get());
            });
            when(replay.heads(anyList())).thenAnswer(invocation->new RealtimeReplay.Heads(epoch,true,Map.copyOf(heads)));
            var settings=new RealtimeSettings(true,8,2,1,100,1,executorQueue,2,
                    30000,30000,1000,writeTimeout,10000,2000,1,10);
            delivery=new RealtimeDelivery(replay,projections,identity,dispatch,settings,
                    dataSource,metrics,new ObjectMapper(),Clock.systemUTC());
            delivery.start();
        }

        RealtimeReplay.RecipientScope scope(String token,long head) {
            return scope(token,head,RealtimeReplay.Role.DRIVER);
        }

        RealtimeReplay.RecipientScope scope(String token,long head,RealtimeReplay.Role role) {
            var scope=new RealtimeReplay.RecipientScope(UUID.randomUUID(),role,UUID.randomUUID());
            when(replay.start(scope.role(),token)).thenReturn(new RealtimeReplay.Start(scope,epoch,0,RealtimeReplay.ReplayStatus.OK));
            heads.put(scope.audience(),head);
            sessions.add(scope.identityScope());
            return scope;
        }

        RealtimeEvent event(RealtimeReplay.RecipientScope scope) {
            UUID profile=UUID.randomUUID();
            var type=scope.role()==RealtimeReplay.Role.CUSTOMER?RealtimeEvent.EventType.BOOKING_CHANGED:RealtimeEvent.EventType.READINESS_CHANGED;
            var event=new RealtimeEvent(UUID.randomUUID(),type,1,
                    type.aggregate(),profile,1,Instant.now(),"stored-cursor",
                    Instant.now().plusSeconds(120),new RealtimeEvent.Invalidation(profile));
            when(replay.read(scope,epoch,0,2)).thenReturn(new RealtimeReplay.Page(
                    RealtimeReplay.ReplayStatus.OK,List.of(event),false));
            when(projections.owns(scope.role(),event)).thenReturn(true);
            return event;
        }

        Stream open(String token,boolean writable) throws Exception {
            return open(RealtimeReplay.Role.DRIVER,token,null,new Output(writable,false));
        }

        Stream open(RealtimeReplay.Role role,String token,UUID booking,Output output) throws Exception {
            var stream=attach(role,token,booking,output);
            output.listener.onWritePossible();
            return stream;
        }

        Stream attach(RealtimeReplay.Role role,String token,UUID booking,Output output) throws Exception {
            var request=mock(HttpServletRequest.class);
            var response=mock(HttpServletResponse.class);
            var context=mock(AsyncContext.class);
            var closed=new CountDownLatch(1);
            when(request.startAsync()).thenReturn(context);
            when(response.getOutputStream()).thenReturn(output);
            doAnswer(invocation->{closed.countDown();return null;}).when(context).complete();
            delivery.open(role,token,booking,request,response);
            return new Stream(output,closed,context);
        }

        @Override public void close() {
            delivery.stop();
            metrics.close();
        }

        java.util.concurrent.ThreadPoolExecutor writers() {
            return (java.util.concurrent.ThreadPoolExecutor)
                    org.springframework.test.util.ReflectionTestUtils.getField(delivery,"writers");
        }
    }

    private record Stream(Output output,CountDownLatch closed,AsyncContext context) { }
    private static final class Output extends ServletOutputStream {
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CountDownLatch heartbeats=new CountDownLatch(2);
        private volatile boolean writable;
        private final boolean pausePrefix;
        private boolean pausePayload;
        private final CountDownLatch prefix=new CountDownLatch(1);
        private final CountDownLatch payload=new CountDownLatch(1);
        private final CountDownLatch writing=new CountDownLatch(1);
        private final CountDownLatch finish=new CountDownLatch(1);
        private WriteListener listener;

        private Output(boolean writable,boolean pausePrefix) {this.writable=writable;this.pausePrefix=pausePrefix;}
        void resume() throws java.io.IOException {writable=true;listener.onWritePossible();}
        @Override public boolean isReady() {return writable;}
        @Override public void setWriteListener(WriteListener value) {listener=value;}
        @Override public synchronized void write(int value) {bytes.write(value);}
        @Override public synchronized void write(byte[] value) {
            String part=new String(value,StandardCharsets.UTF_8);
            if (pausePayload && part.contains("id: ")) {
                writing.countDown();
                try {
                    if (!finish.await(5,TimeUnit.SECONDS)) throw new AssertionError("Payload write did not resume");
                } catch (InterruptedException stopped) {throw new AssertionError(stopped);}
            }
            bytes.writeBytes(value);
            if (part.equals("event:")) {
                if (pausePrefix) writable=false;
                prefix.countDown();
            } else if (prefix.getCount()==0) payload.countDown();
            if (new String(value,StandardCharsets.UTF_8).startsWith(": heartbeat")) heartbeats.countDown();
        }
        synchronized String body() {return bytes.toString(StandardCharsets.UTF_8);}
    }
}
