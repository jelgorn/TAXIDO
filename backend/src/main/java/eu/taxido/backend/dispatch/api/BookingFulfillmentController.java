package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.dispatch.application.BookingFulfillmentReads;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class BookingFulfillmentController {
    private final BookingFulfillmentReads reads;
    BookingFulfillmentController(BookingFulfillmentReads reads) {this.reads=reads;}
    @GetMapping("/api/v1/bookings/{bookingId}/assignment")
    ResponseEntity<BookingFulfillmentReads.Assignment> assignment(@PathVariable UUID bookingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reads.assignment(bookingId));
    }
    @GetMapping("/api/v1/drivers/me/active-booking/customer-contact")
    ResponseEntity<BookingFulfillmentReads.CustomerContact> contact() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reads.customerContact());
    }
}
