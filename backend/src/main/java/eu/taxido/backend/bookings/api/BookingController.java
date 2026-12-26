package eu.taxido.backend.bookings.api;

import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.bookings.application.BookingListPage;
import eu.taxido.backend.bookings.application.BookingListQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.util.MultiValueMap;

@RestController
@RequestMapping("/api/v1/bookings")
class BookingController {
    private final BookingService bookings;
    BookingController(BookingService bookings) {this.bookings=bookings;}
    @PostMapping(value="/{id}/rating",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookingView> rate(@PathVariable UUID id,@Valid @RequestBody Rating request){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(bookings.rate(id,request.stars()));}
    record Rating(@NotNull @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(5) @tools.jackson.databind.annotation.JsonDeserialize(using=StrictStars.class) Integer stars) { }
    static class StrictStars extends tools.jackson.databind.ValueDeserializer<Integer> {
        @Override public Integer deserialize(tools.jackson.core.JsonParser parser,tools.jackson.databind.DeserializationContext context){
            if(parser.currentToken()==tools.jackson.core.JsonToken.VALUE_NUMBER_INT)return parser.getIntValue();
            return context.reportInputMismatch(Integer.class,"stars must be a JSON integer.");
        }
    }
    @GetMapping(value="/{id}/driver-image",produces="image/png")
    ResponseEntity<byte[]> image(@PathVariable UUID id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(bookings.driverImage(id));}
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
}
