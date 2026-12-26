package eu.taxido.backend.identity.infrastructure;

import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.repository.GoogleOAuthTransactionRepository;
import eu.taxido.backend.identity.repository.GoogleOAuthTransactionRepository.Flow;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class GoogleOidcFlow implements AuthorizationRequestRepository<OAuth2AuthorizationRequest>, OAuth2AuthorizationRequestResolver {
    public static final String FLOW = GoogleOidcFlow.class.getName() + ".flow";
    public static final String ACTOR = GoogleOidcFlow.class.getName() + ".actor";
    public static final String AUTHORIZE = "/api/v1/web/auth/google/authorize";
    private final GoogleOidcClient client;
    private final GoogleOAuthTransactionRepository repository;
    private final WebCookiePolicy cookies;
    private final TokenSecrets tokens;
    private final Clock clock;
    private final IdentityService identity;
    private final IdentityRateLimiter limiter;
    private final DefaultOAuth2AuthorizationRequestResolver delegate;
    private final RefreshSessionService sessions;
    private final TransactionTemplate transactions;

    public GoogleOidcFlow(GoogleOidcClient client, GoogleOAuthTransactionRepository repository, WebCookiePolicy cookies,
            TokenSecrets tokens, Clock clock, IdentityService identity, IdentityRateLimiter limiter,
            RefreshSessionService sessions, TransactionTemplate transactions) {
        this.client = client; this.repository = repository; this.cookies = cookies; this.tokens = tokens;
        this.clock = clock; this.identity = identity; this.limiter = limiter;
        this.sessions = sessions; this.transactions = transactions;
        delegate = client.enabled() ? new DefaultOAuth2AuthorizationRequestResolver(new InMemoryClientRegistrationRepository(client.registration())) : null;
        if (delegate != null) delegate.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce()
                .andThen(builder -> builder.additionalParameters(parameters -> parameters.put("prompt", "select_account"))));
    }

    public String begin(boolean linking, AuthenticatedIdentity actor, String password, String returnTo,
            HttpServletRequest request, HttpServletResponse response) {
        if (!client.enabled()) throw new IdentityException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_UNAVAILABLE", "Google sign-in is not configured.");
        limiter.checkGoogle(request.getRemoteAddr());
        if (linking) {
            if (actor == null) throw new IdentityException(HttpStatus.UNAUTHORIZED, "REAUTH_REQUIRED", "Sign in before linking.");
            identity.reauthenticate(actor, password, cookies.loginSource(request));
        } else if (actor != null) {
            throw new IdentityException(HttpStatus.CONFLICT, "ALREADY_AUTHENTICATED", "Sign out before changing account.");
        }
        String safeReturn = linking ? "/ucet" : safeReturn(returnTo);
        String ticket = tokens.generate();
        String browser = tokens.generate();
        repository.purge(clock.instant());
        repository.create(UUID.randomUUID(), tokens.hash(ticket), tokens.hash(browser), linking ? "LINK" : "LOGIN",
                linking ? actor.accountId() : null, linking ? actor.sessionId() : null, safeReturn, clock.instant());
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.oidcCookie(browser, Duration.ofMinutes(5)).toString());
        return AUTHORIZE + "?ticket=" + ticket;
    }

    public static String safeReturn(String path) {
        if (path == null) return "/prihlasenie";
        if (!path.matches("/(?:prihlasenie|jazda|ucet|profil|moje-jazdy|jazdy/[A-Za-z0-9_-]+|vodic(?:/(?:ponuky|aktivna-jazda))?|admin(?:/dispecing)?)?")) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_RETURN_PATH", "Use an internal return path.");
        }
        return path;
    }

    /** Validate-and-issue atomically against cancellation, after Spring has verified the provider proof. */
    public IdentityService.LoginResult complete(Flow flow, java.util.function.Supplier<IdentityService.LoginResult> action) {
        return transactions.execute(status -> {
            if (!repository.lockForCompletion(flow.id(), clock.instant())) throw invalid();
            var result = action.get();
            repository.completed(flow.id(), result == null ? null : tokens.hash(result.token()), clock.instant());
            return result;
        });
    }

    public void cancel(HttpServletRequest request, HttpServletResponse response) {
        byte[] binding;
        try { binding = browser(request); } catch (OAuth2AuthenticationException exception) { return; }
        transactions.executeWithoutResult(status -> {
            for (var issued : repository.lockIssuedSessions(binding)) sessions.logout(issued);
            repository.cancel(binding);
        });
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.oidcCookie("", Duration.ZERO).toString());
    }

    @Override public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        if (!AUTHORIZE.equals(request.getServletPath())) return null;
        if (delegate == null) throw invalid();
        String ticket = single(request, "ticket");
        if (ticket == null || !ticket.matches("[A-Za-z0-9_-]{43}")) throw invalid();
        var flow = repository.claimTicket(tokens.hash(ticket), browser(request), clock.instant()).orElseThrow(GoogleOidcFlow::invalid);
        request.setAttribute(FLOW, flow);
        return delegate.resolve(request, "google");
    }
    @Override public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) { return resolve(request); }

    @Override public void saveAuthorizationRequest(OAuth2AuthorizationRequest authorization, HttpServletRequest request, HttpServletResponse response) {
        if (authorization == null) return;
        var flow = (Flow) request.getAttribute(FLOW);
        if (flow == null) throw invalid();
        repository.save(flow.id(), tokens.hash(authorization.getState()), authorization);
    }

    @Override public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) { return find(request, false); }

    @Override public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request, HttpServletResponse response) {
        OAuth2AuthorizationRequest authorization = find(request, true);
        // Only a successfully correlated transaction may clear its browser binding cookie.
        if (authorization != null) response.addHeader(HttpHeaders.SET_COOKIE, cookies.oidcCookie("", Duration.ZERO).toString());
        return authorization;
    }

    private OAuth2AuthorizationRequest find(HttpServletRequest request, boolean consume) {
        String state = single(request, "state");
        if (state == null || state.length() > 256) return null;
        byte[] browser;
        try { browser = browser(request); } catch (OAuth2AuthenticationException exception) { return null; }
        var found = repository.byState(tokens.hash(state), browser, clock.instant(), consume);
        if (found.isEmpty()) return null;
        if (consume) {
            request.setAttribute(FLOW, found.get());
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedIdentity actor) request.setAttribute(ACTOR, actor);
        }
        return repository.request(found.get());
    }

    private byte[] browser(HttpServletRequest request) {
        var matches = request.getCookies() == null ? java.util.List.<jakarta.servlet.http.Cookie>of()
                : Arrays.stream(request.getCookies()).filter(cookie -> cookie.getName().equals(cookies.oidcCookieName())).toList();
        if (matches.size() != 1 || !matches.getFirst().getValue().matches("[A-Za-z0-9_-]{43}")) throw invalid();
        return tokens.hash(matches.getFirst().getValue());
    }
    private static String single(HttpServletRequest request, String key) {
        var values = request.getParameterValues(key);
        return values != null && values.length == 1 ? values[0] : null;
    }
    private static OAuth2AuthenticationException invalid() { return new OAuth2AuthenticationException(new OAuth2Error("invalid_oauth_transaction")); }
    @Scheduled(fixedDelay = 60000, scheduler = "taskScheduler") public void purgeExpired() { repository.purge(clock.instant()); }
}
