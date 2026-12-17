package knotpay.settlement.domain;

/** Result of applying {@link SettlementPolicy} to a received transaction. */
public record PolicyDecision(boolean accepted, String rejectionReason) {

    public static PolicyDecision accept() {
        return new PolicyDecision(true, null);
    }

    public static PolicyDecision reject(String reason) {
        return new PolicyDecision(false, reason);
    }
}
