package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Module and layer rules of docs/architecture/backend.md, checked on bytecode; SQL ownership, checked on source text.
 * The exceptions listed here existed when the rules were written. Remove them as they are fixed; do not add to them.
 */
class ModuleBoundaryTest {

    private static final String ROOT = "eu.taxido.backend.";
    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("eu.taxido.backend");

    /** Which module may use which. A new edge is an architecture decision. */
    private static final Map<String, Set<String>> ALLOWED = Map.ofEntries(
            Map.entry("identity", Set.of()),
            Map.entry("customers", Set.of("identity")),
            Map.entry("vehicles", Set.of("identity")),
            Map.entry("pricing", Set.of("identity")),
            Map.entry("drivers", Set.of("identity", "vehicles")),
            Map.entry("bookings", Set.of("identity", "customers", "pricing", "payments", "earnings")),
            Map.entry("payments", Set.of("identity", "customers", "pricing", "bookings")),
            Map.entry("earnings", Set.of("identity", "drivers", "bookings", "payments")),
            Map.entry("operations", Set.of("identity", "customers", "bookings")),
            Map.entry("realtime", Set.of("identity", "bookings", "payments")),
            Map.entry("dispatch", Set.of("identity", "customers", "drivers", "vehicles", "pricing", "bookings",
                    "payments", "earnings", "operations", "realtime")));

    /** Foreign code may use only the application layer. */
    private static final Set<String> FOREIGN_LAYER_EXCEPTIONS = Set.of(
            "realtime.api.RealtimeController -> identity.api",
            "realtime.application.RealtimeReplay -> identity.domain",
            // A repository record passed on by the drivers application service.
            "dispatch.application.DispatchService -> drivers.repository",
            "dispatch.application.GeographicDriverDiscovery -> drivers.repository");

    /** The top-level packages that are not business modules. configuration composes the application. */
    private static final Set<String> SHARED = Set.of("", "configuration", "infrastructure");

    @Test
    void modulesUseOnlyTheAllowedModules() {
        classes().should(dependOnlyAs("respect the allowed module dependencies", dependency -> {
            String from = module(dependency.getOriginClass()), to = module(dependency.getTargetClass());
            return from.equals(to) || SHARED.contains(to) || from.equals("configuration")
                    || ALLOWED.getOrDefault(from, Set.of()).contains(to);
        })).check(MAIN);
        // A package without an entry is a new module and needs one.
        assertThat(MAIN.stream().map(ModuleBoundaryTest::module).filter(name -> !SHARED.contains(name)))
                .containsOnly(ALLOWED.keySet().toArray(String[]::new));
    }

    @Test
    void modulesUseOnlyForeignApplicationLayers() {
        classes().should(dependOnlyAs("use only the application layer of other modules", dependency -> {
            JavaClass origin = dependency.getOriginClass(), target = dependency.getTargetClass();
            String from = module(origin), to = module(target), layer = layer(target);
            return from.equals(to) || SHARED.contains(to) || from.equals("configuration") || layer.equals("application")
                    || FOREIGN_LAYER_EXCEPTIONS.contains(outerName(origin) + " -> " + to + "." + layer);
        })).check(MAIN);
    }

    @Test
    void modulesHaveNoNewCycles() {
        // bookings, payments and earnings call each other through application services today.
        SlicesRuleDefinition.slices().matching("eu.taxido.backend.(*)..").should().beFreeOfCycles()
                .ignoreDependency(inModule("bookings"), inModule("payments"))
                .ignoreDependency(inModule("bookings"), inModule("earnings"))
                .ignoreDependency(inModule("configuration"), DescribedPredicate.alwaysTrue())
                .check(MAIN);
    }

    @Test
    void layersPointInwards() {
        for (ArchRule rule : List.of(
                layerMustNotUse("domain", Set.of("api", "application", "repository", "infrastructure")),
                layerMustNotUse("application", Set.of("api")),
                layerMustNotUse("repository", Set.of("api")))) {
            rule.check(MAIN);
        }
        classes().should(dependOnlyAs("not call repositories from the api layer", dependency ->
                !(layer(dependency.getOriginClass()).equals("api") && layer(dependency.getTargetClass()).equals("repository"))
                        || outerName(dependency.getOriginClass()).equals("payments.api.PaymentController")))
                .check(MAIN);
    }

    @Test
    void bookingAndDispatchAdaptersDoNotTouchPersistence() {
        classes().should(dependOnlyAs("leave persistence to application services", dependency -> {
            JavaClass origin = dependency.getOriginClass();
            String name = dependency.getTargetClass().getSimpleName();
            return !(Set.of("bookings", "dispatch").contains(module(origin))
                    && Set.of("api", "infrastructure").contains(layer(origin))
                    && (name.endsWith("JdbcTemplate") || name.equals("JdbcClient") || name.equals("EntityManager")
                        || layer(dependency.getTargetClass()).equals("repository")));
        })).check(MAIN);
    }

    private static ArchRule layerMustNotUse(String layer, Set<String> forbidden) {
        return classes().should(dependOnlyAs("keep " + layer + " independent of " + forbidden, dependency ->
                !(layer(dependency.getOriginClass()).equals(layer)
                        && module(dependency.getOriginClass()).equals(module(dependency.getTargetClass()))
                        && forbidden.contains(layer(dependency.getTargetClass())))));
    }

    private static ArchCondition<JavaClass> dependOnlyAs(String description,
                                                        java.util.function.Predicate<Dependency> allowed) {
        return new ArchCondition<>(description) {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                for (Dependency dependency : origin.getDirectDependenciesFromSelf()) {
                    if (!allowed.test(dependency)) {
                        events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
                    }
                }
            }
        };
    }

    private static DescribedPredicate<JavaClass> inModule(String name) {
        return DescribedPredicate.describe("in " + name, type -> module(type).equals(name));
    }

    /** "bookings" for eu.taxido.backend.bookings.api; "" for the root package and code outside the application. */
    private static String module(JavaClass type) {
        return segment(type, 0);
    }

    private static String layer(JavaClass type) {
        return segment(type, 1);
    }

    private static String segment(JavaClass type, int index) {
        String name = type.getPackageName();
        if (!name.startsWith(ROOT)) return "";
        String[] parts = name.substring(ROOT.length()).split("\\.");
        return parts.length > index ? parts[index] : "";
    }

    private static String outerName(JavaClass type) {
        return type.getName().substring(ROOT.length()).split("\\$")[0];
    }

    // SQL ownership lives in string literals, which bytecode analysis does not see reliably.

    @Test
    void eachTableFamilyIsNamedOnlyByItsRepository() throws Exception {
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (var file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file), path = file.toString().replace('\\', '/');
                if (!path.contains("/earnings/repository/"))
                    assertThat(source).as(path).doesNotContain("taxido.earning_account", "taxido.earning_commission_policy",
                            "taxido.driver_earning", "taxido.earning_event");
                if (!path.contains("/dispatch/repository/"))
                    assertThat(source).as(path).doesNotContain("taxido.dispatch_offer",
                            "taxido.dispatch_capacity_reservation", "taxido.dispatch_capacity_release_audit");
                if (!path.contains("/bookings/repository/"))
                    assertThat(source).as(path).doesNotContainPattern("(?i)\\btaxido\\.booking(?:\\b|_)");
            }
        }
    }
}
