package eu.taxido.backend.identity.api;

import java.time.Duration;

import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.application.RegistrationService;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.infrastructure.WebSessionWriter;
import eu.taxido.backend.identity.infrastructure.GoogleOidcFlow;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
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
    private final WebSessionWriter sessions;
    private final GoogleOidcFlow google;
    private final CsrfLogoutHandler csrfLogout;
    private final RefreshSessionService refresh;
    private final IdentityRateLimiter limiter;
    private final RegistrationService registrations;

    WebIdentityController(IdentityService identity, WebCookiePolicy cookies, WebSessionWriter sessions,
                          CookieCsrfTokenRepository csrfTokens, RefreshSessionService refresh, IdentityRateLimiter limiter, GoogleOidcFlow google,
                          RegistrationService registrations) {
        this.identity = identity;
        this.cookies = cookies;
        this.sessions = sessions;
        this.google = google;
        this.csrfLogout = new CsrfLogoutHandler(csrfTokens);
        this.refresh = refresh;
        this.limiter = limiter;
        this.registrations = registrations;
    }

    @GetMapping("/csrf")
    CsrfMetadata csrf() {
        // spa() loads the native token cookie; JS reads that plain value, not a masked request attribute.
        return new CsrfMetadata("X-XSRF-TOKEN", cookies.csrfCookieName());
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> login(@Valid @RequestBody IdentityController.LoginRequest request,
                               @AuthenticationPrincipal AuthenticatedIdentity previous,
                               HttpServletRequest http, HttpServletResponse response) {
        signIn(identity.login(request.email(), request.password(), cookies.loginSource(http), SessionTransport.WEB), previous, http, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/registration/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> register(@Valid @RequestBody RegistrationController.CompletionRequest request,
                                  @AuthenticationPrincipal AuthenticatedIdentity previous,
                                  HttpServletRequest http, HttpServletResponse response) {
        signIn(registrations.complete(request.registrationToken(), request.completionToken(), request.email(),
                request.password(), http.getRemoteAddr(), SessionTransport.WEB), previous, http, response);
        return ResponseEntity.noContent().build();
    }

    private void signIn(IdentityService.LoginResult result, AuthenticatedIdentity previous,
                        HttpServletRequest http, HttpServletResponse response) {
        if (previous != null && !previous.accountId().equals(result.accountId())) identity.logout(previous);
        google.cancel(http, response);
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.deviceCookie(result.device()).toString());
        sessions.write(result, http, response);
    }

    @PostMapping("/refresh")
    ResponseEntity<Void> refresh(HttpServletRequest http, HttpServletResponse response) {
        limiter.checkRefresh(http.getRemoteAddr());
        var supplied = WebCookiePolicy.refreshCookies(http);
        if (supplied.size() != 1 || !supplied.getFirst().getValue().matches("[A-Za-z0-9_-]{43}")) {
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH", "Unable to refresh this session.");
        }
        var result = IdentityController.rotate(refresh, limiter, supplied.getFirst().getValue(), SessionTransport.WEB, http);
        sessions.write(result, http, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal AuthenticatedIdentity principal,
                                HttpServletRequest http, HttpServletResponse response) {
        google.cancel(http, response);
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
