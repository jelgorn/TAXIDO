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
    @Test void ranksDurationThenRoadDistanceThenStableUnsignedUuid() {
        var time=Instant.parse("2026-10-26T12:00:00Z");var pickup=new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,BigDecimal.ZERO,BigDecimal.ZERO,null);
        var older=eta(pickup,"00000000-0000-0000-0000-000000000001",90,100,time.minusSeconds(1));
        var newer=eta(pickup,"ffffffff-ffff-ffff-ffff-ffffffffffff",90,100,time);
        var shorter=eta(pickup,"ffffffff-ffff-ffff-ffff-ffffffffffff",90,50,time.minusSeconds(1));
        var faster=eta(pickup,"ffffffff-ffff-ffff-ffff-ffffffffffff",60,999,time.minusSeconds(1));
        var tie=eta(pickup,"80000000-0000-0000-0000-000000000001",90,100,time);
        assertThat(List.of(older,newer,shorter,faster,tie).stream().sorted(AutomaticDispatchEvaluation.ranking()).toList()).containsExactly(faster,shorter,older,tie,newer);
    }
    /** Synthetic model, not Google data: it bounds what ranking by average instead of live traffic can cost a pickup. */
    @Test void rankingWithoutLiveTrafficKeepsTheOrderUnlessCongestionDiffersBetweenDrivers() {
        var uniform=pickupDelay(0,1.6);
        assertThat(uniform.changed()).as("congestion shared by the whole area never changes the order").isZero();
        var typical=pickupDelay(0.15,1.2);var uneven=pickupDelay(0.30,1.4);
        System.out.printf(java.util.Locale.ROOT,"MATRIX_RANKING typical changed=%.3f mean=%.1fs p95=%.0fs; uneven changed=%.3f mean=%.1fs p95=%.0fs%n",
                typical.changed(),typical.mean(),typical.p95(),uneven.changed(),uneven.mean(),uneven.p95());
        assertThat(typical.mean()).isLessThan(10);assertThat(uneven.mean()).isLessThan(45);
    }
    private record Delay(double changed,double mean,double p95) { }
    private Delay pickupDelay(double spread,double areaFactor) {
        var random=new java.util.Random(20261226);var time=Instant.parse("2026-12-26T12:00:00Z");
        var pickup=new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,BigDecimal.ZERO,BigDecimal.ZERO,null);
        int rounds=20_000,changed=0;var delays=new double[rounds];
        for(int round=0;round<rounds;round++) {
            var average=new java.util.ArrayList<Eta>();var live=new java.util.HashMap<UUID,Long>();
            for(int i=0;i<5;i++) {
                var id=new UUID(round,i);long base=120+random.nextInt(600);
                average.add(eta(pickup,id.toString(),base,base*9,time));
                live.put(id,Math.round(base*areaFactor*Math.exp(spread*random.nextGaussian())*1000));
            }
            var chosen=average.stream().sorted(AutomaticDispatchEvaluation.ranking()).findFirst().orElseThrow().origin().driverId();
            long best=live.values().stream().mapToLong(Long::longValue).min().orElseThrow();
            delays[round]=(live.get(chosen)-best)/1000d;if(delays[round]>1) changed++;
        }
        java.util.Arrays.sort(delays);
        return new Delay((double)changed/rounds,java.util.Arrays.stream(delays).average().orElseThrow(),delays[(int)(rounds*0.95)]);
    }
    Eta eta(DispatchPickup pickup,String id,long duration,long distance,Instant time) {
        return new Eta(pickup,new LocationSnapshot(UUID.fromString(id),UUID.randomUUID(),UUID.randomUUID(),0,0,10,time,time,time.plusSeconds(30)),"GOOGLE_MATRIX",Outcome.SUCCESS,BigDecimal.valueOf(duration),distance,time,time.plusSeconds(5));
    }
}
