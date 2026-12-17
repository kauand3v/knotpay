package knotpay.settlement.domain;

import static knotpay.settlement.domain.TransactionState.ACCEPTED;
import static knotpay.settlement.domain.TransactionState.FAILED;
import static knotpay.settlement.domain.TransactionState.PROCESSING;
import static knotpay.settlement.domain.TransactionState.RECEIVED;
import static knotpay.settlement.domain.TransactionState.RECONCILIATION_REQUIRED;
import static knotpay.settlement.domain.TransactionState.REJECTED;
import static knotpay.settlement.domain.TransactionState.SETTLED;
import static knotpay.settlement.domain.TransactionState.VALIDATED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TransactionStateMachineTest {

    /** The specification, written out independently of the implementation. */
    static final Set<List<TransactionState>> ALLOWED = Set.of(
            List.of(RECEIVED, VALIDATED),
            List.of(RECEIVED, REJECTED),
            List.of(VALIDATED, ACCEPTED),
            List.of(VALIDATED, REJECTED),
            List.of(ACCEPTED, PROCESSING),
            List.of(PROCESSING, SETTLED),
            List.of(PROCESSING, FAILED),
            List.of(PROCESSING, RECONCILIATION_REQUIRED),
            List.of(RECONCILIATION_REQUIRED, SETTLED),
            List.of(RECONCILIATION_REQUIRED, FAILED));

    static Stream<Arguments> allPairs() {
        List<Arguments> pairs = new ArrayList<>();
        for (TransactionState from : TransactionState.values()) {
            for (TransactionState to : TransactionState.values()) {
                pairs.add(Arguments.of(from, to));
            }
        }
        return pairs.stream();
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("allPairs")
    void everyPairMatchesTheSpecification(TransactionState from, TransactionState to) {
        boolean expected = ALLOWED.contains(List.of(from, to));
        assertThat(TransactionStateMachine.canTransition(from, to)).isEqualTo(expected);
        if (expected) {
            assertThat(TransactionStateMachine.requireTransition(from, to)).isEqualTo(to);
        } else {
            assertThatThrownBy(() -> TransactionStateMachine.requireTransition(from, to))
                    .isInstanceOf(InvalidStateTransitionException.class)
                    .hasMessageContaining(from + " -> " + to);
        }
    }

    @Test
    void validHappyPathWorks() {
        TransactionState s = TransactionStateMachine.initialState();
        for (TransactionState next : List.of(VALIDATED, ACCEPTED, PROCESSING, SETTLED)) {
            s = TransactionStateMachine.requireTransition(s, next);
        }
        assertThat(s).isEqualTo(SETTLED);
    }

    @Test
    void settledCannotSettleAgainOrBeRewritten() {
        assertThat(TransactionStateMachine.allowedTargets(SETTLED)).isEmpty();
        for (TransactionState to : TransactionState.values()) {
            assertThatThrownBy(() -> TransactionStateMachine.requireTransition(SETTLED, to))
                    .isInstanceOf(InvalidStateTransitionException.class);
        }
    }

    @Test
    void rejectedCanNeverSettle() {
        assertThat(TransactionStateMachine.canTransition(REJECTED, SETTLED)).isFalse();
        assertThat(TransactionStateMachine.allowedTargets(REJECTED)).isEmpty();
    }

    @Test
    void unknownOutcomeGoesToReconciliationAndOnlyReconciliationResolvesIt() {
        assertThat(TransactionStateMachine.canTransition(PROCESSING, RECONCILIATION_REQUIRED)).isTrue();
        assertThat(TransactionStateMachine.allowedTargets(RECONCILIATION_REQUIRED))
                .containsExactlyInAnyOrder(SETTLED, FAILED);
        assertThat(TransactionStateMachine.canTransition(RECONCILIATION_REQUIRED, PROCESSING)).isFalse();
        assertThat(RECONCILIATION_REQUIRED.isTerminal()).isFalse();
    }

    @Test
    void failedIsTerminalAndDistinctFromUnknown() {
        assertThat(FAILED.isTerminal()).isTrue();
        assertThat(TransactionStateMachine.canTransition(FAILED, RECONCILIATION_REQUIRED)).isFalse();
        assertThat(TransactionStateMachine.canTransition(FAILED, SETTLED)).isFalse();
    }

    @Test
    void terminalStatesAreExactlyThoseWithoutExits() {
        for (TransactionState s : TransactionState.values()) {
            assertThat(TransactionStateMachine.allowedTargets(s).isEmpty()).isEqualTo(s.isTerminal());
        }
        assertThat(EnumSet.of(SETTLED, REJECTED, FAILED))
                .allMatch(TransactionState::isTerminal);
    }

    @Test
    void stepsCannotBeSkipped() {
        assertThat(TransactionStateMachine.canTransition(RECEIVED, SETTLED)).isFalse();
        assertThat(TransactionStateMachine.canTransition(RECEIVED, PROCESSING)).isFalse();
        assertThat(TransactionStateMachine.canTransition(ACCEPTED, SETTLED)).isFalse();
        assertThat(TransactionStateMachine.canTransition(ACCEPTED, REJECTED)).isFalse();
    }
}
