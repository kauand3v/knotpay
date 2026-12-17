package knotpay.settlement.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A validated request to create and settle one simulated transaction.
 *
 * <p>Money is an integer amount of minor units (for example cents) plus an explicit ISO-4217-style
 * currency code. Floating point is never used for amounts.
 *
 * <p>Party references are synthetic identifiers (for example {@code acct_test_001}); they are not
 * real bank accounts, card numbers or Pix keys.
 *
 * <p>Construction performs format validation only. Business rules (supported currency, limits)
 * are applied later by {@link SettlementPolicy} and lead to a persisted REJECTED transaction.
 */
public record SubmitTransactionCommand(
        String payerRef,
        String payeeRef,
        long amountMinor,
        String currency,
        String reference) {

    private static final Pattern PARTY_REF = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final Pattern REFERENCE = Pattern.compile("^[\\x20-\\x7E]{1,140}$");

    public SubmitTransactionCommand {
        List<String> violations = new ArrayList<>();
        if (payerRef == null || !PARTY_REF.matcher(payerRef).matches()) {
            violations.add("payerRef must match [A-Za-z0-9_-]{1,64}");
        }
        if (payeeRef == null || !PARTY_REF.matcher(payeeRef).matches()) {
            violations.add("payeeRef must match [A-Za-z0-9_-]{1,64}");
        }
        if (amountMinor <= 0) {
            violations.add("amountMinor must be a positive integer number of minor units");
        }
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            violations.add("currency must be a three-letter upper-case code, e.g. BRL");
        }
        if (reference != null && !REFERENCE.matcher(reference).matches()) {
            violations.add("reference, when present, must be 1-140 printable ASCII characters");
        }
        if (!violations.isEmpty()) {
            throw new InvalidRequestException(violations);
        }
    }
}
