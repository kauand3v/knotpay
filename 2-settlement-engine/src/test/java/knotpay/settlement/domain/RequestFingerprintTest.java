package knotpay.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestFingerprintTest {

    private static SubmitTransactionCommand cmd(String payer, String payee, long amount, String currency, String ref) {
        return new SubmitTransactionCommand(payer, payee, amount, currency, ref);
    }

    @Test
    void isDeterministicAndHex() {
        String a = RequestFingerprint.of(cmd("acct_a", "acct_b", 1000, "BRL", "order-1"));
        String b = RequestFingerprint.of(cmd("acct_a", "acct_b", 1000, "BRL", "order-1"));
        assertThat(a).isEqualTo(b).matches("^[0-9a-f]{64}$");
    }

    @Test
    void changesWhenAnyFieldChanges() {
        String base = RequestFingerprint.of(cmd("acct_a", "acct_b", 1000, "BRL", "order-1"));
        assertThat(RequestFingerprint.of(cmd("acct_x", "acct_b", 1000, "BRL", "order-1"))).isNotEqualTo(base);
        assertThat(RequestFingerprint.of(cmd("acct_a", "acct_x", 1000, "BRL", "order-1"))).isNotEqualTo(base);
        assertThat(RequestFingerprint.of(cmd("acct_a", "acct_b", 1001, "BRL", "order-1"))).isNotEqualTo(base);
        assertThat(RequestFingerprint.of(cmd("acct_a", "acct_b", 1000, "USD", "order-1"))).isNotEqualTo(base);
        assertThat(RequestFingerprint.of(cmd("acct_a", "acct_b", 1000, "BRL", "order-2"))).isNotEqualTo(base);
        assertThat(RequestFingerprint.of(cmd("acct_a", "acct_b", 1000, "BRL", null))).isNotEqualTo(base);
    }

    @Test
    void fieldBoundariesCannotBeShifted() {
        assertThat(RequestFingerprint.of(cmd("ab", "c", 1, "BRL", null)))
                .isNotEqualTo(RequestFingerprint.of(cmd("a", "bc", 1, "BRL", null)));
    }

    @Test
    void absentReferenceDiffersFromAnyPresentReference() {
        assertThat(RequestFingerprint.of(cmd("a", "b", 1, "BRL", null)))
                .isNotEqualTo(RequestFingerprint.of(cmd("a", "b", 1, "BRL", "-1:")));
    }
}
