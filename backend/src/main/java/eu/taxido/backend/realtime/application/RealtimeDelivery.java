package eu.taxido.backend.realtime.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;

import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.realtime.application.RealtimeReplay.RecipientScope;
import eu.taxido.backend.realtime.application.RealtimeReplay.ReplayStatus;
import eu.taxido.backend.realtime.application.RealtimeReplay.Role;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.postgresql.PGConnection;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** One nonblocking servlet stream per admitted connection, with bounded pull from the durable outbox. */
@Service
public class RealtimeDelivery implements SmartLifecycle {
    private enum End { DISCONNECT, REVOKED, POLICY, TIMEOUT, SLOW, OVERLOAD, RESYNC, FAILURE, SHUTDOWN }
    private static final Frame START_EVENT=new Frame("event:",null,false);
    private static final String CHANNEL = "taxido_realtime_event";

    private final RealtimeReplay replay;
    private final RealtimeProjections projections;
    private final IdentityAccountAccess identity;
    private final RealtimeDispatchAccess dispatch;
    private final RealtimeSettings settings;
    private final DataSource dataSource;
    private final MeterRegistry meters;
    private final ObjectMapper json;
    private final Clock clock;
    private final ThreadPoolExecutor writers;
    private final ScheduledExecutorService recovery;
    private final ScheduledExecutorService timer;
    private final Set<Connection> streams = new HashSet<>();
    private final Map<UUID,Long> reconnects = new HashMap<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private volatile boolean stopping;
    private volatile boolean running;
    private Thread listener;
    private long nextSessionCheck;

