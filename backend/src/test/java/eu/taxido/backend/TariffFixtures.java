package eu.taxido.backend;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.springframework.jdbc.core.JdbcTemplate;

final class TariffFixtures {
    static final List<String> CATEGORIES=List.of("ECONOMY","BUSINESS","FIRST_CLASS","XX7");

    @FunctionalInterface interface DraftRequest<E extends Exception> {
        String post(Map<String,Object> body) throws E;
    }

    static <E extends Exception> String drafts(Map<String,?> primary,DraftRequest<E> request) throws E {
        String id=request.post(new LinkedHashMap<>(primary));
        companions(primary,request);
        return id;
    }

    static <E extends Exception> void companions(Map<String,?> primary,DraftRequest<E> request) throws E {
        for(var category:CATEGORIES) {
            if(category.equals(primary.get("vehicleCategory"))) continue;
            var body=new LinkedHashMap<String,Object>(primary);
            body.put("vehicleCategory",category);
            request.post(body);
        }
    }

    static TariffVersion legacyActive(JdbcTemplate owner,TariffVersion t,UUID actor,Instant now) {
        return legacyActive(owner,t,actor,now,true);
    }

    static TariffVersion preV60Active(JdbcTemplate owner,TariffVersion t,UUID actor,Instant now) {
        return legacyActive(owner,t,actor,now,false);
    }

    private static TariffVersion legacyActive(JdbcTemplate owner,TariffVersion t,UUID actor,Instant now,boolean migrated) {
        owner.update("""
                INSERT INTO taxido.pricing_tariff_version(id,version_number,region_code,service_type,vehicle_category,currency,
                    algorithm,entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,
                    valid_from,valid_until,status,created_by,created_at,activated_by,activated_at%s)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'ACTIVE',?,?,?,?%s)
                """.formatted(migrated?",set_member":"",migrated?",false":""),t.id(),t.versionNumber(),
                t.regionCode(),t.serviceType(),t.vehicleCategory(),t.currency(),t.algorithm(),
                t.entryFeeNet(),t.fixedFeeNet(),t.perMinuteNet(),t.perKmNet(),t.outsidePerKmNet(),t.minimumNet(),t.vatPercent(),
                Timestamp.from(t.validFrom()),Timestamp.from(t.validUntil()),actor,Timestamp.from(now),actor,Timestamp.from(now));
        return new TariffVersion(t.id(),t.versionNumber(),t.regionCode(),t.serviceType(),t.vehicleCategory(),t.currency(),
                t.algorithm(),t.entryFeeNet(),t.fixedFeeNet(),t.perMinuteNet(),t.perKmNet(),t.outsidePerKmNet(),t.minimumNet(),
                t.vatPercent(),t.validFrom(),t.validUntil(),"ACTIVE");
    }

    private TariffFixtures() { }
}
