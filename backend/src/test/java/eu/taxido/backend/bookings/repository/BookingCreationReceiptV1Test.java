package eu.taxido.backend.bookings.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingCreationReceiptV1Test {
    private static final JsonMapper LEGACY_JSON = JsonMapper.builder()
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    @Test void unknownVersionIsRejectedBeforeThePayloadIsRead() {
        assertThatThrownBy(() -> BookingCreationReceiptV1.read(2, "internal-fixture-marker"))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessage("Unsupported stored booking creation receipt schema.").hasNoCause();
    }

    @ParameterizedTest
    @CsvSource({"0,0,0.5", "1,0,0.5", "0,1,1.75", "1,1,1.75", "0,0,2147483648", "1,0,2147483648",
            "0,0,-2147483649", "1,0,-2147483649"})
    void rejectsNonIntegerOrOutOfRangeStopPosition(int version, int stopIndex, String value) {
        var stored = snapshot(version, receipt());
        ((ObjectNode) stored.get("stops").get(stopIndex)).set("position", LEGACY_JSON.readTree(value));

        assertThatThrownBy(() -> BookingCreationReceiptV1.read(version, stored.toString()))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessage("Invalid stored booking creation receipt.").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void readsIntegerPositionsAndKeepsDecimalFacts(int version) {
        var initial = receipt();
        var stored = snapshot(version, initial);
        var read = BookingCreationReceiptV1.read(version, stored.toString());

        assertThat(read).isEqualTo(initial);
        assertThat(read.stops()).extracting(BookingView.Stop::position).containsExactly(0, 1);
        assertThat(read.stops().getFirst().latitude()).isEqualByComparingTo("48.1485962");
        assertThat(read.stops().getFirst().longitude()).isEqualByComparingTo("17.1077477");
        assertThat(read.stops().getFirst().placeId()).isNull();
        assertThat(read.stops().getFirst().name()).isNull();
        assertThat(read.arrivedAt()).isNull();
        assertThat(read.payment()).isNull();
        assertThat(read.price().currency()).isEqualTo("EUR");
        assertThat(read.price().netTotal()).isEqualByComparingTo("1.01");
        assertThat(read.price().vatTotal()).isEqualByComparingTo("0.23");
        assertThat(read.price().grossTotal()).isEqualByComparingTo("1.24");
    }

    private static ObjectNode snapshot(int version, BookingView receipt) {
        var stored = (ObjectNode) LEGACY_JSON.readTree(version == 0
                ? LEGACY_JSON.writeValueAsString(receipt) : BookingCreationReceiptV1.write(receipt));
        if (version == 0) {
            ((ObjectNode) stored.get("stops").get(0)).remove("placeId");
        }
        return stored;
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
