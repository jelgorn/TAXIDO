package eu.taxido.customer.feature.quote

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.rideoptions.RideRouteSummary
import eu.taxido.customer.feature.route.*
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.first

class QuoteView(val quoteId: UUID, val owner: UUID, val category: VehicleCategory,
    val distanceMeters: BigDecimal?, val durationSeconds: BigDecimal?, val grossTotal: BigDecimal,
    val netTotal: BigDecimal, val vatTotal: BigDecimal, val vatPercent: BigDecimal,
    val createdAt: Instant, val expiresAt: Instant, val road: List<Coordinates>? = null,
    val availability: QuoteAvailability? = null, val googleRoute: Boolean = false,
    val operationalPoints: List<Coordinates>? = null) {
    fun expired(now: Instant) = !now.isBefore(expiresAt)
    /** A quote made from a held estimate carries no Google metrics; the estimate of the same route already has them on this device. */
    fun withRoute(held: RideRouteSummary) = if (distanceMeters != null) this else QuoteView(quoteId, owner, category, held.distanceMeters,
        held.durationSeconds, grossTotal, netTotal, vatTotal, vatPercent, createdAt, expiresAt, held.road, availability,
        held.googleRoute, operationalPoints ?: held.operationalPoints)
    override fun toString() = "QuoteView[redacted]"
}

enum class QuoteAvailability { SERVICE_NOT_READY, NO_NEARBY_DRIVER, CANDIDATE_DETECTED, AVAILABILITY_UNKNOWN }

