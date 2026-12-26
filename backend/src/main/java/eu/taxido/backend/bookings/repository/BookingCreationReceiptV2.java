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
record BookingCreationReceiptV2(UUID bookingId, UUID customerId, UUID quoteId, String status, String paymentMethod,
                                Instant createdAt, Contact contact, Price price, List<Object> stops) {
    /** Database constraints require this value in every stored receipt; the API no longer exposes it. */
    private static final String PAYMENT_METHOD = "CARD";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    static String write(BookingView view) {
        var price = view.price();
        return JSON.writeValueAsString(new BookingCreationReceiptV2(view.bookingId(), view.customerId(), view.quoteId(),
                view.status(), PAYMENT_METHOD, view.createdAt(), new Contact(view.contact().name(), view.contact().phoneNumber()),
                new Price(price.tariffVersionId(), price.vehicleCategory(), price.currency(), price.netTotal(), price.vatTotal(), price.grossTotal()),
                List.of()));
    }

    static BookingCreationReceiptV2 read(String json) {
        try {
            var receipt=JSON.readValue(json,BookingCreationReceiptV2.class);
            receipt.validate();
            return receipt;
        } catch (JacksonException | IllegalArgumentException | NullPointerException invalid) {
            throw new DataRetrievalFailureException("Invalid stored booking creation receipt.");
        }
    }

    private void validate() {
        if (!"SEARCHING".equals(status) || !PAYMENT_METHOD.equals(paymentMethod) || !stops.isEmpty()) {
            throw new IllegalArgumentException("Invalid creation receipt.");
        }
        requireNonNull(bookingId);
        requireNonNull(customerId);
        requireNonNull(quoteId);
        requireNonNull(createdAt);
        requireNonNull(contact.name());
        requireNonNull(contact.phoneNumber());
        price.restore();
    }

    BookingView response(List<BookingView.Stop> currentStops) {
        return new BookingView(requireNonNull(bookingId), requireNonNull(customerId), requireNonNull(quoteId),
                status, requireNonNull(createdAt), null, null, null, null,
                new BookingView.Contact(requireNonNull(contact.name()), requireNonNull(contact.phoneNumber())),
                price.restore(), currentStops);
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

    @Override public String toString() { return "BookingCreationReceiptV2[redacted]"; }
}
