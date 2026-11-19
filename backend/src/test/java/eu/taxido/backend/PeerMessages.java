package eu.taxido.backend;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** A visible peer marker/message must already contain its complete value. */
final class PeerMessages {
    private PeerMessages() { }
    static void publish(Path destination,String value) throws IOException {
        Path temporary=destination.resolveSibling(destination.getFileName()+".tmp");
        Files.writeString(temporary,value);
        Files.move(temporary,destination,StandardCopyOption.ATOMIC_MOVE);
    }
}
