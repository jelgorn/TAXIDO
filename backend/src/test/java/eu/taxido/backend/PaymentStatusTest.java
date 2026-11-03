package eu.taxido.backend;

import eu.taxido.backend.payments.domain.PaymentStatus;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentStatusTest {
    @Test void cardCannotSucceedBeforeAuthorizationAndCashCannotAuthorize() {
        assertThat(PaymentStatus.UNSETTLED.permits(PaymentStatus.DEMO_SUCCEEDED,"CARD",false)).isFalse();
        assertThat(PaymentStatus.UNSETTLED.permits(PaymentStatus.DEMO_AUTHORIZED,"CASH",false)).isFalse();
        assertThat(PaymentStatus.UNSETTLED.permits(PaymentStatus.DEMO_AUTHORIZED,"CARD",false)).isTrue();
        assertThat(PaymentStatus.DEMO_AUTHORIZED.permits(PaymentStatus.DEMO_SUCCEEDED,"CARD",true)).isTrue();
    }
    @Test void finalDemoResultCannotBeRewrittenAndNoPaidStateExists() {
        for(var next:PaymentStatus.values())assertThat(PaymentStatus.DEMO_SUCCEEDED.permits(next,"CASH",false)).isFalse();
        assertThat(java.util.Arrays.stream(PaymentStatus.values()).map(Enum::name)).doesNotContain("PAID");
        assertThat(PaymentStatus.UNKNOWN.permits(PaymentStatus.UNSETTLED,"CARD",false)).isFalse();
    }
}
