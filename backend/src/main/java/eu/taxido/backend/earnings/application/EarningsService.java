package eu.taxido.backend.earnings.application;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingPaymentAccess;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.earnings.repository.EarningsRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class EarningsService {
    private final EarningsRepository repository;
    private final DemoCommissionPolicy policy;
    private final BookingPaymentAccess bookings;
    private final DriverService drivers;
    private final IdentityAccountAccess accounts;
    private final Clock clock;
    public EarningsService(EarningsRepository repository,DemoCommissionPolicy policy,BookingPaymentAccess bookings,DriverService drivers,IdentityAccountAccess accounts,Clock clock) {
        this.repository=repository;this.policy=policy;this.bookings=bookings;this.drivers=drivers;this.accounts=accounts;this.clock=clock;
    }
    /** Dispatch already holds Account -> Booking -> Driver -> Vehicle -> Reservation; acquire no earlier locks here. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void completed(UUID booking,UUID driver,UUID owner,UUID vehicle,UUID reservation,UUID offer) {
        if(!policy.enabled()) return;
        if(!accounts.requireAuthenticatedAccount().equals(owner)) throw new IllegalStateException("Completion owner changed");
        var snapshot=bookings.read(booking,null,false);
        if(!snapshot.status().equals("COMPLETED") || snapshot.completedAt()==null) throw new IllegalStateException("Earnings require completed booking");
        repository.accrue(snapshot,driver,owner,vehicle,reservation,offer,policy,clock.instant().truncatedTo(ChronoUnit.MICROS));
    }
    /** PaymentService holds Booking -> Payment; the immutable event is verified again by PostgreSQL at commit. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void confirmed(UUID booking,UUID payment,UUID event,java.time.Instant at) {
        if(policy.enabled()) repository.confirm(booking,payment,event,at);
    }
    public EarningsSummary summary() {return repository.summary(ownDriver());}
    public History history(int page,int size) {
        if(page<0 || page>10000 || size<1 || size>100) throw new EarningsException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Earnings pagination is invalid.");
        var rows=repository.history(ownDriver(),page*size,size+1);
        return new History(rows.stream().limit(size).toList(),page,size,rows.size()>size);
    }
    private UUID ownDriver() {
        accounts.requireAuthenticatedAccount();
        return drivers.currentApprovedDriver().orElseThrow(()->new EarningsException(HttpStatus.FORBIDDEN,"DRIVER_NOT_ELIGIBLE","An approved driver is required."));
    }
    public record History(List<EarningView> items,int page,int size,boolean hasMore) { }
}
