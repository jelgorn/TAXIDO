package eu.taxido.backend.bookings.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import org.springframework.dao.DataRetrievalFailureException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import static java.util.Objects.requireNonNull;

/** Original creation response for replay. Later ride state and payment projections are separate. */
record BookingCreationReceiptV1(UUID bookingId, UUID customerId, UUID quoteId, String status, String paymentMethod,
                                Instant createdAt, Contact contact, Price price, List<Stop> stops) {
    static final int VERSION = 1;
    static final int ROUTE_REFERENCE_VERSION = 2;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    static String write(BookingView view) {return write(view,VERSION);}

    static String write(BookingView view,int version) {
        var price = view.price();
        return JSON.writeValueAsString(new BookingCreationReceiptV1(view.bookingId(), view.customerId(), view.quoteId(),
                view.status(), view.paymentMethod(), view.createdAt(), new Contact(view.contact().name(), view.contact().phoneNumber()),
                new Price(price.tariffVersionId(), price.vehicleCategory(), price.currency(), price.netTotal(), price.vatTotal(), price.grossTotal()),
                version==ROUTE_REFERENCE_VERSION?List.of():view.stops().stream().map(Stop::capture).toList()));
    }

    static BookingView read(int version, String json) {
        if (version != 0 && version != VERSION && version != ROUTE_REFERENCE_VERSION) {
            throw new DataRetrievalFailureException("Unsupported stored booking creation receipt schema.");
        }
        try {
            return JSON.readValue(json, BookingCreationReceiptV1.class).restore(version);
        } catch (JacksonException | IllegalArgumentException | NullPointerException invalid) {
            throw new DataRetrievalFailureException("Invalid stored booking creation receipt.");
        }
    }

    private BookingView restore(int version) {
        if (!"SEARCHING".equals(status) || !("CARD".equals(paymentMethod) || "CASH".equals(paymentMethod))) {
            throw new IllegalArgumentException("Invalid original booking state.");
        }
        if (version == ROUTE_REFERENCE_VERSION && !stops.isEmpty()) throw new IllegalArgumentException("Unexpected operational payload.");
        if (version == VERSION) {
            if (stops.size() < 2 || stops.size() > 10) throw new IllegalArgumentException("Invalid route size.");
            for (int i = 0; i < stops.size(); i++) {
                var expectedKind = i == 0 ? "PICKUP" : i == stops.size() - 1 ? "DROPOFF" : "VIA";
                if (stops.get(i).position() != i || !expectedKind.equals(stops.get(i).kind())) {
                    throw new IllegalArgumentException("Invalid stop order.");
                }
            }
        }
        return new BookingView(requireNonNull(bookingId), requireNonNull(customerId), requireNonNull(quoteId),
                status, paymentMethod, requireNonNull(createdAt), null, null, null, null,
                new BookingView.Contact(requireNonNull(contact.name()), requireNonNull(contact.phoneNumber())),
                price.restore(), stops.stream().map(Stop::restore).toList());
    }

    record Contact(String name, String phoneNumber) {
        @Override public String toString() { return "Contact[redacted]"; }
    }

    record Price(UUID tariffVersionId, String vehicleCategory, String currency, BigDecimal netTotal, BigDecimal vatTotal,
                 BigDecimal grossTotal) {
        BookingView.Price restore() {
            if (netTotal.signum() < 0 || vatTotal.signum() < 0 || grossTotal.signum() <= 0
                    || grossTotal.compareTo(netTotal.add(vatTotal)) != 0) {
                throw new IllegalArgumentException("Invalid receipt totals.");
            }
            return new BookingView.Price(requireNonNull(tariffVersionId), requireNonNull(vehicleCategory),
                    requireNonNull(currency), netTotal, vatTotal, grossTotal);
        }
    }

    record Stop(Integer position, String kind, BigDecimal latitude, BigDecimal longitude, String name,
                String formattedAddress, String placeId, String source, String verification) {
        static Stop capture(BookingView.Stop stop) {
            return new Stop(stop.position(), stop.kind(), stop.latitude(), stop.longitude(), stop.name(),
                    stop.formattedAddress(), stop.placeId(), stop.source(), stop.verification());
        }

        BookingView.Stop restore() {
            return new BookingView.Stop(position, requireNonNull(kind), requireNonNull(latitude), requireNonNull(longitude),
                    name, formattedAddress, placeId, source, verification);
        }

        @Override public String toString() { return "Stop[position=" + position + "]"; }
    }

    @Override public String toString() { return "BookingCreationReceiptV1[redacted]"; }
}
