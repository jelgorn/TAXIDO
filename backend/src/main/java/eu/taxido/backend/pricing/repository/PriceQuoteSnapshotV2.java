package eu.taxido.backend.pricing.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Objects;
import com.fasterxml.jackson.annotation.JsonInclude;
import eu.taxido.backend.pricing.application.PlaceLabel;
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

/** Stored quote contract. Financial facts and operational routing are decoded separately. */
record PriceQuoteSnapshotV2(UUID quoteId, UUID ownerAccountId, Tariff tariff, String currency,
                            Breakdown breakdown, Instant createdAt, Instant expiresAt,
                            @JsonInclude(JsonInclude.Include.NON_NULL) String availability) {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    static String write(PriceQuote quote) {
        return JSON.writeValueAsString(new PriceQuoteSnapshotV2(quote.quoteId(), quote.ownerAccountId(),
                Tariff.capture(quote.tariff()), quote.currency(), Breakdown.capture(quote.breakdown()),
                quote.createdAt(), quote.expiresAt(), quote.availability()));
    }

    static String writeRoute(PriceQuote quote) {
        return JSON.writeValueAsString(Route.capture(quote.route()));
    }

    static String writeInputs(VerifiedRoute route, List<PlaceLabel> labels, boolean transientRoute) {
        return JSON.writeValueAsString(new Inputs(Request.capture(route.request()), labels,
                transientRoute ? RouteSource.capture(route) : null,
                route.operationalRequest()==null ? null : Request.capture(route.operationalRequest())));
    }

    static Inputs readInputs(String json) {
        try {
            return requireNonNull(JSON.readValue(json, Inputs.class));
        } catch (JacksonException | NullPointerException invalid) {
            throw new DataRetrievalFailureException("Invalid stored quote inputs.");
        }
    }

    static PriceQuote read(String json, String routeJson, Request request) {
        return read(json, routeJson, request, null);
    }

    static PriceQuote read(String json, String routeJson, Request request, RouteSource source) {
        return read(json, routeJson, request, source, null);
    }

    static PriceQuote read(String json, String routeJson, Request request, RouteSource source, Request operational) {
        try {
            var facts = JSON.readValue(json, PriceQuoteSnapshotV2.class);
            var points = request.restore();
            var route = source == null
                    ? JSON.readValue(requireNonNull(routeJson), Route.class).restore(points)
                    : source.restore(points);
            if (source == null ? !route.validFor(points) : routeJson != null) {
                throw new IllegalArgumentException("Invalid stored quote route.");
            }
            return facts.restore(operational == null ? route : route.withOperationalRequest(operational.restore()));
        } catch (JacksonException | IllegalArgumentException | NullPointerException invalid) {
            throw new DataRetrievalFailureException("Invalid stored quote snapshot.");
        }
    }

    private PriceQuote restore(VerifiedRoute storedRoute) {
        var storedTariff = tariff.restore();
        var storedBreakdown = breakdown.restore();
        if (!currency.equals(storedTariff.currency()) || !expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("Invalid quote facts.");
        }
        return new PriceQuote(requireNonNull(quoteId), requireNonNull(ownerAccountId), storedRoute,
                storedTariff, currency, storedBreakdown, createdAt, expiresAt, availability);
    }

    record Route(BigDecimal distanceMeters, BigDecimal durationSeconds, String pickupRegionCode,
                 String pickupMunicipalityCode, String dropoffMunicipalityCode, String provider, String encodedPolyline) {
        static Route capture(VerifiedRoute route) {
            return new Route(route.distanceMeters(), route.durationSeconds(),
                    route.pickupRegionCode(), route.pickupMunicipalityCode(), route.dropoffMunicipalityCode(),
                    route.provider(), route.encodedPolyline());
        }

        VerifiedRoute restore(RouteRequest request) {
            return new VerifiedRoute(request, distanceMeters, durationSeconds, pickupRegionCode,
                    pickupMunicipalityCode, dropoffMunicipalityCode, provider, encodedPolyline);
        }
    }

    record RouteSource(String pickupRegionCode, String pickupMunicipalityCode, String dropoffMunicipalityCode,
                       String provider) {
        RouteSource {
            if (provider == null || !(provider.matches("google_[A-Za-z0-9_-]{1,57}") || provider.equals("fixture_google_nationwide"))
                    || !List.of(pickupRegionCode, pickupMunicipalityCode, dropoffMunicipalityCode).stream()
                            .allMatch(code -> code.matches("[A-Z0-9_-]{1,32}"))) {
                throw new IllegalArgumentException("Invalid transient route source.");
            }
        }

        static RouteSource capture(VerifiedRoute route) {
            return new RouteSource(route.pickupRegionCode(), route.pickupMunicipalityCode(),
                    route.dropoffMunicipalityCode(), route.provider());
        }

        VerifiedRoute restore(RouteRequest request) {
            return new VerifiedRoute(request, null, null, pickupRegionCode, pickupMunicipalityCode,
                    dropoffMunicipalityCode, provider);
        }
    }

    record Inputs(Request request, List<PlaceLabel> labels,
                  @JsonInclude(JsonInclude.Include.NON_NULL) RouteSource transientRoute,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Request operationalRequest) {
        Inputs {
            if (request == null || request.stops() == null || !request.stops().isEmpty() || labels == null || labels.size() != 2
                    || labels.stream().anyMatch(Objects::isNull)
                    || labels.stream().anyMatch(label->label.hasGoogleContent() && !label.temporaryPlace())) {
                throw new IllegalArgumentException("Invalid stored quote inputs.");
            }
            if (operationalRequest != null) {
                var original = request.restore().orderedPoints();
                var operational = operationalRequest.restore().orderedPoints();
                if (transientRoute == null || operational.size() != original.size()) {
                    throw new IllegalArgumentException("Invalid stored operational points.");
                }
                for (int i = 0; i < original.size(); i++) {
                    if (!original.get(i).equals(operational.get(i)) && !labels.get(i).temporaryPlace()) {
                        throw new IllegalArgumentException("Invalid stored operational point source.");
                    }
                }
            }
            labels=List.copyOf(labels);
        }

        @Override public String toString() { return "Inputs[redacted]"; }
    }

    /** The persisted JSON keeps a constant empty "stops" array: stored-schema checks require it, the product has no stops. */
    record Request(Point pickup, Point dropoff, List<Point> stops) {
        static Request capture(RouteRequest request) {
            return new Request(Point.capture(request.pickup()), Point.capture(request.dropoff()), List.of());
        }

        RouteRequest restore() {
            if (stops == null || !stops.isEmpty()) throw new IllegalArgumentException("Intermediate stops are not supported.");
            return new RouteRequest(pickup.restore(), dropoff.restore());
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

    @Override public String toString() { return "PriceQuoteSnapshotV2[redacted]"; }
}
