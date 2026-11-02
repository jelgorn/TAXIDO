package eu.taxido.backend;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.bookings.application.BookingService;

/** Disposable discovery fixtures: real verified quotes and service transitions, never SQL status writes. */
final class BookingListBrowserFixture {
    private static boolean seeded;
    static void seed(ConfigurableApplicationContext app,JdbcTemplate sql,Map<String,UUID> accounts) {
        if(!"yes".equals(System.getenv("TAXIDO_NEXT_BOOKING_LIFECYCLE")) || seeded) throw new IllegalStateException("Fresh isolated discovery fixture required");
        BookingLifecycleBrowserFixture.actor(app,sql,accounts.get("one"),()->{
            var quotes=app.getBean(QuoteService.class);var bookings=app.getBean(BookingService.class);
            var route=new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),new RouteRequest.Point(new BigDecimal("48.2"),new BigDecimal("17.2")));
            var categories=new String[]{"ECONOMY","BUSINESS","FIRST_CLASS","XX7"};
            for(int i=0;i<42;i++) {
                var quote=quotes.create(route,"TAXI",categories[i%4]);
                var booking=bookings.create(quote.quoteId(),"CASH",UUID.randomUUID().toString());
                if(i>=21)bookings.cancel(booking.bookingId());
            }
            return true;
        });
        seeded=true;
    }
}
