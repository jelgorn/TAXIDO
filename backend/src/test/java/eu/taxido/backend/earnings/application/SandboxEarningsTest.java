package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.time.*;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.earnings.repository.EarningsRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.application.PaymentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SandboxEarningsTest {
    @ParameterizedTest
    @CsvSource({"5.00,0.50,4.50","8.50,0.85,7.65","19.99,2.00,17.99","10.05,1.01,9.04","0.05,0.01,0.04","100.00,10.00,90.00"})
    void usesApprovedCommissionAndExactResidual(String gross,String expectedCommission,String expectedEarning) {
        var amount=new BigDecimal(gross);
        var commission=SandboxCommissionPolicy.commission(amount,SandboxCommissionPolicy.RATE,SandboxCommissionPolicy.ROUNDING);
        assertThat(commission).isEqualTo(new BigDecimal(expectedCommission));
        assertThat(amount.subtract(commission)).isEqualTo(new BigDecimal(expectedEarning));
    }

    @ParameterizedTest
    @CsvSource({"2026-03-29,2026-03-28T23:00:00Z,2026-03-29T22:00:00Z,23",
                "2026-10-25,2026-10-24T22:00:00Z,2026-10-25T23:00:00Z,25",
                "2026-11-26,2026-11-25T23:00:00Z,2026-11-26T23:00:00Z,24"})
    void dayUsesTwoLocalMidnights(String date,String start,String end,long hours) {
        var repository=mock(EarningsRepository.class);
        var drivers=mock(DriverService.class);
        UUID driver=UUID.randomUUID();
        when(drivers.currentApprovedDriver()).thenReturn(Optional.of(driver));
        var service=new EarningsService(repository,null,null,drivers,mock(IdentityAccountAccess.class),
                Clock.fixed(Instant.parse(start),ZoneOffset.UTC),null,null);
        assertThat(service.sandboxSummary(null).date()).isEqualTo(LocalDate.parse(date));
        verify(repository).sandboxTotals(driver,Instant.parse(start),Instant.parse(end));
        assertThat(Duration.between(Instant.parse(start),Instant.parse(end)).toHours()).isEqualTo(hours);
    }

    @Test void defaultOffAndActivationBoundary() {
        var payments=mock(PaymentService.class);
        when(payments.sandboxCheckoutEnabled()).thenReturn(true);
        var env=new MockEnvironment();
        Instant start=Instant.parse("2026-11-26T12:00:00Z");
        assertThat(new SandboxCommissionPolicy(env,payments).admits(start)).isFalse();
        env.setProperty("taxido.earnings.sandbox.enabled","true");
        env.setProperty("taxido.earnings.sandbox.activation-at",start.toString());
        env.setProperty("taxido.earnings.sandbox.activation-reference","CONTROLLED_TEST");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments)).isInstanceOf(IllegalArgumentException.class);
        env.setActiveProfiles("local","test");
        assertThat(new SandboxCommissionPolicy(env,payments).admits(start.minusNanos(1000))).isFalse();
        assertThat(new SandboxCommissionPolicy(env,payments).admits(start)).isTrue();
        env.setActiveProfiles("local","test","prod");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void stagingRequiresItsOwnSandboxAuthorityEvenDuringDrain() {
        var payments=mock(PaymentService.class);
        when(payments.sandboxCheckoutEnabled()).thenReturn(true);
        var env=new MockEnvironment();env.setActiveProfiles("staging");
        Instant start=Instant.parse("2026-11-28T12:00:00Z");
        env.setProperty("taxido.earnings.sandbox.enabled","true");
        env.setProperty("taxido.earnings.sandbox.activation-at",start.toString());
        env.setProperty("taxido.earnings.sandbox.activation-reference","FIXTURE_STAGE_EARNINGS");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments)).isInstanceOf(IllegalArgumentException.class);
        when(payments.sandboxCheckoutEnabled()).thenReturn(false);
        when(payments.stagingSandboxEnabled()).thenReturn(true);
        assertThat(new SandboxCommissionPolicy(env,payments).admits(start)).isTrue();
        env.setActiveProfiles("staging","test");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments)).isInstanceOf(IllegalArgumentException.class);
    }
}
