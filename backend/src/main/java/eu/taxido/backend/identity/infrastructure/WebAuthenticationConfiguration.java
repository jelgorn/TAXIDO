package eu.taxido.backend.identity.infrastructure;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

@Configuration(proxyBeanMethods = false)
class WebAuthenticationConfiguration {

    @Bean
    WebCookiePolicy webCookiePolicy(Environment environment) {
        return WebCookiePolicy.from(environment);
    }

    @Bean
    CookieCsrfTokenRepository webCsrfTokens(WebCookiePolicy policy) {
        var repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName(policy.csrfCookieName());
        repository.setCookiePath("/");
        repository.setCookieCustomizer(cookie -> cookie.secure(policy.secure()).httpOnly(false)
                .path("/").sameSite("Lax"));
        return repository;
    }
}
