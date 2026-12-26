package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.location.LocationReceipt
import eu.taxido.mobile.core.location.LocationSample
import eu.taxido.mobile.core.location.RideLocationReceipt
import eu.taxido.mobile.core.location.TrackingLease
import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.earnings.EarningsJson
import eu.taxido.mobile.feature.ride.*
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.serialization.json.*

/** Pinned to one verified /me identity and epoch, including before the first HTTP byte. */
class DriverRepository(val auth: AuthRepository, val identity: Identity, val epoch: Long,
    private val elapsedNanos: () -> Long = System::nanoTime) {
    private val root = "/api/v1/drivers/me"
    fun checkSession() {
        val s = auth.state.value
        if (s.status != SessionStatus.AUTHENTICATED || s.epoch != epoch || s.identity != identity || Role.DRIVER !in identity.roles)
            throw AuthException(Failure.STALE)
    }
    private suspend fun request(method: String, path: String, body: String? = null, query: OfferQuery? = null,
        admit: (() -> Unit)? = null): String {
        checkSession()
        val value = try { auth.request(method, path, body, query, epoch, admit) }
        catch (error: AuthException) {
            if (method != "GET" || error.failure != Failure.NETWORK) throw error
            checkSession()
            auth.request(method, path, body, query, epoch, admit)
        }
        checkSession()
        return value
    }
    private suspend fun <T> absent(read: suspend () -> T): T? = try { read() }
        catch (error: AuthException) { if (error.failure == Failure.NOT_FOUND) null else throw error }
    suspend fun readiness(retryNetwork: Boolean = false): DriverReadiness {
        val path = "$root/readiness"
        val response = if (retryNetwork) request("GET", path) else readOnce(path)
        return DriverJson.readiness(response, identity.accountId)
    }
    suspend fun profile(): DriverView? = absent { DriverJson.driver(request("GET", root), identity.accountId) }
    suspend fun earningsSummary() = EarningsJson.summary(readOnce("$root/earnings/summary"))
    suspend fun earnings(page: Int, size: Int) =
        EarningsJson.page(readOnce("$root/earnings", OfferQuery(page, size)), page, size)
    /** Totals computed by the server for all time and for one accounting day; today when [date] is null. */
    suspend fun sandboxEarningsSummary(date: java.time.LocalDate? = null) = EarningsJson.sandboxSummary(
        readOnce("$root/earnings/sandbox/summary", date?.let { OfferQuery(0, date = it) }), date)
    /** Every accounting day from [from] to [to], read by the server in one transaction. */
    suspend fun sandboxEarningsDays(from: java.time.LocalDate, to: java.time.LocalDate) = EarningsJson.sandboxDays(
        readOnce("$root/earnings/sandbox/summary", OfferQuery(0, date = to, from = from)), from, to)
    suspend fun sandboxEarnings(page: Int, size: Int) =
        EarningsJson.page(readOnce("$root/earnings/sandbox", OfferQuery(page, size)), page, size, sandbox = true)
    suspend fun sandboxEarning(booking: UUID) = absent {
        EarningsJson.sandboxDetail(readOnce("$root/earnings/sandbox/$booking"), booking)
    }
    suspend fun history(page: Int, size: Int) =
        DriverHistoryJson.page(readOnce("$root/bookings/history", OfferQuery(page, size)), page, size)
    suspend fun historyDetail(bookingId: UUID) =
        DriverHistoryJson.detail(readOnce("$root/bookings/history/$bookingId"), bookingId)

    private suspend fun readOnce(path: String, query: OfferQuery? = null): String {
        checkSession()
        val response = auth.request("GET", path, query = query, expectedEpoch = epoch)
        checkSession()
        return response
    }
    suspend fun vehicles() = DriverJson.vehicles(request("GET", "$root/vehicles"))
    suspend fun vehicle(): VehicleView? = absent { DriverJson.vehicle(request("GET", "$root/active-vehicle")) }
    suspend fun active(driverId: UUID): ActiveBooking? = absent { DriverJson.active(request("GET", "$root/active-booking"), driverId) }
    suspend fun ride(driverId: UUID): ActiveRide? = absent { ActiveRideJson.ride(request("GET", "$root/active-booking"), driverId) }
    internal suspend fun recoveryRide(driverId: UUID): ActiveRide? = try {
        ActiveRideJson.ride(request("GET", "$root/active-booking"), driverId)
    } catch (error: AuthException) {
        checkSession()
        if (error.failure != Failure.NOT_FOUND || !error.activeBookingAbsent) throw error
        null
    }
    suspend fun demoMapRoute(bookingId: UUID): String {
        checkSession()
        val body = auth.request("GET", "$root/bookings/$bookingId/demo-map-route", expectedEpoch = epoch)
        checkSession()
        return try {
            val value = Json.parseToJsonElement(body).jsonObject
            require(value.getValue("provider").jsonPrimitive.content.removePrefix("fixture_").startsWith("google_"))
            value.getValue("encodedPolyline").jsonPrimitive.content.also {
                require(it.length in 2..100_000 && it.all { char -> char in '?'..'~' })
            }
        } catch (_: IllegalArgumentException) { throw AuthException(Failure.PROTOCOL) }
          catch (_: NoSuchElementException) { throw AuthException(Failure.PROTOCOL) }
    }
    // Tracking recovery performs one safe read; no network retry loop or business command.
    suspend fun trackingActive(driverId: UUID): ActiveBooking? = absent {
        checkSession()
        val body = auth.request("GET", "$root/active-booking", expectedEpoch = epoch)
        checkSession()
        DriverJson.active(body, driverId)
    }
    private fun trackingGrant(bookingId: UUID) = "$root/bookings/$bookingId/tracking-grant"

    internal suspend fun prepareTracking(bookingId: UUID, attemptId: UUID, admit: () -> Unit): UUID =
        parseTracking(request("POST", trackingGrant(bookingId), AuthJson.body("attemptId" to attemptId.toString()),
            admit = admit)) { UUID.fromString(it.getValue("ticket").jsonPrimitive.content) }

    internal suspend fun confirmTracking(bookingId: UUID, ticket: UUID, admit: () -> Unit): TrackingLease =
        readTrackingLease(request("POST", trackingGrant(bookingId) + "/confirm", AuthJson.body("ticket" to ticket.toString()),
            admit = admit))

    internal suspend fun renewTracking(bookingId: UUID, ticket: UUID, expiresAt: Instant, admit: () -> Unit): TrackingLease =
        readTrackingLease(request("POST", trackingGrant(bookingId) + "/renew",
            AuthJson.body("ticket" to ticket.toString(), "expiresAt" to expiresAt.toString()), admit = admit))

    internal suspend fun revokeTracking(bookingId: UUID, ticket: UUID, revision: Long, admit: (() -> Unit)? = null) {
        request("POST", trackingGrant(bookingId) + "/revoke", AuthJson.body("ticket" to ticket.toString()), admit = {
            if (!auth.state.value.authorizes(epoch, revision)) throw AuthException(Failure.STALE)
            admit?.invoke()
        })
    }

    private fun readTrackingLease(body: String): TrackingLease = parseTracking(body) { value ->
        fun instant(name: String) = DriverJson.instant(value.getValue(name).jsonPrimitive.content)
        TrackingLease(instant("serverNow"), instant("expiresAt"), instant("renewAfter"))
    }

    private fun <T> parseTracking(body: String, parse: (JsonObject) -> T): T = try {
        parse(Json.parseToJsonElement(body).jsonObject)
    } catch (_: IllegalArgumentException) {
        throw AuthException(Failure.PROTOCOL)
    } catch (_: NoSuchElementException) {
        throw AuthException(Failure.PROTOCOL)
    }

    suspend fun rideLocation(bookingId: UUID, sample: LocationSample, trackingGrant: UUID? = null, admit: (() -> Unit)? = null): RideLocationReceipt {
        val body = buildJsonObject {
            put("latitude", sample.latitude); put("longitude", sample.longitude)
            put("accuracyMeters", sample.accuracyMeters); put("observedAt", sample.observedAt.toString())
            trackingGrant?.let { put("trackingGrant", it.toString()) }
        }.toString()
        val response = request("PUT", "$root/bookings/$bookingId/location", body, admit = admit)
        return try {
            val v = Json.parseToJsonElement(response).jsonObject
            require(v.keys == setOf("observedAt", "receivedAt", "expiresAt"))
            fun instant(k: String) = DriverJson.instant((v.getValue(k) as JsonPrimitive).also { require(it.isString) }.content)
            RideLocationReceipt(instant("observedAt"), instant("receivedAt"), instant("expiresAt")).also {
                require(it.observedAt == sample.observedAt.truncatedTo(ChronoUnit.MICROS))
                val start = minOf(it.observedAt, it.receivedAt)
                require(Duration.between(start, it.expiresAt) in Duration.ofSeconds(5)..Duration.ofMinutes(2))
                require(it.observedAt <= it.receivedAt.plusSeconds(2) && it.observedAt > it.receivedAt.minusSeconds(45))
                require(it.expiresAt > it.receivedAt)
            }
        } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
    }
    suspend fun contact(snapshot: ActiveRide): CustomerContact {
        checkSession()
        val body = auth.requestOptionalGet("$root/active-booking/customer-contact", epoch)
        checkSession()
        return ActiveRideJson.contact(body, snapshot)
    }
    suspend fun rideCommand(intent: PendingCommand, admit: (() -> Unit)? = null): ActiveRide {
        require(intent.operation == DriverOperation.ARRIVE || intent.operation == DriverOperation.START)
        val body = intent.arrivalMode?.let { mode -> buildJsonObject { put("mode", mode.name) }.toString() }
        return ActiveRideJson.ride(request("POST", "$root/bookings/${requireNotNull(intent.bookingId)}/${intent.operation.name.lowercase()}", body, admit = admit), intent.driverId, intent)
    }
    internal suspend fun terminalArrivalStartConfirmed(intent: PendingCommand): Boolean? = absent {
        ActiveRideJson.terminalArrivalStartConfirmed(readOnce("$root/bookings/${requireNotNull(intent.bookingId)}/arrival-start-status"), intent)
    }
    internal suspend fun releasedBy(bookingId: UUID): String? = absent {
        ActiveRideJson.releasedBy(readOnce("$root/bookings/$bookingId/arrival-start-status"), bookingId)
    }
    suspend fun complete(intent: PendingCommand, admit: (() -> Unit)? = null): CompletionView {
        require(intent.operation == DriverOperation.COMPLETE)
        return ActiveRideJson.completion(request("POST", "$root/bookings/${requireNotNull(intent.bookingId)}/complete", admit = admit), intent)
    }
    suspend fun abort(intent: PendingCommand, admit: (() -> Unit)? = null): AbortView {
        require(intent.operation == DriverOperation.ABORT)
        val body = buildJsonObject {
            put("driverId", intent.driverId.toString())
            put("vehicleId", requireNotNull(intent.vehicleId).toString())
            put("reason", requireNotNull(intent.abortReason).name)
            if (intent.incident) put("confirmIncident", true)
        }.toString()
        return ActiveRideJson.abort(request("POST", "$root/bookings/${requireNotNull(intent.bookingId)}/abort", body, admit = admit), intent)
    }
    suspend fun abortReceipt(intent: PendingCommand): AbortView? = absent {
        ActiveRideJson.abort(request("GET", "$root/bookings/${requireNotNull(intent.bookingId)}/abort"), intent, originalCommand = false)
    }
    /** History holds only finished rides: completed, or ended early by this Driver or by support. */
    suspend fun endedInHistory(bookingId: UUID): Boolean = finishedRide(bookingId) != null
    suspend fun finishedRide(bookingId: UUID): DriverHistoryRide? = absent { historyDetail(bookingId) }?.ride
    suspend fun offers(page: Int, size: Int = 20): OfferPage {
        val started = elapsedNanos()
        return DriverJson.page(request("GET", "$root/offers", query = OfferQuery(page, size)), page, size, started)
    }
    internal suspend fun fallbackOffers(page: Int): OfferPage {
        val started = elapsedNanos()
        checkSession()
        val credentials = auth.state.value.revision
        val body = auth.request("GET", "$root/offers", query = OfferQuery(page, 20), expectedEpoch = epoch) {
            if (auth.state.value.revision != credentials) throw AuthException(Failure.STALE)
        }
        checkSession()
        return DriverJson.page(body, page, 20, started)
    }

    suspend fun offer(id: UUID): OfferView {
        // Count the full request time so transport or an auth refresh cannot extend the offer.
        val started = elapsedNanos()
        return DriverJson.offer(request("GET", "$root/offers/$id"), id, started)
    }
    suspend fun presence(intent: PendingCommand, admit: (() -> Unit)? = null): DriverView = DriverJson.driver(request("PATCH", "$root/presence",
        buildJsonObject { put("online", requireNotNull(intent.online)) }.toString(), admit = admit), identity.accountId).also {
        if (it.driverId != intent.driverId || it.online != intent.online) throw AuthException(Failure.PROTOCOL)
    }
    suspend fun accept(intent: PendingCommand, admit: (() -> Unit)? = null) = DriverJson.acceptance(request("POST", "$root/offers/${requireNotNull(intent.offerId)}/accept", admit = admit), intent)
    suspend fun decline(intent: PendingCommand, admit: (() -> Unit)? = null): OfferView = DriverJson.offer(request("POST", "$root/offers/${requireNotNull(intent.offerId)}/decline", admit = admit), intent.offerId).also {
        if (it.bookingId != intent.bookingId || it.vehicleId != intent.vehicleId || it.status != OfferStatus.DECLINED) throw AuthException(Failure.PROTOCOL)
    }
    suspend fun location(driverId: UUID, sample: LocationSample, trackingGrant: UUID? = null, admit: (() -> Unit)? = null): LocationReceipt {
        val body = buildJsonObject {
            put("latitude", sample.latitude); put("longitude", sample.longitude)
            put("accuracyMeters", sample.accuracyMeters); put("observedAt", sample.observedAt.toString())
            trackingGrant?.let { put("trackingGrant", it.toString()) }
        }.toString()
        val response = request("PUT", "$root/location", body, admit = admit)
        return try {
            val v = Json.parseToJsonElement(response).jsonObject
            require(v.keys == setOf("driverId", "observedAt", "receivedAt", "expiresAt"))
            fun text(k: String) = (v.getValue(k) as JsonPrimitive).also { require(it.isString) }.content
            LocationReceipt(DriverJson.uuid(text("driverId")), DriverJson.instant(text("observedAt")),
                DriverJson.instant(text("receivedAt")), DriverJson.instant(text("expiresAt"))).also {
                require(it.driverId == driverId && it.observedAt == sample.observedAt.truncatedTo(ChronoUnit.MICROS))
                val start = minOf(it.observedAt, it.receivedAt)
                require(Duration.between(start, it.expiresAt) in Duration.ofSeconds(5)..Duration.ofMinutes(2))
                require(it.observedAt <= it.receivedAt.plusSeconds(5) && it.observedAt > it.receivedAt.minusSeconds(120))
            }
        } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
    }
}
