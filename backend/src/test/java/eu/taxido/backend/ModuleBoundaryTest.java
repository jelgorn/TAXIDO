package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModuleBoundaryTest {

    @Test void earningsOwnTheirSqlAndUseOnlyForeignApplicationBoundaries() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                String source=Files.readString(file),path=file.toString().replace('\\','/');
                if(!path.contains("/earnings/repository/")) assertThat(source).doesNotContain("taxido.earning_account","taxido.earning_commission_policy","taxido.driver_earning","taxido.earning_event");
                if(path.contains("/earnings/") || path.contains("/payments/") || path.contains("/dispatch/")) {
                    for(String module:new String[]{"earnings","bookings","drivers","vehicles","payments","identity"})
                        if(!path.contains("/"+module+"/")) for(String layer:new String[]{"repository","domain","api","infrastructure"})
                            assertThat(source).doesNotContain("eu.taxido.backend."+module+"."+layer);
                }
            }
        }
    }

    @Test void dispatchOnlyUsesForeignApplicationBoundaries() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/dispatch"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                String source=Files.readString(file);
                for(String module:new String[]{"bookings","drivers","vehicles","fleet","identity","customers","pricing","notifications"}) {
                    for(String layer:new String[]{"domain","repository","api","infrastructure"}) assertThat(source).doesNotContain("eu.taxido.backend."+module+"."+layer);
                }
            }
        }
    }
    @Test void notificationsUseForeignApplicationPortsAndOwnTheirSql() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                String source=Files.readString(file),path=file.toString().replace('\\','/');
                if(path.contains("/notifications/")) {
                    assertThat(source).doesNotContain("eu.taxido.backend.dispatch");
                    for(String module:new String[]{"identity","drivers","bookings","fleet","vehicles"})
                        for(String layer:new String[]{"repository","domain","api","infrastructure"})
                            assertThat(source).doesNotContain("eu.taxido.backend."+module+"."+layer);
                }
                if(!path.contains("/notifications/repository/")) assertThat(source).doesNotContain("taxido.mobile_device_registration","taxido.push_event","taxido.push_delivery","taxido.push_pacing");
            }
        }
    }
    @Test void dispatchOwnsItsSqlAndDoesNotCreateReverseDependencies() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                String source=Files.readString(file),path=file.toString().replace('\\','/');
                if(!path.contains("/dispatch/")) assertThat(source).doesNotContain("eu.taxido.backend.dispatch");
                if(!path.contains("/dispatch/repository/")) assertThat(source).doesNotContain("taxido.dispatch_offer","taxido.dispatch_capacity_reservation","taxido.dispatch_capacity_release_audit");
                if(path.contains("/dispatch/api/") || path.contains("/dispatch/infrastructure/")) assertThat(source).doesNotContain("dispatch.repository","JdbcTemplate","EntityManager");
            }
        }
    }

    @Test
    void bookingStateSqlStaysInsideBookingRepositoryAndControllersUseServices() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                String source=Files.readString(file),path=file.toString().replace('\\','/');
                if(!path.contains("/bookings/repository/")) assertThat(source).doesNotContainPattern("(?i)\\btaxido\\.booking(?:\\b|_)");
                if(path.contains("/bookings/api/") || path.contains("/bookings/infrastructure/")) {
                    assertThat(source).doesNotContain("bookings.repository","JdbcTemplate","EntityManager");
                }
            }
        }
    }

    @Test
    void bookingsOnlyUseCustomerPricingAndIdentityApplicationBoundaries() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/bookings"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) assertThat(Files.readString(file))
                    .doesNotContain("eu.taxido.backend.identity.repository","eu.taxido.backend.identity.domain","eu.taxido.backend.identity.api","eu.taxido.backend.identity.infrastructure","eu.taxido.backend.customers.domain","eu.taxido.backend.customers.repository",
                            "eu.taxido.backend.customers.api","eu.taxido.backend.pricing.domain","eu.taxido.backend.pricing.repository",
                            "eu.taxido.backend.pricing.infrastructure","eu.taxido.backend.pricing.api","eu.taxido.backend.drivers","eu.taxido.backend.fleet","eu.taxido.backend.vehicles");
        }
    }
    @Test
    void existingModulesDoNotDependOnBookings() throws Exception {
        for(String module:new String[]{"identity","customers","pricing","drivers","vehicles","fleet"}) {
            try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/"+module))) {
                for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) assertThat(Files.readString(file)).doesNotContain("eu.taxido.backend.bookings");
            }
        }
    }

    @Test
    void pricingOnlyUsesIdentityApplicationAndHasNoBookingDependency() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/pricing"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file)).doesNotContain("eu.taxido.backend.identity.repository","eu.taxido.backend.identity.domain",
                        "eu.taxido.backend.identity.infrastructure","eu.taxido.backend.identity.api","eu.taxido.backend.customers",
                        "eu.taxido.backend.drivers","eu.taxido.backend.vehicles","eu.taxido.backend.fleet","eu.taxido.backend.booking");
            }
        }
    }

    @Test
    void existingDomainsHaveNoReversePricingDependency() throws Exception {
        for(String module:new String[]{"identity","customers","drivers","vehicles","fleet"}) {
            try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/"+module))) {
                for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) assertThat(Files.readString(file)).doesNotContain("eu.taxido.backend.pricing");
            }
        }
    }

    @Test
    void fleetDependsOnlyOnIdentityApplicationAndResourcePort() throws Exception {
        try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/fleet"))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file)).as("Fleet dependency boundary in %s",file)
                        .doesNotContain("eu.taxido.backend.drivers", "eu.taxido.backend.vehicles", "eu.taxido.backend.customers",
                                "eu.taxido.backend.identity.repository", "eu.taxido.backend.identity.domain",
                                "eu.taxido.backend.identity.infrastructure", "eu.taxido.backend.identity.api");
            }
        }
    }

    @Test
    void fleetPersistenceIsOnlyReachedThroughApplicationBoundary() throws Exception {
        for(String module:new String[]{"drivers","vehicles","identity","customers"}) {
            try(var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/"+module))) {
                for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                    var source=Files.readString(file);
                    assertThat(source).doesNotContain("eu.taxido.backend.fleet.repository","eu.taxido.backend.fleet.domain","eu.taxido.backend.fleet.api");
                    if(module.equals("identity")) assertThat(source).doesNotContain("eu.taxido.backend.fleet");
                }
            }
        }
    }

    @Test
    void customersOnlyReferencesIdentityApplicationBoundary() throws Exception {
        try (var files = Files.walk(Path.of("src/main/java/eu/taxido/backend/customers"))) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file)).as("Identity boundary in %s", file)
                        .doesNotContain("eu.taxido.backend.identity.repository", "eu.taxido.backend.identity.domain",
                                "eu.taxido.backend.identity.infrastructure", "eu.taxido.backend.identity.api");
            }
        }
    }

    @Test
    void identityDoesNotDependOnCustomers() throws Exception {
        try (var files = Files.walk(Path.of("src/main/java/eu/taxido/backend/identity"))) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file)).as("No reverse module dependency in %s", file)
                        .doesNotContain("eu.taxido.backend.customers");
            }
        }
    }

    @Test
    void driversOnlyUseOtherModulesApplicationBoundaries() throws Exception {
        try (var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/drivers"))) {
            for (var file:files.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file)).as("Driver module boundary in %s", file)
                        .doesNotContain("eu.taxido.backend.identity.repository", "eu.taxido.backend.identity.domain",
                                "eu.taxido.backend.identity.api", "eu.taxido.backend.identity.infrastructure",
                                "eu.taxido.backend.vehicles.repository", "eu.taxido.backend.vehicles.domain",
                                "eu.taxido.backend.customers");
            }
        }
    }

    @Test
    void vehiclesAndIdentityHaveNoReverseModuleDependencies() throws Exception {
        for (String module: new String[]{"vehicles", "identity"}) {
            try (var files=Files.walk(Path.of("src/main/java/eu/taxido/backend/"+module))) {
                for (var file:files.filter(path -> path.toString().endsWith(".java")).toList()) {
                    assertThat(Files.readString(file)).as("No reverse dependency in %s", file)
                            .doesNotContain("eu.taxido.backend.drivers", "eu.taxido.backend.customers");
                    if (module.equals("vehicles")) {
                        assertThat(Files.readString(file)).doesNotContain("eu.taxido.backend.identity.repository",
                                "eu.taxido.backend.identity.domain", "eu.taxido.backend.identity.api", "eu.taxido.backend.identity.infrastructure");
                    }
                }
            }
        }
    }
}
