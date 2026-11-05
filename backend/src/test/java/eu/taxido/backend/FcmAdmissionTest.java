package eu.taxido.backend;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import eu.taxido.backend.notifications.application.PushProvider;
import eu.taxido.backend.notifications.infrastructure.FcmContractAdapter;
import eu.taxido.backend.notifications.infrastructure.FcmHttpProvider;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;

class FcmAdmissionTest {
    private static final String FID="c"+"a".repeat(21),OAUTH="isolated-synthetic-oauth";
    private static final Duration TTL=Duration.ofSeconds(19),TIMEOUT=Duration.ofSeconds(5);

    Map<String,String> payload() {return Map.of("eventType","OFFER_AVAILABLE","version","1","eventId",UUID.randomUUID().toString(),"offerId",UUID.randomUUID().toString(),
            "contextId",UUID.randomUUID().toString(),"expiresAt",Instant.now().plusSeconds(20).toString(),"applicationId","eu.taxido.mobile.debug","environment","test");}
    PushProvider.Result send(FcmHttpProvider adapter) {return adapter.send(FID,payload(),TTL);}

    @Test void sequentialSuccessQuotaUnavailableAndRecoveryEachSendExactlyOnce() throws Exception {
        try(var stub=new FcmHttpStub();var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT)) {
            int requests=0;
            for(var status:new int[]{200,200,429,503,200}) {
                stub.status=status;stub.retryAfter="61";
                var response=send(adapter);
                assertThat(response.outcome()).isEqualTo(status==429?PushProvider.Outcome.QUOTA:status==503?PushProvider.Outcome.UNAVAILABLE:PushProvider.Outcome.ACCEPTED);
                if(status==429 || status==503) assertThat(response.retryAfter()).isEqualTo(Duration.ofSeconds(61));
                assertThat(stub.requests).hasSize(++requests);
            }
        }
    }

    @RepeatedTest(10) void completedAttemptHandsOffBeforeWorkerReturnsWithoutIncreasingCapacity() throws Exception {
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(true);
                var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT,()->OAUTH,worker);
                var callers=Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                await(worker.firstFinished);
                var next=callers.submit(()->send(adapter));
                await(worker.queued);
                assertThat(worker.getQueue()).hasSize(1);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNAVAILABLE);
                assertThat(stub.requests).hasSize(1);
                worker.resume.countDown();
                assertThat(next.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                assertThat(stub.requests).hasSize(2);
                assertThat(worker.getLargestPoolSize()).isEqualTo(1);
            } finally {worker.resume.countDown();}
        }
    }

    @Test void activeAttemptRejectsConcurrentCallsWithoutQueueingOrProviderIo() throws Exception {
        var entered=new CountDownLatch(1);var release=new Semaphore(0);
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(false);
                var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT,blockedCredentials(entered,release),worker);
                var callers=Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var first=callers.submit(()->send(adapter));await(entered);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNAVAILABLE);
                assertThat(worker.getQueue()).isEmpty();assertThat(stub.requests).isEmpty();
                release.release();
                assertThat(first.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                assertThat(stub.requests).hasSize(2);
            } finally {release.release();}
        }
    }

    @Test void timeoutKeepsAdmissionUntilUncooperativeAttemptActuallyExits() throws Exception {
        var entered=new CountDownLatch(1);var release=new Semaphore(0);
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(false);
                var adapter=FcmContractAdapter.create(stub.endpoint(),Duration.ofSeconds(1),blockedCredentials(entered,release),worker);
                var callers=Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var first=callers.submit(()->send(adapter));await(entered);
                assertThat(first.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(PushProvider.Outcome.UNKNOWN);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNAVAILABLE);
                assertThat(worker.getQueue()).isEmpty();assertThat(stub.requests).isEmpty();
                release.release();await(worker.firstFinished);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                assertThat(stub.requests).hasSize(1);
            } finally {release.release();}
        }
    }

    @Test void interruptedCallerKeepsFlagAndAdmissionUntilAttemptActuallyExits() throws Exception {
        var entered=new CountDownLatch(1);var release=new Semaphore(0);
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(false);
                var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT,blockedCredentials(entered,release),worker)) {
            var answer=new CompletableFuture<PushProvider.Result>();var interrupted=new AtomicBoolean();
            var caller=Thread.ofVirtual().start(()->{
                try {var result=send(adapter);interrupted.set(Thread.currentThread().isInterrupted());answer.complete(result);}
                catch(Throwable failure) {answer.completeExceptionally(failure);}
            });
            try {
                await(entered);caller.interrupt();
                assertThat(answer.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(PushProvider.Outcome.UNKNOWN);
                assertThat(interrupted).isTrue();
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNAVAILABLE);
                assertThat(stub.requests).isEmpty();
                release.release();await(worker.firstFinished);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                assertThat(stub.requests).hasSize(1);
            } finally {release.release();caller.interrupt();caller.join(10000);}
            assertThat(caller.isAlive()).isFalse();
        }
    }

    @Test void cancellationBeforeStartReleasesAdmissionWithoutSending() throws Exception {
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(true);
                var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT,()->OAUTH,worker);
                var callers=Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);await(worker.firstFinished);
                var next=callers.submit(()->adapter.send(FID,payload(),Duration.ofSeconds(1)));await(worker.queued);
                assertThat(next.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(PushProvider.Outcome.UNKNOWN);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNAVAILABLE);
                assertThat(stub.requests).hasSize(1);
                worker.resume.countDown();await(worker.secondFinished);
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
                assertThat(stub.requests).hasSize(2);
            } finally {worker.resume.countDown();}
        }
    }

    @Test void exceptionalAttemptReleasesAdmissionForNextRequest() throws Exception {
        var first=new AtomicBoolean(true);
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(false);
                var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT,()->{
                    if(first.getAndSet(false)) throw new IllegalStateException("Synthetic credential failure");return OAUTH;
                },worker)) {
            assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNKNOWN);
            assertThat(stub.requests).isEmpty();
            assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
            assertThat(stub.requests).hasSize(1);
        }
    }

    @Test void closeCancelsQueuedHandoffAndTerminatesWorkerWithoutSending() throws Exception {
        try(var stub=new FcmHttpStub();var worker=new ControlledExecutor(true);
                var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT,()->OAUTH,worker);
                var callers=Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);await(worker.firstFinished);
                var next=callers.submit(()->send(adapter));await(worker.queued);
                adapter.close();
                assertThat(next.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(PushProvider.Outcome.UNKNOWN);
                assertThat(worker.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
                assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.UNAVAILABLE);
                assertThat(stub.requests).hasSize(1);
            } finally {worker.resume.countDown();}
        }
    }

    @Test void invalidTtlAndTransactionGuardDoNotConsumeAdmission() throws Exception {
        try(var stub=new FcmHttpStub();var adapter=FcmContractAdapter.create(stub.endpoint(),TIMEOUT)) {
            assertThat(adapter.send(FID,payload(),Duration.ZERO).outcome()).isEqualTo(PushProvider.Outcome.INVALID_PAYLOAD);
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {assertThatThrownBy(()->send(adapter)).isInstanceOf(IllegalStateException.class);}
            finally {TransactionSynchronizationManager.setActualTransactionActive(false);}
            assertThat(stub.requests).isEmpty();
            assertThat(send(adapter).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
            assertThat(stub.requests).hasSize(1);
        }
    }

    Supplier<String> blockedCredentials(CountDownLatch entered,Semaphore release) {
        var first=new AtomicBoolean(true);
        return ()->{if(first.getAndSet(false)) {entered.countDown();release.acquireUninterruptibly();}return OAUTH;};
    }
    static void await(CountDownLatch latch) throws InterruptedException {assertThat(latch.await(10,TimeUnit.SECONDS)).as("Controlled test checkpoint").isTrue();}

    static final class ControlledExecutor extends ThreadPoolExecutor {
        final CountDownLatch firstFinished=new CountDownLatch(1),secondFinished=new CountDownLatch(1),queued=new CountDownLatch(1),resume=new CountDownLatch(1);
        private final AtomicInteger finished=new AtomicInteger();
        private final boolean holdFirst;
        ControlledExecutor(boolean holdFirst) {
            super(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1));this.holdFirst=holdFirst;
        }
        @Override public void execute(Runnable task) {super.execute(task);if(!getQueue().isEmpty()) queued.countDown();}
        @Override protected void afterExecute(Runnable task,Throwable failure) {
            int count=finished.incrementAndGet();
            if(count==1) {
                firstFinished.countDown();
                if(holdFirst) try {await(resume);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
            }
            if(count==2) secondFinished.countDown();
        }
    }
}