    public RealtimeDelivery(RealtimeReplay replay,RealtimeProjections projections,IdentityAccountAccess identity,
                            RealtimeDispatchAccess dispatch,RealtimeSettings settings,DataSource dataSource,
                            MeterRegistry meters,ObjectMapper json,Clock clock) {
        this.replay=replay;
        this.projections=projections;
        this.identity=identity;
        this.dispatch=dispatch;
        this.settings=settings;
        this.dataSource=dataSource;
        this.meters=meters;
        this.json=json;
        this.clock=clock;
        writers=new ThreadPoolExecutor(settings.workers(),settings.workers(),0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(settings.executorQueue()),Thread.ofPlatform().name("realtime-write-",0).factory());
        recovery=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("realtime-recovery").factory());
        timer=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("realtime-timer").factory());
        meters.gauge("taxido.realtime.connections",this,delivery->delivery.connections().size());
        meters.gauge("taxido.realtime.executor.queue",writers,executor->executor.getQueue().size());
        meters.gauge("taxido.realtime.queue.depth",this,delivery->
                delivery.connections().stream().mapToInt(connection->connection.depth).sum());
    }

    @Override
    public void start() {
        if (!settings.enabled()) return;
        if (dataSource instanceof com.zaxxer.hikari.HikariDataSource pool
                && pool.getMaximumPoolSize()<settings.workers()+settings.snapshotConcurrency()+4) {
            throw new IllegalStateException("JDBC pool too small for realtime workers, snapshots and business reserve");
        }
        running=true;
        recovery.scheduleWithFixedDelay(()->recover(true),0,settings.recoveryMillis(),TimeUnit.MILLISECONDS);
        timer.scheduleWithFixedDelay(this::checkTransport,50,50,TimeUnit.MILLISECONDS);
        listener=Thread.ofPlatform().daemon().name("realtime-listen").start(this::listen);
    }

    public void open(Role role,String token,UUID trackingBooking,HttpServletRequest request,HttpServletResponse response)
            throws IOException {
        projections.requireEnabled();
        if (trackingBooking!=null && role!=Role.CUSTOMER) {
            throw new IdentityException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Tracking requires a customer stream.");
        }
        var start=replay.start(role,token);
        if (start.status()==ReplayStatus.DISABLED) throw RealtimeProjections.disabled();
        if (start.status()!=ReplayStatus.OK) {
            count("resync","cursor");
            throw RealtimeProjections.resync();
        }
        var tracking=trackingBooking==null?null:dispatch.requireTracking(trackingBooking);
        var connection=new Connection(start,trackingBooking,tracking,SecurityContextHolder.getContext().getAuthentication());
        admit(connection);
        try {
            if (connection.trackingGeneration>0) response.setHeader(RealtimeDispatchAccess.TRACKING_CAPABILITY_HEADER,RealtimeDispatchAccess.TRACKING_CAPABILITY);
            response.setContentType("text/event-stream");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setHeader("Cache-Control","private, no-store, no-transform");
            response.setHeader("X-Accel-Buffering","no");
            connection.attach(request.startAsync(),response.getOutputStream());
        } catch (IOException | RuntimeException error) {
            connection.close(End.FAILURE);
            throw error;
        }
        wake();
    }

    private synchronized void admit(Connection connection) {
        if (stopping) throw RealtimeProjections.disabled();
        long now=System.nanoTime();
        reconnects.values().removeIf(until->until<=now);
        var scope=connection.scope;
        if (reconnects.containsKey(scope.session()) || reconnects.size()>=settings.connections()*4) {
            count("rejected","rate");
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS,"REALTIME_RATE_LIMITED","Retry the stream after backoff.");
        }
        long account=0,session=0;
        for (var existing:streams) {
            if (existing.scope.account().equals(scope.account())) account++;
            if (existing.scope.session().equals(scope.session())) session++;
        }
        if (streams.size()>=settings.connections() || account>=settings.perAccount() || session>=settings.perSession()) {
            count("rejected","capacity");
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS,"REALTIME_CAPACITY","Realtime connection capacity is exhausted.");
        }
        reconnects.put(scope.session(),now+nanos(settings.reconnectMillis()));
        streams.add(connection);
        count("opens","authorized");
    }

    private synchronized List<Connection> connections() {
        return List.copyOf(streams);
    }

    private void recover(boolean periodic) {
        var active=connections();
        if (active.isEmpty()) return;
        long began=System.nanoTime();
        try {
            long now=System.nanoTime();
            if (now>=nextSessionCheck) {
                var sessions=identity.liveSessions(active.stream().map(connection->connection.scope.identityScope()).distinct().toList());
                for (var connection:active) {
                    if (!sessions.contains(connection.scope.identityScope())) connection.close(End.REVOKED);
                }
                nextSessionCheck=now+nanos(settings.sessionCheckMillis());
            }
            if (periodic) recoverTracking(active,now);
            var heads=replay.heads(active.stream().map(connection->connection.scope.audience()).distinct().toList());
            long lag=0;
            for (var connection:active) {
                if (!heads.enabled() || !connection.epoch.equals(heads.epoch())) {
                    connection.close(End.POLICY);
                } else {
                    long head=heads.positions().getOrDefault(connection.scope.audience(),0L);
                    lag=Math.max(lag,head-connection.position);
                    if (connection.head.accumulateAndGet(head,Math::max)>connection.position) connection.submit();
                }
            }
            meters.summary("taxido.realtime.outbox.lag").record(lag);
            count("recovery",periodic?"poll":"signal");
        } catch (RuntimeException error) {
            count("recovery","failure");
        } finally {
            meters.timer("taxido.realtime.recovery.duration").record(System.nanoTime()-began,TimeUnit.NANOSECONDS);
        }
    }

    private void recoverTracking(List<Connection> active,long now) {
        var due=new LinkedHashMap<UUID,List<Connection>>();
        for (var connection:active) {
            if (connection.trackingGeneration>0 && !connection.closed.get() && connection.invalidatedAt.get()==0
                    && now>=connection.trackingCheckAt) {
                due.computeIfAbsent(connection.trackingBooking,key->new java.util.ArrayList<>()).add(connection);
            }
        }
        var bookings=List.copyOf(due.keySet());
        for (int first=0;first<bookings.size();first+=128) {
            var batch=bookings.subList(first,Math.min(first+128,bookings.size()));
            Map<UUID,RealtimeDispatchAccess.TrackingState> states;
            try {
                meters.summary("taxido.realtime.tracking.batch").record(batch.size());
                states=dispatch.trackingStates(batch);
            } catch (RuntimeException unavailable) {
                count("tracking","check_failure");
                batch.forEach(booking->due.get(booking).forEach(connection->connection.close(End.FAILURE)));
                continue;
            }
            for (var booking:batch) {
                var state=states.get(booking);
                for (var connection:due.get(booking)) {
                    connection.trackingCheckAt=now+nanos(settings.trackingMillis());
                    if (state==null || state.generation()!=connection.trackingGeneration) {
                        connection.invalidateTracking();
                    } else {
                        connection.trackingExpiresAt=state.expiresAt();
                        connection.trackingSample=state.sampleAt();
                        if (connection.trackingHasWork()) connection.submit();
                    }
                }
            }
        }
    }

    private void wake() {
        if (stopping || !wakePending.compareAndSet(false,true)) return;
        try {
            recovery.schedule(()->{
                wakePending.set(false);
                recover(false);
            },25,TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            wakePending.set(false);
        }
    }

    private void listen() {
        while (!stopping) {
            try (var connection=dataSource.getConnection();var statement=connection.createStatement()) {
                statement.execute("LISTEN "+CHANNEL);
                try {
                    var pg=connection.unwrap(PGConnection.class);
                    while (!stopping) {
                        var signals=pg.getNotifications(1000);
                        if (signals!=null && signals.length>0) wake();
                    }
                } finally {
                    if (!connection.isClosed()) statement.execute("UNLISTEN "+CHANNEL);
                }
            } catch (SQLException | RuntimeException error) {
                if (!stopping) {
                    count("signal","failure");
                    try {
                        TimeUnit.SECONDS.sleep(1);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private void checkTransport() {
        long now=System.nanoTime();
        for (var connection:connections()) {
            long blocked=connection.blockedSince;
            long invalidated=connection.invalidatedAt.get();
            if ((invalidated!=0 && now-invalidated>=nanos(settings.writeTimeoutMillis()))
                    || (blocked!=0 && now-blocked>=nanos(settings.writeTimeoutMillis()))) {
                connection.close(End.SLOW);
            } else if (connection.trackingExpiresAt!=null && !connection.trackingExpiresAt.isAfter(clock.instant())) {
                // Recovery may have missed a renewal. Failing closed only forces re-admission.
                connection.invalidateTracking();
            } else if (now>=connection.heartbeatAt || now>=connection.trackingAt || connection.trackingHasWork()) {
                connection.submit();
            }
        }
    }

    @Override public boolean isRunning() {return running;}

    @Override
    @PreDestroy
    public void stop() {
        if (stopping) return;
        stopping=true;
        running=false;
        recovery.shutdownNow();
        timer.shutdownNow();
        for (var connection:connections()) connection.close(End.SHUTDOWN);
        writers.shutdownNow();
        if (listener!=null) {
            listener.interrupt();
            try {
                listener.join(1500);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void count(String metric,String outcome) {
        meters.counter("taxido.realtime."+metric,"outcome",outcome).increment();
    }

    private static long nanos(int millis) {return TimeUnit.MILLISECONDS.toNanos(millis);}

    private final class Connection implements WriteListener,AsyncListener {
        private final RecipientScope scope;
        private final UUID epoch;
        private final UUID trackingBooking;
        private final long trackingGeneration;
        private volatile Instant trackingExpiresAt;
        private volatile Instant trackingSample;
        private volatile Instant trackingAttempted;
        private volatile long trackingCheckAt;
        private final AtomicLong invalidatedAt=new AtomicLong();
        private final Authentication actor;
        private final AtomicBoolean busy = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        // Keep the response valid through each non-blocking I/O call. Admission stays outside the lock.
        private final Object transport = new Object();
        private final ArrayDeque<RealtimeEvent> queue = new ArrayDeque<>(settings.replayBatch());
        private volatile long position;
        private final AtomicLong head;
        private volatile long blockedSince;
        private volatile long heartbeatAt;
        private volatile long trackingAt;
        private volatile int depth;
        private volatile boolean ready;
        private volatile AsyncContext async;
        private ServletOutputStream output;
        private enum Prefix { NONE, BUFFERED, FLUSHED }
        private Prefix prefix=Prefix.NONE;
        private Frame pending;
        private Instant lastLocation;
        private final boolean reconnect;

        private Connection(RealtimeReplay.Start start,UUID trackingBooking,RealtimeDispatchAccess.Tracking tracking,Authentication actor) {
            scope=start.scope();
            epoch=start.epoch();
            position=start.position();
            head=new AtomicLong(position);
            reconnect=position>0;
            this.trackingBooking=trackingBooking;
            trackingGeneration=tracking==null?-1:tracking.generation();
            trackingExpiresAt=tracking==null?null:tracking.expiresAt();
            this.actor=actor;
            blockedSince=System.nanoTime();
            heartbeatAt=blockedSince;
            trackingAt=trackingGeneration==0?blockedSince:Long.MAX_VALUE;
            trackingCheckAt=blockedSince;
        }

        private boolean trackingHasWork() {
            Instant candidate=trackingSample;
            return invalidatedAt.get()!=0 || (candidate!=null && !candidate.equals(trackingAttempted));
        }

        private void invalidateTracking() {
            if (invalidatedAt.compareAndSet(0,System.nanoTime())) {
                count("tracking","invalidated");
                submit();
            }
        }

        private void attach(AsyncContext context,ServletOutputStream output) {
            async=context;
            this.output=output;
            if (closed.get()) {
                complete();
                return;
            }
            context.setTimeout(settings.streamTimeoutMillis());
            context.addListener(this);
            output.setWriteListener(this);
            if (reconnect) count("reconnect","cursor");
        }

        @Override public void onWritePossible() {ready=true;submit();}
        @Override public void onError(Throwable error) {close(End.DISCONNECT);}
        @Override public void onComplete(AsyncEvent event) {detach(End.DISCONNECT);}
        @Override public void onTimeout(AsyncEvent event) {close(End.TIMEOUT);}
        @Override public void onError(AsyncEvent event) {close(End.DISCONNECT);}
        @Override public void onStartAsync(AsyncEvent event) {close(End.FAILURE);}

        private void submit() {
            if (closed.get() || !ready || !busy.compareAndSet(false,true)) return;
            try {
                writers.execute(this::pump);
            } catch (RejectedExecutionException overloaded) {
                // A rejected stream stays busy until it is detached, so no callback can submit it again.
                count("queue.overflow","executor");
                close(End.OVERLOAD);
            }
        }

        private void pump() {
            try {
                if (closed.get() || !writable()) return;
                if (pending!=null) {
                    flush();
                    return;
                }
                if (prefix==Prefix.NONE) {
                    Frame frame=next();
                    if (frame==null || closed.get()) return;
                    blockedSince=System.nanoTime();
                    if (frame!=START_EVENT) {
                        write(frame);
                        return;
                    }
                    if (!writeBytes(START_EVENT.data().getBytes(StandardCharsets.US_ASCII))) return;
                    prefix=Prefix.BUFFERED;
                    if (!writable()) return;
                }
                if (prefix==Prefix.BUFFERED) {
                    if (!flushOutput()) return;
                    prefix=Prefix.FLUSHED;
                    if (!writable()) return;
                }
                var admission=asActor(()->replay.admitFrame(scope,epoch,this::authorizedPayload));
                if (admission.grant()!=RealtimeReplay.Grant.ALLOWED) {
                    close(admission.grant()==RealtimeReplay.Grant.POLICY?End.POLICY:End.REVOKED);
                    return;
                }
                prefix=Prefix.NONE;
                if (!closed.get()) write(admission.value());
            } catch (IdentityException denied) {
                close(End.REVOKED);
            } catch (IOException | RuntimeException failed) {
                count("delivery","failure");
                close(End.FAILURE);
            } finally {
                busy.set(false);
                if (!closed.get() && (prefix!=Prefix.NONE || pending!=null || head.get()>position || depth>0
                        || System.nanoTime()>=heartbeatAt || System.nanoTime()>=trackingAt || trackingHasWork())) submit();
            }
        }

        private boolean writable() {
            synchronized (transport) {
                if (closed.get()) return false;
                ready=false;
                if (!output.isReady()) {
                    if (blockedSince==0) blockedSince=System.nanoTime();
                    return false;
                }
                ready=true;
                return true;
            }
        }

        private void write(Frame frame) throws IOException {
            pending=frame;
            if (writeBytes(frame.data().getBytes(StandardCharsets.UTF_8)) && writable()) flush();
        }

        private void flush() throws IOException {
            if (flushOutput() && writable()) finished();
        }

        private boolean writeBytes(byte[] bytes) throws IOException {
            synchronized (transport) {
                if (closed.get()) return false;
                output.write(bytes);
                return true;
            }
        }

        private boolean flushOutput() throws IOException {
            synchronized (transport) {
                if (closed.get()) return false;
                output.flush();
                return true;
            }
        }

        private Frame next() {
            if (invalidatedAt.get()!=0) return START_EVENT;
            if (queue.isEmpty() && head.get()>position) {
                var page=replay.read(scope,epoch,position,settings.replayBatch());
                if (page.status()==ReplayStatus.DISABLED) {close(End.POLICY);return null;}
                if (page.status()!=ReplayStatus.OK || page.events().isEmpty()) {
                    if (page.failure()==RealtimeReplay.Failure.EXPIRED) count("expired","replay");
                    if (trackingGeneration>0) {
                        invalidateTracking();
                        return START_EVENT;
                    }
                    return resyncFrame(page.failure()==null?"history":page.failure().name());
                }
                meters.summary("taxido.realtime.replay.batch").record(page.events().size());
                queue.addAll(page.events());
                depth=queue.size();
                meters.counter("taxido.realtime.delivery","outcome","queued").increment(depth);
                head.accumulateAndGet(position+depth,Math::max);
            }
            if (!queue.isEmpty()) return START_EVENT;
            long now=System.nanoTime();
            if (now>=heartbeatAt) return new Frame(": heartbeat\n\n",null,false);
            Instant candidate=trackingSample;
            if (candidate!=null && !candidate.equals(trackingAttempted)) {
                if (head.get()>position) return null;
                trackingAttempted=candidate;
                if (!candidate.equals(lastLocation)) return START_EVENT;
            }
            if (now>=trackingAt) {
                trackingAt=now+nanos(settings.trackingMillis());
                boolean changed=asActor(()->newLocation(dispatch.latestTracking(trackingBooking))!=null);
                if (head.get()>position) return null; // pump resubmits before starting a GPS frame.
                if (changed) return START_EVENT;
            }
            return null;
        }

        private <T> T asActor(java.util.function.Supplier<T> operation) {
            SecurityContextHolder.getContext().setAuthentication(actor);
            try {
                return operation.get();
            } finally {
                SecurityContextHolder.clearContext();
            }
        }

        private RealtimeDispatchAccess.Location newLocation(RealtimeDispatchAccess.Location location) {
            return location!=null && !location.observedAt().equals(lastLocation)
                    && location.expiresAt().isAfter(clock.instant())?location:null;
        }

        // Called inside one admission snapshot. The writer has already sent "event:" and is ready.
        private Frame authorizedPayload() {
            if (invalidatedAt.get()!=0) return resyncSuffix("tracking");
            var event=queue.peekFirst();
            if (event!=null) {
                boolean owned=projections.owns(scope.role(),event);
                boolean expired=!event.expiresAt().isAfter(clock.instant());
                if (!owned || expired) {
                    if (expired) count("expired","delivery");
                    return resyncSuffix("authorization");
                }
                count("delivery","attempted");
                return new Frame(" "+event.eventType().wireName()+"\nid: "+event.cursor()
                        +"\ndata: "+json.writeValueAsString(event)+"\n\n",event,false);
            }
            if (head.get()>position || trackingBooking==null) return new Frame("\n\n",null,false);
            RealtimeDispatchAccess.Location location;
            if (trackingGeneration>0) {
                var tracking=dispatch.tracking(trackingBooking);
                if (tracking.generation()!=trackingGeneration || invalidatedAt.get()!=0) {
                    invalidateTracking();
                    return resyncSuffix("tracking");
                }
                location=newLocation(tracking.location());
            } else {
                location=newLocation(dispatch.latestTracking(trackingBooking));
            }
            // An empty SSE field with no data or id dispatches nothing and leaves Last-Event-ID intact.
            if (location==null || head.get()>position) return new Frame("\n\n",null,false);
            lastLocation=location.observedAt();
            return new Frame(" location.latest\ndata: "+json.writeValueAsString(location)+"\n\n",null,false);
        }

        private Frame resyncSuffix(String reason) {
            count("resync",reason);
            return new Frame(" resync-required\ndata: {\"code\":\"RESYNC_REQUIRED\"}\n\n",null,true);
        }

        private Frame resyncFrame(String reason) {
            count("resync",reason);
            return new Frame("event: resync-required\ndata: {\"code\":\"RESYNC_REQUIRED\"}\n\n",null,true);
        }

        private void finished() {
            var frame=pending;
            pending=null;
            blockedSince=0;
            int interval=settings.heartbeatMillis();
            if (scope.role()==Role.DRIVER) interval=Math.min(interval,4000);
            heartbeatAt=System.nanoTime()+nanos(interval);
            if (frame.close()) {
                close(End.RESYNC);
            } else if (frame.event()!=null) {
                queue.removeFirst();
                depth=queue.size();
                position++;
                var age=Duration.between(frame.event().occurredAt(),clock.instant());
                if (!age.isNegative()) {
                    meters.timer("taxido.realtime.delivery.latency","type",frame.event().eventType().wireName()).record(age);
                    if (frame.event().expiresAt().isAfter(clock.instant())) {
                        meters.timer("taxido.realtime.useful.age","type",frame.event().eventType().wireName()).record(age);
                    }
                }
                count("delivery","write_completed");
            }
        }

        private void close(End reason) {
            if (detach(reason)) complete();
        }

        private boolean detach(End reason) {
            // Tomcat can recycle its response as soon as the completion callback returns.
            synchronized (transport) {
                if (!closed.compareAndSet(false,true)) return false;
                synchronized (RealtimeDelivery.this) {streams.remove(this);}
                count("disconnect",reason.name());
                long invalidated=invalidatedAt.get();
                if (invalidated!=0) meters.timer("taxido.realtime.tracking.close", "reason",reason.name())
                        .record(System.nanoTime()-invalidated,TimeUnit.NANOSECONDS);
                return true;
            }
        }

        private void complete() {
            var context=async;
            if (context==null) return;
            try {context.complete();} catch (IllegalStateException alreadyComplete) { }
        }
    }

    private record Frame(String data,RealtimeEvent event,boolean close) { }
}
