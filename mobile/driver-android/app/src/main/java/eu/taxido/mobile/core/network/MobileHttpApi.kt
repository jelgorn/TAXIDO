package eu.taxido.mobile.core.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** The only HTTP adapter. No cookies/authenticator/logging; unsafe request bodies cannot repeat. */
class MobileHttpApi(baseUrl: String, debug: Boolean, private val requestTimeoutMillis: Long = 25_000,
    idleConnectionMillis: Long = 20_000,
    private val device: eu.taxido.mobile.core.security.DeviceTokenStore? = null) : AuthApi {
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
        // Drop idle connections before servers and proxies do (30 s and up). OkHttp does not health-check
        // a pooled connection for a GET, so a socket closed by the peer fails the read.
        .connectionPool(ConnectionPool(5, idleConnectionMillis, TimeUnit.MILLISECONDS))
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS).callTimeout(requestTimeoutMillis, TimeUnit.MILLISECONDS).build()

    private val singleAttempt = client.newBuilder().addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        // OkHttp otherwise follows a 503 with zero delay before the caller can apply its retry policy.
        if (response.code == 503 && response.header("Retry-After")?.toLongOrNull() == 0L)
            response.newBuilder().removeHeader("Retry-After").build()
        else response
    }.build()

    private val streaming = singleAttempt.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS).build()
    private val uploading = singleAttempt.newBuilder().callTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    override suspend fun stream(cursor: String, access: String, epoch: Long, opened: () -> Unit, heartbeat: () -> Unit, frame: (DriverFrame) -> Unit) {
        exchange("GET", "/api/v1/realtime/driver/stream", null, access, epoch,
            accept = "text/event-stream", cursor = cursor, stream = true) { response ->
            if (!response.isSuccessful) read(response, 200)
            val type = response.body.contentType()
            if (response.code != 200 || type?.type != "text" || type.subtype != "event-stream")
                throw AuthException(Failure.PROTOCOL)
            opened()
            readDriverFrames(response.body.source(), heartbeat, frame)
        }
    }

    override suspend fun realtime(request: DriverRealtimeRequest, access: String, epoch: Long): String {
        val receipt = request is DriverRealtimeRequest.Receipt
        return exchange(if (receipt) "POST" else "GET", "/api/v1/realtime/driver/${request.path}", null, access, epoch,
            cursor = request.cursor, transport = singleAttempt) {
            if (receipt || !it.isSuccessful) read(it, if (receipt) 204 else 200)
            else {
                if (it.code != 200) throw AuthException(Failure.PROTOCOL)
                readJson(it, 2L * 1024 * 1024)
            }
        }
    }

    override suspend fun login(email: String, password: String, epoch: Long) = AuthJson.tokens(
        send("POST", "/api/v1/auth/login", AuthJson.body("email" to email, "password" to password), null, epoch, 200))
    override suspend fun completeRegistration(token: String, completionToken: String, email: String, password: String, epoch: Long) = AuthJson.tokens(
        send("POST", "/api/v1/auth/registration/complete", AuthJson.body("registrationToken" to token, "completionToken" to completionToken,
            "email" to email, "password" to password), null, epoch, 200))
    override suspend fun anonymous(path: String, body: String, epoch: Long): String {
        val (expected, answers) = requireNotNull(mapOf("/api/v1/auth/registration" to (202 to true), "/api/v1/auth/registration/resend" to (202 to false),
            "/api/v1/auth/registration/verify" to (200 to true), "/api/v1/auth/password-reset/request" to (202 to false))[path])
        return exchange("POST", path, body, null, epoch) {
            // Other accepted requests carry no data the app needs.
            if (answers || !it.isSuccessful) read(it, expected) else if (it.code != expected) throw AuthException(Failure.PROTOCOL) else ""
        }
    }
    override suspend fun upload(path: String, jpeg: ByteArray, access: String, epoch: Long, progress: (Float) -> Unit): String {
        require(Regex("/api/v1/driver-registration/files/(PROFILE|LICENCE_FRONT|LICENCE_BACK|VEHICLE)").matches(path))
        val body = object : RequestBody() {
            override fun contentType() = "image/jpeg".toMediaType()
            override fun contentLength() = jpeg.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                var sent = 0
                while (sent < jpeg.size) {
                    val count = minOf(16 * 1024, jpeg.size - sent)
                    sink.write(jpeg, sent, count)
                    sink.flush()
                    sent += count
                    progress(sent.toFloat() / jpeg.size)
                }
            }
        }
        // A photo on a slow connection needs longer than an API call.
        return exchange("PUT", path, null, access, epoch, payload = body, timeoutMillis = 120_000, transport = uploading) { read(it, 200) }
    }
    override suspend fun registrationImage(path: String, access: String, epoch: Long): ByteArray {
        require(Regex("/api/v1/driver-registration/files/(PROFILE|LICENCE_FRONT|LICENCE_BACK|VEHICLE)").matches(path))
        return exchange("GET", path, null, access, epoch, accept = "image/*") {
            if (!it.isSuccessful) read(it, 200)
            val type = it.body.contentType()
            val source = it.body.source()
            val limit = 8L * 1024 * 1024
            if (it.code != 200 || type?.type != "image" || type.subtype !in setOf("png", "jpeg") ||
                it.body.contentLength() > limit || source.request(limit + 1)) throw AuthException(Failure.PROTOCOL)
            source.readByteArray().also { bytes -> if (bytes.isEmpty()) throw AuthException(Failure.PROTOCOL) }
        }
    }
    override suspend fun refresh(token: String, attempt: String, epoch: Long) = AuthJson.tokens(
        exchange("POST", "/api/v1/auth/refresh", AuthJson.body("refreshToken" to token), null, epoch, attempt = attempt) { read(it, 200) })
    override suspend fun me(access: String, epoch: Long) = AuthJson.identity(send("GET", "/api/v1/auth/me", null, access, epoch, 200))
    // Always the refresh-only logout form, including when the access token has expired.
    override suspend fun logout(refresh: String, epoch: Long) {
        send("POST", "/api/v1/auth/logout", AuthJson.body("refreshToken" to refresh), null, epoch, 204)
    }
    override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?) =
        apiRequest(method, path, body, access, epoch, query, null)

    override suspend fun requestChecked(method: String, path: String, body: String?, access: String, epoch: Long,
        query: OfferQuery?, admit: () -> Unit) = apiRequest(method, path, body, access, epoch, query, admit)

    private suspend fun apiRequest(method: String, path: String, body: String?, access: String, epoch: Long,
        query: OfferQuery?, admit: (() -> Unit)?): String {
        require(method in setOf("GET", "POST", "PUT", "PATCH", "DELETE"))
        require(path.startsWith("/api/v1/") && !path.startsWith("/api/v1/auth/") && !path.startsWith("/api/v1/web/"))
        require(!path.contains("..") && !path.contains('%') && !path.contains('\\') && !path.contains('#') && !path.contains('?'))
        require(Regex("/api/v1/[A-Za-z0-9/_-]+").matches(path))
        query?.validate(method, path)
        val boundedRead = method == "GET" && (admit != null && path == "/api/v1/drivers/me/offers" ||
            path.substringBeforeLast('/') in setOf("/api/v1/drivers/me/bookings/history", "/api/v1/drivers/me/earnings/sandbox"))
        val transport = if (boundedRead) singleAttempt else client
        val expected = if (method == "POST" && path.endsWith("/tracking-grant/revoke")) 204 else 200
        return exchange(method, path, body, access, epoch, query, admit = admit ?: {}, transport = transport) { read(it, expected) }
    }
    override fun cancelBefore(epoch: Long) {
        synchronized(epochGuard) {
            minimumEpoch = maxOf(minimumEpoch, epoch)
            (client.dispatcher.queuedCalls() + client.dispatcher.runningCalls())
                .filter { (it.request().tag(Long::class.javaObjectType) ?: Long.MIN_VALUE) < minimumEpoch }.forEach { it.cancel() }
        }
    }

    override suspend fun profileImage(access: String, epoch: Long): ByteArray =
        exchange("GET", "/api/v1/drivers/me/profile-image", null, access, epoch, accept = "image/png") {
            if (!it.isSuccessful) read(it, 200)
            val type = it.body.contentType()
            val source = it.body.source()
            val limit = 2L * 1024 * 1024
            if (it.code != 200 || type?.type != "image" || type.subtype != "png" ||
                it.body.contentLength() > limit || source.request(limit + 1)) throw AuthException(Failure.PROTOCOL)
            source.readByteArray().also { bytes -> if (bytes.isEmpty()) throw AuthException(Failure.PROTOCOL) }
        }

    private suspend fun send(method: String, path: String, body: String?, access: String?, epoch: Long, expected: Int?): String =
        exchange(method, path, body, access, epoch) { read(it, expected) }

    private suspend fun <T> exchange(method: String, path: String, body: String?, access: String?, epoch: Long,
        query: OfferQuery? = null, accept: String = "application/json", admit: () -> Unit = {}, cursor: String? = null,
        stream: Boolean = false, transport: OkHttpClient = if (stream) streaming else client, payload: RequestBody? = null,
        timeoutMillis: Long = requestTimeoutMillis, attempt: String? = null, decode: (Response) -> T): T {
        val url = base.newBuilder().encodedPath(path).apply {
            query?.let {
                if (it.from != null) addQueryParameter("from", it.from.toString())
                if (it.date != null) addQueryParameter("date", it.date.toString())
                else { addQueryParameter("page", it.page.toString()); addQueryParameter("size", it.size.toString()) }
            }
        }.build()
        val request = Request.Builder().url(url)
            .tag(Long::class.javaObjectType, epoch).header("Accept", accept)
            .header("Cache-Control", "no-store")
        if (access != null) request.header("Authorization", "Bearer $access")
        if (cursor != null) request.header(if (stream) "Last-Event-ID" else "X-Realtime-Cursor", cursor)
        if (attempt != null) request.header("X-Refresh-Attempt", attempt)
        val identifiesDevice = path in DEVICE_PATHS
        if (identifiesDevice) withContext(Dispatchers.IO) { device?.load() }?.let { request.header(DEVICE_HEADER, it) }
        val requestBody = if (method == "GET") null else payload ?: run {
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
        // The coroutine deadline also covers a cancelled call whose callback is still waiting on DNS.
        suspend fun execute(): T =
            suspendCancellableCoroutine<T> { continuation ->
                val sent = Sent()
                val call = transport.newCall(request.tag(Sent::class.java, sent).build())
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
                val refusal = try {
                    synchronized(epochGuard) {
                        if (epoch < minimumEpoch) AuthException(Failure.STALE)
                        else {
                            if (continuation.isActive) {
                                // This callback reads owner and lease snapshots without taking the auth guard.
                                admit()
                                if (continuation.isActive) call.enqueue(callback)
                            }
                            null
                        }
                    }
                } catch (error: AuthException) {
                    error
                } catch (error: CancellationException) {
                    continuation.cancel(error)
                    null
                }
                if (refusal != null) continuation.resumeWithException(refusal)
            }
        return if (stream) execute() else withTimeoutOrNull(timeoutMillis) { execute() } ?: throw AuthException(Failure.NETWORK)
    }

    private fun read(response: Response, expected: Int?): String {
        if (!response.isSuccessful) throw AuthException(when (response.code) {
            400, 413, 415 -> Failure.BAD_REQUEST; 401 -> Failure.UNAUTHORIZED; 403 -> Failure.FORBIDDEN
            404 -> Failure.NOT_FOUND; 409 -> Failure.CONFLICT; 422 -> Failure.UNPROCESSABLE
            429 -> Failure.RATE_LIMITED; 503 -> Failure.UNAVAILABLE
            in 500..599 -> Failure.UNAVAILABLE; else -> Failure.PROTOCOL
        }, activeBookingAbsent = isActiveBookingAbsent(response), retryAfterMillis = response.header("Retry-After")
            ?.toLongOrNull()?.coerceIn(0, Long.MAX_VALUE / 1000)?.times(1000) ?: 0,
            trackingConflict = readTrackingConflict(response), dispatchLocationStale = isDispatchLocationStale(response),
            arrivalRejectionCode = readArrivalRejection(response))
        if (expected != null && response.code != expected) throw AuthException(Failure.PROTOCOL)
        if (response.code == 204) {
            if (readBody(response).isNotEmpty()) throw AuthException(Failure.PROTOCOL)
            return ""
        }
        return readJson(response)
    }

    private fun isActiveBookingAbsent(response: Response): Boolean {
        if (response.code != 404 || response.request.method != "GET" ||
            response.request.url.encodedPath != "/api/v1/drivers/me/active-booking") return false
        return readErrorCode(response) == "ACTIVE_BOOKING_NOT_FOUND"
    }

    private fun isDispatchLocationStale(response: Response): Boolean =
        response.code == 422 && response.request.method == "PUT" &&
            response.request.url.encodedPath == "/api/v1/drivers/me/location" &&
            readErrorCode(response) == "LOCATION_STALE"

    private fun readArrivalRejection(response: Response): String? {
        val path = response.request.url.pathSegments
        if (response.code != 409 || response.request.method != "POST" ||
            path.take(5) != listOf("api", "v1", "drivers", "me", "bookings") || path.drop(6) != listOf("arrive")) return null
        return readErrorCode(response)
    }

    private fun readTrackingConflict(response: Response): TrackingConflict? {
        if (response.code != 409) return null
        val path = response.request.url.pathSegments
        if (path.take(5) != listOf("api", "v1", "drivers", "me", "bookings")) return null
        val operation = path.drop(6)
        val upload = response.request.method == "PUT" && operation == listOf("location")
        val lease = response.request.method == "POST" && operation.firstOrNull() == "tracking-grant" &&
            operation.size == 2 && operation.last() in setOf("confirm", "renew")
        if (!upload && !lease) return null
        return when (readErrorCode(response)) {
            "RIDE_TRACKING_GRANT_EXPIRED" -> TrackingConflict.EXPIRED
            "LOCATION_OUT_OF_ORDER" -> TrackingConflict.OUT_OF_ORDER.takeIf { upload }
            else -> null
        }
    }

    private fun readErrorCode(response: Response): String? =
        runCatching {
            val error = Json.parseToJsonElement(readJson(response)).jsonObject
            (error["code"] as? JsonPrimitive)?.takeIf { it.isString && error["status"] == JsonPrimitive(response.code) }?.content
        }.getOrNull()

    private fun readJson(response: Response, limit: Long = 64L * 1024): String {
        if (response.body.contentType()?.let { it.type == "application" && it.subtype == "json" } != true)
            throw AuthException(Failure.PROTOCOL)
        return readBody(response, limit).toString(Charsets.UTF_8)
    }

    private fun readBody(response: Response, limit: Long = 64L * 1024): ByteArray {
        val source = response.body.source()
        if (response.body.contentLength() > limit || source.request(limit + 1)) throw AuthException(Failure.PROTOCOL)
        return source.readByteArray()
    }
    private class Sent { @Volatile var started = false }
    private companion object {
        const val DEVICE_HEADER = "X-Device-Token"
        val DEVICE_PATHS = setOf("/api/v1/auth/login", "/api/v1/auth/registration/complete")
    }
}
