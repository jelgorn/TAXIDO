package eu.taxido.backend.identity.infrastructure;

import java.net.URI;
import eu.taxido.backend.identity.application.IdentityException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class PasswordResetLinks {
    private final String origin;

    public PasswordResetLinks(@Value("${taxido.identity.password-reset.public-origin:}") String origin) {
        if (!origin.isEmpty()) {
            URI uri = URI.create(origin);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !uri.getRawPath().isEmpty() || uri.getPort() != -1)
                throw new IllegalArgumentException("Password reset origin must be a bare HTTPS origin");
        }
        this.origin = origin;
    }

    public void requireAvailable() {
        if (origin.isEmpty()) throw new IdentityException(HttpStatus.SERVICE_UNAVAILABLE, "RECOVERY_UNAVAILABLE", "Account recovery is not configured.");
    }

    public boolean available() { return !origin.isEmpty(); }

    public String link(String token) {
        requireAvailable();
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException("Invalid reset credential");
        // Fragment stays out of HTTP access logs and referrers. GET never consumes the credential.
        return origin + "/nove-heslo#token=" + token;
    }
}
