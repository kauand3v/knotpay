package knotpay.settlement.application;

import org.springframework.stereotype.Component;

/** Production fault injector: never injects anything. */
@Component
public class NoFaultInjector implements FaultInjector {

    @Override
    public void at(FaultPoint point) {
        // intentionally empty
    }
}
