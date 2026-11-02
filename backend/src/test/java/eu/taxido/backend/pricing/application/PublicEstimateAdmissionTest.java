package eu.taxido.backend.pricing.application;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PublicEstimateAdmissionTest {
    @Test void arbitraryNegativeMonotonicOriginDoesNotOpenCircuit() {
        var limiter=new PublicEstimateAdmission(true,1,3,1,1,()->-100L);limiter.acquire("a");limiter.release(false);
    }
    @Test void rollingBudgetsAndCircuitExpireWithoutRetainingClients() {
        var time=new AtomicLong(1);var limiter=new PublicEstimateAdmission(true,1,3,1,1,time::get);
        limiter.acquire("a");limiter.release(true);limiter.acquire("b");limiter.release(true);limiter.acquire("c");limiter.release(true);
        assertThatThrownBy(()->limiter.acquire("d")).hasMessageContaining("temporarily unavailable");
        time.addAndGet(TimeUnit.SECONDS.toNanos(30));assertThatThrownBy(()->limiter.acquire("d")).hasMessageContaining("limit");
        time.addAndGet(TimeUnit.SECONDS.toNanos(30));limiter.acquire("a");limiter.release(false);
        assertThatThrownBy(()->limiter.acquire("a")).hasMessageContaining("limit");
        limiter.acquire("d");limiter.release(false);limiter.acquire("e");limiter.release(false);
    }
    @Test void simultaneousCallsNeverExceedConcurrency() throws Exception {
        var limiter=new PublicEstimateAdmission(true,1,10,10,1);var start=new CountDownLatch(1);var attempted=new CountDownLatch(8);var release=new CountDownLatch(1);
        var successes=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(8)) {
            var futures=new java.util.ArrayList<Future<?>>();
            try {
                for(int i=0;i<8;i++) futures.add(pool.submit(()->{
                try {
                    start.await();boolean acquired=false;
                    try {limiter.acquire("same-client");acquired=true;successes.incrementAndGet();}
                    catch(PricingException expected) { }
                    finally {attempted.countDown();}
                    if(acquired) {release.await();limiter.release(false);}
                }
                catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new AssertionError(interrupted);}
            }));
            start.countDown();assertThat(attempted.await(2,TimeUnit.SECONDS)).isTrue();assertThat(successes.get()).isEqualTo(1);
            release.countDown();for(var future:futures) future.get(2,TimeUnit.SECONDS);
            } finally {release.countDown();}
        }
    }
}
