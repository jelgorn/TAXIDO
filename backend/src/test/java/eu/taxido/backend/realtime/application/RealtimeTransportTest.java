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
    void revocationWhileOwnershipCheckIsRunningPreventsTheQueuedWrite() throws Exception {
        try(var fixture=new Fixture(1000)) {
            var scope=fixture.scope("queued",1);
            var event=fixture.event(scope);
            var preparing=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            var revoked=new AtomicBoolean();
            when(fixture.projections.owns(scope.role(),event)).thenAnswer(invocation->{
                preparing.countDown();
                if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("Write preparation did not resume");
                return true;
            });
            when(fixture.replay.grant(scope,fixture.epoch)).thenAnswer(invocation->
                    revoked.get()?RealtimeReplay.Grant.SESSION:RealtimeReplay.Grant.ALLOWED);
            var stream=fixture.open("queued",true);
            try {
                assertThat(preparing.await(5,TimeUnit.SECONDS)).isTrue();
                revoked.set(true);
            } finally {
                release.countDown();
            }
            assertThat(stream.closed.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(stream.output.body()).doesNotContain("readiness.changed","id: ");
            assertThat(fixture.metrics.get("taxido.realtime.disconnect").tag("outcome","REVOKED").counter().count()).isEqualTo(1);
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
            verify(fixture.replay,never()).grant(any(),any());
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
            when(fixture.replay.grant(scope,fixture.epoch)).thenReturn(RealtimeReplay.Grant.ALLOWED);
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
        private final RealtimeDelivery delivery;

        Fixture(int writeTimeout) throws SQLException {this(writeTimeout,8);}

        Fixture(int writeTimeout,int executorQueue) throws SQLException {
            var dataSource=mock(DataSource.class);
            when(dataSource.getConnection()).thenThrow(new SQLException("synthetic dropped signal"));
            var identity=mock(IdentityAccountAccess.class);
            when(identity.liveSessions(anyList())).thenReturn(sessions);
            when(replay.heads(anyList())).thenAnswer(invocation->new RealtimeReplay.Heads(epoch,true,Map.copyOf(heads)));
            var settings=new RealtimeSettings(true,8,2,1,100,1,executorQueue,2,
                    30000,30000,1000,writeTimeout,10000,2000,1,10);
            delivery=new RealtimeDelivery(replay,projections,identity,mock(RealtimeDispatchAccess.class),settings,
                    dataSource,metrics,new ObjectMapper(),Clock.systemUTC());
            delivery.start();
        }

        RealtimeReplay.RecipientScope scope(String token,long head) {
            var scope=new RealtimeReplay.RecipientScope(UUID.randomUUID(),RealtimeReplay.Role.DRIVER,UUID.randomUUID());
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
            return event;
        }

        Stream open(String token,boolean writable) throws Exception {
            var output=new Output(writable);
            var request=mock(HttpServletRequest.class);
            var response=mock(HttpServletResponse.class);
            var context=mock(AsyncContext.class);
            var closed=new CountDownLatch(1);
            when(request.startAsync()).thenReturn(context);
            when(response.getOutputStream()).thenReturn(output);
            doAnswer(invocation->{closed.countDown();return null;}).when(context).complete();
            delivery.open(RealtimeReplay.Role.DRIVER,token,null,request,response);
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
        private final boolean writable;
        private WriteListener listener;

        private Output(boolean writable) {this.writable=writable;}
        @Override public boolean isReady() {return writable;}
        @Override public void setWriteListener(WriteListener value) {listener=value;}
        @Override public synchronized void write(int value) {bytes.write(value);}
        @Override public synchronized void write(byte[] value) {
            bytes.writeBytes(value);
            if (new String(value,StandardCharsets.UTF_8).startsWith(": heartbeat")) heartbeats.countDown();
        }
        synchronized String body() {return bytes.toString(StandardCharsets.UTF_8);}
    }
}
