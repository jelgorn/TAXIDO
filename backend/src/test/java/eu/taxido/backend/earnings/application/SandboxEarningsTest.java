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
    @CsvSource({"0.10,5.00,0.50,4.50","0.10,8.50,0.85,7.65","0.10,19.99,2.00,17.99",
                "0.10,10.05,1.01,9.04","0.10,0.05,0.01,0.04","0.10,100.00,10.00,90.00",
                "0.05,10.00,0.50,9.50","0.05,13.00,0.65,12.35","0.05,18.00,0.90,17.10",
                "0.05,15.00,0.75,14.25","0.05,10.10,0.51,9.59","0.05,10.09,0.50,9.59"})
    void usesApprovedCommissionAndExactResidual(String rate,String gross,String expectedCommission,String expectedEarning) {
        var amount=new BigDecimal(gross);
        var commission=SandboxCommissionPolicy.commission(amount,new BigDecimal(rate),java.math.RoundingMode.HALF_UP);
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
        assertThat(service.sandboxSummary(null,null).date()).isEqualTo(LocalDate.parse(date));
        verify(repository).sandboxTotals(driver,Instant.parse(start),Instant.parse(end));
        assertThat(Duration.between(Instant.parse(start),Instant.parse(end)).toHours()).isEqualTo(hours);
    }

    @Test void rangeReadsEveryLocalDayOnceAndRefusesMoreThanAMonth() {
        var repository=mock(EarningsRepository.class);
        var drivers=mock(DriverService.class);
        UUID driver=UUID.randomUUID();
        when(drivers.currentApprovedDriver()).thenReturn(Optional.of(driver));
        var service=new EarningsService(repository,null,null,drivers,mock(IdentityAccountAccess.class),
                Clock.fixed(Instant.parse("2026-10-26T12:00:00Z"),ZoneOffset.UTC),null,null);
        var summary=service.sandboxSummary("2026-10-26","2026-10-24");
        assertThat(summary.days()).extracting(SandboxEarningsSummary.Day::date).containsExactly(
                LocalDate.parse("2026-10-24"),LocalDate.parse("2026-10-25"),LocalDate.parse("2026-10-26"));
        // The clock change in between: every day still runs from one local midnight to the next.
        verify(repository).sandboxTotals(driver,Instant.parse("2026-10-24T22:00:00Z"),Instant.parse("2026-10-25T23:00:00Z"));
        assertThat(service.sandboxSummary("2026-10-31","2026-10-01").days()).hasSize(31);
        assertThat(service.sandboxSummary(null,null).days()).isNull();
        for(String[] bad:new String[][]{{"2026-10-31","2026-09-30"},{"2026-10-01","2026-10-02"},{"2026-10-01","yesterday"}})
            assertThatThrownBy(()->service.sandboxSummary(bad[0],bad[1])).isInstanceOf(EarningsException.class);
    }

    @Test void defaultOffAndActivationBoundary() {
        var payments=mock(PaymentService.class);
        var repository=mock(EarningsRepository.class);when(repository.hasSandboxCommissionPolicy((short)2)).thenReturn(true);
        when(payments.sandboxCheckoutEnabled()).thenReturn(true);
        var env=new MockEnvironment();
        Instant start=Instant.parse("2026-11-26T12:00:00Z");
        assertThat(new SandboxCommissionPolicy(env,payments,repository).admits(start)).isFalse();
        env.setProperty("taxido.earnings.sandbox.enabled","true");
        env.setProperty("taxido.earnings.sandbox.activation-at",start.toString());
        env.setProperty("taxido.earnings.sandbox.activation-reference","CONTROLLED_TEST");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments,repository)).isInstanceOf(IllegalArgumentException.class);
        env.setActiveProfiles("local","test");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments,repository)).isInstanceOf(IllegalStateException.class);
        env.setProperty("taxido.earnings.sandbox.policy-version","3");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments,repository)).isInstanceOf(IllegalArgumentException.class);
        env.setProperty("taxido.earnings.sandbox.policy-version","2");
        assertThat(new SandboxCommissionPolicy(env,payments,repository).admits(start.minusNanos(1000))).isFalse();
        assertThat(new SandboxCommissionPolicy(env,payments,repository).admits(start)).isTrue();
        env.setActiveProfiles("local","test","prod");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments,repository)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void stagingRequiresItsOwnSandboxAuthorityEvenDuringDrain() {
        var payments=mock(PaymentService.class);
        var repository=mock(EarningsRepository.class);when(repository.hasSandboxCommissionPolicy((short)2)).thenReturn(true);
        when(payments.sandboxCheckoutEnabled()).thenReturn(true);
        var env=new MockEnvironment();env.setActiveProfiles("staging");
        Instant start=Instant.parse("2026-11-28T12:00:00Z");
        env.setProperty("taxido.earnings.sandbox.enabled","true");
        env.setProperty("taxido.earnings.sandbox.activation-at",start.toString());
        env.setProperty("taxido.earnings.sandbox.activation-reference","FIXTURE_STAGE_EARNINGS");
        env.setProperty("taxido.earnings.sandbox.policy-version","2");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments,repository)).isInstanceOf(IllegalArgumentException.class);
        when(payments.sandboxCheckoutEnabled()).thenReturn(false);
        when(payments.stagingSandboxEnabled()).thenReturn(true);
        assertThat(new SandboxCommissionPolicy(env,payments,repository).admits(start)).isTrue();
        env.setActiveProfiles("staging","test");
        assertThatThrownBy(()->new SandboxCommissionPolicy(env,payments,repository)).isInstanceOf(IllegalArgumentException.class);
    }
}
