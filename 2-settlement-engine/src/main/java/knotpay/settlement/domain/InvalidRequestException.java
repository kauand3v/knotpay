package knotpay.settlement.domain;

import java.util.List;

/**
 * Raised when external input is malformed. Thrown before anything is persisted, so a malformed
 * request never creates a transaction or consumes an idempotency key.
 */
public final class InvalidRequestException extends RuntimeException {

    private final List<String> violations;

    public InvalidRequestException(List<String> violations) {
        super("Invalid request: " + String.join("; ", violations));
        this.violations = List.copyOf(violations);
    }

    public List<String> violations() {
        return violations;
    }
}
