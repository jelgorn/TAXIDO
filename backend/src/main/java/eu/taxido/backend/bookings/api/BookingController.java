package eu.taxido.backend.bookings.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.bookings.application.BookingListPage;
import eu.taxido.backend.bookings.application.BookingListQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.util.MultiValueMap;

@RestController
@RequestMapping("/api/v1/bookings")
class BookingController {
    private final BookingService bookings;
    BookingController(BookingService bookings) {this.bookings=bookings;}
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookingView> create(@Valid @RequestBody Request request,
            @RequestHeader(value="Idempotency-Key",required=false) List<String> keys) {
        if(keys==null || keys.size()!=1) throw new BookingException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        var booking=bookings.create(request.quoteId(),request.paymentMethod(),keys.getFirst());
        return ResponseEntity.created(URI.create("/api/v1/bookings/"+booking.bookingId())).cacheControl(CacheControl.noStore()).body(booking);
    }
    @GetMapping("/{id}") ResponseEntity<BookingView> get(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bookings.get(id));}
    @GetMapping
    ResponseEntity<BookingListPage> list(@RequestParam MultiValueMap<String,String> parameters) {
        if(parameters.entrySet().stream().anyMatch(p->!List.of("scope","limit","cursor").contains(p.getKey()) || p.getValue().size()!=1)) throw BookingListQuery.invalid();
        var query=BookingListQuery.parse(parameters.getFirst("scope"),parameters.getFirst("limit"),parameters.getFirst("cursor"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bookings.list(query));
    }
    @PostMapping("/{id}/cancel")
    ResponseEntity<BookingView> cancel(@PathVariable UUID id,@Valid @RequestBody(required=false) CancelRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bookings.cancel(id));
    }
    record CancelRequest() { }
    record Request(@NotNull UUID quoteId,@NotNull @Pattern(regexp="CASH|CARD") String paymentMethod) { }
}
