package eu.taxido.backend.bookings.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingCreationReceiptV2Test {
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    @Test void keepsReceiptFinancialFactsAndReadsStopsOnlyFromCurrentProjection() {
        var initial=receipt();
        String stored=BookingCreationReceiptV2.write(initial);
        assertThat(JSON.readTree(stored).get("stops").size()).isZero();
        var receipt=BookingCreationReceiptV2.read(stored);
        assertThat(receipt.response(initial.stops())).isEqualTo(initial);
        assertThat(receipt.response(List.of()).price()).isEqualTo(initial.price());
    }

    @Test void rejectsStoredOperationalStops() {
        var stored=(ObjectNode)JSON.readTree(BookingCreationReceiptV2.write(receipt()));
        stored.putArray("stops").addObject().put("latitude",48).put("longitude",17);
        assertThatThrownBy(()->BookingCreationReceiptV2.read(stored.toString()))
                .isInstanceOf(DataRetrievalFailureException.class).hasNoCause();
    }

    private static BookingView receipt() {
        var stops = List.of(new BookingView.Stop(0, "PICKUP", new BigDecimal("48.1485962"), new BigDecimal("17.1077477")),
                new BookingView.Stop(1, "DROPOFF", new BigDecimal("48.1501234"), new BigDecimal("17.1105678")));
        var price = new BookingView.Price(UUID.randomUUID(), "ECONOMY", "EUR", new BigDecimal("1.01"),
                new BigDecimal("0.23"), new BigDecimal("1.24"));
        return new BookingView(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SEARCHING", "CARD",
                Instant.parse("2026-11-30T12:00:00Z"), null, null, null, null,
                new BookingView.Contact("Synthetic Fixture", "+421900000000"), price, stops);
    }
}
