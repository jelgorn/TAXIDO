package eu.taxido.backend.earnings.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingPaymentAccess;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.earnings.repository.EarningsRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.application.PaymentService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;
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
    private final SandboxCommissionPolicy sandbox;
    private final PaymentService payments;
    private static final ZoneId ACCOUNTING_ZONE=ZoneId.of("Europe/Bratislava");
    public EarningsService(EarningsRepository repository,DemoCommissionPolicy policy,BookingPaymentAccess bookings,DriverService drivers,
            IdentityAccountAccess accounts,Clock clock,SandboxCommissionPolicy sandbox,PaymentService payments) {
        this.repository=repository;this.policy=policy;this.bookings=bookings;this.drivers=drivers;this.accounts=accounts;this.clock=clock;
        this.sandbox=sandbox;this.payments=payments;
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void bookingCreated(UUID booking,Instant bookedAt) {
        if(sandbox.admits(bookedAt)) repository.admitSandbox(bookings.read(booking,null,false),
                payments.sandboxAuthorization(booking),sandbox);
    }
    /** Dispatch already holds Account -> Booking -> Driver -> Vehicle -> Reservation; acquire no earlier locks here. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void completed(UUID booking,UUID driver,UUID owner,UUID vehicle,UUID reservation,UUID offer) {
        var terms=repository.sandboxTerms(booking);
        if(terms.isPresent()) {
            if(!sandbox.isolated()) throw new IllegalStateException("Admitted Sandbox earning requires its isolated runtime");
            var snapshot=bookings.read(booking,null,false);
            if(!snapshot.status().equals("COMPLETED") || snapshot.completedAt()==null)
                throw new IllegalStateException("Sandbox earnings require completed booking");
            repository.accrueSandbox(booking,driver,reservation,snapshot.completedAt(),terms.get());
        }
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
        validatePage(page,size);
        var rows=repository.history(ownDriver(),page*size,size+1);
        return new History(rows.stream().limit(size).toList(),page,size,rows.size()>size);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public SandboxEarningsSummary sandboxSummary(String date,String from) {
        UUID driver=ownDriver();
        LocalDate day=date==null?LocalDate.ofInstant(clock.instant(),ACCOUNTING_ZONE):isoDate(date);
        List<SandboxEarningsSummary.Day> days=null;
        if(from!=null) {
            LocalDate first=isoDate(from);
            // A calendar month is the longest period a Driver can ask for.
            if(first.isAfter(day) || first.isBefore(day.minusDays(30)))
                throw new EarningsException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Expected at most 31 days.");
            days=first.datesUntil(day.plusDays(1)).map(value->new SandboxEarningsSummary.Day(value,totals(driver,value))).toList();
        }
        return new SandboxEarningsSummary("EUR",ACCOUNTING_ZONE.getId(),day,repository.sandboxTotals(driver,null,null),totals(driver,day),days);
    }
    private SandboxEarningsSummary.Totals totals(UUID driver,LocalDate day) {
        return repository.sandboxTotals(driver,day.atStartOfDay(ACCOUNTING_ZONE).toInstant(),
                day.plusDays(1).atStartOfDay(ACCOUNTING_ZONE).toInstant());
    }
    private static LocalDate isoDate(String value) {
        try {
            if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new DateTimeParseException("Expected ISO date",value,0);
            return LocalDate.parse(value);
        } catch(DateTimeParseException invalid) {
            throw new EarningsException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Expected a valid ISO date.");
        }
    }
    public SandboxHistory sandboxHistory(int page,int size) {
        validatePage(page,size);
        var rows=repository.sandboxHistory(ownDriver(),page*size,size+1);
        return new SandboxHistory(rows.stream().limit(size).toList(),page,size,rows.size()>size);
    }
    public SandboxEarningView sandboxDetail(UUID booking) {
        return repository.sandboxDetail(ownDriver(),booking).orElseThrow(()->new EarningsException(
                HttpStatus.NOT_FOUND,"EARNING_NOT_FOUND","Sandbox earning was not found."));
    }
    private void validatePage(int page,int size) {
        if(page<0 || page>10000 || size<1 || size>100)
            throw new EarningsException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Earnings pagination is invalid.");
    }
    private UUID ownDriver() {
        accounts.requireAuthenticatedAccount();
        return drivers.currentApprovedDriver().orElseThrow(()->new EarningsException(HttpStatus.FORBIDDEN,"DRIVER_NOT_ELIGIBLE","An approved driver is required."));
    }
    public record History(List<EarningView> items,int page,int size,boolean hasMore) { }
    public record SandboxHistory(List<SandboxEarningView> items,int page,int size,boolean hasMore) { }
}
