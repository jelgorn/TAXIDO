package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Private files carry generated fixture configuration, never command-line secrets. */
final class Md01Peer implements AutoCloseable {
    final Path config,ready,log;
    final Process process;
    Md01Peer(FullRideTestEnvironment env,boolean crash) throws Exception {
        String suffix=UUID.randomUUID().toString();config=Path.of("target/md01-peer-"+suffix+".json");ready=Path.of("target/md01-peer-"+suffix+".ready");log=Path.of("target/md01-peer-"+suffix+".log");
        var values=new LinkedHashMap<String,String>();
        for(String arg:env.runtimeArguments) {int split=arg.indexOf('=');values.put(arg.substring(0,split),arg.substring(split+1));}
        values.put("--taxido.dispatch.automatic.worker-enabled","false");values.put("--md01.crash-after-accept",Boolean.toString(crash));
        Files.writeString(config,env.mapper.writeValueAsString(values.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).toArray(String[]::new)));
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Djava.security.manager=allow","-Xmx384m","-cp",System.getProperty("java.class.path"),Md01PeerProcess.class.getName(),config.toString(),ready.toString());
        String unixSocketTemp=System.getProperty("jdk.net.unixdomain.tmpdir");
        if(unixSocketTemp!=null)builder.command().add(1,"-Djdk.net.unixdomain.tmpdir="+unixSocketTemp);
        builder.environment().put("TAXIDO_MD01_PEER","yes");builder.redirectErrorStream(true).redirectOutput(log.toFile());process=builder.start();
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<end && process.isAlive() && !Files.exists(ready)) Thread.sleep(40);
        if(!Files.exists(ready)) {close();throw new AssertionError("MD01 second JVM readiness failed; ignored peer log");}
    }
    tools.jackson.databind.JsonNode invoke(String operation) throws Exception {
        Path command=Path.of(ready+".command"),result=Path.of(ready+".result"),temp=Path.of(ready+".tmp");Files.deleteIfExists(result);
        Files.writeString(temp,operation);Files.move(temp,command,StandardCopyOption.ATOMIC_MOVE);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(process.isAlive() && !Files.exists(result) && System.nanoTime()<end) Thread.sleep(20);
        var mapper=new tools.jackson.databind.ObjectMapper();
        if(!process.isAlive()) return mapper.readTree("{}");
        if(!Files.exists(result)) throw new AssertionError("MD01 peer command deadline");return mapper.readTree(Files.readString(result));
    }
    public void close() throws Exception {
        if(process.isAlive()) {process.destroy();if(!process.waitFor(5,TimeUnit.SECONDS)) {process.destroyForcibly();process.waitFor(5,TimeUnit.SECONDS);}}
        Files.deleteIfExists(config);Files.deleteIfExists(ready);for(String suffix:List.of(".command",".result",".tmp",".result.tmp")) Files.deleteIfExists(Path.of(ready+suffix));
    }
}
