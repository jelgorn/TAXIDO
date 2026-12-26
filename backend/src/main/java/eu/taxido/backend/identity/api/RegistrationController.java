package eu.taxido.backend.identity.api;

import java.time.Instant;

import eu.taxido.backend.identity.api.IdentityController.LoginResponse;
import eu.taxido.backend.identity.application.RegistrationService;
import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.SessionTransport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The only way to a password account. The web finishes in WebIdentityController, because it signs in by cookies. */
@RestController
@RequestMapping(value = "/api/v1/auth/registration", consumes = MediaType.APPLICATION_JSON_VALUE)
class RegistrationController {

    private static final String TOKEN = "[A-Za-z0-9_-]{43}";
    private final RegistrationService registrations;

    RegistrationController(RegistrationService registrations) {
        this.registrations = registrations;
    }

    @PostMapping
    ResponseEntity<StartedResponse> start(@Valid @RequestBody StartRequest request, HttpServletRequest http) {
        var started = registrations.start(request.email(), http.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(new StartedResponse(started.token(), started.expiresAt()));
    }

    @PostMapping("/resend")
    ResponseEntity<Void> resend(@Valid @RequestBody ResendRequest request, HttpServletRequest http) {
        registrations.resend(request.registrationToken(), request.email(), http.getRemoteAddr());
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/verify")
    ResponseEntity<VerifiedResponse> verify(@Valid @RequestBody VerificationRequest request, HttpServletRequest http) {
        var verified = registrations.verify(request.registrationToken(), request.email(), request.code(), http.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new VerifiedResponse(verified.token(), verified.expiresAt()));
    }

    @PostMapping("/complete")
    LoginResponse complete(@Valid @RequestBody CompletionRequest request, HttpServletRequest http, HttpServletResponse response) {
        return IdentityController.signedIn(registrations.complete(request.registrationToken(), request.completionToken(),
                request.email(), request.password(), http.getRemoteAddr(), SessionTransport.MOBILE), response);
    }

    record StartRequest(@NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email) {
        StartRequest { email = Account.normalizeEmail(email); }
        @Override public String toString() { return "StartRequest[redacted]"; }
    }

    record ResendRequest(@NotBlank @Pattern(regexp = TOKEN) String registrationToken,
                         @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email) {
        ResendRequest { email = Account.normalizeEmail(email); }
        @Override public String toString() { return "ResendRequest[redacted]"; }
    }

    record VerificationRequest(@NotBlank @Pattern(regexp = TOKEN) String registrationToken,
                               @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
                               @NotBlank @Pattern(regexp = "[0-9]{6}") String code) {
        VerificationRequest { email = Account.normalizeEmail(email); }
        @Override public String toString() { return "VerificationRequest[redacted]"; }
    }

    record CompletionRequest(@NotBlank @Pattern(regexp = TOKEN) String registrationToken,
                             @NotBlank @Pattern(regexp = TOKEN) String completionToken,
                             @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email,
                             @NotBlank @Size(min = 12, max = 128) String password) {
        CompletionRequest { email = Account.normalizeEmail(email); }
        @Override public String toString() { return "CompletionRequest[redacted]"; }
    }

    record StartedResponse(String registrationToken, Instant expiresAt) {
        @Override public String toString() { return "StartedResponse[expiresAt=" + expiresAt + "]"; }
    }

    record VerifiedResponse(String completionToken, Instant expiresAt) {
        @Override public String toString() { return "VerifiedResponse[expiresAt=" + expiresAt + "]"; }
    }
}
