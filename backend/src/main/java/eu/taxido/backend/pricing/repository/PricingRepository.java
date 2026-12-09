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
import tools.jackson.databind.ObjectMapper;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PricingRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public PricingRepository(JdbcTemplate jdbc,ObjectMapper mapper) {this.jdbc=jdbc;this.mapper=mapper;}
    public void insertPlace(UUID quote,int position,eu.taxido.backend.pricing.application.PlaceLabel p) {
        if(p==null)return;
        jdbc.update("INSERT INTO taxido.pricing_quote_place VALUES (?,?,?,?,?,?, 'UNVERIFIED')",quote,position,p.name(),p.formattedAddress(),p.placeId(),p.source());
    }
    public eu.taxido.backend.pricing.application.PlaceLabel place(UUID quote,int position) {
        return jdbc.query("SELECT * FROM taxido.pricing_quote_place WHERE quote_id=? AND position=?",(rs,row)->new eu.taxido.backend.pricing.application.PlaceLabel(rs.getString("name"),rs.getString("formatted_address"),rs.getString("place_id"),rs.getString("source")),quote,position).stream().findFirst().orElse(null);
    }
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
    public void insertQuote(PriceQuote q) {
        insertQuote(q,PriceQuoteSnapshotV1.write(q),PriceQuoteSnapshotV1.VERSION);
    }
    public void insertRetainedQuote(PriceQuote quote,Instant acquiredAt,List<PlaceLabel> labels) {
        insertQuote(quote,PriceQuoteSnapshotV1.writeFinancial(quote),PriceQuoteSnapshotV1.FINANCIAL_VERSION);
        jdbc.update("""
                INSERT INTO taxido.pricing_quote_route(quote_id,acquired_at,expires_at,retention_class,provider,route,point_labels)
                VALUES (?,?,?,'OPERATIONAL_ROUTE',?,CAST(? AS jsonb),CAST(? AS jsonb))
                """,quote.quoteId(),ts(acquiredAt),ts(acquiredAt.plus(java.time.Duration.ofDays(29))),quote.route().provider(),
                PriceQuoteSnapshotV1.writeRoute(quote),mapper.writeValueAsString(labels));
    }
    private void insertQuote(PriceQuote q,String json,int version) {
        jdbc.update("""
                INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,
                    net_total,vat_total,gross_total,snapshot,snapshot_schema_version) VALUES (?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),?)
                """,q.quoteId(),q.ownerAccountId(),q.tariff().id(),ts(q.createdAt()),ts(q.expiresAt()),q.currency(),q.breakdown().netTotal(),
                q.breakdown().vatTotal(),q.breakdown().grossTotal(),json,version);
    }
    public Optional<PriceQuote> ownQuote(UUID id,UUID account) {
        return ownStoredQuote(id,account).map(StoredQuote::quote);
    }
    public void lockQuote(UUID id) {
        jdbc.query("SELECT pg_advisory_xact_lock(?)",(rs,row)->0,id.getMostSignificantBits()^id.getLeastSignificantBits());
    }
    public Optional<StoredQuote> ownStoredQuote(UUID id,UUID account) {
        return jdbc.query("""
                SELECT q.snapshot::text,q.snapshot_schema_version,r.route::text FROM taxido.pricing_quote q
                LEFT JOIN taxido.current_pricing_quote_route r ON r.quote_id=q.id
                WHERE q.id=? AND q.owner_account_id=?
                """,(rs,row)->{
                    String json=rs.getString(1);
                    int version=rs.getInt(2);
                    return new StoredQuote(PriceQuoteSnapshotV1.read(version,json,rs.getString(3)),json,version);
                },id,account).stream().findFirst();
    }
    public record StoredQuote(PriceQuote quote,String json,int schemaVersion) {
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
