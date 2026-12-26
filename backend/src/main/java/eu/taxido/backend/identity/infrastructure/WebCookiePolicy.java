package eu.taxido.backend.identity.infrastructure;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import eu.taxido.backend.identity.application.LoginSource;
import eu.taxido.backend.identity.application.PasswordAttempts;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseCookie;

public record WebCookiePolicy(boolean secure) {

    private static final Set<String> SESSION_NAMES = Set.of("__Host-TAXIDO_SESSION", "TAXIDO_DEV_SESSION");
    private static final Set<String> REFRESH_NAMES = Set.of("__Host-TAXIDO_REFRESH", "TAXIDO_DEV_REFRESH");

    public static WebCookiePolicy from(Environment environment) {
        boolean development = environment.getProperty("taxido.identity.web.development-http", Boolean.class, false);
        if (development) {
            var profiles = Set.copyOf(Arrays.asList(environment.getActiveProfiles()));
            String address = environment.getProperty("server.address", "");
            if (!profiles.contains("local") || !Set.of("local", "test").containsAll(profiles)
                    || !Set.of("127.0.0.1", "::1").contains(address)) {
                throw new IllegalStateException("HTTP development cookies require only local/test profiles and a loopback bind");
            }
        }
        return new WebCookiePolicy(!development);
    }

    public String sessionCookieName() {
        return secure ? "__Host-TAXIDO_SESSION" : "TAXIDO_DEV_SESSION";
    }

    public String csrfCookieName() {
        return secure ? "__Host-XSRF-TOKEN" : "TAXIDO_DEV_XSRF_TOKEN";
    }

    public String refreshCookieName() {
        return secure ? "__Host-TAXIDO_REFRESH" : "TAXIDO_DEV_REFRESH";
    }

    /** Recognises a browser that has already signed in; it is not a credential and signs nobody in. */
    public String deviceCookieName() { return secure ? "__Host-TAXIDO_DEVICE" : "TAXIDO_DEV_DEVICE"; }

    public ResponseCookie deviceCookie(String token) {
        return ResponseCookie.from(deviceCookieName(), token).httpOnly(true).secure(secure)
                .sameSite("Lax").path("/").maxAge(PasswordAttempts.DEVICE_REMEMBERED).build();
    }

    public LoginSource loginSource(HttpServletRequest request) {
        return new LoginSource(request.getRemoteAddr(), request.getCookies() == null ? null : Arrays.stream(request.getCookies())
                .filter(cookie -> deviceCookieName().equals(cookie.getName())).map(Cookie::getValue).findFirst().orElse(null));
    }

    public String oidcCookieName() { return secure ? "__Host-TAXIDO_OIDC" : "TAXIDO_DEV_OIDC"; }

    public ResponseCookie oidcCookie(String binding, Duration maxAge) {
        return ResponseCookie.from(oidcCookieName(), binding).httpOnly(true).secure(secure)
                .sameSite("Lax").path("/").maxAge(maxAge).build();
    }

    public ResponseCookie refreshCookie(String token, Duration maxAge) {
        return ResponseCookie.from(refreshCookieName(), token).httpOnly(true).secure(secure)
                .sameSite("Lax").path("/").maxAge(maxAge).build();
    }

    public static List<Cookie> refreshCookies(HttpServletRequest request) {
        return request.getCookies() == null ? List.of() : Arrays.stream(request.getCookies())
                .filter(cookie -> REFRESH_NAMES.contains(cookie.getName())).toList();
    }

    public static boolean authenticationCookies(HttpServletRequest request) {
        return !sessionCookies(request).isEmpty() || !refreshCookies(request).isEmpty();
    }

    public ResponseCookie sessionCookie(String token, Duration maxAge) {
        return ResponseCookie.from(sessionCookieName(), token).httpOnly(true).secure(secure)
                .sameSite("Lax").path("/").maxAge(maxAge).build();
    }

    public static List<Cookie> sessionCookies(HttpServletRequest request) {
        return request.getCookies() == null ? List.of() : Arrays.stream(request.getCookies())
                .filter(cookie -> SESSION_NAMES.contains(cookie.getName())).toList();
    }

    public static boolean mobileAuthPath(HttpServletRequest request) {
        String path = request.getServletPath();
        return path.equals("/api/v1/auth") || path.startsWith("/api/v1/auth/");
    }

    public static boolean webAuthPath(HttpServletRequest request) {
        String path = request.getServletPath();
        return path.equals("/api/v1/web/auth") || path.startsWith("/api/v1/web/auth/");
    }

    public static boolean publicHealth(HttpServletRequest request) {
        return request.getMethod().equals("GET") && request.getServletPath().equals("/actuator/health");
    }

    public static boolean cookieTransport(HttpServletRequest request) {
        return webAuthPath(request) || (!mobileAuthPath(request) && !publicHealth(request)
                && authenticationCookies(request));
    }
}
