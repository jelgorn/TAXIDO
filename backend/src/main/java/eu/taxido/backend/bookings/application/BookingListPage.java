package eu.taxido.backend.bookings.application;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;

public record BookingListPage(List<BookingListItem> items,@JsonInclude(JsonInclude.Include.ALWAYS) String nextCursor) {
    public BookingListPage {items=List.copyOf(items);}
}
