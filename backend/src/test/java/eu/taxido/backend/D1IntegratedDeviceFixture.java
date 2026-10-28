package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Two real clients share one disposable server. Controls coordinate/assert; never create the main booking/offer. */
final class D1IntegratedDeviceFixture extends AndroidActiveRideDeviceFixture {
    final FcmHttpStub provider;
    final String customerEmail;
    volatile boolean driverReady, completed;
    String quoteSnapshot;
    int navigationUploads;
    D1IntegratedDeviceFixture() throws Exception {this(18130,18131);}
    D1IntegratedDeviceFixture(int apiPort,int controlPort) throws Exception {this(apiPort,controlPort,new FcmHttpStub());}
    private D1IntegratedDeviceFixture(int apiPort,int controlPort,FcmHttpStub provider) throws Exception {
        super(apiPort,controlPort,"d1",D1ProviderConfiguration.class,
            "--taxido.dispatch.automatic.response-window=PT2M",
            "--taxido.notifications.push.enabled=true","--taxido.notifications.push.registration-enabled=true",
            "--taxido.notifications.push.project-id=md01-isolated","--taxido.notifications.push.poll-delay=PT0.1S",
            "--taxido.notifications.push.encryption-key="+Base64.getEncoder().encodeToString(java.security.SecureRandom.getSeed(32)),
            "--d1.provider.endpoint="+provider.endpoint());
        this.provider=provider;customerEmail="d1-customer-"+env.suffix+"@example.test";
        for(var container:List.of(env.postgres,env.mailpit)) for(int port:container.getExposedPorts())
            for(var binding:container.getContainerInfo().getNetworkSettings().getPorts().getBindings().get(new com.github.dockerjava.api.model.ExposedPort(port)))
                require(binding.getHostIp().equals("127.0.0.1"));
        if("yes".equals(System.getenv("TAXIDO_D1_TECH"))) {
            var docker=org.testcontainers.DockerClientFactory.instance().client();
            for(var container:docker.listContainersCmd().withLabelFilter(Map.of(org.testcontainers.DockerClientFactory.TESTCONTAINERS_SESSION_ID_LABEL,org.testcontainers.DockerClientFactory.SESSION_ID)).exec()) {
                var ports=docker.inspectContainerCmd(container.getId()).exec().getNetworkSettings().getPorts();
                if(ports!=null) for(var bindings:ports.getBindings().values()) if(bindings!=null)
                    for(var binding:bindings) require(binding.getHostIp().equals("127.0.0.1"));
            }
            evidence.put("allSessionContainerPortsIncludingRyukLoopback","PASS");
        }
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit WHERE source='LOCAL_BOOTSTRAP'",Integer.class)==1);
        require(!env.sql.queryForObject("SELECT rolcanlogin FROM pg_roles WHERE rolname='taxido_d1_provisioner'",Boolean.class));
        evidence.put("safeAdminBootstrapAndLoopbackPorts","PASS");
    }
    @Override Object operation(String path) throws Exception {
        if(path.startsWith("/d1/book/")) {
            require(first==null);first=current=UUID.fromString(path.substring("/d1/book/".length()));
            require(count("booking","id=? AND status='SEARCHING' AND payment_method='CASH'",first)==1);
            require(count("booking","true")==1);
            quoteSnapshot=env.sql.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q JOIN taxido.booking b ON b.quote_id=q.id WHERE b.id=?",String.class,first);
            return Map.of("adopted",true);
        }
        return switch(path) {
            case "/d1/status" -> Map.of("driverReady",driverReady,"booked",first!=null,"completed",completed);
            case "/d1/ready" -> {
                require(locationUploads.get()>0);
                require(count("mobile_device_registration","driver_id=? AND revoked_at IS NULL AND notifications_enabled",driver.id())==1);
                driverReady=true;yield Map.of("ready",true);
            }
            case "/d1/booking" -> {require(first!=null);yield Map.of("bookingId",first);}
            case "/d1/push" -> {
                UUID offer=offered(first);
                await(()->provider.requests.stream().anyMatch(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())));
                require(count("push_event","offer_id=? AND driver_id=?",offer,driver.id())==1);
                require(count("dispatch_capacity_reservation","booking_id=?",first)==0);
                var payload=provider.requests.stream().filter(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())).findFirst().orElseThrow().get("message").get("data");
                evidence.put("realSchedulerSystemOfferDurableOutboxLocalFcm","PASS");yield Map.of("payload",payload);
            }
            case "/mn01/assigned" -> {
                require(driver.client().call("GET","/drivers/me/active-booking",null,200).get("status").asString().equals("ASSIGNED"));
                require(posts.isEmpty() && offerReads.get()>0 && offerPosts.get()==1);
                require(count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",first)==1);
                navigationUploads=locationUploads.get();yield Map.of("verified",true);
            }
            case "/mn01/arrived" -> {require(posted(first,"arrive")==1);yield Map.of("verified",true);}
            case "/mn01/started" -> {
                require(posted(first,"start")==1 && posted(first,"complete")==0 && locationUploads.get()==navigationUploads);
                yield Map.of("verified",true);
            }
            case "/mn01/completed" -> {
                var owner=env.client();owner.login(customerEmail);assertCompleted(first,owner);
                require(count("booking","true")==1 && count("dispatch_offer","booking_id=?",first)==1 && count("dispatch_offer","booking_id=? AND status='ACCEPTED'",first)==1);
                require(count("dispatch_offer_audit","actor_type='ADMIN'")==0);
                require(count("dispatch_capacity_reservation","status='ACTIVE'")==0);
                require(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?) IS NULL",Boolean.class,first));
                require(posted(first,"arrive")==1 && posted(first,"start")==1 && posted(first,"complete")==1);
                require(locationUploads.get()==navigationUploads);
                require(quoteSnapshot.equals(env.sql.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q JOIN taxido.booking b ON b.quote_id=q.id WHERE b.id=?",String.class,first)));
                require(env.sql.queryForObject("SELECT count(*) FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id JOIN taxido.dispatch_offer o ON o.id=e.offer_id WHERE o.booking_id=? AND d.status='ACCEPTED'",Integer.class,first)==1);
                evidence.put("singleBookingAcceptedOfferReservationReleaseImmutableQuoteTimestampsOutbox","PASS");
                completed=true;yield Map.of("verified",true);
            }
            default -> super.operation(path);
        };
    }
    @Override public void close() {super.close();if(provider!=null) provider.close();}
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_D1_TECH"))) throw new IllegalStateException("D1-TECH explicit isolated opt-in required");
        Path ready=Path.of("../.cache/d1/device-fixture.json");
        try(var fixture=new D1IntegratedDeviceFixture()) {
            Files.createDirectories(ready.getParent());
            var manifest=new LinkedHashMap<String,Object>();
            manifest.put("email",fixture.driver.email());manifest.put("otherEmail",fixture.other.email());manifest.put("password",fixture.env.password);
            manifest.put("controlKey",fixture.controlKey);manifest.put("driverId",fixture.driver.id());manifest.put("customerEmail",fixture.customerEmail);
            manifest.put("backend",fixture.env.origin);manifest.put("mailpit","http://127.0.0.1:"+fixture.env.mailpit.getMappedPort(8025));
            Files.writeString(ready,fixture.env.mapper.writeValueAsString(manifest));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_D1_DEVICE_FIXTURE_READY");fixture.stop.await(45,TimeUnit.MINUTES);
            Files.writeString(Path.of("../.cache/d1/server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(ready);}
    }
}
