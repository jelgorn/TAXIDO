package eu.taxido.backend.dispatch.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AutomaticDispatchRankingTest {
    @Test void ranksDurationThenRoadDistanceThenFreshnessThenUnsignedUuid() {
        var time=Instant.parse("2026-10-26T12:00:00Z");var pickup=new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,BigDecimal.ZERO,BigDecimal.ZERO,null);
        var older=eta(pickup,"00000000-0000-0000-0000-000000000001",90,100,time.minusSeconds(1));
        var newer=eta(pickup,"ffffffff-ffff-ffff-ffff-ffffffffffff",90,100,time);
        var shorter=eta(pickup,"ffffffff-ffff-ffff-ffff-ffffffffffff",90,50,time.minusSeconds(1));
        var faster=eta(pickup,"ffffffff-ffff-ffff-ffff-ffffffffffff",60,999,time.minusSeconds(1));
        var tie=eta(pickup,"80000000-0000-0000-0000-000000000001",90,100,time);
        assertThat(List.of(older,newer,shorter,faster,tie).stream().sorted(AutomaticDispatchEvaluation.ranking()).toList()).containsExactly(faster,shorter,tie,newer,older);
    }
    Eta eta(DispatchPickup pickup,String id,long duration,long distance,Instant time) {
        return new Eta(pickup,new LocationSnapshot(UUID.fromString(id),UUID.randomUUID(),UUID.randomUUID(),0,0,10,time,time,time.plusSeconds(30)),"GOOGLE_MATRIX",Outcome.SUCCESS,BigDecimal.valueOf(duration),distance,time,time.plusSeconds(5));
    }
}
