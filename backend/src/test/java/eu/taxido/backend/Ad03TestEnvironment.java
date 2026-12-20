package eu.taxido.backend;

import java.time.Instant;
import java.util.*;

/** Real-clock AD03 environment; all business setup uses HTTP, only first ADMIN is bootstrapped offline. */
final class Ad03TestEnvironment implements AutoCloseable {
    final MatrixHttpStub matrix=new MatrixHttpStub();
    final FullRideTestEnvironment env;
    final FullRideTestEnvironment.Client admin,customer;
    final Driver a,b;
    record Driver(FullRideTestEnvironment.Client client,UUID id,UUID vehicle,String email) { }
    Ad03TestEnvironment(boolean worker,String... overrides) throws Exception {
        this(worker,TaxidoApplication.class,overrides);
    }
    Ad03TestEnvironment(boolean worker,Class<?> configuration,String... overrides) throws Exception {
        this(worker,"ad03",configuration,overrides);
    }
    Ad03TestEnvironment(boolean worker,String stage,Class<?> configuration,String... overrides) throws Exception {
        var arguments=new ArrayList<>(List.of("--taxido.dispatch.automatic.enabled=true","--taxido.dispatch.automatic.api-key=isolated-ad03-test-no-access",
                "--taxido.dispatch.automatic.endpoint="+matrix.endpoint(),"--taxido.dispatch.automatic.isolated-test=true",
                "--taxido.dispatch.automatic.worker-enabled="+worker,"--taxido.dispatch.automatic.poll-delay=PT0.1S",
                "--taxido.dispatch.automatic.connect-timeout=PT0.1S","--taxido.dispatch.automatic.response-timeout=PT0.5S","--taxido.dispatch.automatic.round-deadline=PT1S",
                "--taxido.dispatch.automatic.lease-duration=PT3S",
                "--taxido.dispatch.automatic.retry-backoff-min=PT0.2S","--taxido.dispatch.automatic.retry-backoff-max=PT2S",
                "--taxido.bookings.search.worker-enabled=true","--taxido.bookings.search.poll-delay=PT0.1S",
                "--taxido.dispatch.offers.worker-enabled=true","--taxido.dispatch.offers.poll-delay=PT0.1S"));arguments.addAll(List.of(overrides));
        env=new FullRideTestEnvironment(stage,configuration,arguments.toArray(String[]::new));admin=env.client();admin.login(env.adminEmail);
        customer=env.client();customer.register("ad03-customer-"+env.suffix+"@example.test");
        customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","AD03","phoneNumber","+421900000001"),201);
        a=driver("A");b=driver("B");gps(a,48.13,17.13);gps(b,48.1235,17.1235);
    }
    Driver driver(String name) throws Exception {
        var client=env.client();String email="ad03-driver-"+name.toLowerCase()+"-"+env.suffix+"@example.test";UUID account=client.register(email);
        return driver(name,client,email,account);
    }
    Driver driver(String name,FullRideTestEnvironment.Client client,String email,UUID account) throws Exception {
        UUID id=UUID.fromString(admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString());
        admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
        UUID vehicle=UUID.fromString(admin.call("POST","/admin/vehicles",Map.of("registrationNumber","AD03TEST"+name,"brand","Synthetic","model","AD03","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);client.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        return new Driver(client,id,vehicle,email);
    }
    void gps(Driver d,double lat,double lng) throws Exception {d.client().call("PUT","/drivers/me/location",Map.of("latitude",lat,"longitude",lng,"accuracyMeters",10,"observedAt",Instant.now()),200);}
    UUID booking() throws Exception {
        return booking("CARD");
    }
    UUID booking(String method) throws Exception {
        var quote=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.123456,"longitude",17.123456),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201);
        String quoteId=quote.get("quoteId").asString();
        if(!method.equals("CARD"))throw new IllegalArgumentException("New fixtures must use CARD");
        return UUID.fromString(customer.cardBooking(quoteId,UUID.randomUUID().toString()).get("bookingId").asString());
    }
    int offers(UUID id) {return env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=?",Integer.class,id);}
    public void close() {env.close();matrix.close();}
}
