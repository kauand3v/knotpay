package knotpay.settlement.domain;

import static knotpay.settlement.domain.TransactionState.ACCEPTED;
import static knotpay.settlement.domain.TransactionState.FAILED;
import static knotpay.settlement.domain.TransactionState.PROCESSING;
import static knotpay.settlement.domain.TransactionState.RECEIVED;
import static knotpay.settlement.domain.TransactionState.RECONCILIATION_REQUIRED;
import static knotpay.settlement.domain.TransactionState.REJECTED;
import static knotpay.settlement.domain.TransactionState.SETTLED;
import static knotpay.settlement.domain.TransactionState.VALIDATED;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The single source of truth for allowed transaction state transitions.
 *
 * <p>Pure domain code: no database or transport dependencies. The same table is mirrored in the
 * {@code allowed_transition} database table (migration V1) so that PostgreSQL enforces it too;
 * {@code TransactionStateMachineTest} and {@code SchemaInvariantsIT} check that both agree.
 *
 * <pre>
 * RECEIVED                -> VALIDATED | REJECTED
 * VALIDATED               -> ACCEPTED  | REJECTED
 * ACCEPTED                -> PROCESSING
 * PROCESSING              -> SETTLED   | FAILED | RECONCILIATION_REQUIRED
 * RECONCILIATION_REQUIRED -> SETTLED   | FAILED
 * SETTLED, REJECTED, FAILED are terminal.
 * </pre>
 */
public final class TransactionStateMachine {

    private static final Map<TransactionState, Set<TransactionState>> ALLOWED;

    static {
        Map<TransactionState, Set<TransactionState>> m = new EnumMap<>(TransactionState.class);
        m.put(RECEIVED, EnumSet.of(VALIDATED, REJECTED));
        m.put(VALIDATED, EnumSet.of(ACCEPTED, REJECTED));
        m.put(ACCEPTED, EnumSet.of(PROCESSING));
        m.put(PROCESSING, EnumSet.of(SETTLED, FAILED, RECONCILIATION_REQUIRED));
        m.put(RECONCILIATION_REQUIRED, EnumSet.of(SETTLED, FAILED));
        m.put(SETTLED, EnumSet.noneOf(TransactionState.class));
        m.put(REJECTED, EnumSet.noneOf(TransactionState.class));
        m.put(FAILED, EnumSet.noneOf(TransactionState.class));
        for (TransactionState s : TransactionState.values()) {
            if (s.isTerminal() != m.get(s).isEmpty()) {
                throw new IllegalStateException("Terminal flag and transition table disagree for " + s);
            }
        }
        ALLOWED = Collections.unmodifiableMap(m);
    }

    private TransactionStateMachine() {
    }

    /** The state every new transaction starts in. */
    public static TransactionState initialState() {
        return RECEIVED;
    }

    public static boolean canTransition(TransactionState from, TransactionState to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return ALLOWED.get(from).contains(to);
    }

    /**
     * Validates a transition and returns the target state.
     *
     * @throws InvalidStateTransitionException if the transition is not allowed, including any
     *     self-transition such as SETTLED -> SETTLED
     */
    public static TransactionState requireTransition(TransactionState from, TransactionState to) {
        if (!canTransition(from, to)) {
            throw new InvalidStateTransitionException(from, to);
        }
        return to;
    }

    public static Set<TransactionState> allowedTargets(TransactionState from) {
        Objects.requireNonNull(from, "from");
        // Values are EnumSets, so copyOf works even when the set is empty.
        return Collections.unmodifiableSet(EnumSet.copyOf(ALLOWED.get(from)));
    }
}
