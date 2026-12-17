package knotpay.settlement.support;

import java.util.EnumSet;
import java.util.Set;
import knotpay.settlement.application.FaultInjector;
import knotpay.settlement.application.FaultPoint;

/** Test fault injector: throws {@link InjectedFault} once at each armed point. */
public class ScriptedFaultInjector implements FaultInjector {

    private final Set<FaultPoint> armed = EnumSet.noneOf(FaultPoint.class);

    public synchronized void failOnceAt(FaultPoint point) {
        armed.add(point);
    }

    public synchronized void reset() {
        armed.clear();
    }

    @Override
    public synchronized void at(FaultPoint point) {
        if (armed.remove(point)) {
            throw new InjectedFault(point);
        }
    }

    public static final class InjectedFault extends RuntimeException {
        public InjectedFault(FaultPoint point) {
            super("injected fault at " + point);
        }
    }
}
