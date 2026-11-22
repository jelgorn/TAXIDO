package eu.taxido.backend.identity.infrastructure;

import java.io.IOException;

import eu.taxido.backend.identity.application.GoogleIdentityService;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.repository.GoogleOAuthTransactionRepository.Flow;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.stereotype.Component;

@Component
public class GoogleOidcSecurity {
    private final GoogleOidcClient client;
    private final GoogleOidcFlow flow;
    private final GoogleIdentityService identities;
    private final WebSessionWriter sessions;
    private final java.time.Clock clock;
    public GoogleOidcSecurity(GoogleOidcClient client, GoogleOidcFlow flow, GoogleIdentityService identities,
            WebSessionWriter sessions, java.time.Clock clock) {
        this.client = client; this.flow = flow; this.identities = identities; this.sessions = sessions; this.clock = clock;
    }

    public void configure(HttpSecurity http) throws Exception {
        if (!client.enabled()) return;
        http.oauth2Login(oauth -> oauth.clientRegistrationRepository(new InMemoryClientRegistrationRepository(client.registration()))
                .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(flow).authorizationRequestRepository(flow))
                .redirectionEndpoint(endpoint -> endpoint.baseUri("/api/v1/web/auth/google/callback"))
                .authorizedClientRepository(new DiscardAuthorizedClients())
                // All needed claims come from the validated ID token. No UserInfo, offline access or profile synchronization.
                .userInfoEndpoint(endpoint -> endpoint.oidcUserService(request -> new DefaultOidcUser(
                        java.util.List.of(new SimpleGrantedAuthority("OIDC_USER")), request.getIdToken())))
                .successHandler(this::success).failureHandler(this::failure)
                .withObjectPostProcessor(new ObjectPostProcessor<org.springframework.web.filter.OncePerRequestFilter>() {
                    @Override public <O extends org.springframework.web.filter.OncePerRequestFilter> O postProcess(O filter) {
                        if (filter instanceof OAuth2AuthorizationRequestRedirectFilter redirect) redirect.setAuthenticationFailureHandler(GoogleOidcSecurity.this::failure);
                        return filter;
                    }
                })
                .withObjectPostProcessor(new ObjectPostProcessor<OAuth2LoginAuthenticationFilter>() {
                    @Override public <O extends OAuth2LoginAuthenticationFilter> O postProcess(O filter) {
                        filter.setSecurityContextRepository(new NullSecurityContextRepository());
                        filter.setSessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy());
                        return filter;
                    }
                }));
    }

    private void success(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        var context = (Flow) request.getAttribute(GoogleOidcFlow.FLOW);
        var actor = (AuthenticatedIdentity) request.getAttribute(GoogleOidcFlow.ACTOR);
        try {
            if (context == null || !context.expiresAt().isAfter(clock.instant()) || !(authentication.getPrincipal() instanceof OidcUser user)
                    || !Boolean.TRUE.equals(user.getIdToken().getEmailVerified())) {
                throw new AuthenticationServiceException("Google identity could not be verified");
            }
            if (context.intent().equals("LINK")) {
                if (actor == null || !actor.accountId().equals(context.accountId()) || !actor.sessionId().equals(context.sessionId())) {
                    redirect(response, "/ucet", "reauth-required");
                    return;
                }
                flow.complete(context, () -> { identities.link(user.getIdToken().getSubject(), actor); return null; });
                sessions.rotateCsrf(request, response);
                redirect(response, "/ucet", "linked");
            } else {
                if (actor != null) {
                    redirect(response, "/prihlasenie", "already-authenticated");
                    return;
                }
                var result = flow.complete(context, () -> identities.login(user.getIdToken().getSubject(), user.getIdToken().getEmail()));
                sessions.write(result, request, response);
                redirect(response, context.returnTo(), "success");
            }
        } catch (IdentityException exception) {
            String marker = switch (exception.code()) {
                case "GOOGLE_LINK_REQUIRED" -> "link-required";
                case "GOOGLE_LINK_CONFLICT" -> "conflict";
                case "REAUTH_REQUIRED" -> "reauth-required";
                case "ACCOUNT_NOT_ELIGIBLE" -> "account-unavailable";
                default -> "failed";
            };
            redirect(response, context != null && context.intent().equals("LINK") ? "/ucet" : "/prihlasenie", marker);
        } catch (AuthenticationException | DataAccessException exception) {
            redirect(response, context != null && context.intent().equals("LINK") ? "/ucet" : "/prihlasenie", "failed");
        } finally {
            // OIDC's principal is never retained as a parallel TAXIDO authentication context.
            SecurityContextHolder.clearContext();
        }
    }

    private void failure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception) {
        var context = (Flow) request.getAttribute(GoogleOidcFlow.FLOW);
        String marker = exception instanceof OAuth2AuthenticationException oauth && "access_denied".equals(oauth.getError().getErrorCode())
                ? "cancelled" : "failed";
        redirect(response, context != null && context.intent().equals("LINK") ? "/ucet" : "/prihlasenie", marker);
        SecurityContextHolder.clearContext();
    }

    private static void redirect(HttpServletResponse response, String path, String marker) {
        response.setStatus(303);
        response.setHeader("Location", path + "?google=" + marker);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
    }

    static class DiscardAuthorizedClients implements OAuth2AuthorizedClientRepository {
        @Override public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String id, Authentication principal, HttpServletRequest request) { return null; }
        @Override public void saveAuthorizedClient(OAuth2AuthorizedClient authorized, Authentication principal, HttpServletRequest request, HttpServletResponse response) { }
        @Override public void removeAuthorizedClient(String id, Authentication principal, HttpServletRequest request, HttpServletResponse response) { }
    }
}
