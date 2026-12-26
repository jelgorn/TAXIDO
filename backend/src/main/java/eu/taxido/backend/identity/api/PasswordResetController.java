package eu.taxido.backend.identity.api;

import eu.taxido.backend.identity.application.PasswordResetService;
import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/v1/auth/password-reset", "/api/v1/web/auth/password-reset"})
class PasswordResetController {

    private final PasswordResetService resets;
    private final WebCookiePolicy cookies;
    private final CsrfLogoutHandler csrfLogout;

    PasswordResetController(PasswordResetService resets, WebCookiePolicy cookies, CookieCsrfTokenRepository csrf) {
        this.resets = resets;
        this.cookies = cookies;
        this.csrfLogout = new CsrfLogoutHandler(csrf);
    }

    @PostMapping(value = "/request", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ResetAccepted> request(@Valid @RequestBody ResetRequest request, HttpServletRequest http) {
        resets.request(request.email(), http.getRemoteAddr());
        return ResponseEntity.accepted().body(new ResetAccepted(
                "If account recovery is available, a password reset email will be sent."));
    }

    @PostMapping(value = "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> confirm(@Valid @RequestBody ResetConfirm request, HttpServletRequest http,
                                 HttpServletResponse response) {
        String device = resets.confirm(request.token(), request.newPassword(), http.getRemoteAddr());
        if (!WebCookiePolicy.webAuthPath(http)) {
            response.setHeader(IdentityController.DEVICE_HEADER, device);
        } else {
            response.addHeader(HttpHeaders.SET_COOKIE, cookies.deviceCookie(device).toString());
            response.addHeader(HttpHeaders.SET_COOKIE, cookies.sessionCookie("", Duration.ZERO).toString());
            response.addHeader(HttpHeaders.SET_COOKIE, cookies.refreshCookie("", Duration.ZERO).toString());
            csrfLogout.logout(http, response, null);
        }
        return ResponseEntity.noContent().build();
    }

    record ResetRequest(@NotBlank @Email @Size(max = 254) @Pattern(regexp = "[\\x21-\\x7E]+") String email) {
        ResetRequest { email = Account.normalizeEmail(email); }
    }
    record ResetConfirm(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
                        @NotBlank @Size(min = 12, max = 128) String newPassword) {
        @Override public String toString() { return "ResetConfirm[redacted]"; }
    }
    record ResetAccepted(String message) { }
}
