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
            "Nemocnica, Bratislava | NULL",
            "811 01 Bratislava | NULL",
            "48.123456, 17.123456 | NULL",
            "NULL | NULL"})
    void keepsTheStreetAndNeverTheHouseNumber(String address,String street) {
        assertThat(BookingService.HistoricalRide.streetOnly(address)).isEqualTo(street);
    }
}
