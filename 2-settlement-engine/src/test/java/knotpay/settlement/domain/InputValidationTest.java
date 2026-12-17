package knotpay.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InputValidationTest {

    @Test
    void acceptsWellFormedCommand() {
        SubmitTransactionCommand c = new SubmitTransactionCommand("acct_a", "acct-b", 1, "BRL", "ref 1");
        assertThat(c.amountMinor()).isEqualTo(1);
    }

    @Test
    void reportsEveryViolation() {
        assertThatThrownBy(() -> new SubmitTransactionCommand("bad ref", null, 0, "brl", "\u0000"))
                .isInstanceOfSatisfying(InvalidRequestException.class,
                        e -> assertThat(e.violations()).hasSize(5));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void rejectsNonPositiveAmounts(long amount) {
        assertThatThrownBy(() -> new SubmitTransactionCommand("a", "b", amount, "BRL", null))
                .isInstanceOf(InvalidRequestException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "short", "has space here", "tab\tinside", "éééééééé"})
    void rejectsMalformedIdempotencyKeys(String key) {
        assertThatThrownBy(() -> new IdempotencyKey(key)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsNullAndOverlongIdempotencyKeys() {
        assertThatThrownBy(() -> new IdempotencyKey(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> new IdempotencyKey("k".repeat(129))).isInstanceOf(InvalidRequestException.class);
        assertThat(new IdempotencyKey("k".repeat(128)).value()).hasSize(128);
    }

    @Test
    void policyRejectsUnsupportedCurrencyLimitAndSelfTransfer() {
        SettlementPolicy p = new SettlementPolicy();
        assertThat(p.evaluate(new SubmitTransactionCommand("a", "b", 100, "BRL", null)).accepted()).isTrue();
        assertThat(p.evaluate(new SubmitTransactionCommand("a", "b", 100, "JPY", null)).accepted()).isFalse();
        assertThat(p.evaluate(new SubmitTransactionCommand("a", "b", SettlementPolicy.MAX_AMOUNT_MINOR + 1, "BRL", null))
                .accepted()).isFalse();
        assertThat(p.evaluate(new SubmitTransactionCommand("a", "b", SettlementPolicy.MAX_AMOUNT_MINOR, "BRL", null))
                .accepted()).isTrue();
        assertThat(p.evaluate(new SubmitTransactionCommand("a", "a", 100, "BRL", null)).accepted()).isFalse();
    }
}
