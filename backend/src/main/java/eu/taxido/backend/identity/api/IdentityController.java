package eu.taxido.backend.identity.api;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.application.LoginSource;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class IdentityController {

    /** Mobile counterpart of the known-device cookie, both in the request and in the response. */
    static final String DEVICE_HEADER = "X-Device-Token";
    /** See RefreshSessionService.rotate: lets the same client repeat a rotation whose response was lost. */
    static final String REFRESH_ATTEMPT_HEADER = "X-Refresh-Attempt";

    private final IdentityService identity;
    private final RefreshSessionService refresh;
    private final IdentityRateLimiter limiter;

    IdentityController(IdentityService identity, RefreshSessionService refresh, IdentityRateLimiter limiter) {
        this.identity = identity;
        this.refresh = refresh;
        this.limiter = limiter;
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        var result = identity.login(request.email(), request.password(), source(http), SessionTransport.MOBILE);
        return signedIn(result, response);
    }

    static LoginResponse signedIn(IdentityService.LoginResult result, HttpServletResponse response) {
        response.setHeader(DEVICE_HEADER, result.device());
        return new LoginResponse(result.token(), "Bearer", result.expiresAt(), result.refreshToken(), result.refreshExpiresAt());
    }

    @PostMapping(value = "/refresh", consumes = MediaType.APPLICATION_JSON_VALUE)
    LoginResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
        limiter.checkRefresh(http.getRemoteAddr());
        var result = rotate(refresh, limiter, request.refreshToken(), SessionTransport.MOBILE, http);
        return new LoginResponse(result.token(), "Bearer", result.expiresAt(), result.refreshToken(), result.refreshExpiresAt());
    }

    static RefreshSessionService.SessionResult rotate(RefreshSessionService refresh, IdentityRateLimiter limiter,
            String token, SessionTransport transport, HttpServletRequest http) {
        try {
            return refresh.rotate(token, transport, http.getHeader(REFRESH_ATTEMPT_HEADER));
        } catch (IdentityException rejected) {
            limiter.refreshFailed(http.getRemoteAddr());
            throw rejected;
        }
    }

    private static LoginSource source(HttpServletRequest http) {
        return new LoginSource(http.getRemoteAddr(), http.getHeader(DEVICE_HEADER));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal AuthenticatedIdentity principal,
                               @Valid @RequestBody(required = false) RefreshRequest request) {
        if (principal != null && request != null) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "AMBIGUOUS_CREDENTIALS", "Use exactly one authentication credential.");
        }
        if (principal != null) {
            identity.logout(principal);
        } else if (request != null) {
            refresh.logoutWithRefresh(request.refreshToken(), SessionTransport.MOBILE);
        } else {
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "A valid session is required.");
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    MeResponse me(@AuthenticationPrincipal AuthenticatedIdentity principal) {
        return new MeResponse(principal.accountId(), principal.email(), principal.roles());
    }

    record LoginRequest(
            @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
            @NotBlank @Size(max = 128) String password) {
        LoginRequest {
            email = Account.normalizeEmail(email);
        }
        @Override public String toString() { return "LoginRequest[redacted]"; }
    }

    record RefreshRequest(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String refreshToken) {
        @Override public String toString() { return "RefreshRequest[redacted]"; }
    }

    record LoginResponse(String accessToken, String tokenType, Instant expiresAt,
                         String refreshToken, Instant refreshExpiresAt) {
        @Override
        public String toString() {
            return "LoginResponse[tokenType=" + tokenType + ", expiresAt=" + expiresAt + "]";
        }
    }

    record MeResponse(UUID accountId, String email, Set<AccountRole> roles) {
    }
}
