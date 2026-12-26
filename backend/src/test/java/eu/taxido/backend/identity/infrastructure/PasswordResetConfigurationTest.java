package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;

import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.application.PasswordAttempts;
import eu.taxido.backend.identity.application.PasswordResetService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class PasswordResetConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(PasswordResetRepository.class, () -> mock(PasswordResetRepository.class))
            .withBean(IdentityRepository.class, () -> mock(IdentityRepository.class))
            .withBean(RefreshSessionService.class, () -> mock(RefreshSessionService.class))
            .withBean(IdentityRateLimiter.class, () -> mock(IdentityRateLimiter.class))
            .withBean(PasswordAttempts.class, () -> mock(PasswordAttempts.class))
            .withBean(TokenSecrets.class, TokenSecrets::new)
            .withBean(PasswordResetLinks.class, () -> new PasswordResetLinks("https://sandbox.taxido.eu"))
            .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
            .withBean(TransactionTemplate.class, () -> mock(TransactionTemplate.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(PasswordResetService.class);

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1S"})
    void nonPositiveLifetimeFailsStartup(String ttl) {
        runner.withPropertyValues("taxido.identity.password-reset.token-ttl="+ttl).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage("Password reset TTL must be positive");
        });
    }

    @Test
    void positiveLifetimeIsConfigurable() {
        runner.withPropertyValues("taxido.identity.password-reset.token-ttl=PT10M")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
