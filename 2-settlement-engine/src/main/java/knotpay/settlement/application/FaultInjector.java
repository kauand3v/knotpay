package knotpay.settlement.application;

/**
 * Hook for deterministic fault injection. The production bean does nothing; tests replace it
 * to throw at chosen {@link FaultPoint}s and prove rollback and recovery behaviour.
 */
@FunctionalInterface
public interface FaultInjector {

    void at(FaultPoint point);
}
