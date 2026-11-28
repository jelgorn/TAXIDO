package eu.taxido.backend.identity.api;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import jakarta.servlet.http.HttpServletRequest;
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

    private final IdentityService identity;
    private final RefreshSessionService refresh;
    private final IdentityRateLimiter limiter;

    IdentityController(IdentityService identity, RefreshSessionService refresh, IdentityRateLimiter limiter) {
        this.identity = identity;
        this.refresh = refresh;
        this.limiter = limiter;
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RegistrationResponse> register(@Valid @RequestBody RegistrationRequest request,
                                                 HttpServletRequest http) {
        identity.register(request.email(), request.password(), http.getRemoteAddr());
        return ResponseEntity.accepted().body(new RegistrationResponse(
                "If registration is available, a verification email will be sent."));
    }

    @PostMapping(value = "/verify-email", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> verify(@Valid @RequestBody VerificationRequest request, HttpServletRequest http) {
        identity.verifyEmail(request.email(), request.code(), http.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/verification/resend", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RegistrationResponse> resend(@Valid @RequestBody ResendRequest request, HttpServletRequest http) {
        identity.resendVerification(request.email(),http.getRemoteAddr());
        return ResponseEntity.accepted().body(new RegistrationResponse(
                "If registration is available, a verification email will be sent."));
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        var result = identity.login(request.email(), request.password(), http.getRemoteAddr(), SessionTransport.MOBILE, Boolean.TRUE.equals(request.resumeVerification()));
        return new LoginResponse(result.token(), "Bearer", result.expiresAt(), result.refreshToken(), result.refreshExpiresAt());
    }

    @PostMapping(value = "/verification/change-email", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RegistrationResponse> correctEmail(@Valid @RequestBody EmailCorrection request, HttpServletRequest http) {
        identity.correctPendingEmail(request.email(), request.password(), request.newEmail(), http.getRemoteAddr());
        return ResponseEntity.accepted().body(new RegistrationResponse("If this correction is available, a verification email will be sent."));
    }

    record EmailCorrection(
            @NotBlank @Email @Size(max=254) @Pattern(regexp="[\\x21-\\x7E]+") String email,
            @NotBlank @Size(max=128) String password,
            @NotBlank @Email @Size(max=254) @Pattern(regexp="[\\x21-\\x7E]+") String newEmail) {
        @Override public String toString() { return "EmailCorrection[redacted]"; }
    }

    @PostMapping(value = "/refresh", consumes = MediaType.APPLICATION_JSON_VALUE)
    LoginResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
        limiter.checkRefresh(http.getRemoteAddr());
        var result = refresh.rotate(request.refreshToken(), SessionTransport.MOBILE);
        return new LoginResponse(result.token(), "Bearer", result.expiresAt(), result.refreshToken(), result.refreshExpiresAt());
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

    record RegistrationRequest(
            @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
            @NotBlank @Size(min = 12, max = 128) String password) {
        RegistrationRequest {
            email = Account.normalizeEmail(email);
        }
        @Override public String toString() { return "RegistrationRequest[redacted]"; }
    }

    record LoginRequest(
            @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
            @NotBlank @Size(max = 128) String password, Boolean resumeVerification) {
        LoginRequest {
            email = Account.normalizeEmail(email);
        }
        @Override public String toString() { return "LoginRequest[redacted]"; }
    }

    record VerificationRequest(
            @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
            @NotBlank @Pattern(regexp = "[0-9]{6}") String code) {
        VerificationRequest {
            email = Account.normalizeEmail(email);
        }
        @Override public String toString() { return "VerificationRequest[redacted]"; }
    }

    record ResendRequest(@NotBlank @Email @Size(max=254) @Pattern(regexp="[\\x21-\\x7E]+") String email) {
        ResendRequest { email=Account.normalizeEmail(email); }
        @Override public String toString() { return "ResendRequest[redacted]"; }
    }

    record RegistrationResponse(String message) {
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
