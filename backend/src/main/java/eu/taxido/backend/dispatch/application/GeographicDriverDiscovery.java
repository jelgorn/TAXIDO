package eu.taxido.backend.dispatch.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.LocationSnapshot;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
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
    public GeographicDriverDiscovery(JdbcTemplate jdbc,DriverLocationPolicy locations,AutomaticDispatchSettings settings,Clock clock) {
        this.jdbc=jdbc;this.locations=locations;this.settings=settings;this.clock=clock;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<LocationSnapshot> nearest(DispatchPickup pickup,int radius,List<UUID> evaluated) {
        if(!settings.radiiMeters().contains(radius) || evaluated.size()>60) throw new IllegalArgumentException("Invalid geographic bounds");
        double lat=pickup.latitude().doubleValue(),lng=pickup.longitude().doubleValue();
        if(!Double.isFinite(lat) || Math.abs(lat)>90 || !Double.isFinite(lng) || Math.abs(lng)>180) throw new IllegalArgumentException("Invalid pickup");
        var now=clock.instant();var cutoff=Timestamp.from(now.minus(locations.freshness()));
        var arguments=new ArrayList<Object>(List.of(lat,lng,pickup.vehicleCategory(),cutoff,cutoff,Timestamp.from(now),
                Timestamp.from(now.plus(locations.futureSkew())),locations.maxAccuracyMeters(),pickup.bookingId(),
                Math.max(-90,lat-Math.toDegrees((radius+locations.maxAccuracyMeters())/6371000)),
                Math.min(90,lat+Math.toDegrees((radius+locations.maxAccuracyMeters())/6371000))));
        arguments.addAll(evaluated);arguments.add(radius);arguments.add(settings.candidates());
        String query=DispatchDiscoveryRepository.geographicSql(evaluated.size());
        var rows=jdbc.query(connection->{var statement=connection.prepareStatement(query);statement.setQueryTimeout((int)Math.max(1,(settings.roundDeadline().toMillis()+999)/1000));
            for(int i=0;i<arguments.size();i++) statement.setObject(i+1,arguments.get(i));return statement;},
            (rs,row)->new LocationSnapshot(rs.getObject("driver_id",UUID.class),rs.getObject("vehicle_id",UUID.class),rs.getObject("assignment_id",UUID.class),
                rs.getDouble("latitude"),rs.getDouble("longitude"),rs.getDouble("accuracy_meters"),rs.getTimestamp("observed_at").toInstant(),
                rs.getTimestamp("received_at").toInstant(),locations.expiresAt(rs.getTimestamp("observed_at").toInstant(),rs.getTimestamp("received_at").toInstant())));
        var returned=clock.instant();
        return rows.stream().filter(c->returned.isBefore(c.expiresAt()) && !c.receivedAt().isAfter(returned)
                && !c.observedAt().isAfter(returned.plus(locations.futureSkew()))).toList();
    }
}
