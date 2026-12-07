package eu.taxido.backend;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.sun.net.httpserver.HttpServer;

/** Opt-in, disposable real Spring/PostgreSQL/SMTP fixture. Control credentials stay outside Git. */
public final class AuthUxDeviceFixture {
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_AUTH_UX_FIXTURE"))) throw new IllegalStateException("Explicit auth fixture mode required");
        Path ready = Path.of(System.getenv("TAXIDO_AUTH_UX_READY"));
        if (!ready.isAbsolute() || Files.exists(ready)) throw new IllegalArgumentException("Fresh private ready path required");
        String key = UUID.randomUUID().toString();
        var stop = new CountDownLatch(1);
        try (var env = new FullRideTestEnvironment("i19", "--taxido.identity.password-reset.public-origin=https://sandbox.taxido.eu");
             var hop = new FullRideTestEnvironment.Hop(18140,"127.0.0.1",URI.create(env.origin).getPort())) {
            var control = HttpServer.create(new InetSocketAddress("127.0.0.1",18174),0);
            control.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
            control.createContext("/", exchange -> {
                try {
                    if (!"POST".equals(exchange.getRequestMethod()) || !key.equals(exchange.getRequestHeaders().getFirst("X-Fixture-Key"))) {
                        exchange.sendResponseHeaders(403,-1); return;
                    }
                    String action = exchange.getRequestURI().getPath();
                    Object result;
                    if (action.equals("/stop")) { stop.countDown(); result=Map.of("stopping",true); }
                    else if (action.equals("/mail")) {
                        var request=env.mapper.readTree(exchange.getRequestBody());
                        String email=request.get("email").asString(), purpose=request.get("purpose").asString();
                        if (!email.endsWith("@example.test")) throw new IllegalArgumentException("Synthetic recipients only");
                        String proof=null;
                        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
                        while(proof==null && System.nanoTime()<deadline) {
                            var messages=mail(env,"/api/v1/messages").get("messages");
                            for(var item:messages) for(var recipient:item.get("To")) if(email.equals(recipient.get("Address").asString())) {
                                String body=mail(env,"/api/v1/message/"+item.get("ID").asString()).get("Text").asString();
                                var pattern=java.util.regex.Pattern.compile(purpose.equals("verification")?"(?m)^([0-9]{6})\\r?$":"(https://sandbox\\.taxido\\.eu/nove-heslo#token=[A-Za-z0-9_-]{43})");
                                var match=pattern.matcher(body);
                                if(match.find()) { proof=match.group(1); break; }
                            }
                            if(proof==null) Thread.sleep(100);
                        }
                        if(proof==null) throw new IllegalStateException("SMTP delivery deadline exceeded");
                        result=Map.of("proof",proof);
                    } else if (action.equals("/evidence")) {
                        var messages=mail(env,"/api/v1/messages").get("messages");
                        var subjects=new java.util.ArrayList<String>();
                        for(var item:messages) subjects.add(item.get("Subject").asString());
                        result=Map.of("mailpitMessages",subjects.size(),"subjects",subjects,
                                "activeSessions",env.sql.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NULL",Integer.class),
                                "schemaVersion",env.sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success",Integer.class));
                    } else { exchange.sendResponseHeaders(404,-1);return; }
                    byte[] bytes=env.mapper.writeValueAsBytes(result);
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
                } catch(Exception failure) { exchange.sendResponseHeaders(500,-1); }
                finally { exchange.close(); }
            });
            control.start();
            Files.writeString(ready,env.mapper.writeValueAsString(Map.of("apiOrigin","http://127.0.0.1:18140","controlOrigin","http://127.0.0.1:18174",
                    "controlKey",key,"email","auth-ux-"+env.suffix+"@example.test","password",env.password)));
            System.out.println("AUTH_UX_ISOLATED_FIXTURE_READY");
            try { stop.await(40,TimeUnit.MINUTES); } finally { control.stop(0); }
        } finally { Files.deleteIfExists(ready); }
    }

    private static tools.jackson.databind.JsonNode mail(FullRideTestEnvironment env,String path) throws Exception {
        var response=env.http.send(HttpRequest.newBuilder(URI.create("http://"+env.mailpit.getHost()+":"+env.mailpit.getMappedPort(8025)+path)).GET().build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200) throw new IllegalStateException("Mailpit unavailable");
        return env.mapper.readTree(response.body());
    }
}
