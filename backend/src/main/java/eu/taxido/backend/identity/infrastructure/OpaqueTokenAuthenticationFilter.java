package eu.taxido.backend.identity.infrastructure;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.Optional;

import eu.taxido.backend.identity.api.IdentityErrorWriter;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.repository.IdentityRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class OpaqueTokenAuthenticationFilter extends OncePerRequestFilter {

    public static final String VERIFIED_BEARER = OpaqueTokenAuthenticationFilter.class.getName() + ".bearer";

    private final IdentityRepository repository;
    private final TokenSecrets tokens;
    private final Clock clock;
    private final IdentityErrorWriter errors;
    private final WebCookiePolicy cookies;
    private final boolean cookieTransport;

    public OpaqueTokenAuthenticationFilter(IdentityRepository repository, TokenSecrets tokens,
            Clock clock, IdentityErrorWriter errors, WebCookiePolicy cookies, boolean cookieTransport) {
        this.repository = repository;
        this.tokens = tokens;
        this.clock = clock;
        this.errors = errors;
        this.cookies = cookies;
        this.cookieTransport = cookieTransport;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return WebCookiePolicy.publicHealth(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (WebCookiePolicy.mobileAuthPath(request) || WebCookiePolicy.webAuthPath(request) || cookieTransport) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Pragma", "no-cache");
        }
        var headers = Collections.list(request.getHeaders("Authorization"));
        var sessionCookies = WebCookiePolicy.sessionCookies(request);
        var refreshCookies = WebCookiePolicy.refreshCookies(request);
        if (sessionCookies.size() > 1 || refreshCookies.size() > 1
                || (!headers.isEmpty() && WebCookiePolicy.authenticationCookies(request))) {
            errors.write(response, 400, "AMBIGUOUS_CREDENTIALS", "Use exactly one authentication transport.");
            return;
        }
        String token = null;
        boolean refreshRequest = request.getMethod().equals("POST")
                && (request.getServletPath().equals("/api/v1/web/auth/refresh")
                    || request.getServletPath().equals("/api/v1/auth/refresh"));
        if (cookieTransport) {
            if (!headers.isEmpty()) {
                errors.write(response, 401, "UNAUTHENTICATED", "Web authentication requires a session cookie.");
                return;
            }
            if (!refreshCookies.isEmpty() && !refreshCookies.getFirst().getName().equals(cookies.refreshCookieName())) {
                errors.write(response, 401, "UNAUTHENTICATED", "A valid web session is required.");
                return;
            }
            if (!sessionCookies.isEmpty()) {
                var cookie = sessionCookies.getFirst();
                if (!cookie.getName().equals(cookies.sessionCookieName())) {
                    errors.write(response, 401, "UNAUTHENTICATED", "A valid web session is required.");
                    return;
                }
                token = cookie.getValue();
            }
        } else if (WebCookiePolicy.authenticationCookies(request)) {
            errors.write(response, 401, "UNAUTHENTICATED", "Mobile authentication requires a bearer session.");
            return;
        } else if (!headers.isEmpty()) {
            if (refreshRequest) {
                errors.write(response, 400, "AMBIGUOUS_CREDENTIALS", "Refresh requires only its refresh credential.");
                return;
            }
            String header = headers.getFirst();
            if (headers.size() != 1 || header.length() != 50
                    || !header.regionMatches(true, 0, "Bearer ", 0, 7)
                    || !header.substring(7).matches("[A-Za-z0-9_-]{43}")) {
                errors.write(response, 401, "UNAUTHENTICATED", "A valid bearer session is required.");
                return;
            }
            token = header.substring(7);
        }
        if (token != null) {
            Optional<AuthenticatedIdentity> principal;
            try {
                principal = token.matches("[A-Za-z0-9_-]{43}")
                        ? repository.authenticate(tokens.hash(token), clock.instant()) : Optional.empty();
            } catch (DataAccessException exception) {
                logger.error("Identity store unavailable");
                errors.write(response, 503, "IDENTITY_UNAVAILABLE", "Identity service is unavailable.");
                return;
            }
            if (principal.isEmpty()) {
                if (cookieTransport && (publicWebEntry(request) || refreshRequest)) {
                    // Let a browser recover from a revoked/expired cookie without treating it as an identity.
                    response.addHeader(HttpHeaders.SET_COOKIE, cookies.sessionCookie("", Duration.ZERO).toString());
                    chain.doFilter(request, response);
                    return;
                }
                errors.write(response, 401, "UNAUTHENTICATED", "A valid session is required.");
                return;
            }
            var identity = principal.get();
            var authorities = identity.roles().stream()
                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name())).toList();
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(identity, null, authorities));
            SecurityContextHolder.setContext(context);
            if (!cookieTransport) {
                request.setAttribute(VERIFIED_BEARER, Boolean.TRUE);
            }
        }
        chain.doFilter(request, response);
    }

    private boolean publicWebEntry(HttpServletRequest request) {
        return (request.getMethod().equals("GET") && (request.getServletPath().equals("/api/v1/web/auth/csrf")
                    || request.getServletPath().equals("/api/v1/web/auth/google/authorize")
                    || request.getServletPath().equals("/api/v1/web/auth/google/callback")))
                || (request.getMethod().equals("POST") && (request.getServletPath().equals("/api/v1/web/auth/login")
                    || request.getServletPath().equals("/api/v1/web/auth/google/login")
                    || request.getServletPath().equals("/api/v1/web/auth/logout")
                    || request.getServletPath().equals("/api/v1/web/auth/password-reset/request")
                    || request.getServletPath().equals("/api/v1/web/auth/password-reset/confirm")));
    }
}
