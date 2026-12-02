package eu.taxido.backend.identity.api;

import eu.taxido.backend.earnings.application.EarningsSummary;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.payments.application.PaymentIntentView;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RestCompatibilityTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withInitializer(application -> {
                try {
                    var yaml = new ClassPathResource("application.yaml");
                    new YamlPropertySourceLoader().load("rest-wire", yaml)
                            .forEach(application.getEnvironment().getPropertySources()::addLast);
                } catch (java.io.IOException error) {
                    throw new UncheckedIOException(error);
                }
            });

    @Test
    void productionResponsesMatchSharedFixtures() {
        context.run(application -> {
            var mapper = application.getBean(JsonMapper.class);
            assertWire(mapper, "identity", new IdentityController.MeResponse(
                    UUID.fromString("10000000-0000-4000-8000-000000000001"),
                    "customer@example.test", Set.of(AccountRole.CUSTOMER)));
            assertWire(mapper, "driver-earnings", new EarningsSummary("EUR", 1, new BigDecimal("10.00"),
                    new BigDecimal("1.00"), new BigDecimal("9.00"), new BigDecimal("9.00"), new BigDecimal("0.00")));
            assertWire(mapper, "payment-intent", new PaymentIntentView(
                    UUID.fromString("20000000-0000-4000-8000-000000000001"),
                    UUID.fromString("20000000-0000-4000-8000-000000000002"),
                    "CARD", "GOPAY", new BigDecimal("18.45"), "EUR", "UNKNOWN",
                    Instant.parse("2026-11-26T12:00:00Z"), Instant.parse("2026-11-26T12:15:00Z"),
                    null, null, 2, null, "SANDBOX", null, false));
        });
    }

    private static void assertWire(JsonMapper mapper, String name, Object response) throws Exception {
        var fixture = Files.readString(Path.of("..", "contracts", "fixtures", "rest", name + ".json"));
        assertThat(mapper.readTree(mapper.writeValueAsString(response))).isEqualTo(mapper.readTree(fixture));
    }

    record Command(int count, BigDecimal amount, AccountRole role, boolean active) { }

    @Test
    void requestScalarsRemainTypedAndUnknownPropertiesAreRejected() {
        context.run(application -> {
            var mapper = application.getBean(JsonMapper.class);
            var valid = """
                    {"count":1,"amount":12.5,"role":"CUSTOMER","active":true}
                    """;
            assertThat(mapper.readValue(valid, Command.class))
                    .isEqualTo(new Command(1, new BigDecimal("12.5"), AccountRole.CUSTOMER, true));
            for (String invalid : new String[] {
                    valid.replace(":1,", ":1.5,"), valid.replace(":1,", ":\"1\","),
                    valid.replace("12.5", "\"12.5\""), valid.replace("\"CUSTOMER\"", "0"),
                    valid.replace("\"CUSTOMER\"", "\"OPERATOR\""), valid.replace("true", "\"true\""),
                    valid.replace("}", ",\"metadata\":{}}"), "{"
            }) {
                assertThatThrownBy(() -> mapper.readValue(invalid, Command.class)).isInstanceOf(JacksonException.class);
            }
            assertThatThrownBy(() -> mapper.readValue("""
                    {"email":"customer@example.test","password":"fixture-password","resumeVerification":"true"}
                    """, IdentityController.LoginRequest.class)).isInstanceOf(DatabindException.class);
        });
    }
}
