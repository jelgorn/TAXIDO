package eu.taxido.backend;

import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;

/**
 * The migrations shipped in db/migration: what a fully migrated schema must contain.
 * Read from the files, never from the database under test. Use it wherever a test means "the current schema";
 * tests of one historical migration keep their explicit version.
 */
final class MigrationCatalog {
    private static final int[] VERSIONS = read();

    static int latestVersion() { return VERSIONS[VERSIONS.length - 1]; }

    static String latest() { return Integer.toString(latestVersion()); }

    static int total() { return VERSIONS.length; }

    /** All shipped versions in order. Numbers may skip: a branch can reserve one that is not merged yet. */
    static List<Integer> versions() { return Arrays.stream(VERSIONS).boxed().toList(); }

    /** How many migrations an upgrade from {@code version} must execute. */
    static int countAfter(int version) { return (int) Arrays.stream(VERSIONS).filter(v -> v > version).count(); }

    private static int[] read() {
        try {
            int[] versions = Arrays.stream(new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*__*.sql"))
                    .mapToInt(file -> Integer.parseInt(file.getFilename().substring(1, file.getFilename().indexOf("__"))))
                    .sorted().toArray();
            // A repeated number means two branches took the same version.
            if (versions.length == 0 || Arrays.stream(versions).distinct().count() != versions.length)
                throw new IllegalStateException("db/migration must hold each version exactly once: " + Arrays.toString(versions));
            return versions;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
