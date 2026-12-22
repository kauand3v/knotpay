package knotpay.settlement.application;

import static knotpay.settlement.domain.TransactionState.ACCEPTED;
import static knotpay.settlement.domain.TransactionState.FAILED;
import static knotpay.settlement.domain.TransactionState.PROCESSING;
import static knotpay.settlement.domain.TransactionState.RECONCILIATION_REQUIRED;
import static knotpay.settlement.domain.TransactionState.REJECTED;
import static knotpay.settlement.domain.TransactionState.SETTLED;
import static knotpay.settlement.domain.TransactionState.VALIDATED;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import knotpay.settlement.domain.IdempotencyKey;
import knotpay.settlement.domain.PolicyDecision;
import knotpay.settlement.domain.RequestFingerprint;
import knotpay.settlement.domain.SettlementPolicy;
import knotpay.settlement.domain.StateChangedV1;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.domain.TransactionState;
import knotpay.settlement.domain.TransactionStateMachine;
import knotpay.settlement.persistence.EventRepository;
import knotpay.settlement.persistence.ReconciliationAttempt;
import knotpay.settlement.persistence.ReconciliationAttemptRepository;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.persistence.TransactionRepository;
import knotpay.settlement.simulation.SettlementInstruction;
import knotpay.settlement.simulation.SettlementSimulator;
import knotpay.settlement.simulation.SimulatorOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates the simulated transaction lifecycle.
 *
 * <h2>Transaction boundaries</h2>
 * <ol>
 *   <li><b>Intake</b> (one database transaction): insert RECEIVED under the unique idempotency
 *       key, apply policy, then VALIDATED &rarr; ACCEPTED &rarr; PROCESSING, or REJECTED. Any
 *       failure rolls the whole intake back, leaving no row and freeing the key.</li>
 *   <li><b>Simulator call</b> (no database transaction held): ask the simulator to settle under
 *       the transaction's simulation id. Any exception means the outcome is unknown.</li>
 *   <li><b>Outcome</b> (one database transaction, row locked with {@code SELECT ... FOR UPDATE}):
 *       record SETTLED, FAILED or RECONCILIATION_REQUIRED, only if the row is still PROCESSING.</li>
 * </ol>
 * Every state change, its history entry and its outbox event are written in the same database
 * transaction, and deferred database constraints reject any commit in which one is missing.
 */
@Service
public class SettlementService {

    static final String ACTOR_API = "api";
    static final String ACTOR_POLICY = "policy";
    static final String ACTOR_ENGINE = "engine";
    static final String ACTOR_RECONCILER = "reconciler";

    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    private final TransactionRepository repository;
    private final EventRepository events;
    private final ReconciliationAttemptRepository attempts;
    private final SettlementSimulator simulator;
    private final FaultInjector faults;
    private final ReconciliationProperties reconciliation;
    private final SettlementPolicy policy = new SettlementPolicy();
    private final TransactionTemplate tx;
    private final TransactionTemplate snapshotRead;

    public SettlementService(TransactionRepository repository, EventRepository events,
                             ReconciliationAttemptRepository attempts, SettlementSimulator simulator,
                             FaultInjector faults, ReconciliationProperties reconciliation,
                             PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.events = events;
        this.attempts = attempts;
        this.simulator = simulator;
        this.faults = faults;
        this.reconciliation = reconciliation;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.snapshotRead = new TransactionTemplate(transactionManager);
        this.snapshotRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotRead.setReadOnly(true);
    }

    // -----------------------------------------------------------------------------------------
    // Submission
    // -----------------------------------------------------------------------------------------

