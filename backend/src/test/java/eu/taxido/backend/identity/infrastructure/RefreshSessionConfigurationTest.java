package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;

import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.RefreshSessionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RefreshSessionConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(RefreshSessionRepository.class, () -> mock(RefreshSessionRepository.class))
            .withBean(IdentityRepository.class, () -> mock(IdentityRepository.class))
            .withBean(TokenSecrets.class, TokenSecrets::new)
            .withBean(TransactionTemplate.class, () -> mock(TransactionTemplate.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(RefreshSessionService.class);

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1S", "P31D"})
    void invalidTokenLifetimesFailStartup(String ttl) {
        runner.withPropertyValues("taxido.identity.refresh.token-ttl=" + ttl,
                        "taxido.identity.refresh.absolute-ttl=P30D")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseMessage(
                            "Refresh TTL must be positive and no greater than the absolute TTL");
                });
    }

    @Test
    void configurablePositiveLifetimesStart() {
        runner.withPropertyValues("taxido.identity.refresh.token-ttl=PT6H", "taxido.identity.refresh.absolute-ttl=P2D")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
