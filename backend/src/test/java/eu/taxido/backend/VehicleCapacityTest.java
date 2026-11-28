package eu.taxido.backend;

import java.time.Instant;
import eu.taxido.backend.vehicles.domain.Vehicle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;

class VehicleCapacityTest {
    @ParameterizedTest
    @CsvSource({"ECONOMY,4","BUSINESS,4","FIRST_CLASS,3","XX7,7"})
    void effectiveSeatsRespectPolicyAndPhysicalCapacity(Vehicle.Category category,int limit) {
        var fleetVehicle=new Vehicle("TEST012","Fixture","Eight",8,category,Instant.EPOCH);
        assertThat(fleetVehicle.passengerCapacity()).isEqualTo(8);
        assertThat(fleetVehicle.servicePassengerCapacity()).isEqualTo(limit);
        var smallVehicle=new Vehicle("TEST013","Fixture","Two",2,category,Instant.EPOCH);
        assertThat(smallVehicle.servicePassengerCapacity()).isEqualTo(2);
    }
}
