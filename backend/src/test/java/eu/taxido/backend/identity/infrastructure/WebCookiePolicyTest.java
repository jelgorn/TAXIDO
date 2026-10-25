package eu.taxido.backend.identity.infrastructure;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

import static org.assertj.core.api.Assertions.assertThat;

class WebCookiePolicyTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(WebAuthenticationConfiguration.class);

    @Test
    void defaultConfigurationAlwaysUsesSecureHostOnlyCookies() {
        runner.run(context -> {
            var policy = context.getBean(WebCookiePolicy.class);
            assertThat(policy.secure()).isTrue();
            var cookie = policy.sessionCookie("test-value", Duration.ofMinutes(15));
            assertThat(cookie.isHttpOnly()).isTrue();
            assertThat(cookie.isSecure()).isTrue();
            assertThat(cookie.getDomain()).isNull();
            assertThat(cookie.getPath()).isEqualTo("/");
            assertThat(cookie.getName()).isEqualTo("__Host-TAXIDO_SESSION");
            assertThat(cookie.getSameSite()).isEqualTo("Lax");
            var request = new MockHttpServletRequest();
            request.setSecure(false);
            var response = new MockHttpServletResponse();
            var repository = context.getBean(CookieCsrfTokenRepository.class);
            repository.saveToken(repository.generateToken(request), request, response);
            assertThat(response.getHeader("Set-Cookie").contains("Secure")).isTrue();
            assertThat(response.getHeader("Set-Cookie").contains("HttpOnly")).isFalse();
            assertThat(response.getHeader("Set-Cookie").startsWith("__Host-XSRF-TOKEN=")).isTrue();
        });
    }

    @Test
    void httpCookiesRequireExplicitLocalProfileAndLoopback() {
        runner.withPropertyValues("taxido.identity.web.development-http=true", "server.address=127.0.0.1")
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("local"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var policy = context.getBean(WebCookiePolicy.class);
                    assertThat(policy.secure()).isFalse();
                    var cookie = policy.sessionCookie("test-value", Duration.ZERO);
                    assertThat(cookie.getName()).isEqualTo("TAXIDO_DEV_SESSION");
                    assertThat(cookie.isHttpOnly()).isTrue();
                    assertThat(cookie.getMaxAge()).isZero();
                    assertThat(cookie.getDomain()).isNull();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "production", "staging"})
    void otherProfilesCannotEnableInsecureCookiesEvenAlongsideLocal(String profile) {
        runner.withPropertyValues("taxido.identity.web.development-http=true", "server.address=127.0.0.1")
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("local", profile))
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", "::", "192.0.2.10"})
    void localHttpCookiesCannotBeEnabledOnNonLoopbackBind(String address) {
        runner.withPropertyValues("taxido.identity.web.development-http=true", "server.address=" + address)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("local"))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void environmentFlagCannotDowngradeProductionWithoutLocalProfile() {
        runner.withPropertyValues("taxido.identity.web.development-http=true", "server.address=127.0.0.1")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void refreshCookieUsesTheSameProtectedProductionAndDevelopmentPolicy() {
        for (boolean secure : new boolean[] {true, false}) {
            var policy = new WebCookiePolicy(secure);
            var cookie = policy.refreshCookie("test-value", Duration.ofDays(7));
            assertThat(cookie.isHttpOnly()).isTrue();
            assertThat(cookie.isSecure()).isEqualTo(secure);
            assertThat(cookie.getName()).isEqualTo(secure ? "__Host-TAXIDO_REFRESH" : "TAXIDO_DEV_REFRESH");
            assertThat(cookie.getPath()).isEqualTo("/");
            assertThat(cookie.getDomain()).isNull();
            assertThat(cookie.getSameSite()).isEqualTo("Lax");
            assertThat(policy.refreshCookie("", Duration.ZERO).getMaxAge()).isZero();
        }
    }
}
