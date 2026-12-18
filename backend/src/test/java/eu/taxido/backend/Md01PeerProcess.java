package eu.taxido.backend;

import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.notifications.application.PushDelivery;
import eu.taxido.backend.notifications.repository.PushRepository;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Two actual Spring JVMs share PostgreSQL; no production control endpoint. */
public final class Md01PeerProcess {
    public static void main(String[] args) throws Exception {
        LoopbackTestNetwork.install();
        if(!"yes".equals(System.getenv("TAXIDO_MD01_PEER"))) throw new IllegalStateException("Explicit isolated peer opt-in required");
        var mapper=new tools.jackson.databind.ObjectMapper();String[] config=mapper.readValue(Files.readString(Path.of(args[0])),String[].class);
        try(var app=new SpringApplicationBuilder(TaxidoApplication.class,Md01ProviderConfiguration.class).profiles("local","test").run(config)) {
            var repository=app.getBean(PushRepository.class);var tx=new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
            PushRepository.Claim claim=null;PeerMessages.publish(Path.of(args[1]),"ready");
            Path command=Path.of(args[1]+".command"),result=Path.of(args[1]+".result");
            while(true) {
                if(!Files.exists(command)) {Thread.sleep(20);continue;}
                String operation=Files.readString(command);Files.delete(command);Object output;
                switch(operation) {
                    case "CLAIM" -> {claim=tx.execute(transaction->repository.claim(UUID.randomUUID(),Duration.ofSeconds(30))).orElse(null);output=java.util.Collections.singletonMap("claim",claim);}
                    case "RELEASE" -> {var current=claim;tx.executeWithoutResult(transaction->repository.finish(current,"PENDING","UNKNOWN",Duration.ZERO));output=Map.of("done",true);}
                    case "PROCESS" -> {app.getBean(PushDelivery.class).processOne();output=Map.of("done",true);}
                    default -> throw new IllegalArgumentException("Unknown MD01 peer command");
                }
                PeerMessages.publish(result,mapper.writeValueAsString(output));
            }
        }
    }
}
