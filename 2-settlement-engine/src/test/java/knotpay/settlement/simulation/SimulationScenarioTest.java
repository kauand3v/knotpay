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

    @Test
    void misreportedAmountIsSelectedByItsOwnEnding() {
        assertThat(SimulationScenario.forAmount(1079)).isEqualTo(SimulationScenario.MISREPORTED_AMOUNT);
    }

    @Test
    void deliveryScenarioIsSelectedByTheLastTwoDigits() {
        assertThat(DeliveryScenario.forAmount(1000)).isEqualTo(DeliveryScenario.NORMAL);
        assertThat(DeliveryScenario.forAmount(1021)).isEqualTo(DeliveryScenario.DUPLICATED);
        assertThat(DeliveryScenario.forAmount(1022)).isEqualTo(DeliveryScenario.OUT_OF_ORDER);
        assertThat(DeliveryScenario.forAmount(1023)).isEqualTo(DeliveryScenario.TEMPORARY_OUTAGE);
        assertThat(DeliveryScenario.forAmount(1024)).isEqualTo(DeliveryScenario.OUTAGE_UNTIL_REPLAY);
        assertThat(DeliveryScenario.forAmount(1025)).isEqualTo(DeliveryScenario.LOST_ACKNOWLEDGEMENT);
    }
}
