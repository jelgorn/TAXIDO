package eu.taxido.backend.identity.api;

import java.time.Clock;
import java.time.Duration;

import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/web/auth")
class WebIdentityController {

    private final IdentityService identity;
    private final WebCookiePolicy cookies;
    private final Clock clock;
    private final CsrfAuthenticationStrategy csrfLogin;
    private final CsrfLogoutHandler csrfLogout;
    private final RefreshSessionService refresh;
    private final IdentityRateLimiter limiter;

    WebIdentityController(IdentityService identity, WebCookiePolicy cookies, Clock clock,
                          CookieCsrfTokenRepository csrfTokens, RefreshSessionService refresh, IdentityRateLimiter limiter) {
        this.identity = identity;
        this.cookies = cookies;
        this.clock = clock;
        this.csrfLogin = new CsrfAuthenticationStrategy(csrfTokens);
        this.csrfLogout = new CsrfLogoutHandler(csrfTokens);
        this.refresh = refresh;
        this.limiter = limiter;
    }

    @GetMapping("/csrf")
    CsrfMetadata csrf() {
        // spa() loads the native token cookie; JS reads that plain value, not a masked request attribute.
        return new CsrfMetadata("X-XSRF-TOKEN", cookies.csrfCookieName());
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> login(@Valid @RequestBody IdentityController.LoginRequest request,
                               HttpServletRequest http, HttpServletResponse response) {
        var result = identity.login(request.email(), request.password(), http.getRemoteAddr(), SessionTransport.WEB);
        long seconds = Math.max(0, Duration.between(clock.instant(), result.expiresAt()).getSeconds());
        response.addHeader(HttpHeaders.SET_COOKIE,
                cookies.sessionCookie(result.token(), Duration.ofSeconds(seconds)).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.refreshCookie(result.refreshToken(),
                remaining(result.refreshExpiresAt())).toString());
        // Native strategy accepts null for custom authentication; it clears the old CSRF cookie.
        csrfLogin.onAuthentication(null, http, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/refresh")
    ResponseEntity<Void> refresh(HttpServletRequest http, HttpServletResponse response) {
        limiter.checkRefresh(http.getRemoteAddr());
        var supplied = WebCookiePolicy.refreshCookies(http);
        if (supplied.size() != 1 || !supplied.getFirst().getValue().matches("[A-Za-z0-9_-]{43}")) {
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH", "Unable to refresh this session.");
        }
        var result = refresh.rotate(supplied.getFirst().getValue(), SessionTransport.WEB);
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.sessionCookie(result.token(), remaining(result.expiresAt())).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.refreshCookie(result.refreshToken(),
                remaining(result.refreshExpiresAt())).toString());
        csrfLogin.onAuthentication(null, http, response);
        return ResponseEntity.noContent().build();
    }

    private Duration remaining(java.time.Instant expiry) {
        return Duration.ofSeconds(Math.max(0, Duration.between(clock.instant(), expiry).getSeconds()));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal AuthenticatedIdentity principal,
                                HttpServletRequest http, HttpServletResponse response) {
        if (principal != null) {
            identity.logout(principal);
        } else {
            var supplied = WebCookiePolicy.refreshCookies(http);
            if (supplied.size() != 1 || !supplied.getFirst().getValue().matches("[A-Za-z0-9_-]{43}")) {
                throw new IdentityException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "A valid session is required.");
            }
            refresh.logoutWithRefresh(supplied.getFirst().getValue(), SessionTransport.WEB);
        }
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.sessionCookie("", Duration.ZERO).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.refreshCookie("", Duration.ZERO).toString());
        csrfLogout.logout(http, response, null);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    IdentityController.MeResponse me(@AuthenticationPrincipal AuthenticatedIdentity principal) {
        return new IdentityController.MeResponse(principal.accountId(), principal.email(), principal.roles());
    }

    record CsrfMetadata(String headerName, String cookieName) {
    }
}