    /**
     * Submits a simulated transaction exactly once per idempotency key.
     *
     * <p>Same key and same payload returns the same transaction (with {@code replayed=true}) and
     * never creates another row or settlement. Same key and a different payload throws
     * {@link IdempotencyConflictException}.
     */
    public SubmissionResult submit(String idempotencyKey, SubmitTransactionCommand command) {
        IdempotencyKey key = new IdempotencyKey(idempotencyKey);
        faults.at(FaultPoint.BEFORE_PERSIST);
        String fingerprint = RequestFingerprint.of(command);

        SubmissionResult intake = tx.execute(status -> intake(key, fingerprint, command));
        if (intake.replayed()) {
            log.info("submission replayed for transaction {} (status {})",
                    intake.transaction().id(), intake.transaction().status());
            return intake;
        }
        TransactionRecord t = intake.transaction();
        if (t.status() == PROCESSING) {
            t = executeSettlement(t);
        }
        log.info("transaction {} submitted, status {}", t.id(), t.status());
        return new SubmissionResult(t, false);
    }

    private SubmissionResult intake(IdempotencyKey key, String fingerprint, SubmitTransactionCommand c) {
        Optional<UUID> inserted = repository.insertReceivedIfAbsent(UUID.randomUUID(), key.value(), fingerprint, c);
        if (inserted.isEmpty()) {
            TransactionRecord existing = repository.findByIdempotencyKey(key.value())
                    .orElseThrow(() -> new IllegalStateException("idempotency key conflict without a row"));
            if (!existing.requestFingerprint().equals(fingerprint)) {
                throw new IdempotencyConflictException();
            }
            return new SubmissionResult(existing, true);
        }
        UUID id = inserted.get();
        TransactionRecord t = load(id);
        record(t, null, "simulated submission received", ACTOR_API);
        faults.at(FaultPoint.AFTER_RECEIVED);

        PolicyDecision decision = policy.evaluate(c);
        if (!decision.accepted()) {
            return new SubmissionResult(transition(t, REJECTED, null, decision.rejectionReason(), ACTOR_POLICY), false);
        }
        t = transition(t, VALIDATED, null, "policy checks passed", ACTOR_POLICY);
        faults.at(FaultPoint.AFTER_VALIDATED);
        t = transition(t, ACCEPTED, null, "accepted for simulated settlement", ACTOR_ENGINE);
        t = transition(t, PROCESSING, UUID.randomUUID(), "simulated settlement started", ACTOR_ENGINE);
        faults.at(FaultPoint.BEFORE_INTAKE_COMMIT);
        return new SubmissionResult(t, false);
    }

    // -----------------------------------------------------------------------------------------
    // Settlement
    // -----------------------------------------------------------------------------------------

    /**
     * (Re)drives settlement of a PROCESSING transaction, e.g. on redelivery of a "settle" event.
     * Safe to call any number of times: the simulator is idempotent per simulation id and the
     * outcome is only recorded while the row is still PROCESSING.
     */
    public TransactionRecord completeSettlement(UUID id) {
        TransactionRecord t = load(id);
        if (t.status() != PROCESSING) {
            return t;
        }
        return executeSettlement(t);
    }

    private TransactionRecord executeSettlement(TransactionRecord t) {
        Optional<SimulatorOutcome> outcome;
        try {
            outcome = Optional.of(simulator.settle(instructionFor(t)));
        } catch (RuntimeException e) {
            // Timeout, lost response, unreachable simulator: we cannot know what happened.
            log.warn("simulated settlement outcome unknown for transaction {} ({})", t.id(), e.getClass().getSimpleName());
            outcome = Optional.empty();
        }
        faults.at(FaultPoint.AFTER_SIMULATOR_RESPONSE);

        Optional<SimulatorOutcome> result = outcome;
        return tx.execute(status -> {
            TransactionRecord current = lock(t.id());
            if (current.status() != PROCESSING) {
                return current; // resolved concurrently by a duplicate call or by reconciliation
            }
            TransactionRecord updated = result
                    .map(o -> applySimulatorOutcome(current, o, ACTOR_ENGINE, ""))
                    .orElseGet(() -> transition(current, RECONCILIATION_REQUIRED, null,
                            "simulated settlement outcome unknown", ACTOR_ENGINE));
            faults.at(FaultPoint.BEFORE_OUTCOME_COMMIT);
            return updated;
        });
    }

    // -----------------------------------------------------------------------------------------
    // Reconciliation
    // -----------------------------------------------------------------------------------------

