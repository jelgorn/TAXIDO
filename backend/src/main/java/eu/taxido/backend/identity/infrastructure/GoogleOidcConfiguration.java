package eu.taxido.backend.identity.infrastructure;

import java.net.URI;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;

@Configuration(proxyBeanMethods = false)
class GoogleOidcConfiguration {
    @Bean
    GoogleOidcClient googleOidcClient(@Value("${taxido.identity.google.enabled:false}") boolean enabled,
            @Value("${taxido.identity.google.client-id:}") String clientId,
            @Value("${taxido.identity.google.client-secret:}") String secret,
            @Value("${taxido.identity.google.redirect-uri:}") String redirectUri, WebCookiePolicy cookies) {
        if (!enabled || clientId.isBlank() || secret.isBlank() || redirectUri.isBlank()) return new GoogleOidcClient(null);
        URI uri = URI.create(redirectUri);
        boolean localHttp = !cookies.secure() && "http".equals(uri.getScheme())
                && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()) || "[::1]".equals(uri.getHost()));
        if ((!"https".equals(uri.getScheme()) && !localHttp) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null
                || !"/api/v1/web/auth/google/callback".equals(uri.getPath())) {
            throw new IllegalArgumentException("Google redirect URI requires the exact same-origin HTTPS callback path");
        }
        return new GoogleOidcClient(CommonOAuth2Provider.GOOGLE.getBuilder("google").clientId(clientId)
                .clientSecret(secret).redirectUri(redirectUri).scope("openid", "email").build());
    }
}
