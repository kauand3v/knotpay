package knotpay.settlement.application;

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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.domain.TransactionState;
import knotpay.settlement.persistence.StateHistoryEntry;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.simulation.SettlementInstruction;
import knotpay.settlement.simulation.SettlementSimulator;
import knotpay.settlement.simulation.SimulatorOutcome;
import knotpay.settlement.support.PostgresIntegrationTest;
import knotpay.settlement.support.ScriptedFaultInjector.InjectedFault;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SettlementLifecycleIT extends PostgresIntegrationTest {

    @Autowired
    SettlementService service;

    @Autowired
    SettlementSimulator simulator;

    private static List<TransactionState> states(List<StateHistoryEntry> history) {
        return history.stream().map(StateHistoryEntry::toState).toList();
    }

    @Test
    void validTransactionIsPersistedAndSettledWithFullHistory() {
        SubmissionResult r = service.submit(newKey(), command(12_345));
        TransactionRecord t = r.transaction();

        assertThat(r.replayed()).isFalse();
        assertThat(t.status()).isEqualTo(SETTLED);
        assertThat(t.simulated()).isTrue();
        assertThat(t.simulationId()).isNotNull();
        assertThat(t.amountMinor()).isEqualTo(12_345L);
        assertThat(t.currency()).isEqualTo("BRL");
        assertThat(t.version()).isEqualTo(5);
        assertThat(states(repository.history(t.id())))
                .containsExactly(RECEIVED, VALIDATED, ACCEPTED, PROCESSING, SETTLED);
        assertThat(simulatorOutcome(t.id())).isEqualTo("SETTLED");
        assertHistoryConsistent(t.id());
    }

    @Test
    void declinedSettlementIsFailedNotSettled() {
        TransactionRecord t = service.submit(newKey(), command(1_013)).transaction();
        assertThat(t.status()).isEqualTo(FAILED);
        assertThat(t.outcomeReason()).contains("declined");
        assertThat(simulatorOutcome(t.id())).isEqualTo("DECLINED");
        assertHistoryConsistent(t.id());
    }

    @Test
    void policyRejectionIsPersistedAndNeverReachesTheSimulator() {
        TransactionRecord t = service.submit(newKey(),
                new SubmitTransactionCommand("acct_a", "acct_b", 500, "JPY", null)).transaction();
        assertThat(t.status()).isEqualTo(REJECTED);
        assertThat(t.simulationId()).isNull();
        assertThat(states(repository.history(t.id()))).containsExactly(RECEIVED, REJECTED);
        assertThat(countSimulatorRecords(t.id())).isZero();
        assertHistoryConsistent(t.id());
    }

    @Test
    void rejectedTransactionCanNeverSettle() {
        TransactionRecord t = service.submit(newKey(),
                new SubmitTransactionCommand("acct_same", "acct_same", 500, "BRL", null)).transaction();
        assertThat(t.status()).isEqualTo(REJECTED);

        // Redelivered "settle" command is a no-op.
        assertThat(service.completeSettlement(t.id()).status()).isEqualTo(REJECTED);
        // Reconciliation does not touch it.
        assertThat(service.reconcile(t.id()).action()).isEqualTo(ReconciliationAction.NOT_ELIGIBLE);
        // A direct write that bypasses the application is refused by the database.
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE simulated_transaction SET status = 'SETTLED', version = version + 1 WHERE id = ?", t.id()))
                .hasMessageContaining("invalid transition REJECTED -> SETTLED");

        assertThat(repository.findById(t.id()).orElseThrow().status()).isEqualTo(REJECTED);
        assertThat(countSimulatorRecords(t.id())).isZero();
    }

    @Test
    void lostResponseIsNeverReportedAsSettledUntilReconciled() {
        TransactionRecord t = service.submit(newKey(), command(2_077)).transaction();

        // The simulator did execute, but the engine never learned that: unknown, not success.
        assertThat(t.status()).isEqualTo(RECONCILIATION_REQUIRED);
        assertThat(t.status()).isNotEqualTo(SETTLED);
        assertThat(t.status().isTerminal()).isFalse();
        assertThat(simulatorOutcome(t.id())).isEqualTo("SETTLED");

        ReconciliationResult rec = service.reconcile(t.id());
        assertThat(rec.action()).isEqualTo(ReconciliationAction.RESOLVED);
        assertThat(rec.transaction().status()).isEqualTo(SETTLED);
        assertThat(rec.transaction().outcomeReason()).contains("confirmed by reconciliation");
        assertThat(countSimulatorRecords(t.id())).isEqualTo(1);
        assertThat(states(repository.history(t.id())))
                .containsExactly(RECEIVED, VALIDATED, ACCEPTED, PROCESSING, RECONCILIATION_REQUIRED, SETTLED);
        assertHistoryConsistent(t.id());

        // Reconciling again changes nothing.
        assertThat(service.reconcile(t.id()).action()).isEqualTo(ReconciliationAction.NOT_ELIGIBLE);
        assertThat(repository.history(t.id())).hasSize(6);
    }

    @Test
    void timeoutBeforeExecutionIsVoidedAndFencedDuringReconciliation() {
        TransactionRecord t = service.submit(newKey(), command(3_078)).transaction();
        assertThat(t.status()).isEqualTo(RECONCILIATION_REQUIRED);
        assertThat(countSimulatorRecords(t.id())).isZero();

        ReconciliationResult rec = service.reconcile(t.id());
        assertThat(rec.transaction().status()).isEqualTo(FAILED);
        assertThat(rec.transaction().outcomeReason()).contains("voided");
        assertThat(simulatorOutcome(t.id())).isEqualTo("VOIDED");

        // A late or retried settle call for the same simulation id can no longer execute.
        TransactionRecord failed = rec.transaction();
        SimulatorOutcome late = simulator.settle(new SettlementInstruction(
                failed.simulationId(), failed.id(), 3_000, failed.currency()));
        assertThat(late).isEqualTo(SimulatorOutcome.VOIDED);
        assertThat(countSimulatorRecords(t.id())).isEqualTo(1);
        assertHistoryConsistent(t.id());
    }

    @Test
    void unreachableSimulatorDuringReconciliationLeavesTheOutcomeUnknown() {
        TransactionRecord t = service.submit(newKey(), command(4_077)).transaction();
        assertThat(t.status()).isEqualTo(RECONCILIATION_REQUIRED);

        faults.failOnceAt(FaultPoint.BEFORE_RECONCILIATION_LOOKUP);
        ReconciliationResult rec = service.reconcile(t.id());

        assertThat(rec.action()).isEqualTo(ReconciliationAction.STILL_UNKNOWN);
        assertThat(repository.findById(t.id()).orElseThrow().status()).isEqualTo(RECONCILIATION_REQUIRED);
        assertHistoryConsistent(t.id());

        // Once the simulator is reachable again, the true outcome is recorded.
        assertThat(service.reconcile(t.id()).transaction().status()).isEqualTo(SETTLED);
    }

    @Test
    void crashAfterSimulatorResponseLeavesProcessingAndReconciliationRecoversIt() {
        String key = newKey();
        faults.failOnceAt(FaultPoint.AFTER_SIMULATOR_RESPONSE);
        assertThatThrownBy(() -> service.submit(key, command(5_000))).isInstanceOf(InjectedFault.class);

        TransactionRecord stuck = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(stuck.status()).isEqualTo(PROCESSING);
        assertThat(simulatorOutcome(stuck.id())).isEqualTo("SETTLED");
        assertHistoryConsistent(stuck.id());

        // Retrying the request does not settle a second time.
        SubmissionResult replay = service.submit(key, command(5_000));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.transaction().id()).isEqualTo(stuck.id());
        assertThat(countSimulatorRecords(stuck.id())).isEqualTo(1);

        ReconciliationResult rec = service.reconcile(stuck.id());
        assertThat(rec.action()).isEqualTo(ReconciliationAction.RESOLVED);
        assertThat(rec.transaction().status()).isEqualTo(SETTLED);
        assertHistoryConsistent(stuck.id());
    }

    @Test
    void staleProcessingWithoutAnySimulatorRecordGoesToReconciliationNotToAGuess() {
        String key = newKey();
        faults.failOnceAt(FaultPoint.AFTER_SIMULATOR_RESPONSE);
        // ..78 = timeout before execution: the simulator recorded nothing.
        assertThatThrownBy(() -> service.submit(key, command(6_078))).isInstanceOf(InjectedFault.class);
        TransactionRecord stuck = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(stuck.status()).isEqualTo(PROCESSING);

        ReconciliationResult first = service.reconcile(stuck.id());
        assertThat(first.action()).isEqualTo(ReconciliationAction.MARKED_RECONCILIATION_REQUIRED);
        assertThat(first.transaction().status()).isEqualTo(RECONCILIATION_REQUIRED);

        ReconciliationResult second = service.reconcile(stuck.id());
        assertThat(second.transaction().status()).isEqualTo(FAILED);
        assertHistoryConsistent(stuck.id());
    }

    @Test
    void failureWhileRecordingTheOutcomeRollsBackOnlyThatStep() {
        String key = newKey();
        faults.failOnceAt(FaultPoint.BEFORE_OUTCOME_COMMIT);
        assertThatThrownBy(() -> service.submit(key, command(7_000))).isInstanceOf(InjectedFault.class);

        TransactionRecord t = repository.findByIdempotencyKey(key).orElseThrow();
        // Intake committed, outcome transaction rolled back as a unit.
        assertThat(t.status()).isEqualTo(PROCESSING);
        assertThat(repository.history(t.id())).hasSize(4);
        assertHistoryConsistent(t.id());

        // Redelivery completes it exactly once.
        assertThat(service.completeSettlement(t.id()).status()).isEqualTo(SETTLED);
        assertThat(service.completeSettlement(t.id()).status()).isEqualTo(SETTLED);
        assertThat(countSimulatorRecords(t.id())).isEqualTo(1);
        assertThat(repository.history(t.id())).hasSize(5);
        assertHistoryConsistent(t.id());
    }

    @Test
    void duplicateSettleEventsDeliveredConcurrentlyProduceOneSettlement() throws Exception {
        String key = newKey();
        faults.failOnceAt(FaultPoint.AFTER_SIMULATOR_RESPONSE);
        assertThatThrownBy(() -> service.submit(key, command(8_000))).isInstanceOf(InjectedFault.class);
        UUID id = repository.findByIdempotencyKey(key).orElseThrow().id();

        List<TransactionRecord> results = runConcurrently(12, () -> service.completeSettlement(id));

        assertThat(results).allMatch(r -> r.status() == SETTLED);
        assertThat(countSimulatorRecords(id)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM transaction_state_history WHERE transaction_id = ? AND to_state = 'SETTLED'",
                Integer.class, id)).isEqualTo(1);
        assertHistoryConsistent(id);
    }

    @Test
    void concurrentReconciliationResolvesOnce() throws Exception {
        TransactionRecord t = service.submit(newKey(), command(9_077)).transaction();
        assertThat(t.status()).isEqualTo(RECONCILIATION_REQUIRED);

        List<ReconciliationResult> results = runConcurrently(8, () -> service.reconcile(t.id()));

        assertThat(results).filteredOn(r -> r.action() == ReconciliationAction.RESOLVED).hasSize(1);
        assertThat(results).allMatch(r -> r.transaction().status() == SETTLED);
        assertThat(repository.history(t.id())).hasSize(6);
        assertHistoryConsistent(t.id());
    }

    @Test
    void sweepReconcilesPendingTransactions() {
        TransactionRecord lost = service.submit(newKey(), command(10_077)).transaction();
        TransactionRecord timedOut = service.submit(newKey(), command(10_078)).transaction();

        service.reconcilePending();

        assertThat(repository.findById(lost.id()).orElseThrow().status()).isEqualTo(SETTLED);
        assertThat(repository.findById(timedOut.id()).orElseThrow().status()).isEqualTo(FAILED);
    }

    @Test
    void freshProcessingIsNotConsideredStale() {
        String key = newKey();
        faults.failOnceAt(FaultPoint.AFTER_SIMULATOR_RESPONSE);
        assertThatThrownBy(() -> service.submit(key, command(11_000))).isInstanceOf(InjectedFault.class);
        UUID id = repository.findByIdempotencyKey(key).orElseThrow().id();
        assertThat(repository.isProcessingStale(id, java.time.Duration.ofHours(1))).isFalse();
        assertThat(repository.isProcessingStale(id, java.time.Duration.ZERO)).isTrue();
    }

    private static <T> List<T> runConcurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new java.util.ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
