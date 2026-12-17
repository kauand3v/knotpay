package knotpay.settlement.application;

import java.util.UUID;

public final class TransactionNotFoundException extends RuntimeException {

    public TransactionNotFoundException(UUID id) {
        super("Simulated transaction not found: " + id);
    }
}
