package eu.taxido.backend.dispatch.infrastructure;

import java.math.BigDecimal;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.Ad02Settings;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class EtaProviderGuardTest {
    DispatchPickup pickup() {return new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,BigDecimal.ZERO,BigDecimal.ZERO,null);}
    @Test void slidingFailuresOpenSingleHalfOpenProbeAndVerifiedSuccessCloses() throws Exception {
        var guard=new EtaProviderGuard(Ad02Settings.settings(Map.of("breaker-open","PT1S","breaker-samples","2")),new GoogleCallBudget(120,20),Clock.systemUTC());
        for(int i=0;i<2;i++) {var permit=guard.circuitPermit();assertThat(permit).isEqualTo(EtaProviderGuard.Permit.NORMAL);guard.circuitResult(permit,true);}
        assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.DENIED);Thread.sleep(1050);
        var probe=guard.circuitPermit();assertThat(probe).isEqualTo(EtaProviderGuard.Permit.PROBE);assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.DENIED);
        guard.circuitResult(EtaProviderGuard.Permit.NORMAL,false);assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.DENIED);
        guard.circuitResult(probe,false);assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.NORMAL);
    }
    @Test void noRouteSuccessDoesNotOpenBreakerAndSlidingWindowExpires() throws Exception {
        var guard=new EtaProviderGuard(Ad02Settings.settings(Map.of("breaker-window","PT1S","breaker-samples","2")),new GoogleCallBudget(120,20),Clock.systemUTC());
        guard.circuitResult(guard.circuitPermit(),true);Thread.sleep(1050);
        for(int i=0;i<10;i++) {assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.NORMAL);guard.circuitResult(EtaProviderGuard.Permit.NORMAL,false);}
        assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.NORMAL);
    }
    @Test void roundsElementsRetriesAndBoundedRegistryAreIndependentLimits() {
        var guard=new EtaProviderGuard(Ad02Settings.settings(Map.of("tracked-bookings","1","booking-elements","15")),new GoogleCallBudget(120,20),Clock.systemUTC());
        var pickup=pickup();assertThat(guard.budget(pickup,6,true)).isFalse();
        assertThat(guard.budget(pickup,5,true)).isTrue();assertThat(guard.budget(pickup,5,false)).isTrue();
        assertThat(guard.budget(pickup,5,true)).isTrue();assertThat(guard.budget(pickup,1,true)).isFalse();assertThat(guard.budget(pickup(),1,true)).isFalse();
        var rounds=new EtaProviderGuard(Ad02Settings.settings(Map.of()),new GoogleCallBudget(120,20),Clock.systemUTC());
        for(int i=0;i<3;i++) assertThat(rounds.budget(pickup,1,true)).isTrue();assertThat(rounds.budget(pickup,1,true)).isFalse();
    }
    @Test void processElementAndHttpCallLimitsIncludeRetryAttempts() {
        var guard=new EtaProviderGuard(Ad02Settings.settings(Map.of("elements-per-minute","6","calls-per-minute","2")),new GoogleCallBudget(120,20),Clock.systemUTC());
        var pickup=pickup();
        assertThat(guard.budget(pickup,5,true)).isTrue();assertThat(guard.budget(pickup,2,false)).isFalse();
        assertThat(guard.budget(pickup,1,false)).isTrue();
        assertThat(guard.budget(pickup(),1,true)).isFalse();
    }
}
