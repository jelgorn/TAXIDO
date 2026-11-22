package eu.taxido.backend.dispatch.application;

import eu.taxido.backend.bookings.application.BookingRideData;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.drivers.application.DriverCustomerProfile;
import java.util.UUID;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
class CustomerRideData implements BookingRideData {
    private final DispatchRepository dispatch;
    private final DriverCustomerProfile profiles;
    CustomerRideData(DispatchRepository dispatch,DriverCustomerProfile profiles){this.dispatch=dispatch;this.profiles=profiles;}
    public Optional<Snapshot> snapshot(UUID booking,boolean completed){return dispatch.customerSnapshot(booking,completed);}
    public Optional<byte[]> image(UUID image){return profiles.image(image);}
}
