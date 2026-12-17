package knotpay.settlement.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SimulationScenarioTest {

    @Test
    void scenarioIsSelectedByLastTwoDigits() {
        assertThat(SimulationScenario.forAmount(1000)).isEqualTo(SimulationScenario.SETTLE);
        assertThat(SimulationScenario.forAmount(1013)).isEqualTo(SimulationScenario.DECLINE);
        assertThat(SimulationScenario.forAmount(1077)).isEqualTo(SimulationScenario.LOST_RESPONSE);
        assertThat(SimulationScenario.forAmount(1078)).isEqualTo(SimulationScenario.TIMEOUT_BEFORE_EXECUTION);
        assertThat(SimulationScenario.forAmount(13)).isEqualTo(SimulationScenario.DECLINE);
    }
}