    /**
     * Attempts to establish the real (simulated) outcome of a transaction whose outcome is unknown.
     *
     * <ul>
     *   <li>RECONCILIATION_REQUIRED: asks the simulator with {@code resolveOrVoid}. SETTLED becomes
     *       SETTLED; DECLINED or VOIDED become FAILED. If the simulator is unreachable nothing changes.</li>
     *   <li>PROCESSING older than {@code processingStaleAfter}: read-only lookup. A known outcome is
     *       recorded; no record means RECONCILIATION_REQUIRED, never an assumed success or failure.</li>
     *   <li>Anything else is not eligible.</li>
     * </ul>
     * Each attempt on an eligible transaction is stored in {@code reconciliation_attempt}.
     */
    public ReconciliationResult reconcile(UUID id) {
        return reconcile(id, ReconciliationInitiator.API);
    }

    private ReconciliationResult reconcile(UUID id, ReconciliationInitiator initiator) {
        TransactionRecord t = load(id);
        if (t.status() == RECONCILIATION_REQUIRED) {
            SimulatorOutcome outcome;
            try {
                faults.at(FaultPoint.BEFORE_RECONCILIATION_LOOKUP);
                outcome = simulator.resolveOrVoid(instructionFor(t));
            } catch (RuntimeException e) {
                log.warn("reconciliation of transaction {}: simulator unreachable ({})", id, e.getClass().getSimpleName());
                String error = e.getClass().getSimpleName();
                return tx.execute(status -> {
                    TransactionRecord current = lock(id);
                    if (current.status() != RECONCILIATION_REQUIRED) {
                        return new ReconciliationResult(current, ReconciliationAction.ALREADY_RESOLVED);
                    }
                    attempts.append(id, ReconciliationAction.STILL_UNKNOWN.name(), initiator.name(), error);
                    return new ReconciliationResult(current, ReconciliationAction.STILL_UNKNOWN);
                });
            }
            return tx.execute(status -> {
                TransactionRecord current = lock(id);
                if (current.status() != RECONCILIATION_REQUIRED) {
                    return new ReconciliationResult(current, ReconciliationAction.ALREADY_RESOLVED);
                }
                attempts.append(id, ReconciliationAction.RESOLVED.name(), initiator.name(), null);
                return new ReconciliationResult(
                        applySimulatorOutcome(current, outcome, ACTOR_RECONCILER, " (confirmed by reconciliation)"),
                        ReconciliationAction.RESOLVED);
            });
        }

        if (t.status() == PROCESSING) {
            if (!repository.isProcessingStale(id, reconciliation.processingStaleAfter())) {
                return new ReconciliationResult(t, ReconciliationAction.NOT_ELIGIBLE);
            }
            Optional<SimulatorOutcome> outcome;
            try {
                faults.at(FaultPoint.BEFORE_RECONCILIATION_LOOKUP);
                outcome = simulator.lookup(t.simulationId());
            } catch (RuntimeException e) {
                log.warn("reconciliation of transaction {}: simulator unreachable ({})", id, e.getClass().getSimpleName());
                outcome = Optional.empty();
            }
            Optional<SimulatorOutcome> found = outcome;
            return tx.execute(status -> {
                TransactionRecord current = lock(id);
                if (current.status() != PROCESSING || current.version() != t.version()) {
                    return new ReconciliationResult(current, ReconciliationAction.ALREADY_RESOLVED);
                }
                if (found.isPresent()) {
                    attempts.append(id, ReconciliationAction.RESOLVED.name(), initiator.name(), null);
                    return new ReconciliationResult(
                            applySimulatorOutcome(current, found.get(), ACTOR_RECONCILER, " (confirmed by reconciliation)"),
                            ReconciliationAction.RESOLVED);
                }
                attempts.append(id, ReconciliationAction.MARKED_RECONCILIATION_REQUIRED.name(), initiator.name(), null);
                return new ReconciliationResult(
                        transition(current, RECONCILIATION_REQUIRED, null,
                                "processing outcome unknown after timeout", ACTOR_RECONCILER),
                        ReconciliationAction.MARKED_RECONCILIATION_REQUIRED);
            });
        }

        return new ReconciliationResult(t, ReconciliationAction.NOT_ELIGIBLE);
    }

