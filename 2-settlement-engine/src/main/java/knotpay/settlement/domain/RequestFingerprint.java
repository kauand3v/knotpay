package knotpay.settlement.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Deterministic SHA-256 fingerprint of the business payload of a submission.
 *
 * <p>Each field is length-prefixed in a fixed order, so different payloads cannot collide by
 * concatenation (for example {@code "ab"+"c"} versus {@code "a"+"bc"}). The format is versioned
 * ({@code v1}) so that a future change of fields does not silently change existing fingerprints.
 * The idempotency key itself is not part of the fingerprint.
 */
public final class RequestFingerprint {

    private static final String VERSION = "knotpay.submit.v1";

    private RequestFingerprint() {
    }

    public static String of(SubmitTransactionCommand c) {
        StringBuilder canonical = new StringBuilder(VERSION);
        append(canonical, c.payerRef());
        append(canonical, c.payeeRef());
        append(canonical, Long.toString(c.amountMinor()));
        append(canonical, c.currency());
        append(canonical, c.reference());
        return sha256Hex(canonical.toString());
    }

    private static void append(StringBuilder sb, String field) {
        if (field == null) {
            sb.append("|-1:");
        } else {
            sb.append('|').append(field.length()).append(':').append(field);
        }
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }
}
