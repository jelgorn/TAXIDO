package eu.taxido.mobile

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal class NotificationWaitTimeout : AssertionError("System notification deadline expired")

internal class NotificationDeadline(private val nowNanos: () -> Long) {
    private val end = nowNanos() + 3_000_000_000L

    suspend fun remaining(): Long {
        currentCoroutineContext().ensureActive()
        return (end - nowNanos()).also { if (it <= 0) throw NotificationWaitTimeout() }
    }

    suspend fun pause() {
        delay(minOf(20L, (remaining() + 999_999) / 1_000_000))
    }

    suspend fun <T : Any> await(sample: suspend () -> T?): T {
        while (true) {
            remaining()
            val result = sample()
            remaining()
            if (result != null) return result
            pause()
        }
    }
}

internal class NotificationWorkerBusy : IllegalStateException("Notification worker still occupied")

internal class NotificationWorker : AutoCloseable {
    private val occupied = AtomicBoolean()
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1)) { task ->
        Thread(task, "md01-notification-worker").apply { isDaemon = true }
    }

    // The worker owns all I/O resources. Only the observed value may cross back to the coordinator.
    suspend fun <T : Any> observe(deadline: NotificationDeadline, operation: suspend () -> T): T {
        val result = withTimeoutOrNull((deadline.remaining() + 999_999) / 1_000_000) {
            suspendCancellableCoroutine<T> { continuation ->
                if (!occupied.compareAndSet(false, true)) {
                    continuation.resumeWith(Result.failure(NotificationWorkerBusy()))
                    return@suspendCancellableCoroutine
                }
                val job = Job()
                continuation.invokeOnCancellation { job.cancel() }
                try {
                    executor.execute {
                        val observed = runCatching {
                            runBlocking(job) {
                                deadline.remaining()
                                operation().also { deadline.remaining() }
                            }
                        }
                        job.complete()
                        occupied.set(false)
                        continuation.resumeWith(observed)
                    }
                } catch (error: RejectedExecutionException) {
                    job.cancel()
                    occupied.set(false)
                    continuation.resumeWith(Result.failure(error))
                }
            }
        } ?: throw NotificationWaitTimeout()
        deadline.remaining()
        return result
    }

    override fun close() = executor.shutdown()

    fun awaitTermination(timeoutMs: Long): Boolean = executor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
}

// Own the descriptor until EOF, timeout or cancellation. No reader thread can block in read().
internal suspend fun NotificationDeadline.readKeys(pipe: ParcelFileDescriptor): String = pipe.use {
    val fd = it.fileDescriptor
    remaining()
    val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
    Os.fcntlInt(fd, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        remaining()
        val count = try {
            Os.read(fd, buffer, 0, buffer.size)
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.EAGAIN && error.errno != OsConstants.EINTR) throw error
            pause()
            continue
        }
        remaining()
        if (count == 0) break
        if (bytes.size() + count > 65_536) throw IOException("System notification list exceeds test limit")
        bytes.write(buffer, 0, count)
    }
    bytes.toString(Charsets.UTF_8.name())
}
