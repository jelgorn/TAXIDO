package eu.taxido.backend.operations.api;

import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.operations.application.CustomerReports;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/bookings/{bookingId}")
class CustomerReportController {
    private final CustomerReports reports;
    CustomerReportController(CustomerReports reports) {this.reports=reports;}
    @PostMapping("/end-request")
    ResponseEntity<BookingView> endRequest(@PathVariable UUID bookingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.requestEnd(bookingId));
    }
    @PostMapping("/problem")
    ResponseEntity<BookingView> problem(@PathVariable UUID bookingId,@Valid @RequestBody ProblemRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.reportProblem(bookingId,request.category(),request.note()));
    }
    record ProblemRequest(@NotNull @Pattern(regexp="SAFETY|ROUTE|DRIVER|VEHICLE|PAYMENT|OTHER") String category,
            @Size(max=400) @Pattern(regexp="[^\\p{Cntrl}]*") String note) { }
}
