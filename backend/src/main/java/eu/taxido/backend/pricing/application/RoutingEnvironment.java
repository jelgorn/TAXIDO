package eu.taxido.backend.pricing.application;

import java.util.Arrays;
import java.util.List;
import org.springframework.core.env.Environment;

public final class RoutingEnvironment {
    private RoutingEnvironment() { }

    public static boolean isolatedGoogleFixture(Environment environment, String requiredProfile) {
        var profiles = List.of(environment.getActiveProfiles());
        return profiles.contains(requiredProfile)
                && List.of("local", "test", "demo", "routes-stub").containsAll(profiles);
    }
}
