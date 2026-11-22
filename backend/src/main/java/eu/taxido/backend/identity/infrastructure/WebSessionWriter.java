package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.stereotype.Component;

@Component
public class WebSessionWriter {
    private final WebCookiePolicy cookies;
    private final Clock clock;
    private final CsrfAuthenticationStrategy csrf;
    public WebSessionWriter(WebCookiePolicy cookies, Clock clock, CookieCsrfTokenRepository repository) {
        this.cookies = cookies; this.clock = clock; this.csrf = new CsrfAuthenticationStrategy(repository);
    }
    public void write(IdentityService.LoginResult result, HttpServletRequest request, HttpServletResponse response) {
        write(result.token(), result.expiresAt(), result.refreshToken(), result.refreshExpiresAt(), request, response);
    }
    public void write(RefreshSessionService.SessionResult result, HttpServletRequest request, HttpServletResponse response) {
        write(result.token(), result.expiresAt(), result.refreshToken(), result.refreshExpiresAt(), request, response);
    }
    private void write(String access, Instant accessExpiry, String refresh, Instant refreshExpiry,
            HttpServletRequest request, HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.sessionCookie(access, remaining(accessExpiry)).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.refreshCookie(refresh, remaining(refreshExpiry)).toString());
        rotateCsrf(request, response);
    }
    public void rotateCsrf(HttpServletRequest request, HttpServletResponse response) { csrf.onAuthentication(null, request, response); }
    private Duration remaining(Instant expiry) { return Duration.ofSeconds(Math.max(0, Duration.between(clock.instant(), expiry).getSeconds())); }
}
