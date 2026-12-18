package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class Ad03Peer implements AutoCloseable {
    final Path config,ready,log;final Process process;
    Ad03Peer(FullRideTestEnvironment env,String... overrides) throws Exception {
        this(env,null,overrides);
    }
    Ad03Peer(FullRideTestEnvironment env,Path pause,String... overrides) throws Exception {
        String suffix=UUID.randomUUID().toString();config=Path.of("target/ad03-peer-"+suffix+".json");ready=Path.of("target/ad03-peer-"+suffix+".ready");log=Path.of("target/ad03-peer-"+suffix+".log");
        var values=new LinkedHashMap<String,String>();
        for(String arg:env.runtimeArguments) {int split=arg.indexOf('=');values.put(arg.substring(0,split),arg.substring(split+1));}
        for(String arg:overrides) {int split=arg.indexOf('=');values.put(arg.substring(0,split),arg.substring(split+1));}
        Files.writeString(config,env.mapper.writeValueAsString(values.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).toArray(String[]::new)));
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Djava.security.manager=allow","-Xmx384m","-cp",System.getProperty("java.class.path"),Ad03PeerProcess.class.getName(),config.toString(),ready.toString());
        String unixSocketTemp=System.getProperty("jdk.net.unixdomain.tmpdir");
        if(unixSocketTemp!=null)builder.command().add(1,"-Djdk.net.unixdomain.tmpdir="+unixSocketTemp);
        builder.environment().put("TAXIDO_AD03_PEER","yes");if(pause!=null) builder.environment().put("TAXIDO_AD03_PAUSE_BEFORE_CREATE",pause.toString());
        builder.environment().put("TAXIDO_AD03_PROFILES",String.join(",",env.app.getEnvironment().getActiveProfiles()));
        builder.redirectErrorStream(true).redirectOutput(log.toFile());process=builder.start();
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<until && process.isAlive() && !Files.exists(ready)) Thread.sleep(50);
        if(!Files.exists(ready)) {close();throw new AssertionError("Isolated second JVM failed readiness; inspect ignored peer log");}
    }
    tools.jackson.databind.JsonNode invoke(Map<String,Object> command) throws Exception {
        Path input=Path.of(ready+".command"),output=Path.of(ready+".result");Files.deleteIfExists(output);
        var mapper=new tools.jackson.databind.ObjectMapper();Path temporary=Path.of(ready+".tmp");Files.writeString(temporary,mapper.writeValueAsString(command));Files.move(temporary,input,StandardCopyOption.ATOMIC_MOVE);
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
        while(process.isAlive() && !Files.exists(output) && System.nanoTime()<until) Thread.sleep(20);
        if(!process.isAlive()) return mapper.readTree("{}");
        if(!Files.exists(output)) throw new AssertionError("Isolated peer command timeout");return mapper.readTree(Files.readString(output));
    }
    eu.taxido.backend.dispatch.application.AutomaticDispatchClaim claim(UUID booking) throws Exception {
        var n=invoke(Map.of("operation","CLAIM","bookingId",booking)).get("claim");
        return n==null || n.isNull()?null:new eu.taxido.backend.dispatch.application.AutomaticDispatchClaim(UUID.fromString(n.get("bookingId").asString()),UUID.fromString(n.get("owner").asString()),n.get("generation").asLong(),java.time.Instant.parse(n.get("leaseUntil").asString()));
    }
    void crash() throws Exception {process.destroyForcibly();if(!process.waitFor(10,TimeUnit.SECONDS)) throw new AssertionError("Peer did not stop");}
    public void close() throws Exception {
        if(process.isAlive()) {process.destroy();if(!process.waitFor(10,TimeUnit.SECONDS)) crash();}
        Files.deleteIfExists(config);Files.deleteIfExists(ready);
        for(String suffix:List.of(".command",".result",".tmp",".result.tmp")) Files.deleteIfExists(Path.of(ready+suffix));
    }
}
