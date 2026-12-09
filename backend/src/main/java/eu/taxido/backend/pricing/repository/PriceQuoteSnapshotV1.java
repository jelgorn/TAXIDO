package eu.taxido.backend.pricing.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;
import eu.taxido.backend.pricing.domain.PriceBreakdown;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.springframework.dao.DataRetrievalFailureException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import static java.util.Objects.requireNonNull;

/** Stored quote contract. Keep the field names stable for SQL checks and V50 runtime readers. */
record PriceQuoteSnapshotV1(UUID quoteId, UUID ownerAccountId, @JsonInclude(JsonInclude.Include.NON_NULL) Route route, Tariff tariff, String currency,
                            Breakdown breakdown, Instant createdAt, Instant expiresAt,
                            @JsonInclude(JsonInclude.Include.NON_NULL) String availability) {
    static final int VERSION = 1;
    static final int FINANCIAL_VERSION = 2;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    static String write(PriceQuote quote) {
        return write(quote,Route.capture(quote.route()));
    }

    static String writeFinancial(PriceQuote quote) {
        return write(quote,null);
    }

    private static String write(PriceQuote quote,Route route) {
        return JSON.writeValueAsString(new PriceQuoteSnapshotV1(quote.quoteId(), quote.ownerAccountId(),
                route, Tariff.capture(quote.tariff()), quote.currency(),
                Breakdown.capture(quote.breakdown()), quote.createdAt(), quote.expiresAt(), quote.availability()));
    }

    static String writeRoute(PriceQuote quote) {
        return JSON.writeValueAsString(Route.capture(quote.route()));
    }

    static PriceQuote read(int version, String json, String routeJson) {
        if (version != FINANCIAL_VERSION) return read(version, json);
        try {
            var facts = (tools.jackson.databind.node.ObjectNode) JSON.readTree(json);
            if (facts.has("route")) throw new IllegalArgumentException("Unexpected operational payload.");
            if (routeJson != null) facts.set("route", JSON.readTree(routeJson));
            return JSON.treeToValue(facts, PriceQuoteSnapshotV1.class).restore(version);
        } catch (JacksonException | IllegalArgumentException | NullPointerException | ClassCastException invalid) {
            throw new DataRetrievalFailureException("Invalid stored quote snapshot.");
        }
    }

    static PriceQuote read(int version, String json) {
        if (version != 0 && version != VERSION) {
            throw new DataRetrievalFailureException("Unsupported stored quote snapshot schema.");
        }
        try {
            // Legacy quotes may omit availability, encodedPolyline and the list of intermediate stops.
            return JSON.readValue(json, PriceQuoteSnapshotV1.class).restore(version);
        } catch (JacksonException | IllegalArgumentException | NullPointerException invalid) {
            throw new DataRetrievalFailureException("Invalid stored quote snapshot.");
        }
    }

    private PriceQuote restore(int version) {
        if (version != FINANCIAL_VERSION || route != null) {
            requireNonNull(route);
            if (version != 0) requireNonNull(route.request().stops());
        }
        var storedRoute = route == null ? null : route.restore();
        var storedTariff = tariff.restore();
        var storedBreakdown = breakdown.restore();
        if (storedRoute != null && !storedRoute.validFor(storedRoute.request()) || !currency.equals(storedTariff.currency())
                || !expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("Invalid quote facts.");
        }
        return new PriceQuote(requireNonNull(quoteId), requireNonNull(ownerAccountId), storedRoute,
                storedTariff, currency, storedBreakdown, createdAt, expiresAt, availability);
    }

    record Route(Request request, BigDecimal distanceMeters, BigDecimal durationSeconds, String pickupRegionCode,
                 String pickupMunicipalityCode, String dropoffMunicipalityCode, String provider, String encodedPolyline) {
        static Route capture(VerifiedRoute route) {
            var points = route.request();
            return new Route(new Request(Point.capture(points.pickup()), Point.capture(points.dropoff()),
                    points.stops().stream().map(Point::capture).toList()), route.distanceMeters(), route.durationSeconds(),
                    route.pickupRegionCode(), route.pickupMunicipalityCode(), route.dropoffMunicipalityCode(),
                    route.provider(), route.encodedPolyline());
        }

        VerifiedRoute restore() {
            return new VerifiedRoute(request.restore(), distanceMeters, durationSeconds, pickupRegionCode,
                    pickupMunicipalityCode, dropoffMunicipalityCode, provider, encodedPolyline);
        }
    }

    record Request(Point pickup, Point dropoff, List<Point> stops) {
        RouteRequest restore() {
            return new RouteRequest(pickup.restore(), dropoff.restore(),
                    stops == null ? List.of() : stops.stream().map(Point::restore).toList());
        }
    }

    record Point(BigDecimal latitude, BigDecimal longitude) {
        static Point capture(RouteRequest.Point point) {
            return new Point(point.latitude(), point.longitude());
        }

        RouteRequest.Point restore() {
            return new RouteRequest.Point(latitude, longitude);
        }
    }

    record Tariff(UUID id, Long versionNumber, String regionCode, String serviceType, String vehicleCategory,
                  String currency, String algorithm, BigDecimal entryFeeNet, BigDecimal fixedFeeNet,
                  BigDecimal perMinuteNet, BigDecimal perKmNet, BigDecimal outsidePerKmNet, BigDecimal minimumNet,
                  BigDecimal vatPercent, Instant validFrom, Instant validUntil, String status) {
        static Tariff capture(TariffVersion tariff) {
            return new Tariff(tariff.id(), tariff.versionNumber(), tariff.regionCode(), tariff.serviceType(),
                    tariff.vehicleCategory(), tariff.currency(), tariff.algorithm(), tariff.entryFeeNet(),
                    tariff.fixedFeeNet(), tariff.perMinuteNet(), tariff.perKmNet(), tariff.outsidePerKmNet(),
                    tariff.minimumNet(), tariff.vatPercent(), tariff.validFrom(), tariff.validUntil(), tariff.status());
        }

        TariffVersion restore() {
            if (versionNumber <= 0 || !validUntil.isAfter(validFrom)) {
                throw new IllegalArgumentException("Invalid tariff facts.");
            }
            return new TariffVersion(requireNonNull(id), versionNumber, regionCode, requireNonNull(serviceType),
                    requireNonNull(vehicleCategory), requireNonNull(currency), requireNonNull(algorithm),
                    requireNonNull(entryFeeNet), requireNonNull(fixedFeeNet), requireNonNull(perMinuteNet),
                    requireNonNull(perKmNet), requireNonNull(outsidePerKmNet), requireNonNull(minimumNet),
                    requireNonNull(vatPercent), validFrom, validUntil, requireNonNull(status));
        }
    }

    record Breakdown(BigDecimal entryFeeNet, BigDecimal fixedFeeNet, BigDecimal timeChargeNet, BigDecimal surchargeNet,
                     BigDecimal perKmNetUsed, Boolean outsideRateApplied, BigDecimal distanceChargeNet,
                     BigDecimal minimumAdjustmentNet, BigDecimal vatPercent, BigDecimal netTotal, BigDecimal vatTotal,
                     BigDecimal grossTotal) {
        static Breakdown capture(PriceBreakdown price) {
            return new Breakdown(price.entryFeeNet(), price.fixedFeeNet(), price.timeChargeNet(), price.surchargeNet(),
                    price.perKmNetUsed(), price.outsideRateApplied(), price.distanceChargeNet(),
                    price.minimumAdjustmentNet(), price.vatPercent(), price.netTotal(), price.vatTotal(), price.grossTotal());
        }

        PriceBreakdown restore() {
            if (netTotal.signum() < 0 || vatTotal.signum() < 0 || grossTotal.signum() <= 0
                    || grossTotal.compareTo(netTotal.add(vatTotal)) != 0) {
                throw new IllegalArgumentException("Invalid quote totals.");
            }
            return new PriceBreakdown(requireNonNull(entryFeeNet), requireNonNull(fixedFeeNet), requireNonNull(timeChargeNet),
                    requireNonNull(surchargeNet), requireNonNull(perKmNetUsed), requireNonNull(outsideRateApplied),
                    requireNonNull(distanceChargeNet), requireNonNull(minimumAdjustmentNet), requireNonNull(vatPercent),
                    netTotal, vatTotal, grossTotal);
        }
    }

    @Override public String toString() { return "PriceQuoteSnapshotV1[redacted]"; }
}
