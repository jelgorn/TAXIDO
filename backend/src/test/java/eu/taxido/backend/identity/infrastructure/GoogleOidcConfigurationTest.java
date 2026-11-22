package eu.taxido.backend.identity.infrastructure;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleOidcConfigurationTest {
    private final GoogleOidcConfiguration configuration = new GoogleOidcConfiguration();
    @Test void missingOrDisabledProviderNeverBreaksPasswordAuthenticationStartup() {
        assertThat(configuration.googleOidcClient(false, "", "", "", new WebCookiePolicy(true)).enabled()).isFalse();
        assertThat(configuration.googleOidcClient(true, "client", "", "", new WebCookiePolicy(true)).enabled()).isFalse();
    }
    @Test void secureRegistrationIsPinnedToGoogleAndNeedsOnlyIdentityScopes() {
        var client = configuration.googleOidcClient(true, "client", "test-secret", "https://localhost:5173/api/v1/web/auth/google/callback", new WebCookiePolicy(true));
        assertThat(client.enabled()).isTrue();
        assertThat(client.registration().getScopes()).containsExactlyInAnyOrder("openid", "email");
        assertThat(client.registration().getProviderDetails().getIssuerUri()).isEqualTo("https://accounts.google.com");
        assertThat(client.toString()).doesNotContain("test-secret");
    }
    @Test void redirectCannotUseInsecureProductionForeignPathOrUserInfo() {
        for (String uri : new String[]{"http://example.test/api/v1/web/auth/google/callback", "https://example.test/wrong", "https://user@example.test/api/v1/web/auth/google/callback", "https://example.test/api/v1/web/auth/google/callback?next=//foreign"}) {
            assertThatThrownBy(() -> configuration.googleOidcClient(true, "client", "test-secret", uri, new WebCookiePolicy(true))).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
