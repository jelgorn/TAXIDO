package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;

/** Disposable loopback router; existing map data is never modified or downloaded. */
final class LocalOsrmTestRouter {
    private LocalOsrmTestRouter() { }
    static GenericContainer<?> create() {
        Path data = Path.of(System.getenv("TAXIDO_WEB_SEC_OSRM_DATA"));
        if (!data.isAbsolute() || !Files.isRegularFile(data.resolve("slovakia-261113.osrm.properties")))
            throw new IllegalArgumentException("Prepared absolute OSRM dataset required");
        return new GenericContainer<>("ghcr.io/project-osrm/osrm-backend@sha256:641770fc71eb46209353a547143b13237bb63bd984cc38ddaa20f6c666bda8dd")
            .withFileSystemBind(data.toString(), "/data", BindMode.READ_ONLY).withExposedPorts(5000)
            .withCommand("osrm-routed", "--threads", "1", "--algorithm", "mld", "/data/slovakia-261113.osrm")
            .withCreateContainerCmdModifier(command -> {
                command.withUser("1000:1000");
                command.getHostConfig().withReadonlyRootfs(true).withMemory(2L * 1024 * 1024 * 1024).withNanoCPUs(1_000_000_000L)
                    .withPortBindings(new com.github.dockerjava.api.model.PortBinding(
                        com.github.dockerjava.api.model.Ports.Binding.bindIpAndPort("127.0.0.1", 0), new com.github.dockerjava.api.model.ExposedPort(5000)));
            });
    }
}
