package eu.taxido.backend.identity.infrastructure;

import org.springframework.security.oauth2.client.registration.ClientRegistration;

/** Nullable registration means the optional provider is unavailable, without breaking password login. */
public record GoogleOidcClient(ClientRegistration registration) {
    public boolean enabled() { return registration != null; }
    @Override public String toString() { return "GoogleOidcClient[enabled=" + enabled() + "]"; }
}
