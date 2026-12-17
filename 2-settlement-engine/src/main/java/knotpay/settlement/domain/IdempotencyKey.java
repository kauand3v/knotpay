package knotpay.settlement.domain;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Client-supplied key that identifies one logical submission.
 *
 * <p>Restricted to 8-128 visible ASCII characters (no spaces or control characters) so it is safe
 * to store, index and echo back.
 */
public record IdempotencyKey(String value) {

    private static final Pattern FORMAT = Pattern.compile("^[\\x21-\\x7E]{8,128}$");

    public IdempotencyKey {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw new InvalidRequestException(List.of(
                    "Idempotency-Key must be 8-128 visible ASCII characters without spaces"));
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
