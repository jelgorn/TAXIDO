package eu.taxido.backend.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;

import eu.taxido.backend.identity.api.IdentityErrorWriter;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.OpaqueTokenAuthenticationFilter;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.infrastructure.GoogleOidcSecurity;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.context.NullSecurityContextRepository;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

    @Bean
    @Order(-1)
    SecurityFilterChain goPayNotificationSecurity(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/v1/payments/gopay/notifications")
                .authorizeHttpRequests(authorize->authorize.anyRequest().permitAll())
                .csrf(csrf->csrf.disable())
                .sessionManagement(sessions->sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS)).build();
    }

    @Bean
    @Order(0)
    SecurityFilterChain publicRideOptions(HttpSecurity http,
            eu.taxido.backend.pricing.application.PublicEstimateAdmission admission,
            tools.jackson.databind.ObjectMapper mapper,org.springframework.core.env.Environment environment) throws Exception {
        if(environment.getProperty("taxido.pricing.public.enabled",Boolean.class,false)
                && !"none".equalsIgnoreCase(environment.getProperty("server.forward-headers-strategy","none")))
            throw new IllegalArgumentException("Public estimates require direct peer addressing");
        return http.securityMatcher(request -> eu.taxido.backend.pricing.api.PublicRideOptionsFilter.PATH.equals(request.getServletPath()))
                .authorizeHttpRequests(authorize -> authorize.requestMatchers(HttpMethod.POST,
                        eu.taxido.backend.pricing.api.PublicRideOptionsFilter.PATH).permitAll().anyRequest().denyAll())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
                .addFilterBefore(new eu.taxido.backend.pricing.api.PublicRideOptionsFilter(admission,mapper),CsrfFilter.class)
                .build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain webSecurity(HttpSecurity http, IdentityRepository identities,
            TokenSecrets tokens, Clock clock, IdentityErrorWriter errors, WebCookiePolicy cookies,
            CookieCsrfTokenRepository csrfTokens, GoogleOidcSecurity google) throws Exception {
        http.securityMatcher(WebCookiePolicy::cookieTransport);
        google.configure(http);
        return common(http, identities, tokens, clock, errors, cookies, true)
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokens))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain bearerSecurity(HttpSecurity http, IdentityRepository identities,
            TokenSecrets tokens, Clock clock, IdentityErrorWriter errors, WebCookiePolicy cookies) throws Exception {
        return common(http, identities, tokens, clock, errors, cookies, false)
                .csrf(csrf -> csrf
                        .ignoringRequestMatchers("/api/v1/auth/register", "/api/v1/auth/verify-email", "/api/v1/auth/verification/resend", "/api/v1/auth/verification/change-email",
                                "/api/v1/auth/login", "/api/v1/auth/logout", "/api/v1/auth/refresh",
                                "/api/v1/auth/password-reset/request", "/api/v1/auth/password-reset/confirm",
                                "/api/v1/driver-registration/account")
                        .ignoringRequestMatchers(request -> Boolean.TRUE.equals(
                                request.getAttribute(OpaqueTokenAuthenticationFilter.VERIFIED_BEARER))))
                .build();
    }

    private HttpSecurity common(HttpSecurity http, IdentityRepository identities,
            TokenSecrets tokens, Clock clock, IdentityErrorWriter errors, WebCookiePolicy cookies,
            boolean cookieTransport) throws Exception {
        return http
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/api/v1/web/auth/csrf", "/api/v1/web/auth/google",
                                "/api/v1/web/auth/google/authorize", "/api/v1/web/auth/google/callback").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register",
                                "/api/v1/auth/verify-email", "/api/v1/auth/verification/resend", "/api/v1/auth/verification/change-email", "/api/v1/auth/login",
                                "/api/v1/web/auth/login", "/api/v1/web/auth/google/login", "/api/v1/auth/refresh", "/api/v1/web/auth/refresh",
                                "/api/v1/web/auth/logout", "/api/v1/auth/logout",
                                "/api/v1/auth/password-reset/request", "/api/v1/auth/password-reset/confirm",
                                "/api/v1/driver-registration/account",
                                "/api/v1/web/auth/password-reset/request", "/api/v1/web/auth/password-reset/confirm").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/me", "/api/v1/web/auth/me", "/api/v1/web/auth/methods").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/web/auth/google/link", "/api/v1/web/auth/google/unlink").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/logout", "/api/v1/web/auth/logout").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/customers/me").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/realtime/customer/stream",
                                "/api/v1/realtime/customer/snapshot", "/api/v1/realtime/customer/active-v2/snapshot",
                                "/api/v1/realtime/customer/active-v2/events/*", "/api/v1/realtime/customer/events/*").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/realtime/driver/stream",
                                "/api/v1/realtime/driver/snapshot", "/api/v1/realtime/driver/active-v2/snapshot",
                                "/api/v1/realtime/driver/active-v2/events/*", "/api/v1/realtime/driver/events/*").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/realtime/driver/offers/*/receipts/*").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/customers/me").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/customers/me").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/quotes").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/quotes/*").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/payments/methods", "/api/v1/bookings/*/payment").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/payment-intents", "/api/v1/payment-intents/*/reconcile").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/payment-intents/*").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/bookings/*/cancel", "/api/v1/bookings/*/rating",
                                "/api/v1/bookings/*/replacement", "/api/v1/bookings/*/end-request", "/api/v1/bookings/*/problem").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/bookings/*/driver-location", "/api/v1/bookings/*/driver-image").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/drivers/me/bookings/*/tracking-grant",
                                "/api/v1/drivers/me/bookings/*/tracking-grant/confirm",
                                "/api/v1/drivers/me/bookings/*/tracking-grant/renew",
                                "/api/v1/drivers/me/bookings/*/tracking-grant/revoke").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/drivers/me/bookings/*/location").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/bookings/*/assignment").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/active-booking/customer-contact").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/offers", "/api/v1/drivers/me/offers/*").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/drivers/me/offers/*/decline", "/api/v1/drivers/me/offers/*/accept").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/active-booking", "/api/v1/drivers/me/readiness").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/bookings/*/demo-map-route").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/bookings/history", "/api/v1/drivers/me/bookings/history/*").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/bookings/*/abort",
                                "/api/v1/drivers/me/bookings/*/arrival-start-status").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/drivers/me/bookings/*/arrive", "/api/v1/drivers/me/bookings/*/start", "/api/v1/drivers/me/bookings/*/complete", "/api/v1/drivers/me/bookings/*/abort").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/bookings", "/api/v1/bookings/*").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me", "/api/v1/drivers/me/profile", "/api/v1/drivers/me/profile-image", "/api/v1/drivers/me/vehicles",
                                "/api/v1/drivers/me/active-vehicle", "/api/v1/drivers/me/earnings", "/api/v1/drivers/me/earnings/summary").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/drivers/me/earnings/sandbox",
                                "/api/v1/drivers/me/earnings/sandbox/*").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/drivers/me/presence").hasRole("DRIVER")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/drivers/me/location").hasRole("DRIVER")
                        // Own data only; a signed-in account becomes a driver by completing these.
                        .requestMatchers("/api/v1/driver-registration", "/api/v1/driver-registration/**").authenticated()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/driver/**").hasRole("DRIVER")
                        .anyRequest().denyAll())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> errors.write(
                                response, 401, "UNAUTHENTICATED", "A valid session is required."))
                        .accessDeniedHandler((request, response, exception) -> {
                            if (request.getServletPath().startsWith("/api/v1/admin/") && request.getUserPrincipal() instanceof Authentication user
                                    && user.getPrincipal() instanceof AuthenticatedIdentity identity)
                                log.warn("Security event ADMIN_ACCESS_DENIED account={}", identity.accountId());
                            errors.write(response, 403, exception instanceof CsrfException ? "CSRF_INVALID" : "FORBIDDEN",
                                    "Access is denied.");
                        }))
                .addFilterBefore(new OpaqueTokenAuthenticationFilter(identities, tokens, clock, errors,
                                cookies, cookieTransport), CsrfFilter.class)
                .sessionManagement(sessions -> sessions
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable);
    }
}
