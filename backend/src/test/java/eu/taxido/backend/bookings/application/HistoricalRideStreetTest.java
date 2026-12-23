package eu.taxido.backend.bookings.application;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;

class HistoricalRideStreetTest {
    @ParameterizedTest
    @CsvSource(delimiter='|',nullValues="NULL",value={
            "Hlavná 12, 811 01 Bratislava, Slovensko | Hlavná",
            "29. augusta 1234/56, 811 09 Bratislava | 29. augusta",
            "Obchodná 7A, Bratislava | Obchodná",
            "Aupark, Einsteinova 18, Bratislava | Einsteinova",
            "Terminál 2, Ivanská cesta 12, Bratislava | Ivanská cesta",
            "Hlavná 12, Košice 1 | Hlavná",
            "Hlavná 12, 040 01 Košice 1 | Hlavná",
            "Hlavná 5, vchod 2 | Hlavná",
            "Hlavná 12 - 14, Trnava | Hlavná",
            "Hlavná 1234/ 56 | Hlavná",
            "Hlavná 12/A | Hlavná",
            "Nemocnica, Bratislava | NULL",
            "Trnavské mýto, 831 04 Bratislava | NULL",
            "Hlavná / Dlhá, Trnava | NULL",
            "Bratislava, Slovensko | NULL",
            "811 01 Bratislava | NULL",
            "48.123456, 17.123456 | NULL",
            "NULL | NULL"})
    void keepsTheStreetAndNeverTheHouseNumber(String address,String street) {
        assertThat(BookingService.HistoricalRide.approximatePlace("MANUAL",address)).isEqualTo(street);
    }

    @org.junit.jupiter.api.Test void textFromAnyOtherOriginIsNeverKept() {
        for (String source : new String[] {"PLACES", "MAP", "GPS", "UNKNOWN"})
            assertThat(BookingService.HistoricalRide.approximatePlace(source, "Hlavná 12, Košice")).as(source).isNull();
    }
}
