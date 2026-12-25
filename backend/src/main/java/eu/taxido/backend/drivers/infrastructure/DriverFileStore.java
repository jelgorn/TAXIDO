package eu.taxido.backend.drivers.infrastructure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Private files named only by server-generated UUIDs; nothing here is served by path or URL. */
@Component
public class DriverFileStore {
    private final Path directory;

    public DriverFileStore(@Value("${taxido.driver-registration.storage-dir}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    public void write(UUID id, byte[] bytes) {
        try {
            if (!Files.isDirectory(directory)) {
                Files.createDirectories(directory);
                restrict(directory, "rwx------");
            }
            var partial = directory.resolve(id + ".part");
            try {
                Files.write(partial, bytes);
                restrict(partial, "rw-------");
                Files.move(partial, directory.resolve(id.toString()), StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(partial); }
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    public Optional<byte[]> read(UUID id) {
        var file = directory.resolve(id.toString());
        if (!Files.isRegularFile(file)) return Optional.empty();
        try {
            return Optional.of(Files.readAllBytes(file));
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    public void delete(UUID id) {
        try {
            Files.deleteIfExists(directory.resolve(id.toString()));
        } catch (IOException failure) {
            // The replaced file is already unreferenced; the next cleanup of the directory can remove it.
            org.slf4j.LoggerFactory.getLogger(DriverFileStore.class).warn("A replaced driver file could not be removed");
        }
    }

    private static void restrict(Path path, String permissions) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix"))
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
    }

    private static DriverException unavailable() {
        return new DriverException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Photo storage is unavailable.");
    }
}
