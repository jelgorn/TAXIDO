package eu.taxido.backend;

import java.nio.file.Path;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** Production PostGIS prerequisite, provisioned by the disposable container's bootstrap owner. */
final class PostgisTestContainer extends PostgreSQLContainer {
    static final String IMAGE="postgis/postgis:17-3.6@sha256:1ac10b2551ba84ae05db8e7da477afcd0a3fede99bcb7705da2ee157390cb095";
    PostgisTestContainer() {
        super(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));
        withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/10-taxido-postgis.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/10_postgis.sh");
        withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/provision-postgis.sql").toAbsolutePath()),"/opt/taxido/provision-postgis.sql");
    }
    static void provision(PostgreSQLContainer container,String database) throws java.io.IOException,InterruptedException {
        var result=container.execInContainer("psql","-U",container.getUsername(),"-d",database,
                "-v","ON_ERROR_STOP=1","-f","/opt/taxido/provision-postgis.sql");
        if(result.getExitCode()!=0) throw new IllegalStateException("PostGIS provisioning failed for disposable upgrade database");
    }
}
