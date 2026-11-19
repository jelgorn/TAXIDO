package eu.taxido.backend;

import java.util.Map;
import eu.taxido.backend.dispatch.application.GeographicDiscoverySettings;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GeographicDiscoveryConfigurationTest {
    @Test void zonesRequireExplicitOptInAndThereIsNoStrategyProperty() {
        var settings=new Binder(new MapConfigurationPropertySource(Map.of("taxido.dispatch.geography.zones-enabled","false")))
                .bind("taxido.dispatch.geography",Bindable.of(GeographicDiscoverySettings.class)).get();
        assertThat(settings.zonesEnabled()).isFalse();
        assertThat(GeographicDiscoverySettings.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName).containsExactly("zonesEnabled");
    }
    @Test void missingPostgisFailsClearlyWithoutFallbackEvenWithZonesOff() {
        var jdbc=mock(JdbcTemplate.class);
        assertThatThrownBy(()->new DispatchDiscoveryRepository(jdbc).requireGeography())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PostGIS prerequisite missing").hasMessageContaining("no geographic fallback");
    }
}
