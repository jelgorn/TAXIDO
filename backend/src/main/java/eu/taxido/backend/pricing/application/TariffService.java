package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.pricing.domain.TariffVersion;
import eu.taxido.backend.pricing.repository.PricingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Audited ADMIN tariff lifecycle; no automatic tariff seed or activation. */
@Service
public class TariffService {
    private final PricingRepository repository;
    private final IdentityAccountAccess accounts;
    private final Clock clock;
    public TariffService(PricingRepository repository,IdentityAccountAccess accounts,Clock clock) {
        this.repository=repository;this.accounts=accounts;this.clock=clock;
    }
    @Transactional public TariffVersion createDraft(Draft d) {
        UUID actor=accounts.requireAdministrator();
        if(d==null || d.versionNumber()<1 || (d.regionCode()!=null && !d.regionCode().matches("[A-Z0-9_-]{1,32}"))
                || !"TAXI".equals(d.serviceType()) || !category(d.vehicleCategory()) || !"EUR".equals(d.currency())
                || d.validFrom()==null || d.validUntil()==null
                || !d.validUntil().truncatedTo(ChronoUnit.MICROS).isAfter(d.validFrom().truncatedTo(ChronoUnit.MICROS))
                || !amount(d.entryFeeNet()) || !amount(d.fixedFeeNet()) || !amount(d.perMinuteNet())
                || !amount(d.perKmNet()) || !amount(d.outsidePerKmNet()) || !amount(d.minimumNet()) || !amount(d.vatPercent())
                || d.entryFeeNet().signum()!=0 || d.fixedFeeNet().signum()!=0 || d.perMinuteNet().signum()!=0
                || d.vatPercent().compareTo(new BigDecimal("100"))>0
                || (d.perKmNet().signum()==0 && d.minimumNet().signum()==0)
                || d.perKmNet().compareTo(d.outsidePerKmNet())!=0) throw invalid();
        var tariff=new TariffVersion(UUID.randomUUID(),d.versionNumber(),d.regionCode(),d.serviceType(),d.vehicleCategory(),d.currency(),
                TariffVersion.ALGORITHM,d.entryFeeNet(),d.fixedFeeNet(),d.perMinuteNet(),d.perKmNet(),d.outsidePerKmNet(),d.minimumNet(),
                d.vatPercent(),d.validFrom().truncatedTo(ChronoUnit.MICROS),d.validUntil().truncatedTo(ChronoUnit.MICROS),"DRAFT");
        repository.insertTariff(tariff,actor,now());return repository.tariff(tariff.id()).orElseThrow();
    }
    @Transactional public TariffVersion activate(UUID id) {
        accounts.requireAdministrator();repository.lockTariffs();UUID actor=accounts.requireAdministrator();var t=find(id);
        if(t.status().equals("ACTIVE")) return t;
        var activation=now();
        if(!t.status().equals("DRAFT") || !validAt(t,activation) || repository.superseded(t)) throw conflict();
        var members=repository.setMembers(t);
        if(members.size()!=4 || members.stream().noneMatch(member->member.id().equals(id))
                || members.stream().anyMatch(member->!member.status().equals("DRAFT")
                    || !member.validFrom().equals(t.validFrom()) || !member.validUntil().equals(t.validUntil()))) {
            throw new PricingException(HttpStatus.CONFLICT,"TARIFF_SET_INCOMPLETE",
                    "Publication requires four draft categories with the same scope, version and validity.");
        }
        repository.retireScope(t,actor,activation);
        repository.activate(id,actor,activation);
        // Either write can wait for locks. Reject before commit so the old set is restored on rollback.
        if(!validAt(t,now())) throw conflict();
        return find(id);
    }
    @Transactional public TariffVersion retire(UUID id) {
        accounts.requireAdministrator();repository.lockTariffs();UUID actor=accounts.requireAdministrator();var t=find(id);
        if(t.status().equals("RETIRED")) return t;
        if(!t.status().equals("ACTIVE")) throw conflict();
        repository.retire(id,actor,now());return find(id);
    }
    @Transactional(readOnly=true) public TariffVersion get(UUID id) {
        accounts.requireAdministrator();
        return find(id);
    }
    private TariffVersion find(UUID id) {
        return repository.tariff(id).orElseThrow(()->new PricingException(HttpStatus.NOT_FOUND,"TARIFF_NOT_FOUND","Tariff was not found."));
    }
    public static boolean category(String category) {return category!=null && category.matches("ECONOMY|BUSINESS|FIRST_CLASS|XX7");}
    private boolean amount(BigDecimal value) {
        return value!=null && value.signum()>=0 && value.compareTo(new BigDecimal("100000000"))<0 && value.stripTrailingZeros().scale()<=4;
    }
    private boolean validAt(TariffVersion tariff,Instant time) {
        return !tariff.validFrom().isAfter(time) && tariff.validUntil().isAfter(time);
    }
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private PricingException invalid() {return new PricingException(HttpStatus.BAD_REQUEST,"INVALID_TARIFF","Tariff parameters are invalid or unsupported.");}
    private PricingException conflict() {return new PricingException(HttpStatus.CONFLICT,"TARIFF_STATE_CONFLICT","Tariff lifecycle transition is not allowed.");}
    public record Draft(long versionNumber,String regionCode,String serviceType,String vehicleCategory,String currency,
                        BigDecimal entryFeeNet,BigDecimal fixedFeeNet,BigDecimal perMinuteNet,BigDecimal perKmNet,BigDecimal outsidePerKmNet,
                        BigDecimal minimumNet,BigDecimal vatPercent,Instant validFrom,Instant validUntil) { }
}
