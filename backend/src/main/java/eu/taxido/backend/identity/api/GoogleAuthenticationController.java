package eu.taxido.backend.identity.api;

import eu.taxido.backend.identity.application.GoogleIdentityService;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.GoogleOidcClient;
import eu.taxido.backend.identity.infrastructure.GoogleOidcFlow;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.infrastructure.WebSessionWriter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/web/auth")
class GoogleAuthenticationController {
    private final GoogleOidcClient client;
    private final GoogleOidcFlow flow;
    private final GoogleIdentityService identities;
    private final WebSessionWriter sessions;
    private final WebCookiePolicy cookies;
    GoogleAuthenticationController(GoogleOidcClient client, GoogleOidcFlow flow, GoogleIdentityService identities,
            WebSessionWriter sessions, WebCookiePolicy cookies) {
        this.client = client; this.flow = flow; this.identities = identities; this.sessions = sessions; this.cookies = cookies;
    }
    @GetMapping("/google") Capability capability() { return new Capability(client.enabled()); }

    @GetMapping("/methods") GoogleIdentityService.Methods methods(@AuthenticationPrincipal AuthenticatedIdentity actor) { return identities.methods(actor); }

    @PostMapping("/google/login") Authorization beginLogin(@AuthenticationPrincipal AuthenticatedIdentity actor,
            @Valid @RequestBody LoginStart body, HttpServletRequest request, HttpServletResponse response) {
        return new Authorization(flow.begin(false, actor, null, body.returnTo(), request, response));
    }

    @PostMapping("/google/link") Authorization beginLink(@AuthenticationPrincipal AuthenticatedIdentity actor,
            @Valid @RequestBody PasswordProof body, HttpServletRequest request, HttpServletResponse response) {
        if (identities.methods(actor).google()) throw new IdentityException(HttpStatus.CONFLICT, "GOOGLE_LINK_CONFLICT", "Google is already connected.");
        return new Authorization(flow.begin(true, actor, body.password(), "/ucet", request, response));
    }

    @PostMapping("/google/unlink") ResponseEntity<Void> unlink(@AuthenticationPrincipal AuthenticatedIdentity actor,
            @Valid @RequestBody PasswordProof body, HttpServletRequest request, HttpServletResponse response) {
        sessions.write(identities.unlink(actor, body.password(), cookies.loginSource(request)), request, response);
        return ResponseEntity.noContent().build();
    }

    record Capability(boolean enabled) { }
    record Authorization(String authorizationUrl) { }
    record LoginStart(@Size(max = 256) String returnTo) { }
    record PasswordProof(@NotBlank @Size(max = 128) String password) {
        @Override public String toString() { return "PasswordProof[redacted]"; }
    }
}
