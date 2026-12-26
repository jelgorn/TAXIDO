package eu.taxido.backend.dispatch.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.bookings.application.ArrivalCheck;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.drivers.application.DriverLocationDiscovery;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.LocationSnapshot;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GeographicDriverDiscovery {
    private final JdbcTemplate jdbc;
    private final DriverLocationPolicy locations;
    private final AutomaticDispatchSettings settings;
    private final Clock clock;
    private final GeographicDiscoverySettings geography;
    private final DispatchDiscoveryRepository repository;
    private final ArrivalSettings arrival;
    private final RideLocationService rideLocations;
    private final eu.taxido.backend.drivers.application.DriverLocationService driverLocations;
    public GeographicDriverDiscovery(JdbcTemplate jdbc,DriverLocationPolicy locations,AutomaticDispatchSettings settings,Clock clock,
            GeographicDiscoverySettings geography,ArrivalSettings arrival,RideLocationService rideLocations,
            eu.taxido.backend.drivers.application.DriverLocationService driverLocations) {
        this.driverLocations=driverLocations;
        this.jdbc=jdbc;this.locations=locations;this.settings=settings;this.clock=clock;
        this.geography=geography;this.arrival=arrival;this.rideLocations=rideLocations;this.repository=new DispatchDiscoveryRepository(jdbc);
        repository.requireGeography();
    }
    public ArrivalCheck arrival(DispatchRepository.Reservation reservation,List<BookingView.Stop> stops) {
        var pickup=stops.stream().filter(s->"PICKUP".equals(s.kind()) && s.latitude()!=null && s.longitude()!=null)
                .findFirst().orElse(null);
        if(pickup==null) return new ArrivalCheck(ArrivalCheck.Outcome.PICKUP_UNAVAILABLE,arrival.radiusMeters());
        var rideSample=rideLocations.arrivalSample(reservation).orElse(null);
        var now=clock.instant();
        var cutoff=Timestamp.from(now.minusSeconds(arrival.maxAgeSeconds()));
        var current=Timestamp.from(now);
        var sql="""
                SELECT CASE
                    WHEN observed_at>? OR received_at>? THEN 'GPS_UNAVAILABLE'
                    WHEN observed_at<? OR received_at<? THEN 'GPS_STALE'
                    WHEN accuracy_meters>? THEN 'GPS_INACCURATE'
                    WHEN taxido_geo.ST_Distance(geo_point,
                         taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?,?),4326)::taxido_geo.geography)<=? THEN 'INSIDE_ZONE'
                    ELSE 'OUTSIDE_ZONE' END
                FROM (
                """+DriverLocationDiscovery.arrivalRelationSql();
        var values=new ArrayList<>(List.of(current,current,cutoff,cutoff,arrival.maxAccuracyMeters(),
                pickup.longitude().doubleValue(),pickup.latitude().doubleValue(),arrival.radiusMeters(),reservation.driverId()));
        if(rideSample!=null) {
            sql+=" "+"""
                    UNION ALL SELECT taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?,?),4326)::taxido_geo.geography,
                           ?::timestamptz,?::timestamptz,?::double precision
                    """;
            values.addAll(List.of(rideSample.longitude(),rideSample.latitude(),Timestamp.from(rideSample.observedAt()),
                    Timestamp.from(rideSample.receivedAt()),rideSample.accuracyMeters()));
        }
        sql+=") sample ORDER BY observed_at DESC, received_at DESC LIMIT 1";
        var outcome=jdbc.query(sql,(rs,row)->ArrivalCheck.Outcome.valueOf(rs.getString(1)),values.toArray()).stream().findFirst()
                .orElse(ArrivalCheck.Outcome.GPS_UNAVAILABLE);
        return new ArrivalCheck(outcome,arrival.radiusMeters());
    }
    /** The newest server-received position of this reservation's Driver, from the same sources as ARRIVE. */
    Optional<RideIntegrityPolicy.Fix> latestFix(DispatchRepository.Reservation reservation) {
        var ride=rideLocations.arrivalSample(reservation)
                .map(s->new RideIntegrityPolicy.Fix(s.latitude(),s.longitude(),s.accuracyMeters(),s.observedAt(),s.receivedAt()));
        var driver=driverLocations.current(reservation.driverId())
                .map(s->new RideIntegrityPolicy.Fix(s.latitude(),s.longitude(),s.accuracyMeters(),s.observedAt(),s.receivedAt()));
        return java.util.stream.Stream.concat(ride.stream(),driver.stream())
                .max(java.util.Comparator.comparing(RideIntegrityPolicy.Fix::observedAt));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<LocationSnapshot> nearest(DispatchPickup pickup,int radius,List<UUID> evaluated) {
        if(!settings.radiiMeters().contains(radius) || evaluated.size()>60) throw new IllegalArgumentException("Invalid geographic bounds");
        if(geography.zonesEnabled() && pickup.placesPoint()) return List.of();
        double lat=pickup.latitude().doubleValue(),lng=pickup.longitude().doubleValue();
        if(!Double.isFinite(lat) || Math.abs(lat)>90 || !Double.isFinite(lng) || Math.abs(lng)>180) throw new IllegalArgumentException("Invalid pickup");
        var now=clock.instant();var cutoff=Timestamp.from(now.minus(locations.freshness()));
        var arguments=new ArrayList<Object>(List.of(lng,lat,cutoff,cutoff,Timestamp.from(now),
                Timestamp.from(now.plus(locations.futureSkew())),locations.maxAccuracyMeters(),
                radius+locations.maxAccuracyMeters()));
        if(settings.gpsFreshnessReserveEnabled()) {
            var minimum=Timestamp.from(settings.minimumGpsExpiry(now.plus(DispatchPolicy.AUTOMATIC_RESPONSE_WINDOW)).minus(locations.freshness()));
            arguments.add(minimum);arguments.add(minimum);
        }
        arguments.add(pickup.vehicleCategory());arguments.add(pickup.bookingId());
        arguments.addAll(evaluated);arguments.add(radius);arguments.add(settings.candidates());
        String query=DispatchDiscoveryRepository.geographicSql(evaluated.size(),geography.zonesEnabled(),settings.gpsFreshnessReserveEnabled());
        var rows=jdbc.query(connection->{var statement=connection.prepareStatement(query);statement.setQueryTimeout((int)Math.max(1,(settings.roundDeadline().toMillis()+999)/1000));
            for(int i=0;i<arguments.size();i++) {
                Object value=arguments.get(i);
                statement.setObject(i+1,value);
            }
            return statement;},
            (rs,row)->new LocationSnapshot(rs.getObject("driver_id",UUID.class),rs.getObject("vehicle_id",UUID.class),rs.getObject("assignment_id",UUID.class),
                rs.getDouble("latitude"),rs.getDouble("longitude"),rs.getDouble("accuracy_meters"),rs.getTimestamp("observed_at").toInstant(),
                rs.getTimestamp("received_at").toInstant(),locations.expiresAt(rs.getTimestamp("observed_at").toInstant(),rs.getTimestamp("received_at").toInstant())));
        var returned=clock.instant();
        return rows.stream().filter(c->returned.isBefore(c.expiresAt()) && !c.receivedAt().isAfter(returned)
                && !c.observedAt().isAfter(returned.plus(locations.futureSkew()))
                && settings.gpsCoversOffer(c.expiresAt(),returned.plus(DispatchPolicy.AUTOMATIC_RESPONSE_WINDOW))).toList();
    }
    public boolean zonesAllow(UUID driver,double latitude,double longitude,boolean placesPoint) {
        return !geography.zonesEnabled() || !placesPoint && repository.zonesAllow(driver,latitude,longitude);
    }
}
