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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;

import eu.taxido.backend.identity.application.IdentityAccountAccess;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RealtimeTransportTest {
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
                    assertThat(stream.output.body()).contains("event: location.latest","49.0").doesNotContain("48.0","id: ");
                } else {
                    assertThat(stream.output.body()).doesNotContain("location.latest","latitude","id: ");
                }
            }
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
        try(var fixture=new Fixture(1000,1)) {
            var scope=fixture.scope("in-flight",1);
            fixture.scope("queued",0);
            fixture.scope("overflow",0);
            var event=fixture.event(scope);
            var preparing=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            when(fixture.projections.owns(scope.role(),event)).thenAnswer(invocation->{
                preparing.countDown();
                if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("Write preparation did not resume");
                return true;
            });
            var first=fixture.open("in-flight",true);
            try {
                assertThat(preparing.await(5,TimeUnit.SECONDS)).isTrue();
                var queued=fixture.open("queued",true);
                var overflow=fixture.open("overflow",true);
                assertThat(overflow.closed.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(first.closed.getCount()).isEqualTo(1);
                assertThat(queued.closed.getCount()).isEqualTo(1);
                assertThat(fixture.metrics.get("taxido.realtime.queue.overflow").counter().count()).isEqualTo(1);
                fixture.delivery.stop();
                assertThat(first.closed.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(queued.closed.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(first.output.body()).doesNotContain("id: ");
            } finally {
                release.countDown();
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final RealtimeReplay replay=mock(RealtimeReplay.class);
        private final RealtimeProjections projections=mock(RealtimeProjections.class);
        private final SimpleMeterRegistry metrics=new SimpleMeterRegistry();
        private final UUID epoch=UUID.randomUUID();
        private final Map<RealtimeReplay.Audience,Long> heads=new java.util.concurrent.ConcurrentHashMap<>();
        private final Set<IdentityAccountAccess.SessionScope> sessions=java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final RealtimeDispatchAccess dispatch=mock(RealtimeDispatchAccess.class);
        private final RealtimeDelivery delivery;

        Fixture(int writeTimeout) throws SQLException {this(writeTimeout,8);}

        Fixture(int writeTimeout,int executorQueue) throws SQLException {
            var dataSource=mock(DataSource.class);
            when(dataSource.getConnection()).thenThrow(new SQLException("synthetic dropped signal"));
            var identity=mock(IdentityAccountAccess.class);
            when(identity.liveSessions(anyList())).thenReturn(sessions);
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
            var event=new RealtimeEvent(UUID.randomUUID(),RealtimeEvent.EventType.READINESS_CHANGED,1,
                    RealtimeEvent.Aggregate.DRIVER_READINESS,profile,1,Instant.now(),"stored-cursor",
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
            var request=mock(HttpServletRequest.class);
            var response=mock(HttpServletResponse.class);
            var context=mock(AsyncContext.class);
            var closed=new CountDownLatch(1);
            when(request.startAsync()).thenReturn(context);
            when(response.getOutputStream()).thenReturn(output);
            doAnswer(invocation->{closed.countDown();return null;}).when(context).complete();
            delivery.open(role,token,booking,request,response);
            output.listener.onWritePossible();
            return new Stream(output,closed);
        }

        @Override public void close() {
            delivery.stop();
            metrics.close();
        }
    }

    private record Stream(Output output,CountDownLatch closed) { }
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
