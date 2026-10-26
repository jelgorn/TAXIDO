package eu.taxido.backend.dispatch.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.DispatchBookingSnapshot;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import eu.taxido.backend.drivers.application.DispatchCandidateSnapshot;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class AdminDispatchReads {
    private final BookingService bookings;
    private final DispatchDiscoveryRepository drivers;
    private final IdentityAccountAccess accounts;
    private final DispatchPolicy policy;
    private final Clock clock;
    public AdminDispatchReads(BookingService bookings,DispatchDiscoveryRepository drivers,IdentityAccountAccess accounts,DispatchPolicy policy,Clock clock) {
        this.bookings=bookings;this.drivers=drivers;this.accounts=accounts;this.policy=policy;this.clock=clock;
    }
    public QueuePage queue(String limit,String cursor) {
        accounts.requireAdministrator();var query=DispatchReadQuery.parse(limit,cursor,true);
        var rows=bookings.dispatchQueue(query.createdAt(),query.after(),query.limit());Instant now=clock.instant();
        var items=rows.stream().limit(query.limit()).map(b->item(b,now)).toList();
        var last=items.isEmpty()?null:items.getLast();
        return new QueuePage(items,rows.size()>query.limit()?DispatchReadQuery.encode(last.createdAt(),last.bookingId()):null);
    }
    public CandidatePage candidates(UUID id,String limit,String cursor) {
        accounts.requireAdministrator();var query=DispatchReadQuery.parse(limit,cursor,false);
        var booking=bookings.dispatchRead(id).filter(b->b.status().equals("SEARCHING"))
                .orElseThrow(()->new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Searching booking was not found."));
        String reason=reason(booking,clock.instant());
        if(reason!=null) return new CandidatePage(List.of(),null,false,reason);
        var rows=drivers.page(booking.vehicleCategory(),query.after(),query.limit());
        // A slow query must not present eligibility after the deadline has elapsed.
        reason=reason(booking,clock.instant());
        if(reason!=null) return new CandidatePage(List.of(),null,false,reason);
        var items=rows.stream().limit(query.limit()).toList();
        return new CandidatePage(items,rows.size()>query.limit()?DispatchReadQuery.encode(null,items.getLast().driverId()):null,true,null);
    }
    private String reason(DispatchBookingSnapshot booking,Instant now) {
        String reason=booking.unavailableReason(now);
        return reason!=null?reason:policy.enabled()?null:"DISPATCH_DISABLED";
    }
    private QueueItem item(DispatchBookingSnapshot b,Instant now) {
        String reason=reason(b,now);
        return new QueueItem(b.bookingId(),b.status(),b.createdAt(),b.searchDeadline(),b.vehicleCategory(),b.paymentMethod(),reason==null,reason);
    }
    public record QueueItem(UUID bookingId,String status,Instant createdAt,Instant searchDeadline,String vehicleCategory,String paymentMethod,boolean ready,String unavailableReason) { }
    public record QueuePage(List<QueueItem> items,String nextCursor) {public QueuePage {items=List.copyOf(items);}}
    public record CandidatePage(List<DispatchCandidateSnapshot> items,String nextCursor,boolean ready,String unavailableReason) {public CandidatePage {items=List.copyOf(items);}}
}
