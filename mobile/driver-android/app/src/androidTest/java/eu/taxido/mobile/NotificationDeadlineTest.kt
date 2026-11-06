package eu.taxido.mobile

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class NotificationDeadlineTest {
    private fun deadline() = NotificationDeadline(SystemClock::elapsedRealtimeNanos)

    private suspend fun expectTimeout(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected notification timeout")
        } catch (_: NotificationWaitTimeout) {
            // Only the deadline failure satisfies the regression.
        }
    }

    @Test fun rejectsFirstReadAtFourSecondsAndMatchAtDeadline() = runBlocking {
        for (elapsed in listOf(4_000_000_000L, 3_000_000_000L, 3_000_000_001L)) {
            var now = 0L
            expectTimeout { NotificationDeadline { now }.await<String> { now = elapsed; "match" } }
        }
    }

    @Test fun laterReadUsesOnlyRemainingBudget() = runBlocking {
        var now = 0L
        var reads = 0
        expectTimeout {
            NotificationDeadline { now }.await<String> {
                if (++reads == 1) {
                    now += 10_000_000L
                    null
                } else {
                    now += 3_500_000_000L
                    "late match"
                }
            }
        }
        assertEquals(2, reads)
    }

    @Test fun acceptsMatchBeforeDeadline() = runBlocking {
        var now = 0L
        assertEquals("match", NotificationDeadline { now }.await { now = 2_999_999_999L; "match" })
    }

    @Test fun absentNotificationExpiresAndClosesSilentPipe() = runBlocking {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val fd = reader.fileDescriptor
        val start = SystemClock.elapsedRealtime()
        writer.use {
            expectTimeout {
                val deadline = NotificationDeadline(SystemClock::elapsedRealtimeNanos)
                deadline.await<String> { deadline.readKeys(reader) }
            }
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        assertTrue("Deadline elapsed outside 500ms scheduling tolerance: $elapsed", elapsed in 2999L..3500L)
        assertFalse("Reader retained after timeout", fd.valid())
    }

    @Test fun cancellationClosesSilentPipeBeforeWriterCloses() = runBlocking {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val fd = reader.fileDescriptor
        writer.use {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                NotificationDeadline(SystemClock::elapsedRealtimeNanos).readKeys(reader)
                fail("Silent pipe unexpectedly returned")
            }
            assertTrue(fd.valid())
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
            assertFalse("Reader retained after cancellation", fd.valid())
        }
    }

    @Test fun stalledNotificationQueryTimesOutAndRejectsLateMatchWithoutReplacement() = runBlocking {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        NotificationWorker().use { worker ->
            try {
                val start = SystemClock.elapsedRealtime()
                expectTimeout {
                    worker.observe<String>(deadline()) {
                        started.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        "valid late match"
                    }
                }
                assertEquals(0L, started.count)
                val elapsed = SystemClock.elapsedRealtime() - start
                assertTrue("Coordinator timeout outside tolerance: $elapsed", elapsed in 2999L..3500L)
                repeat(5) {
                    try {
                        worker.observe(deadline()) { fail("Replacement worker ran"); "unexpected" }
                        fail("Expected occupied worker to reject the call")
                    } catch (_: NotificationWorkerBusy) {
                        // The original call still owns the worker.
                    }
                }
                worker.close()
                assertFalse("Stalled worker reported as terminated", worker.awaitTermination(0))
            } finally {
                release.countDown()
                worker.close()
                assertTrue(worker.awaitTermination(2000))
            }
        }
    }

    @Test fun stalledShellAcquisitionTimesOutAndClosesLateDescriptor() = runBlocking {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val fd = reader.fileDescriptor
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        NotificationWorker().use { worker ->
            reader.use {
                writer.use {
                    val budget = deadline()
                    try {
                        val start = SystemClock.elapsedRealtime()
                        expectTimeout {
                            worker.observe<String>(budget) {
                                val pipe = run {
                                    started.countDown()
                                    check(release.await(10, TimeUnit.SECONDS))
                                    reader
                                }
                                budget.readKeys(pipe)
                            }
                        }
                        assertEquals(0L, started.count)
                        val elapsed = SystemClock.elapsedRealtime() - start
                        assertTrue("Shell acquisition timeout outside tolerance: $elapsed", elapsed in 2999L..3500L)
                        assertTrue("Descriptor closed before simulated Binder returned", fd.valid())
                    } finally {
                        release.countDown()
                        worker.close()
                        assertTrue(worker.awaitTermination(2000))
                    }
                    assertFalse("Late descriptor leaked after timeout", fd.valid())
                }
            }
        }
    }

    @Test fun externalCancellationDoesNotWaitForStalledWorker() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        NotificationWorker().use { worker ->
            try {
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    worker.observe(deadline()) {
                        started.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        "late"
                    }
                    fail("Accepted result after cancellation")
                }
                assertTrue(started.await(2, TimeUnit.SECONDS))
                withTimeout(1000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
                worker.close()
                assertFalse(worker.awaitTermination(0))
            } finally {
                release.countDown()
                worker.close()
                assertTrue(worker.awaitTermination(2000))
            }
        }
    }

    @Test fun completedWorkerReturnsValueAndPreservesReadFailure() = runBlocking {
        NotificationWorker().use { worker ->
            val start = SystemClock.elapsedRealtime()
            assertEquals("match", worker.observe(deadline()) { "match" })
            assertTrue(SystemClock.elapsedRealtime() - start < 3000)
            val original = IOException("controlled failure")
            try {
                worker.observe<String>(deadline()) { throw original }
                fail("Expected the original read failure")
            } catch (error: IOException) {
                assertSame(original, error)
            }
        }
    }
}
