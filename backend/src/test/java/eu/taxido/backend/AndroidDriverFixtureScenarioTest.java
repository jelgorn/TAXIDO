package eu.taxido.backend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.*;

class AndroidDriverFixtureScenarioTest {
    @ParameterizedTest
    @CsvSource({"I21,2", "ACCEPT_RECOVERY,1", "DECLINE_RECOVERY,1"})
    void exactScenarioCountPasses(String name, int count) {
        AndroidDriverDeviceFixture.Scenario.valueOf(name).verifyLosses(count);
    }
    @ParameterizedTest
    @CsvSource({"I21,1", "I21,3", "ACCEPT_RECOVERY,0", "ACCEPT_RECOVERY,2", "DECLINE_RECOVERY,0", "DECLINE_RECOVERY,2"})
    void missingOrExcessLossFails(String name, int count) {
        assertThatThrownBy(() -> AndroidDriverDeviceFixture.Scenario.valueOf(name).verifyLosses(count))
            .isInstanceOf(AssertionError.class);
    }
    @Test void unknownScenarioFailsInsteadOfDerivingAnExpectationFromObservedEvents() {
        assertThatThrownBy(() -> AndroidDriverDeviceFixture.Scenario.valueOf("UNKNOWN"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
