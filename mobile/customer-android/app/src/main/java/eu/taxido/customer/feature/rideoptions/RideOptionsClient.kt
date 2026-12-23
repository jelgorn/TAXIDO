package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Public, credential-free transport for POST /api/v1/public/ride-options. The only production implementation must be
 * MobileHttpApi (the single HTTP adapter): it sends no Authorization header and, through CookieJar.NO_COOKIES, no cookies.
 * Returns the raw 200 JSON body; non-2xx must surface as AuthException.
 */
interface RideOptionsTransport {
    suspend fun rideOptions(body: String): String
}

/** Why an estimate could not be produced. Each value has its own presentation text and recovery action. */
enum class RideOptionsFailure {
    OFFLINE, TIMEOUT, SERVER_UNAVAILABLE, ESTIMATES_DISABLED, RATE_LIMITED,
    ROUTE_NOT_FOUND, OUTSIDE_COVERAGE, POINT_SOURCE_UNSUPPORTED, REJECTED, INVALID_RESPONSE;

    /** The route itself must change; retrying the same request cannot help. */
    val needsRouteEdit: Boolean get() = this in setOf(ROUTE_NOT_FOUND, OUTSIDE_COVERAGE, POINT_SOURCE_UNSUPPORTED, REJECTED)
}

sealed interface RideOptionsResult {
    class Loaded(val snapshot: RideEstimateSnapshot) : RideOptionsResult
    class Failed(val failure: RideOptionsFailure, val retryAfterMillis: Long = 0) : RideOptionsResult
}

/**
 * One call = one server-side route computation = four estimates. No retries (retrying spends the public budget and
 * the user decides when to refresh). Cancellation always propagates; a timeout is reported as [RideOptionsFailure.TIMEOUT].
 */
class RideOptionsClient(private val transport: RideOptionsTransport,
    private val now: () -> Instant = { Instant.now() }, private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS) {
    init { require(timeoutMillis > 0) }

    suspend fun estimate(request: RideOptionsRequest): RideOptionsResult {
        val body = try { request.json() } catch (_: IllegalArgumentException) { return RideOptionsResult.Failed(RideOptionsFailure.REJECTED) }
        return try {
            val response = withTimeoutOrNull(timeoutMillis) { transport.rideOptions(body) }
                ?: return RideOptionsResult.Failed(RideOptionsFailure.TIMEOUT)
            val received = now()
            RideOptionsResult.Loaded(RideEstimateSnapshot(RideOptionsJson.parse(response), received))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: AuthException) {
            RideOptionsResult.Failed(error.toRideOptionsFailure(), error.retryAfterMillis)
        }
    }

    companion object {
        /** Slightly below MobileHttpApi's 25 s call timeout so a hung call yields TIMEOUT rather than NETWORK. */
        const val DEFAULT_TIMEOUT_MILLIS = 20_000L
    }
}

internal fun AuthException.toRideOptionsFailure(): RideOptionsFailure = when (code) {
    "ROUTE_NOT_FOUND" -> RideOptionsFailure.ROUTE_NOT_FOUND
    "ROUTING_OUTSIDE_COVERAGE" -> RideOptionsFailure.OUTSIDE_COVERAGE
    "ROUTE_POINT_SOURCE_UNSUPPORTED" -> RideOptionsFailure.POINT_SOURCE_UNSUPPORTED
    "PUBLIC_ESTIMATES_DISABLED" -> RideOptionsFailure.ESTIMATES_DISABLED
    "PUBLIC_BUDGET_EXHAUSTED" -> RideOptionsFailure.RATE_LIMITED
    else -> when (failure) {
        Failure.NETWORK -> RideOptionsFailure.OFFLINE
        Failure.PROTOCOL -> RideOptionsFailure.INVALID_RESPONSE
        Failure.RATE_LIMITED -> RideOptionsFailure.RATE_LIMITED
        Failure.UNPROCESSABLE -> RideOptionsFailure.ROUTE_NOT_FOUND
        Failure.BAD_REQUEST -> RideOptionsFailure.REJECTED
        else -> RideOptionsFailure.SERVER_UNAVAILABLE
    }
}
