package eu.taxido.customer.core.network

import kotlin.random.Random

/** Failures that pass by themselves; everything else needs new input or a new session. */
val Failure.transient get() = this == Failure.NETWORK || this == Failure.UNAVAILABLE || this == Failure.RATE_LIMITED

/** Exponential backoff 2-30 s, never shorter than the server's Retry-After (capped at one hour), plus jitter. */
fun retryDelay(attempt: Int, retryAfterMillis: Long = 0, jitter: Long = Random.nextLong(1_000)): Long =
    maxOf(minOf(2_000L shl attempt.coerceIn(0, 4), 30_000L), retryAfterMillis.coerceIn(0, 3_600_000L)) + jitter
