package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import eu.taxido.backend.dispatch.application.AutomaticDispatchEvaluation;
import eu.taxido.backend.dispatch.application.AutomaticDispatchCoordination;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import io.micrometer.core.instrument.MeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicit standalone AD02 E2E proof; test-only direct Spring invocation, never a production/debug HTTP trigger. */
public final class AutomaticDispatchEvidenceFixture {
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_AD02_EVIDENCE_FIXTURE"))) throw new IllegalStateException("Explicit isolated AD02 evidence opt-in required");
        var fixture=new AutomaticDispatchAd02IntegrationTest();var scenarios=new LinkedHashMap<String,String>();
        try {
            fixture.start();
            fixture.restore();fixture.roadEtaSelectsFartherDriverCreatesSystemOfferThenRealDriverAccepts();scenarios.put("A_B_road_selection_system_offer_driver_http_accept","PASS");
            fixture.restore();fixture.changedGpsDuringProviderCallRejectsEveryOldDecision();scenarios.put("C_changed_gps","PASS");
            fixture.restore();fixture.reservedCapacityAfterEtaIsDeniedAndOriginalRideIsUnaffected();scenarios.put("C_capacity_reserved_after_eta","PASS");
            fixture.restore();fixture.permanentPairReplaySurvivesDeclineAndGpsExpiryWithoutNewAudit();scenarios.put("D_terminal_pair_replay","PASS");
            fixture.restore();fixture.twoSystemCreatesSerializeToOneImmutablePair();scenarios.put("D_parallel_system_pair","PASS");
            fixture.restore();fixture.removedAdminCreateCannotRaceAutomaticOfferCreation();scenarios.put("D_removed_admin_create","PASS");
            fixture.restore();fixture.acceptAgainstNewCreateKeepsCapacityUniqueAcrossBookings();scenarios.put("D_accept_create_capacity","PASS");
            fixture.restore();fixture.matrix.status=503;
            assertThat(fixture.evaluateClaimed(fixture.booking()).status()).isEqualTo(AutomaticDispatchEvaluation.Status.ETA_PROVIDER_UNAVAILABLE);scenarios.put("provider_503_bounded_retry","PASS");
            fixture.restore();fixture.matrix.delayMillis=3000;
            assertThat(fixture.evaluateClaimed(fixture.booking()).status()).isEqualTo(AutomaticDispatchEvaluation.Status.ETA_PROVIDER_UNAVAILABLE);fixture.matrix.delayMillis=0;scenarios.put("provider_timeout_deadline","PASS");
            fixture.restore();fixture.matrix.response="[{\"originIndex\":0,\"destinationIndex\":0,\"status\":{},\"condition\":\"ROUTE_NOT_FOUND\"},{\"originIndex\":1,\"destinationIndex\":0,\"status\":{},\"condition\":\"ROUTE_NOT_FOUND\"}]";
            assertThat(fixture.evaluateClaimed(fixture.booking()).status()).isEqualTo(AutomaticDispatchEvaluation.Status.NO_VALID_ETA);scenarios.put("provider_no_route","PASS");
            fixture.restore();var booking=fixture.booking();var pickup=fixture.bookings.pickupForDispatch(booking).orElseThrow();
            var candidates=fixture.geo.nearest(pickup,5000,List.of());var provider=fixture.env.app.getBean(DriverPickupEtaProvider.class);
            var coordination=fixture.env.app.getBean(AutomaticDispatchCoordination.class);
            var claim=coordination.claim(booking).orElseThrow();
            for(int i=0;i<3;i++) assertThat(provider.estimateClaimed(pickup,candidates,fixture.clock.now.plusSeconds(4),claim,coordination).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.SUCCESS);
            assertThat(provider.estimateClaimed(pickup,candidates,fixture.clock.now.plusSeconds(4),claim,coordination).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.BUDGET_EXHAUSTED);scenarios.put("provider_booking_round_budget","PASS");
            var meters=new ArrayList<Map<String,Object>>();
            for(var meter:fixture.env.app.getBean(MeterRegistry.class).getMeters()) {
                if(!meter.getId().getName().startsWith("taxido.dispatch.")) continue;
                var item=new LinkedHashMap<String,Object>();item.put("name",meter.getId().getName());
                var tags=new TreeMap<String,String>();meter.getId().getTags().forEach(tag->tags.put(tag.getKey(),tag.getValue()));
                assertThat(tags.keySet()).allMatch(key->key.equals("outcome"));item.put("tags",tags);
                var values=new TreeMap<String,Double>();meter.measure().forEach(value->values.put(value.getStatistic().name(),value.getValue()));item.put("values",values);meters.add(item);
            }
            meters.sort(Comparator.comparing(item->item.get("name").toString()+item.get("tags")));
            Files.writeString(Path.of("/host-results/ad02-runtime-metrics.json"),fixture.env.mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("scenarios",scenarios,"pass",scenarios.size(),"fail",0,"error",0,"skip",0,"metrics",meters,"scope","isolated Google-contract stub with PostgreSQL usage and explicit claims; no live Google or AD03 worker")));
            System.out.println("ISOLATED_AD02_EVIDENCE_PASS");
        } finally {fixture.stop();}
    }
}
