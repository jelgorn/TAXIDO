package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.payments.application.PaymentIntentService;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.RouteRequest;

/** Disposable discovery fixtures: real quotes, payment intents, worker and service transitions, never SQL status writes. */
final class BookingListBrowserFixture {
    private static boolean seeded;
    static void seed(ConfigurableApplicationContext app,JdbcTemplate sql,Map<String,UUID> accounts) {
        if(!"yes".equals(System.getenv("TAXIDO_NEXT_BOOKING_LIFECYCLE")) || seeded) throw new IllegalStateException("Fresh isolated discovery fixture required");
        var clock=app.getBean(PublicRideOptionsBrowserFixture.FixtureClock.class);
        var route=new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),new RouteRequest.Point(new BigDecimal("48.2"),new BigDecimal("17.2")));
        var categories=new String[]{"ECONOMY","BUSINESS","FIRST_CLASS","XXL"};
        // Newer than earlier expired-quote scenarios, so the frozen clock ties the first active page.
        clock.now=clock.instant().plusSeconds(400);
        for(int i=0;i<42;i++) {
            // Payment creation is rate limited to 30 per owner and minute.
            if(i==21)clock.now=clock.instant().plus(Duration.ofSeconds(61));
            boolean cancel=i>=21;int index=i;
            BookingLifecycleBrowserFixture.actor(app,sql,accounts.get("one"),()->{
                var quote=app.getBean(QuoteService.class).create(route,"TAXI",categories[index%4]);
                var intents=app.getBean(PaymentIntentService.class);
                UUID id=UUID.randomUUID();
                var intent=intents.create(id,quote.quoteId(),UUID.randomUUID().toString());
                for(int attempt=0;intent.bookingId()==null;attempt++) {
                    if(attempt==200)throw new IllegalStateException("Seeded payment intent did not create a Booking");
                    try {Thread.sleep(50);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
                    intent=intents.own(id);
                }
                if(cancel)app.getBean(BookingService.class).cancel(intent.bookingId());
                return true;
            });
        }
        seeded=true;
    }
}
