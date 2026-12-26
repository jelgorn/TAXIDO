package eu.taxido.backend.drivers.infrastructure;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Private files named only by server-generated UUIDs; nothing here is served by path or URL. */
@Component
public class DriverFileStore {
    private static final Logger log = LoggerFactory.getLogger(DriverFileStore.class);
    /** Suffix of a file that is still being written, or whose writing was interrupted. */
    private static final String PARTIAL = ".part";
    private final Path directory;
    private final boolean posix;

    public DriverFileStore(@Value("${taxido.driver-registration.storage-dir}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.posix = this.directory.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    /** Returns only after the whole file is on disk, so a committed reference survives a power loss. */
    public void write(UUID id, byte[] bytes) {
        try {
            if (!Files.isDirectory(directory)) {
                Files.createDirectories(directory);
                restrict(directory, "rwx------");
            }
            var partial = partial(id);
            try {
                try (var channel = FileChannel.open(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    restrict(partial, "rw-------");
                    var content = ByteBuffer.wrap(bytes);
                    while (content.hasRemaining()) channel.write(content);
                    channel.force(true);
                }
                Files.move(partial, file(id), StandardCopyOption.ATOMIC_MOVE);
                // Windows cannot open a directory; staging and production run on Linux.
                if (posix) try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
            } finally { Files.deleteIfExists(partial); }
        } catch (IOException failure) {
            throw unavailable("write", failure);
        }
    }

    public boolean exists(UUID id) { return Files.isRegularFile(file(id)); }

    public Optional<byte[]> read(UUID id) {
        if (!exists(id)) return Optional.empty();
        try {
            return Optional.of(Files.readAllBytes(file(id)));
        } catch (IOException failure) {
            throw unavailable("read", failure);
        }
    }

    public void delete(UUID id) {
        try {
            Files.deleteIfExists(file(id));
            Files.deleteIfExists(partial(id));
        } catch (IOException failure) {
            // Nothing refers to the file any more; the orphan cleanup tries again.
            log.warn("A driver file could not be removed: {}", failure.getClass().getSimpleName());
        }
    }

    /** Files last written before [limit], including interrupted writes. Anything not named by this store is ignored. */
    public Set<UUID> writtenBefore(Instant limit) {
        var ids = new HashSet<UUID>();
        if (!Files.isDirectory(directory)) return ids;
        try (var files = Files.newDirectoryStream(directory)) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (name.endsWith(PARTIAL)) name = name.substring(0, name.length() - PARTIAL.length());
                if (name.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                        && Files.getLastModifiedTime(path).toInstant().isBefore(limit)) ids.add(UUID.fromString(name));
            }
            return ids;
        } catch (IOException | java.nio.file.DirectoryIteratorException failure) {
            throw unavailable("list", failure);
        }
    }

    private Path file(UUID id) { return directory.resolve(id.toString()); }
    private Path partial(UUID id) { return directory.resolve(id + PARTIAL); }

    private void restrict(Path path, String permissions) throws IOException {
        if (posix) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
    }

    /** The operator needs the kind of failure; the path and the file name stay out of the log. */
    private static DriverException unavailable(String operation, Exception failure) {
        log.error("Driver file storage failed to {}: {}", operation, failure.getClass().getSimpleName());
        return new DriverException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Photo storage is unavailable.");
    }
}
