package eu.taxido.customer.core.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import kotlinx.serialization.json.jsonObject

/** The only HTTP adapter. No cookies/authenticator/logging; unsafe request bodies cannot repeat. */
class MobileHttpApi(baseUrl: String, debug: Boolean, private val requestTimeoutMillis: Long = 25_000,
    private val device: eu.taxido.customer.core.security.DeviceTokenStore? = null) : AuthApi, AccountApi, eu.taxido.customer.feature.rideoptions.RideOptionsTransport {
    private val epochGuard = Any()
    private var minimumEpoch = Long.MIN_VALUE
    private val base = baseUrl.toHttpUrl().also {
        require(requestTimeoutMillis > 0)
        require(it.encodedPath == "/" && it.query == null && it.fragment == null && it.username.isEmpty() && it.password.isEmpty())
        require(it.isHttps || (debug && it.scheme == "http" && it.host in setOf("10.0.2.2", "127.0.0.1", "localhost")))
    }
    private val client = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .retryOnConnectionFailure(false)
        .eventListener(object : okhttp3.EventListener() {
            override fun requestHeadersStart(call: Call) { call.request().tag(Sent::class.java)?.started = true }
        })
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // OkHttp may otherwise replay GET on 503 Retry-After: 0 inside a single call.
            if (response.code == 503 && chain.request().url.encodedPath.endsWith("/driver-location"))
                response.newBuilder().header("Retry-After", "60").build()
            else if (response.code == 503 && chain.request().url.encodedPath.startsWith("/api/v1/realtime/customer/") &&
                response.header("Retry-After")?.toLongOrNull() == 0L)
                response.newBuilder().header("Retry-After", "1").build()
            else response
        }
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS).callTimeout(requestTimeoutMillis, TimeUnit.MILLISECONDS).build()

    override suspend fun login(email: String, password: String, epoch: Long) = AuthJson.tokens(
        send("POST", "/api/v1/auth/login", AuthJson.body("email" to email, "password" to password), null, epoch, setOf(200)))
    override suspend fun completeRegistration(token: String, completionToken: String, email: String, password: String, epoch: Long) = AuthJson.tokens(
        send("POST", "/api/v1/auth/registration/complete", AuthJson.body("registrationToken" to token, "completionToken" to completionToken,
            "email" to email, "password" to password), null, epoch, setOf(200)))
    override suspend fun refresh(token: String, attempt: String, epoch: Long) = AuthJson.tokens(
        exchange("POST", "/api/v1/auth/refresh", AuthJson.body("refreshToken" to token), null, epoch, attempt = attempt) { read(it, setOf(200)) })
    override suspend fun me(access: String, epoch: Long) = AuthJson.identity(send("GET", "/api/v1/auth/me", null, access, epoch, setOf(200)))
    // Always the refresh-only logout form, including when the access token has expired.
    override suspend fun logout(refresh: String, epoch: Long) {
        send("POST", "/api/v1/auth/logout", AuthJson.body("refreshToken" to refresh), null, epoch, setOf(204))
    }
    override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String {
        val quote = path == "/api/v1/quotes" && method == "POST" ||
            path.matches(Regex("/api/v1/quotes/[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) && method == "GET"
        require(quote || path == "/api/v1/customers/me" && method in setOf("GET", "POST", "PATCH"))
        return send(method, path, body, access, epoch, if (quote && method == "POST") setOf(201) else if (method == "POST") setOf(200, 201) else setOf(200))
    }
    /** Public, credential-free estimate call: no Authorization header and no cookies (CookieJar.NO_COOKIES). One call = four estimates. */
    override suspend fun rideOptions(body: String): String =
        send("POST", "/api/v1/public/ride-options", body, null, Long.MAX_VALUE, setOf(200))
    override suspend fun startRegistration(email: String, epoch: Long) =
        AuthJson.grant(send("POST", "/api/v1/auth/registration", AuthJson.body("email" to email), null, epoch, setOf(202)), "registrationToken")
            .let { (token, expiresAt) -> StartedRegistration(token, expiresAt) }
    override suspend fun verify(token: String, email: String, code: String, epoch: Long) =
        AuthJson.grant(send("POST", "/api/v1/auth/registration/verify", AuthJson.body("registrationToken" to token, "email" to email, "code" to code),
            null, epoch, setOf(200)), "completionToken").first
    override suspend fun resend(token: String, email: String, epoch: Long) {
        exchange("POST", "/api/v1/auth/registration/resend", AuthJson.body("registrationToken" to token, "email" to email), null, epoch) {
            // An accepted request carries no data the app needs.
            if (!it.isSuccessful) read(it, setOf(202)) else if (it.code != 202) throw AuthException(Failure.PROTOCOL)
        }
    }
    override suspend fun requestReset(email: String, epoch: Long) {
        accepted(send("POST", "/api/v1/auth/password-reset/request", AuthJson.body("email" to email), null, epoch, setOf(202)))
    }
    override suspend fun confirmReset(token: String, password: String, epoch: Long) {
        send("POST", "/api/v1/auth/password-reset/confirm", AuthJson.body("token" to token, "newPassword" to password), null, epoch, setOf(204))
    }
    private fun accepted(body: String) {
        try {
            val message = kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject["message"] as? kotlinx.serialization.json.JsonPrimitive
            require(message?.isString == true)
        } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
    }
    override fun cancelBefore(epoch: Long) {
        synchronized(epochGuard) {
            minimumEpoch = maxOf(minimumEpoch, epoch)
            (client.dispatcher.queuedCalls() + client.dispatcher.runningCalls())
                .filter { (it.request().tag(Long::class.javaObjectType) ?: Long.MIN_VALUE) < minimumEpoch }.forEach { it.cancel() }
        }
    }

    override suspend fun booking(request: BookingRequest, access: String, epoch: Long): String {
        val path = when (request) {
            is BookingRequest.Cancel -> "/api/v1/bookings/${request.id}/cancel"
            is BookingRequest.Rate -> "/api/v1/bookings/${request.id}/rating"
            is BookingRequest.Command -> "/api/v1/bookings/${request.id}/${request.action.path}"
            is BookingRequest.Assignment -> "/api/v1/bookings/${request.id}/assignment"
            is BookingRequest.Detail -> "/api/v1/bookings/${request.id}"
            is BookingRequest.DriverLocation -> "/api/v1/bookings/${request.id}/driver-location"
            else -> "/api/v1/bookings"
        }
        val list = request as? BookingRequest.List
        val body = when (request) {
            is BookingRequest.Rate -> """{"stars":${request.stars}}"""
            is BookingRequest.Command -> request.category?.let { """{"category":"${it.name}"}""" } ?: "{}"
            else -> null
        }
        return send(request.method, path, body,
            access, epoch, if (request is BookingRequest.DriverLocation) setOf(200, 204) else setOf(200), list = list)
    }

    override suspend fun bookingDriverImage(id: java.util.UUID, access: String, epoch: Long): ByteArray =
        exchange("GET", "/api/v1/bookings/$id/driver-image", null, access, epoch, accept = "image/png") { response ->
            if (!response.isSuccessful) read(response, setOf(200))
            val type = response.body.contentType()
            val source = response.body.source()
            val max = 2L * 1024 * 1024
            if (response.code != 200 || type?.type != "image" || type.subtype != "png" ||
                response.body.contentLength() > max || source.request(max + 1)) throw AuthException(Failure.PROTOCOL)
            source.readByteArray().also { if (it.isEmpty()) throw AuthException(Failure.PROTOCOL) }
        }

    override suspend fun payment(request: PaymentIntentRequest, access: String, epoch: Long): String {
        val path = when (request) {
            PaymentIntentRequest.Methods -> "/api/v1/payments/methods"
            is PaymentIntentRequest.Create -> "/api/v1/payment-intents"
            is PaymentIntentRequest.Read -> "/api/v1/payment-intents/${request.id}"
            is PaymentIntentRequest.Reconcile -> "/api/v1/payment-intents/${request.id}/reconcile"
        }
        val body = when (request) {
            is PaymentIntentRequest.Create -> AuthJson.body("intentId" to request.intentId.toString(), "quoteId" to request.quoteId.toString())
            is PaymentIntentRequest.Reconcile -> "{}"
            else -> null
        }
        val key = when (request) { is PaymentIntentRequest.Create -> request.key; is PaymentIntentRequest.Reconcile -> request.key; else -> null }
        return send(request.method, path, body, access, epoch, setOf(200), key)
    }

    override suspend fun activeCustomerSnapshot(access: String, epoch: Long): String =
        exchange("GET", "/api/v1/realtime/customer/active-v2/snapshot", null, access, epoch) {
            read(it, setOf(200), 2L * 1024 * 1024)
        }

    override suspend fun activeCustomerChange(eventId: java.util.UUID, cursor: String, access: String, epoch: Long): String {
        require(customerCursor.matches(cursor))
        return exchange("GET", "/api/v1/realtime/customer/active-v2/events/$eventId", null, access, epoch,
            eventCursor = cursor) { read(it, setOf(200), 2L * 1024 * 1024) }
    }

    // RT-02 defaults to a 15 s heartbeat and the web ingress has a 45 s idle timeout.
    private val streamClient = client.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(45, TimeUnit.SECONDS).build()

    override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: java.util.UUID?, opened: () -> Unit, acceptFrame: (CustomerFrame) -> Unit) {
        require(customerCursor.matches(cursor))
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
        exchange<Unit>("GET", "/api/v1/realtime/customer/stream", null, access, epoch,
            accept = "text/event-stream", eventCursor = cursor, trackingBooking = trackingBooking) { response ->
            if (!response.isSuccessful) read(response, setOf(200))
            val type = response.body.contentType()
            if (response.code != 200 || type?.type != "text" || type.subtype != "event-stream")
                throw AuthException(Failure.PROTOCOL)
            if (trackingBooking != null && response.header("X-Tracking-Authorization") != "lease-v1")
                throw AuthException(Failure.CONFLICT, "TRACKING_CAPABILITY_REQUIRED")
            opened()
            readCustomerFrames(response.body.source()) { frame ->
                if (!job.isActive || synchronized(epochGuard) { epoch < minimumEpoch }) throw AuthException(Failure.STALE)
                acceptFrame(frame)
            }
        }
    }

    private suspend fun send(method: String, path: String, body: String?, access: String?, epoch: Long, expected: Set<Int>,
        bookingKey: String? = null, list: BookingRequest.List? = null): String =
        exchange(method, path, body, access, epoch, bookingKey, list) {
            val limit = if (path == "/api/v1/quotes" || path.startsWith("/api/v1/quotes/")) 256L * 1024 else 64L * 1024
            read(it, expected, limit)
        }

    private suspend fun <T> exchange(method: String, path: String, body: String?, access: String?, epoch: Long,
        bookingKey: String? = null, list: BookingRequest.List? = null, accept: String = "application/json",
        eventCursor: String? = null, trackingBooking: java.util.UUID? = null, attempt: String? = null, decode: (Response) -> T): T {
        val url = base.newBuilder().encodedPath(path).apply {
            trackingBooking?.let { addQueryParameter("trackingBooking", it.toString()) }
            list?.let { addQueryParameter("scope", it.scope.name); addQueryParameter("limit", "20"); it.cursor?.let { cursor -> addQueryParameter("cursor", cursor) } }
        }.build()
        val request = Request.Builder().url(url)
            .tag(Long::class.javaObjectType, epoch).header("Accept", accept)
            .header("Cache-Control", "no-store")
        if (access != null) request.header("Authorization", "Bearer $access")
        val streaming = accept == "text/event-stream"
        if (eventCursor != null) request.header(if (streaming) "Last-Event-ID" else "X-Realtime-Cursor", eventCursor)
        if (bookingKey != null) request.header("Idempotency-Key", bookingKey)
        if (attempt != null) request.header("X-Refresh-Attempt", attempt)
        val identifiesDevice = path in DEVICE_PATHS
        if (identifiesDevice) withContext(Dispatchers.IO) { device?.load() }?.let { request.header(DEVICE_HEADER, it) }
        val requestBody = if (method == "GET") null else {
            val delegate = (body ?: "").toRequestBody("application/json".toMediaType())
            object : RequestBody() {
                override fun contentType() = delegate.contentType()
                override fun contentLength() = delegate.contentLength()
                override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
                // retryOnConnectionFailure=false alone does not prevent 503 Retry-After: 0 follow-ups.
                override fun isOneShot() = true
            }
        }
        request.method(method, requestBody)
        fun isStale() = synchronized(epochGuard) { epoch < minimumEpoch }
        val sent = Sent()
        request.tag(Sent::class.java, sent)
        // The coroutine deadline also covers a cancelled call whose callback is still waiting on DNS.
        suspend fun execute(): T = suspendCancellableCoroutine { continuation ->
            val call = (if (streaming) streamClient else client).newCall(request.build())
            continuation.invokeOnCancellation { call.cancel() }
            val callback = object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(if (isStale()) AuthException(Failure.STALE)
                        else AuthException(Failure.NETWORK, unsent = !sent.started))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (!continuation.isActive) return
                            if (isStale()) throw AuthException(Failure.STALE)
                            Result.success(decode(it).also { _ ->
                                if (identifiesDevice) it.header(DEVICE_HEADER)?.let { token -> device?.save(token) }
                            })
                        }
                    } catch (error: Exception) {
                        Result.failure(if (error is AuthException) error else AuthException(Failure.NETWORK))
                    }
                    if (isStale()) continuation.resumeWithException(AuthException(Failure.STALE))
                    else continuation.resumeWith(result)
                }
            }
            // Refusal can resume an unconfined caller, so publish it outside the transport monitor.
            val stale = synchronized(epochGuard) {
                if (epoch < minimumEpoch) true
                else {
                    if (continuation.isActive) call.enqueue(callback)
                    false
                }
            }
            if (stale) continuation.resumeWithException(AuthException(Failure.STALE))
        }
        return withContext(Dispatchers.IO) {
            if (streaming) execute() else withTimeoutOrNull(requestTimeoutMillis) { execute() } ?: throw AuthException(Failure.NETWORK)
        }
    }

    private class Sent { @Volatile var started = false }
    private companion object {
        const val DEVICE_HEADER = "X-Device-Token"
        val DEVICE_PATHS = setOf("/api/v1/auth/login", "/api/v1/auth/registration/complete", "/api/v1/auth/password-reset/confirm")
    }

    private fun read(response: Response, expected: Set<Int>, limit: Long = 64L * 1024): String {
        if (!response.isSuccessful) {
            // Only allowlisted machine codes cross this boundary; never server text.
            val code = if (response.body.contentType()?.let { it.type == "application" && it.subtype == "json" } == true) try {
                val source = response.body.source()
                if (response.body.contentLength() > 65536 || source.request(65537)) null
                else kotlinx.serialization.json.Json.parseToJsonElement(source.readUtf8()).jsonObject["code"]
                    ?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.takeIf { it.isString && it.content in setOf(
                        "INVALID_VERIFICATION", "INVALID_REGISTRATION", "EMAIL_ALREADY_REGISTERED", "INVALID_RESET",
                        "CUSTOMER_NOT_FOUND", "INVALID_REQUEST", "ROUTE_NOT_FOUND", "ROUTE_POINT_SOURCE_UNSUPPORTED",
                        "ROUTING_TIMEOUT", "ROUTING_UPSTREAM_LIMITED", "ROUTING_RATE_LIMITED", "ROUTING_BUSY",
                        "ROUTING_UNAVAILABLE", "ROUTING_INVALID", "ROUTING_UPSTREAM_ERROR", "TARIFF_UNAVAILABLE",
                        "PRICE_UNAVAILABLE", "QUOTE_EXPIRED", "QUOTE_NOT_FOUND", "BOOKING_NOT_FOUND", "INVALID_IDEMPOTENCY_KEY",
                        "IDEMPOTENCY_CONFLICT", "QUOTE_ALREADY_USED", "BOOKING_STATE_CONFLICT", "CUSTOMER_PROFILE_REQUIRED",
                        "RESYNC_REQUIRED", "RIDE_TRACKING_INACTIVE", "INTENT_NOT_FOUND",
                        "GOPAY_ADMISSION_DENIED", "PAYMENT_RECOVERY_REQUIRED",
                        "PUBLIC_ESTIMATES_DISABLED", "PUBLIC_ESTIMATES_UNAVAILABLE", "PUBLIC_BUDGET_EXHAUSTED", "PUBLIC_CREDENTIALS_REJECTED") }?.content
            } catch (_: Exception) { null } else null
            throw AuthException(when (response.code) {
            400 -> Failure.BAD_REQUEST; 401 -> Failure.UNAUTHORIZED; 403 -> Failure.FORBIDDEN
            404 -> Failure.NOT_FOUND; 409 -> Failure.CONFLICT; 422 -> Failure.UNPROCESSABLE
            429 -> Failure.RATE_LIMITED; 503 -> Failure.UNAVAILABLE
            in 500..599 -> Failure.UNAVAILABLE; else -> Failure.PROTOCOL
        }, code, retryAfterMillis = response.header("Retry-After")?.let { value ->
            value.toLongOrNull()?.coerceIn(0, Long.MAX_VALUE / 1000)?.times(1000)
                ?: response.headers.getDate("Retry-After")?.let { (it.time - System.currentTimeMillis()).coerceAtLeast(0) }
        } ?: 0)
        } // Never expose untrusted server text or include auth response bodies in exceptions.
        if (response.code !in expected) throw AuthException(Failure.PROTOCOL)
        val source = response.body.source()
        if (response.body.contentLength() > limit || source.request(limit + 1)) throw AuthException(Failure.PROTOCOL)
        val bytes = source.readByteArray()
        if (response.code == 204) {
            if (bytes.isNotEmpty()) throw AuthException(Failure.PROTOCOL)
            return ""
        }
        if (bytes.isEmpty()) throw AuthException(Failure.PROTOCOL)
        if (response.body.contentType()?.let { it.type == "application" && it.subtype == "json" } != true) throw AuthException(Failure.PROTOCOL)
        return bytes.toString(Charsets.UTF_8)
    }
}
