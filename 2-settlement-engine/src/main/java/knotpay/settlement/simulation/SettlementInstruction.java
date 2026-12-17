package knotpay.settlement.simulation;

import java.util.UUID;

/** What the engine asks the simulator to (pretend to) settle. Carries no real account data. */
public record SettlementInstruction(UUID simulationId, UUID transactionId, long amountMinor, String currency) {
}
