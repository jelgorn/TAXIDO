package eu.taxido.backend;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.Filter;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

/** Disposable real HTTP auth fixture. No production policy changes or pre-issued sessions. */
public final class NextAuthBrowserFixture {
    static boolean httpsGate;
    static boolean publicRides;
    static final AtomicBoolean delayMe=new AtomicBoolean(), loseLogout=new AtomicBoolean();
    static final AtomicInteger delayed=new AtomicInteger(), loginPosts=new AtomicInteger(), refreshPosts=new AtomicInteger(), logoutPosts=new AtomicInteger();
    static final java.util.concurrent.atomic.AtomicReference<eu.taxido.backend.payments.application.DemoPaymentAdapter.Outcome> paymentOutcome=new java.util.concurrent.atomic.AtomicReference<>(eu.taxido.backend.payments.application.DemoPaymentAdapter.Outcome.SUCCESS);
    static final AtomicInteger authorizations=new AtomicInteger(),reconciliations=new AtomicInteger();
    @TestConfiguration(proxyBeanMethods=false)
    static class Faults {
        @Bean @org.springframework.context.annotation.Primary
        eu.taxido.backend.payments.application.DemoPaymentAdapter fixturePaymentAdapter(eu.taxido.backend.payments.application.ServerDemoPaymentAdapter delegate) {
            return new eu.taxido.backend.payments.application.DemoPaymentAdapter() {
                public Outcome execute(UUID reference,String operation) {
                    var result=delegate.execute(reference,operation);
                    if(!"yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS")))return result;
                    if(operation.equals("AUTHORIZE")) {authorizations.incrementAndGet();return paymentOutcome.get();}
                    if(operation.equals("SETTLE") && Demo01Fixture.unknownSettlement.compareAndSet(true,false)) return Outcome.UNKNOWN;
                    return result;
                }
                public Outcome reconcile(UUID reference) {reconciliations.incrementAndGet();return delegate.reconcile(reference);}
            };
        }
        @Bean static AssignmentSqlCounter assignmentSqlCounter() {return new AssignmentSqlCounter();}
        @Bean FilterRegistrationBean<Filter> authReliabilityFilter() {
            Filter filter=(request,response,chain)-> {
                var http=(jakarta.servlet.http.HttpServletRequest)request;
                String path=http.getRequestURI();
                String unavailable=Demo01Fixture.unavailableComplete.get();
                if(http.getMethod().equals("POST") && path.equals(unavailable)
                        && Demo01Fixture.unavailableComplete.compareAndSet(unavailable,null)) {
                    ((jakarta.servlet.http.HttpServletResponse)response).setStatus(503);
                    return;
                }
                AssignmentSqlCounter.http.incrementAndGet();
                boolean bookingCreate=publicRides && (path.equals("/api/v1/bookings") || path.equals("/api/v1/payment-intents")) && http.getMethod().equals("POST");
                boolean bookingRead=publicRides && (path.startsWith("/api/v1/bookings") || path.startsWith("/api/v1/payment-intents/")) && http.getMethod().equals("GET");
                if(bookingCreate) BookingBrowserFixture.posts.incrementAndGet();
                if(bookingRead) {
                    if(path.equals("/api/v1/bookings")) BookingBrowserFixture.lists.incrementAndGet();else BookingBrowserFixture.details.incrementAndGet();
                    if(BookingBrowserFixture.hideReads.get()) {((jakarta.servlet.http.HttpServletResponse)response).setStatus(503);return;}
                }
                boolean loseBooking=bookingCreate && BookingBrowserFixture.loseAcknowledgement.compareAndSet(true,false);
                boolean pricing=publicRides && path.equals("/api/v1/public/ride-options");
                if(pricing) {
                    PublicRideOptionsBrowserFixture.requests.incrementAndGet();
                    if(http.getHeader("Cookie")!=null || http.getHeader("Authorization")!=null || http.getHeader("X-XSRF-TOKEN")!=null)
                        PublicRideOptionsBrowserFixture.credentials.incrementAndGet();
                }
                boolean holdPrice=publicRides && (pricing || path.equals("/api/v1/quotes")) && PublicRideOptionsBrowserFixture.delay.compareAndSet(true,false);
                if(httpsGate && path.endsWith("/csrf")) {
                    var observed=(jakarta.servlet.http.HttpServletResponse)response;
                    observed.setHeader("X-Fixture-Scheme",http.getScheme());
                    observed.setHeader("X-Fixture-Host",http.getServerName());
                    observed.setHeader("X-Fixture-Port",Integer.toString(http.getServerPort()));
                    observed.setHeader("X-Fixture-Remote",http.getRemoteAddr());
                }
                if(http.getMethod().equals("POST")) {
                    if(path.endsWith("/login")) loginPosts.incrementAndGet();
                    if(path.endsWith("/refresh")) refreshPosts.incrementAndGet();
                    if(path.endsWith("/logout")) logoutPosts.incrementAndGet();
                }
                boolean hold=path.endsWith("/me") && delayMe.compareAndSet(true,false);
                boolean lose=path.endsWith("/logout") && loseLogout.compareAndSet(true,false);
                if(!hold && !lose && !holdPrice && !loseBooking) {chain.doFilter(request,response);return;}
                var buffered=new ContentCachingResponseWrapper((jakarta.servlet.http.HttpServletResponse)response);
                chain.doFilter(request,buffered);
                if(loseBooking) {
                    if(buffered.getStatus()!=(path.equals("/api/v1/payment-intents")?200:201)) throw new IllegalStateException("Lost acknowledgement requires a committed creation receipt");
                    BookingBrowserFixture.lost.incrementAndGet();
                    var original=(jakarta.servlet.http.HttpServletResponse)response;original.reset();original.setStatus(503);return;
                }
                if(holdPrice) PublicRideOptionsBrowserFixture.hold();
                if(hold) {
                    delayed.incrementAndGet();
                    try {Thread.sleep(2000);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
                }
                if(lose) {
                    // The real logout has committed; its successful acknowledgement is lost.
                    // Return an injected transport failure without replaying or changing business security.
                    var original=(jakarta.servlet.http.HttpServletResponse)response;
                    original.reset();original.setStatus(503);return;
                }
                buffered.copyBodyToResponse();
            };
            var bean=new FilterRegistrationBean<>(filter);bean.setOrder(Integer.MIN_VALUE+10);return bean;
        }
    }
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_NEXT_AUTH_FIXTURE"))) throw new IllegalStateException("Explicit fixture mode required");
        httpsGate="yes".equals(System.getenv("TAXIDO_NEXT_AUTH_HTTPS"));
        publicRides="yes".equals(System.getenv("TAXIDO_NEXT_PUBLIC_RIDES"));
        boolean automaticRide="yes".equals(System.getenv("TAXIDO_NEXT_AUTOMATIC_RIDE"));
        boolean demo01="yes".equals(System.getenv("TAXIDO_NEXT_FULL_DEMO")) || "interactive".equals(System.getenv("TAXIDO_NEXT_FULL_DEMO"));
        if(demo01 && !automaticRide) throw new IllegalStateException("DEMO-01 requires isolated automatic ride fixture");
        if(automaticRide && (!httpsGate || !publicRides || !"yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS")))) throw new IllegalStateException("Automatic ride requires isolated HTTPS demo gate");
        Path ready=Path.of(System.getenv("TAXIDO_NEXT_AUTH_READY"));
        if(!ready.isAbsolute() || Files.exists(ready)) throw new IllegalArgumentException("Fresh protected absolute ready path required");
        String appPassword=UUID.randomUUID().toString(), migrationPassword=UUID.randomUUID().toString();
        String password=UUID.randomUUID()+"-Auth1!", controlKey=UUID.randomUUID().toString();
        var postgres=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_next_auth_"+UUID.randomUUID().toString().substring(0,8))
            .withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",appPassword).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",migrationPassword)
            .withCreateContainerCmdModifier(command->command.getHostConfig().withPortBindings(
                new com.github.dockerjava.api.model.PortBinding(com.github.dockerjava.api.model.Ports.Binding.bindIpAndPort("127.0.0.1",0),new com.github.dockerjava.api.model.ExposedPort(5432))))
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
        ConfigurableApplicationContext[] app={null};
        HttpServer control=HttpServer.create(new InetSocketAddress("127.0.0.1",18161),0);
        var workers=Executors.newVirtualThreadPerTaskExecutor();control.setExecutor(workers);
        var stop=new CountDownLatch(1);Runtime.getRuntime().addShutdownHook(new Thread(()-> {stop.countDown();try {Thread.sleep(1500);} catch(InterruptedException ignored) {Thread.currentThread().interrupt();}}));
        try(postgres;var matrix=automaticRide?new MatrixHttpStub():null) {
            postgres.start();
            var flyway=Flyway.configure().dataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword).defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load();
            flyway.migrate();
            if(!flyway.info().current().getVersion().getVersion().equals("31")) throw new IllegalStateException("Expected V31");
            var sql=new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(),"taxido_migration",migrationPassword));
            String[] runtime={"--spring.datasource.url="+postgres.getJdbcUrl(),"--spring.datasource.password="+appPassword,
                "--server.address=127.0.0.1","--server.port=18160","--taxido.identity.web.development-http="+!httpsGate,
                "--server.forward-headers-strategy="+(httpsGate && !publicRides?"framework":"none"),
                "--taxido.pricing.public.enabled="+publicRides,"--taxido.pricing.public.verified-instance-count="+(publicRides?1:0),
                "--taxido.pricing.public.client-requests-per-minute="+(publicRides?10:3),
                "--taxido.dispatch.offers.enabled="+"yes".equals(System.getenv("TAXIDO_NEXT_BOOKING_LIFECYCLE")),"--taxido.dispatch.offers.ttl=PT2M",
                "--taxido.identity.delivery-enabled=false","--taxido.identity.google.enabled=false",
                "--taxido.payments.demo.enabled="+"yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS"))};
            Runnable start=()-> {
                var builder=new SpringApplicationBuilder(TaxidoApplication.class).sources(Faults.class);
                if(publicRides) builder.sources(PublicRideOptionsBrowserFixture.Configuration.class);
                if("yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS")) && !httpsGate) throw new IllegalStateException("Demo payment fixture requires HTTPS");
                var options=new java.util.ArrayList<>(java.util.List.of(runtime));
                if(automaticRide) options.addAll(java.util.List.of(
                    "--taxido.dispatch.automatic.enabled=true","--taxido.dispatch.automatic.worker-enabled=true",
                    "--taxido.dispatch.automatic.api-key=isolated-no-google-access","--taxido.dispatch.automatic.isolated-test=true",
                    "--taxido.dispatch.automatic.endpoint="+matrix.endpoint(),"--taxido.dispatch.automatic.poll-delay=PT0.2S",
                    "--taxido.dispatch.automatic.retry-backoff-min=PT0.2S","--taxido.dispatch.automatic.retry-backoff-max=PT2S",
                    "--taxido.bookings.search.enabled=true","--taxido.bookings.search.timeout=PT5M",
                    "--taxido.bookings.search.worker-enabled=true","--taxido.bookings.search.poll-delay=PT0.2S",
                    "--taxido.dispatch.offers.worker-enabled=true","--taxido.dispatch.offers.poll-delay=PT0.2S"));
                if(demo01) options.addAll(java.util.List.of("--taxido.earnings.demo.enabled=true",
                    "--taxido.earnings.demo.policy-version=DEMO01_SYNTHETIC",
                    "--taxido.earnings.demo.commission-rate="+System.getenv("TAXIDO_NEXT_DEMO_RATE")));
                app[0]=builder.profiles("yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS"))?new String[]{"demo","test"}:new String[]{"local","test"}).run(options.toArray(String[]::new));
            };
            start.run();
            if(app[0].getBean(eu.taxido.backend.identity.infrastructure.WebCookiePolicy.class).secure()!=httpsGate) throw new IllegalStateException("Cookie policy mismatch");
            var encoder=app[0].getBean(PasswordEncoder.class);
            var accounts=new java.util.LinkedHashMap<String,UUID>();
            var names=new java.util.ArrayList<>(java.util.List.of("one","two","driver","outage","uncertain","profile-one","profile-two"));
            if(demo01) names.add("driver-two");
            for(String name:names) {
                UUID id=UUID.randomUUID();accounts.put(name,id);
                sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,name+"@next-auth.example.test");
                sql.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,encoder.encode(password));
                sql.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,name.startsWith("driver")?"DRIVER":"CUSTOMER");
            }
            var mapper=new ObjectMapper();
            if(publicRides) PublicRideOptionsBrowserFixture.seed(app[0],sql);
            if(automaticRide) CustomerFullRideBrowserFixture.seed(app[0],sql,accounts,password);
            var demo=demo01?new Demo01Fixture(sql,postgres.getContainerId()):null;
            control.createContext("/",exchange-> {
                if(!controlKey.equals(exchange.getRequestHeaders().getFirst("X-Fixture-Key")) || !exchange.getRequestMethod().equals("POST")) {exchange.sendResponseHeaders(403,-1);exchange.close();return;}
                try {
                    String action=exchange.getRequestURI().getPath();
                    if(demo!=null && action.startsWith("/demo01/") &&
                            ("yes".equals(System.getenv("TAXIDO_NEXT_FULL_DEMO")) || action.equals("/demo01/identity"))) {
                        byte[] body=mapper.writeValueAsBytes(demo.control(action));
                        exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);return;
                    }
                    if(automaticRide && action.equals("/booking-auto-state")) {
                        byte[] body=mapper.writeValueAsBytes(CustomerFullRideBrowserFixture.evidence(sql,matrix.calls.get()));
                        exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);return;
                    }
                    if(publicRides && action.startsWith("/booking-")) {
                        BookingBrowserFixture.control(action,app[0],sql,accounts);
                        byte[] body=mapper.writeValueAsBytes(BookingBrowserFixture.state(sql));exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);return;
                    }
                    if(publicRides && action.startsWith("/pricing-")) {
                        if(action.equals("/pricing-reset-time")) sql.execute("TRUNCATE taxido.identity_rate_limit");
                        PublicRideOptionsBrowserFixture.control(action,app[0]);
                        byte[] body=mapper.writeValueAsBytes(PublicRideOptionsBrowserFixture.state(app[0],sql));
                        exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);return;
                    }
                    switch(action) {
                        case "/expire" -> sql.update("UPDATE taxido.identity_session SET created_at=now()-interval '2 hours', expires_at=now()-interval '1 hour' WHERE account_id IN (?,?,?) AND revoked_at IS NULL",accounts.get("one"),accounts.get("two"),accounts.get("driver"));
                        case "/revoke" -> {sql.update("UPDATE taxido.identity_refresh_family SET revoked_at=now() WHERE account_id IN (?,?,?)",accounts.get("one"),accounts.get("two"),accounts.get("driver"));sql.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id IN (?,?,?)",accounts.get("one"),accounts.get("two"),accounts.get("driver"));}
                        case "/delay-me" -> delayMe.set(true);
                        case "/lose-logout" -> loseLogout.set(true);
                        case "/offline" -> {app[0].close();app[0]=null;}
                        case "/online" -> {if(app[0]==null) start.run();}
                        case "/stop" -> stop.countDown();
                        case "/state" -> {}
                        default -> throw new IllegalArgumentException("Unknown fixture action");
                    }
                    byte[] body=mapper.writeValueAsBytes(Map.of("delayed",delayed.get(),"loginPosts",loginPosts.get(),"refreshPosts",refreshPosts.get(),"logoutPosts",logoutPosts.get()));
                    exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
                } catch(Exception failure) {exchange.sendResponseHeaders(500,-1);} finally {exchange.close();}
            });control.start();
            var manifest=new java.util.LinkedHashMap<String,Object>(Map.of("password",password,"controlKey",controlKey,"accounts",accounts,
                "backend","http://127.0.0.1:18160","control","http://127.0.0.1:18161","migration",31,"publicRides",publicRides));
            if(demo01) {
                manifest.put("email","driver@next-auth.example.test");manifest.put("otherEmail","driver-two@next-auth.example.test");
                manifest.put("driverId",sql.queryForObject("SELECT id FROM taxido.driver_profile WHERE account_id=?",UUID.class,accounts.get("driver")));
            }
            Files.writeString(ready,mapper.writeValueAsString(manifest));
            System.out.println("NEXT_AUTH_REAL_SPRING_READY");
            stop.await(Duration.ofMinutes(demo01?120:30).toMillis(),java.util.concurrent.TimeUnit.MILLISECONDS);
            control.stop(1);
            if(app[0]!=null) {app[0].close();app[0]=null;}
        } finally {
            control.stop(0);workers.close();if(app[0]!=null) app[0].close();Files.deleteIfExists(ready);
        }
    }
}
