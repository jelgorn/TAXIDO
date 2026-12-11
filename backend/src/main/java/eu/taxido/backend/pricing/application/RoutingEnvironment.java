package eu.taxido.backend.pricing.application;

import java.util.Arrays;
import java.util.List;
import org.springframework.core.env.Environment;

public final class RoutingEnvironment {
    private RoutingEnvironment() { }

    public static boolean liveGoogleLocalDemo(Environment environment) {
        return Arrays.equals(environment.getActiveProfiles(), new String[]{"local"})
                && "127.0.0.1".equals(environment.getProperty("server.address"))
                && "confirm-local-google-demo".equals(environment.getProperty("TAXIDO_LOCAL_GOOGLE_DEMO"));
    }

    public static boolean liveGoogleScopeApproved(Environment environment, String scope) {
        return (liveGoogleLocalDemo(environment)
                && scope.equals(environment.getProperty("TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE")))
                || (List.of("routes-transient", "matrix-transient").contains(scope)
                && Arrays.equals(environment.getActiveProfiles(), new String[]{"staging"})
                && "127.0.0.1".equals(environment.getProperty("server.address"))
                && "routes-matrix-transient".equals(environment.getProperty("TAXIDO_HOSTED_GOOGLE_APPROVED_SCOPE")));
    }

    public static boolean isolatedGoogleFixture(Environment environment, String requiredProfile) {
        var profiles = List.of(environment.getActiveProfiles());
        return profiles.contains(requiredProfile)
                && List.of("local", "test", "demo", "routes-stub").containsAll(profiles);
    }

    public static void requireIsolatedOsrm(Environment environment) {
        var profiles = List.of(environment.getActiveProfiles());
        if (profiles.isEmpty() || !List.of("local", "test", "demo", "routes-stub").containsAll(profiles)
                || !(profiles.contains("local") || profiles.contains("test")) || liveGoogleLocalDemo(environment)) {
            throw new IllegalArgumentException("OSRM requires an isolated local or test runtime.");
        }
    }
}
