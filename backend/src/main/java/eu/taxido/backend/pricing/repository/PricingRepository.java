package eu.taxido.backend.pricing.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import eu.taxido.backend.pricing.application.PlaceLabel;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PricingRepository {
    private final JdbcTemplate jdbc;
    public PricingRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public void lockTariffs() {jdbc.query("SELECT pg_advisory_xact_lock(?)",(rs,row)->0,912774382015L);}
    public Optional<TariffVersion> tariff(UUID id) {
        return jdbc.query("SELECT * FROM taxido.pricing_tariff_version WHERE id=?",this::mapTariff,id).stream().findFirst();
    }
    public Optional<TariffVersion> activeTariff(String region,String category,Supplier<Instant> now) {
        var selected=activeSelections(region,now.get()).stream().filter(t->t.tariff().vehicleCategory().equals(category)).findFirst();
        if(selected.isPresent() && !selected.orElseThrow().setMember()) {
            UUID id=selected.orElseThrow().tariff().id();
            jdbc.queryForObject("SELECT id FROM taxido.pricing_tariff_version WHERE id=? FOR SHARE",UUID.class,id);
            return activeTariffs(region,now.get()).stream().filter(t->t.vehicleCategory().equals(category)).findFirst();
        }
        return selected.map(Selection::tariff);
    }
    public List<TariffVersion> activeTariffs(String region,Instant now) {
        return activeSelections(region,now).stream().map(Selection::tariff).toList();
    }
    private List<Selection> activeSelections(String region,Instant now) {
        // A complete set wins over grandfathered category rows. Among sets, the region wins.
        return jdbc.query("""
                SELECT DISTINCT ON (vehicle_category) * FROM taxido.pricing_tariff_version
                WHERE status='ACTIVE' AND service_type='TAXI' AND currency='EUR'
                    AND (region_code=? OR region_code IS NULL) AND valid_from<=? AND valid_until>?
                ORDER BY vehicle_category,set_member DESC,region_code NULLS LAST
                """,(rs,row)->new Selection(mapTariff(rs,row),rs.getBoolean("set_member")),region,ts(now),ts(now));
    }
    private record Selection(TariffVersion tariff,boolean setMember) { }
    /** Local to the short public transaction. */
    public void boundPublicReads() {
        jdbc.execute("SET LOCAL lock_timeout='100ms'");
        jdbc.execute("SET LOCAL statement_timeout='500ms'");
    }
    public void insertTariff(TariffVersion t,UUID actor,Instant now) {
        jdbc.update("""
                INSERT INTO taxido.pricing_tariff_version(id,version_number,region_code,service_type,vehicle_category,currency,
                    algorithm,entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,
                    valid_from,valid_until,created_by,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,t.id(),t.versionNumber(),t.regionCode(),t.serviceType(),t.vehicleCategory(),t.currency(),t.algorithm(),t.entryFeeNet(),
                t.fixedFeeNet(),t.perMinuteNet(),t.perKmNet(),t.outsidePerKmNet(),t.minimumNet(),t.vatPercent(),ts(t.validFrom()),ts(t.validUntil()),
                actor,ts(now));
    }
    public List<TariffVersion> setMembers(TariffVersion t) {
        return jdbc.query("""
                SELECT * FROM taxido.pricing_tariff_version WHERE set_member AND version_number=?
                    AND region_code IS NOT DISTINCT FROM ? AND service_type=? AND currency=?
                """,this::mapTariff,t.versionNumber(),t.regionCode(),t.serviceType(),t.currency());
    }
    public boolean superseded(TariffVersion t) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM taxido.pricing_tariff_version
                WHERE set_member AND status<>'DRAFT' AND version_number>=?
                    AND region_code IS NOT DISTINCT FROM ? AND service_type=? AND currency=?)
                """,Boolean.class,t.versionNumber(),t.regionCode(),t.serviceType(),t.currency()));
    }
    public void activate(UUID id,UUID actor,Instant now) {
        jdbc.update("""
                UPDATE taxido.pricing_tariff_version t SET status='ACTIVE',activated_by=?,activated_at=?
                FROM taxido.pricing_tariff_version anchor WHERE anchor.id=? AND t.set_member AND t.status='DRAFT'
                    AND t.region_code IS NOT DISTINCT FROM anchor.region_code AND t.version_number=anchor.version_number
                    AND t.service_type=anchor.service_type AND t.currency=anchor.currency
                """,actor,ts(now),id);
    }
    public void retireScope(TariffVersion t,UUID actor,Instant now) {
        jdbc.update("""
                UPDATE taxido.pricing_tariff_version SET status='RETIRED',retired_by=?,retired_at=?
                WHERE status='ACTIVE' AND region_code IS NOT DISTINCT FROM ? AND service_type=? AND currency=?
                """,actor,ts(now),t.regionCode(),t.serviceType(),t.currency());
    }
    public void retire(UUID id,UUID actor,Instant now) {
        jdbc.update("""
                UPDATE taxido.pricing_tariff_version t SET status='RETIRED',retired_by=?,retired_at=?
                FROM taxido.pricing_tariff_version anchor WHERE anchor.id=? AND t.status='ACTIVE' AND
                    (t.id=anchor.id OR anchor.set_member AND t.set_member AND t.version_number=anchor.version_number
                     AND t.region_code IS NOT DISTINCT FROM anchor.region_code AND t.service_type=anchor.service_type
                     AND t.currency=anchor.currency)
                """,actor,ts(now),id);
    }
    public void insertQuote(PriceQuote quote,List<PlaceLabel> labels,Instant routeAcquiredAt) {
        boolean transientRoute=quote.route().distanceMeters()==null || quote.route().provider().regionMatches(true,0,"google",0,"google".length())
                || labels.stream().anyMatch(PlaceLabel::temporaryPlace);
        jdbc.update("""
                INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,
                    net_total,vat_total,gross_total,snapshot,confirmed_inputs) VALUES (?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb))
                """,quote.quoteId(),quote.ownerAccountId(),quote.tariff().id(),ts(quote.createdAt()),ts(quote.expiresAt()),
                quote.currency(),quote.breakdown().netTotal(),quote.breakdown().vatTotal(),quote.breakdown().grossTotal(),
                PriceQuoteSnapshotV2.write(quote),PriceQuoteSnapshotV2.writeInputs(quote.route(),labels,transientRoute));
        if (transientRoute) return;
        jdbc.update("""
                INSERT INTO taxido.pricing_quote_route(quote_id,provider,route,acquired_at)
                VALUES (?,?,CAST(? AS jsonb),?)
                """,quote.quoteId(),quote.route().provider(),
                PriceQuoteSnapshotV2.writeRoute(quote),ts(routeAcquiredAt));
    }
    public Optional<PriceQuote> ownQuote(UUID id,UUID account) {
        return ownStoredQuote(id,account).map(StoredQuote::quote);
    }
    public void lockQuote(UUID id) {
        jdbc.query("SELECT pg_advisory_xact_lock(?)",(rs,row)->0,id.getMostSignificantBits()^id.getLeastSignificantBits());
    }
    public Optional<StoredQuote> ownStoredQuote(UUID id,UUID account) {
        return jdbc.query("""
                SELECT q.snapshot::text,r.route::text,q.confirmed_inputs::text FROM taxido.pricing_quote q
                LEFT JOIN taxido.pricing_quote_route r ON r.quote_id=q.id
                WHERE q.id=? AND q.owner_account_id=? AND q.confirmed_inputs IS NOT NULL
                  AND (r.quote_id IS NOT NULL OR jsonb_typeof(q.confirmed_inputs->'transientRoute')='object')
                  AND (q.expires_at>statement_timestamp() OR NOT jsonb_path_exists(q.confirmed_inputs->'labels',
                       '$[*] ? (@.source == "PLACES")'))
                """,(rs,row)->{
                    String json=rs.getString(1);
                    var inputs=PriceQuoteSnapshotV2.readInputs(rs.getString(3));
                    return new StoredQuote(PriceQuoteSnapshotV2.read(json,rs.getString(2),inputs.request(),inputs.transientRoute(),inputs.operationalRequest())
                            .withPlaces(placesPositions(inputs.labels())),json,inputs.labels());
                },id,account).stream().findFirst();
    }
    public static List<Integer> placesPositions(List<PlaceLabel> labels) {
        return java.util.stream.IntStream.range(0,labels.size()).filter(i->labels.get(i).temporaryPlace()).boxed().toList();
    }
    public void expireTemporaryPlaces() {
        jdbc.queryForObject("SELECT taxido.expire_temporary_places()",Integer.class);
    }
    public record StoredQuote(PriceQuote quote,String json,List<PlaceLabel> labels) {
        @Override public String toString() {return "StoredQuote[quoteId="+quote.quoteId()+"]";}
    }
    private TariffVersion mapTariff(ResultSet rs,int row) throws SQLException {
        return new TariffVersion(rs.getObject("id",UUID.class),rs.getLong("version_number"),rs.getString("region_code"),
                rs.getString("service_type"),rs.getString("vehicle_category"),rs.getString("currency"),rs.getString("algorithm"),
                rs.getBigDecimal("entry_fee_net"),rs.getBigDecimal("fixed_fee_net"),rs.getBigDecimal("per_minute_net"),rs.getBigDecimal("per_km_net"),
                rs.getBigDecimal("outside_per_km_net"),rs.getBigDecimal("minimum_net"),rs.getBigDecimal("vat_percent"),
                rs.getTimestamp("valid_from").toInstant(),rs.getTimestamp("valid_until").toInstant(),rs.getString("status"));
    }
    private Timestamp ts(Instant instant) {return Timestamp.from(instant);}
}