    /**
     * Reconciles one batch of due candidates. A failure on one transaction does not stop the batch.
     * Transactions whose earlier attempts failed wait for their backoff, so they cannot crowd out
     * others, and are skipped once the automatic limit is reached.
     */
    public List<ReconciliationResult> reconcilePending() {
        List<ReconciliationResult> results = new ArrayList<>();
        for (UUID id : repository.findReconciliationCandidates(
                reconciliation.processingStaleAfter(), reconciliation.maxAutomaticAttempts(),
                reconciliation.retryBackoff(), reconciliation.maxRetryBackoff(), reconciliation.batchSize())) {
            try {
                results.add(reconcile(id, ReconciliationInitiator.SWEEP));
            } catch (RuntimeException e) {
                log.error("reconciliation of transaction {} failed ({})", id, e.getClass().getSimpleName());
            }
        }
        return results;
    }

    // -----------------------------------------------------------------------------------------
    // Queries
    // -----------------------------------------------------------------------------------------

    public TransactionRecord get(UUID id) {
        return load(id);
    }

    public List<ReconciliationAttempt> reconciliationAttempts(UUID id) {
        load(id);
        return attempts.of(id);
    }

    /** Unknown outcomes that the sweep has given up on. */
    public List<TransactionRecord> needingAttention(int limit) {
        return repository.findNeedingAttention(reconciliation.maxAutomaticAttempts(), limit);
    }

    /**
     * Reads a transaction and its history from one REPEATABLE READ snapshot, so the returned
     * state and version always match the returned history even while transitions are committing.
     */
    public TransactionWithHistory getWithHistory(UUID id) {
        return snapshotRead.execute(status ->
                new TransactionWithHistory(load(id), repository.history(id)));
    }

    // -----------------------------------------------------------------------------------------
    // Internals
    // -----------------------------------------------------------------------------------------

    private TransactionRecord applySimulatorOutcome(TransactionRecord current, SimulatorOutcome outcome,
                                                    String actor, String suffix) {
        return switch (outcome) {
            case SETTLED -> transition(current, SETTLED, null, "simulated settlement executed" + suffix, actor);
            case DECLINED -> transition(current, FAILED, null, "simulated settlement declined" + suffix, actor);
            case VOIDED -> transition(current, FAILED, null,
                    "voided: simulator confirms no settlement was executed" + suffix, actor);
        };
    }

    /**
     * Applies one validated transition: domain check, compare-and-set update, history and event. Must
     * run inside a database transaction so that all of them commit together.
     */
    private TransactionRecord transition(TransactionRecord current, TransactionState to, UUID newSimulationId,
                                         String reason, String actor) {
        TransactionStateMachine.requireTransition(current.status(), to);
        UUID simulationId = newSimulationId != null ? newSimulationId : current.simulationId();
        String outcomeReason = (to.isTerminal() || to == RECONCILIATION_REQUIRED) ? reason : null;
        repository.updateState(current, to, simulationId, outcomeReason);
        TransactionRecord updated = load(current.id());
        record(updated, current.status(), reason, actor);
        return updated;
    }

    /** Appends the history entry and the outbox event for the state {@code t} has just entered. */
    private void record(TransactionRecord t, TransactionState from, String reason, String actor) {
        repository.appendHistory(t.id(), t.version(), from, t.status(), reason, actor);
        events.append(new StateChangedV1(t.simulated(), t.id(), t.version(), from, t.status(), t.payeeRef(),
                t.amountMinor(), t.currency()));
    }

    private SettlementInstruction instructionFor(TransactionRecord t) {
        return new SettlementInstruction(t.simulationId(), t.id(), t.amountMinor(), t.currency());
    }

    private TransactionRecord load(UUID id) {
        return repository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }

    private TransactionRecord lock(UUID id) {
        return repository.lockById(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }
}