object QuoteJson {
    fun parse(body: String, draft: RouteDraft, owner: UUID, now: Instant = Instant.now(), withoutMetrics: Boolean = false): QuoteView = try {
        require(draft.error() == null)
        val root = Json.parseToJsonElement(body).jsonObject
        fun JsonObject.obj(name: String) = getValue(name).jsonObject
        fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.let { require(it.isString); it.content }
        fun JsonObject.uuid(name: String): UUID {
            val text = text(name); require(text.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")))
            return UUID.fromString(text)
        }
        fun JsonObject.decimal(name: String, max: String, scale: Int, positive: Boolean = false): BigDecimal {
            val raw = getValue(name).jsonPrimitive; require(!raw.isString)
            require(raw.content.length <= 40)
            return raw.content.toBigDecimal().also {
                require(it.signum() >= (if (positive) 1 else 0) && it <= max.toBigDecimal() && it.stripTrailingZeros().scale() <= scale)
            }
        }
        fun point(actual: JsonElement): Coordinates {
            val point = actual.jsonObject
            val lat = point.getValue("latitude").jsonPrimitive; val lon = point.getValue("longitude").jsonPrimitive
            require(!lat.isString && !lon.isString && lat.content.length <= 32 && lon.content.length <= 32)
            fun plain(value: JsonPrimitive) = value.content.toBigDecimal().stripTrailingZeros().also {
                require(it.precision() <= 18 && it.scale() <= 7 && it.scale() >= -3)
            }.toPlainString()
            return requireNotNull(Coordinates.parse(plain(lat), plain(lon)))
        }
        fun points(value: JsonObject) = listOf(point(value.getValue("pickup")), point(value.getValue("dropoff"))).also {
            require((value["stops"]?.jsonArray?.size ?: 0) == 0) // A ride is a single A to B transfer.
        }
        val id = root.uuid("quoteId"); require(root.uuid("ownerAccountId") == owner)
        val route = root.obj("route"); val request = route.obj("request"); val tariff = root.obj("tariff"); val amounts = root.obj("breakdown")
        require(root.text("currency") == "EUR" && tariff.text("currency") == "EUR" && tariff.text("serviceType") == "TAXI")
        require(tariff.text("vehicleCategory") == draft.vehicleCategory.name)
        tariff.uuid("id")
        require(tariff.text("algorithm") == "LEGACY_KM_MIN_V1")
        val entries = draft.entries().map { requireNotNull(it.point) }
        val requested = points(request)
        require(requested == entries.map { it.coordinates })
        for (code in listOf("pickupRegionCode", "pickupMunicipalityCode", "dropoffMunicipalityCode")) require(route.text(code).matches(Regex("[A-Z0-9_-]{1,32}")))
        val provider = route.text("provider")
        require(provider.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        val places = root["placesPositions"]?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList()
        require(places == entries.mapIndexedNotNull { index, entry -> index.takeIf { entry.googlePlace || entry.source == "PLACES" } })
        val operational = route["operationalRequest"]?.takeUnless { it == JsonNull }?.jsonObject?.let(::points)
        if (operational != null) {
            require(operational.size == entries.size && operational.zipWithNext().none { (a, b) -> a == b })
            require(operational.indices.all { i -> operational[i] == requested[i] || entries[i].googlePlace })
        }
        val transient = withoutMetrics && (provider.startsWith("google_") || provider == "fixture_google_nationwide")
            && route["distanceMeters"] == JsonNull && route["durationSeconds"] == JsonNull
            && (route["encodedPolyline"] == null || route["encodedPolyline"] == JsonNull)
        val distance = if (transient) null else route.decimal("distanceMeters", "10000000", 3, true)
        val duration = if (transient) null else route.decimal("durationSeconds", "604800", 3, true)
        // V9: quote money numeric(18,2), tariff rates numeric(12,4), VAT numeric(7,4).
        val moneyMaximum = "9999999999999999.99"
        for (field in listOf("entryFeeNet", "fixedFeeNet", "timeChargeNet", "surchargeNet", "distanceChargeNet", "minimumAdjustmentNet")) amounts.decimal(field, moneyMaximum, 2)
        amounts.decimal("perKmNetUsed", "99999999.9999", 4)
        require(amounts.getValue("outsideRateApplied").jsonPrimitive.booleanOrNull != null)
        val net = amounts.decimal("netTotal", moneyMaximum, 2)
        val vat = amounts.decimal("vatTotal", moneyMaximum, 2)
        val gross = amounts.decimal("grossTotal", moneyMaximum, 2, true)
        val percent = amounts.decimal("vatPercent", "100", 4)
        require((net + vat).compareTo(gross) == 0 && tariff.decimal("vatPercent", "100", 4).compareTo(percent) == 0)
        val created = Instant.parse(root.text("createdAt")); val expires = Instant.parse(root.text("expiresAt"))
        require(expires.isAfter(created) && !created.isAfter(now.plusSeconds(60)) && expires <= created.plusSeconds(86400))
        val road = (route["encodedPolyline"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::decodeRoutePolyline)
        val availability = (root["availability"] as? JsonPrimitive)?.takeIf { it.isString }
            ?.let { value -> QuoteAvailability.entries.firstOrNull { it.name == value.content } }
        QuoteView(id, owner, draft.vehicleCategory, distance, duration, gross, net, vat, percent, created, expires, road, availability,
            googleRoute = provider.startsWith("google_"), operationalPoints = operational)
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
}

class QuoteRepository(private val auth: AuthRepository) {
    suspend fun obtain(draft: RouteDraft, epoch: Long, existing: UUID? = null, offerToken: String? = null): QuoteView {
        val session = auth.state.value
        if (session.status != SessionStatus.AUTHENTICATED || session.epoch != epoch) throw AuthException(Failure.STALE)
        val owner = requireNotNull(session.identity).accountId
        val path = "/api/v1/quotes" + (existing?.let { "/$it" } ?: "")
        val body = auth.request(if (existing == null) "POST" else "GET", path, if (existing == null) draft.request(offerToken) else null, epoch)
        // Foreground /me may overlap an already-sent POST. Await its verdict without replaying POST.
        val verified = auth.state.first { it.epoch != epoch || !it.status.checking }
        if (verified.epoch != epoch || verified.status != SessionStatus.AUTHENTICATED || verified.identity?.accountId != owner) throw AuthException(Failure.STALE)
        return QuoteJson.parse(body, draft, owner, withoutMetrics = existing != null || offerToken != null).also { if (existing != null && it.quoteId != existing) throw AuthException(Failure.PROTOCOL) }
    }
}

fun AuthException.quoteMessage(): String = when (code) {
    "ROUTE_NOT_FOUND" -> "Pre tieto body sa nenašla cestná trasa. Upravte návrh."
    "ROUTE_POINT_SOURCE_UNSUPPORTED" -> "Miesto z vyhľadávania tu zatiaľ nie je dostupné. Vymažte ho krížikom a vyberte bod priamo na mape alebo použite polohu zariadenia."
    "ROUTING_TIMEOUT" -> "Overenie trasy trvalo príliš dlho. Cena nevznikla."
    "ROUTING_UPSTREAM_LIMITED" -> "Výpočet trasy je teraz preťažený. Skúste to neskôr."
    "ROUTING_RATE_LIMITED", "ROUTING_BUSY" -> "Overovanie trás je vyťažené. Skúste neskôr."
    "ROUTING_UNAVAILABLE", "ROUTING_INVALID", "ROUTING_UPSTREAM_ERROR" -> "Cestnú trasu teraz nemožno overiť."
    "TARIFF_UNAVAILABLE", "PRICE_UNAVAILABLE" -> "Pre túto trasu a kategóriu nie je dostupná platná tarifa."
    "INVALID_REQUEST" -> "Túto trasu sa nepodarilo naceniť. Skontrolujte miesta a kategóriu."
    "QUOTE_EXPIRED" -> "Cenová ponuka už neplatí. Vyžiadajte novú cenu."
    "QUOTE_NOT_FOUND" -> "Ponuka nie je dostupná pre tento účet."
    else -> when (failure) {
        Failure.UNAUTHORIZED, Failure.STALE -> "Vaše prihlásenie sa zmenilo. Vyžiadajte cenu znova."
        Failure.FORBIDDEN -> "Cena vyžaduje zákaznícke oprávnenie."
        Failure.RATE_LIMITED -> "Príliš veľa požiadaviek. Skúste neskôr."
        Failure.UNAVAILABLE -> "Cenová služba teraz nie je dostupná."
        Failure.PROTOCOL -> "Cenu pre túto trasu a kategóriu sa nepodarilo overiť. Skúste to znova."
        Failure.NETWORK -> "Odpoveď neprišla. Výsledok nevieme potvrdiť; požiadavku sme nezopakovali. Nová cena vyžaduje vaše potvrdenie."
        else -> "Trasu nemožno naceniť. Skontrolujte body a pripojenie."
    }
}
