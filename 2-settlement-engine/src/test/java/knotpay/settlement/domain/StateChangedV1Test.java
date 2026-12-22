package knotpay.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class StateChangedV1Test {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    /** Changing this text means changing the published contract; add a new version instead. */
    private static final String CONTRACT = """
            {"simulated":true,"transactionId":"00000000-0000-0000-0000-000000000001","sequenceNo":5,\
            "fromState":"PROCESSING","toState":"SETTLED","payeeRef":"acct_b","amountMinor":9007199254740993,\
            "currency":"BRL"}""";

    private static final StateChangedV1 EVENT = new StateChangedV1(true, ID, 5, TransactionState.PROCESSING,
            TransactionState.SETTLED, "acct_b", 9_007_199_254_740_993L, "BRL");

    @Test
    void jsonShapeIsStableAndAmountsKeepEveryDigit() {
        assertThat(EVENT.toJson()).isEqualTo(CONTRACT);
        assertThat(StateChangedV1.fromJson(CONTRACT)).isEqualTo(EVENT);
    }

    @Test
    void addedFieldsAreIgnored() {
        assertThat(StateChangedV1.fromJson(CONTRACT.replace("{\"simulated\"", "{\"addedLater\":1,\"simulated\"")))
                .isEqualTo(EVENT);
    }

    @Test
    void unreadableOrIncompletePayloadsAreRefusedWithoutQuotingThem() {
        for (String payload : new String[] {"not json", "{}", "[]", CONTRACT.replace("SETTLED", "PAID"),
                CONTRACT.replace("acct_b", "secret").replace("\"sequenceNo\":5", "\"sequenceNo\":0")}) {
            assertThatThrownBy(() -> StateChangedV1.fromJson(payload))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("secret")
                    .hasNoCause();
        }
    }
}
