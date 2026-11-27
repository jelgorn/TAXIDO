package eu.taxido.backend.configuration;

import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.drivers.application.DriverCustomerProfile;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods=false)
class DriverRatingConfiguration {
    @Bean
    DriverCustomerProfile.RatingReader driverRatingReader(BookingService bookings) {
        return driver -> {
            var rating=bookings.driverRating(driver);
            return new DriverCustomerProfile.Rating(rating.average(),rating.count());
        };
    }
}
