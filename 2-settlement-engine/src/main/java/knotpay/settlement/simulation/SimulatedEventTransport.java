package knotpay.settlement.simulation;

import knotpay.settlement.application.DeliveryException;
import knotpay.settlement.application.EventTransport;
import knotpay.settlement.consumer.PayeeTotalsConsumer;
import knotpay.settlement.domain.StateChangedV1;
import knotpay.settlement.domain.TransactionEvent;
import knotpay.settlement.persistence.ClaimedEvent;
import org.springframework.stereotype.Component;

/**
 * Unreliable network between the engine and the consumer. It runs in-process and never opens a
 * connection. {@link DeliveryScenario} decides what goes wrong.
 */
@Component
public class SimulatedEventTransport implements EventTransport {

    private static final int OUTAGE_ATTEMPTS = 2;

    private final PayeeTotalsConsumer consumer;

    public SimulatedEventTransport(PayeeTotalsConsumer consumer) {
        this.consumer = consumer;
    }

    @Override
    public void deliver(ClaimedEvent claimed) {
        TransactionEvent event = claimed.event();
        boolean firstAttempt = claimed.attempt() == 1 && claimed.replayCount() == 0;
        switch (scenarioOf(event)) {
            case NORMAL -> consumer.handle(event);
            case DUPLICATED -> {
                consumer.handle(event);
                consumer.handle(event);
            }
            case OUT_OF_ORDER -> {
                if (firstAttempt && !StateChangedV1.fromJson(event.payload()).toState().isTerminal()) {
                    throw new DeliveryException("simulated: delivery delayed");
                }
                consumer.handle(event);
            }
            case TEMPORARY_OUTAGE -> {
                if (claimed.replayCount() == 0 && claimed.attempt() <= OUTAGE_ATTEMPTS) {
                    throw new DeliveryException("simulated: consumer unreachable");
                }
                consumer.handle(event);
            }
            case OUTAGE_UNTIL_REPLAY -> {
                if (claimed.replayCount() == 0) {
                    throw new DeliveryException("simulated: consumer unreachable");
                }
                consumer.handle(event);
            }
            case LOST_ACKNOWLEDGEMENT -> {
                consumer.handle(event);
                if (firstAttempt) {
                    throw new DeliveryException("simulated: acknowledgement lost");
                }
            }
            default -> throw new IllegalStateException("no delivery behaviour for " + scenarioOf(event));
        }
    }

    /** Payloads this version cannot read are passed on unchanged; refusing them is the consumer's job. */
    private static DeliveryScenario scenarioOf(TransactionEvent event) {
        try {
            return DeliveryScenario.forAmount(StateChangedV1.fromJson(event.payload()).amountMinor());
        } catch (IllegalArgumentException e) {
            return DeliveryScenario.NORMAL;
        }
    }
}
