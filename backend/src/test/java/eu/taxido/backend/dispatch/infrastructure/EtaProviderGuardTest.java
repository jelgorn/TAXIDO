package eu.taxido.backend.dispatch.infrastructure;

import java.util.Map;
import eu.taxido.backend.Ad02Settings;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class EtaProviderGuardTest {
    @Test void slidingFailuresOpenSingleHalfOpenProbeAndVerifiedSuccessCloses() throws Exception {
        var guard=new EtaProviderGuard(Ad02Settings.settings(Map.of("breaker-open","PT1S","breaker-samples","2")));
        for(int i=0;i<2;i++) {var permit=guard.circuitPermit();assertThat(permit).isEqualTo(EtaProviderGuard.Permit.NORMAL);guard.circuitResult(permit,true);}
        assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.DENIED);Thread.sleep(1050);
        var probe=guard.circuitPermit();assertThat(probe).isEqualTo(EtaProviderGuard.Permit.PROBE);assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.DENIED);
        guard.circuitResult(EtaProviderGuard.Permit.NORMAL,false);assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.DENIED);
        guard.circuitResult(probe,false);assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.NORMAL);
    }
    @Test void noRouteSuccessDoesNotOpenBreakerAndSlidingWindowExpires() throws Exception {
        var guard=new EtaProviderGuard(Ad02Settings.settings(Map.of("breaker-window","PT1S","breaker-samples","2")));
        guard.circuitResult(guard.circuitPermit(),true);Thread.sleep(1050);
        for(int i=0;i<10;i++) {assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.NORMAL);guard.circuitResult(EtaProviderGuard.Permit.NORMAL,false);}
        assertThat(guard.circuitPermit()).isEqualTo(EtaProviderGuard.Permit.NORMAL);
    }
}
