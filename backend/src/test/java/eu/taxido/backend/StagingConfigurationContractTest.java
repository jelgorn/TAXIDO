package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.AutomaticOrchestrationSettings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

/** Proves canonical env names against the real Spring binder; no Spring app or network. */
class StagingConfigurationContractTest {
    private StandardEnvironment environment() throws Exception {
        var values = new HashMap<String,Object>();
        for (String line : Files.readAllLines(Path.of("../ops/staging/backend.env.example"))) {
            if (line.isBlank() || line.startsWith("#")) continue;
            int equals = line.indexOf('=');
            values.put(line.substring(0, equals), line.substring(equals + 1));
        }
        var env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, values));
        ConfigurationPropertySources.attach(env);
        return env;
    }

    @Test void canonicalEnvironmentNamesBindReviewedDispatchLimits() throws Exception {
        var env = environment();
        var binder = Binder.get(env);
        var automatic = binder.bind("taxido.dispatch.automatic", AutomaticDispatchSettings.class).get();
        var worker = binder.bind("taxido.dispatch.automatic", AutomaticOrchestrationSettings.class).get();
        assertThat(automatic.enabled()).isFalse();
        assertThat(automatic.apiKey()).isEmpty();
        assertThat(automatic.candidates()).isEqualTo(5);
        assertThat(automatic.retries()).isZero();
        assertThat(worker.workerEnabled()).isFalse();
        assertThat(worker.maxBookingAttempts()).isEqualTo(12);
        assertThat(worker.maxBookingsPerBatch()).isEqualTo(1);
        assertThat(worker.responseWindow()).isEqualTo(java.time.Duration.ofSeconds(15));
    }

    @Test void valuePlaceholdersUseTheActualSpringEnvironmentNames() throws Exception {
        var env = environment();
        assertThat(env.resolveRequiredPlaceholders("${taxido.dispatch.automatic.worker-enabled:false}")).isEqualTo("false");
    }
}
