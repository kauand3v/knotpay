package knotpay.settlement.application;

import static knotpay.settlement.domain.TransactionState.FAILED;
import static knotpay.settlement.domain.TransactionState.RECONCILIATION_REQUIRED;
import static knotpay.settlement.domain.TransactionState.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import knotpay.settlement.domain.ExponentialBackoff;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.persistence.EventRepository;
import knotpay.settlement.persistence.ReconciliationAttempt;
import knotpay.settlement.persistence.ReconciliationAttemptRepository;
import knotpay.settlement.persistence.ReconciliationRun;
import knotpay.settlement.persistence.ReconciliationRun.Finding;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.simulation.DeterministicSettlementSimulator;
import knotpay.settlement.simulation.SettlementInstruction;
import knotpay.settlement.simulation.SimulatorOutcome;
import knotpay.settlement.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/** Bounded resolution of unknown outcomes, and comparison of both sides' records. */
class ReconciliationIT extends PostgresIntegrationTest {

    @Autowired
    SettlementService service;

    @Autowired
    ReconciliationRunService runs;

    @Autowired
    ReconciliationAttemptRepository attempts;

    @Autowired
    EventRepository events;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionRecord unknown() {
        TransactionRecord t = service.submit(newKey(), command(2_077)).transaction();
        assertThat(t.status()).isEqualTo(RECONCILIATION_REQUIRED);
        return t;
    }

    private void failAttempt(UUID id) {
        faults.failOnceAt(FaultPoint.BEFORE_RECONCILIATION_LOOKUP);
        assertThat(service.reconcile(id).action()).isEqualTo(ReconciliationAction.STILL_UNKNOWN);
    }

    private List<UUID> candidates(int maxFailures, Duration backoff, Duration maxBackoff) {
        return repository.findReconciliationCandidates(Duration.ofHours(1), maxFailures, backoff, maxBackoff, 10_000);
    }

    // --- Attempts ----------------------------------------------------------------------------

    @Test
    void everyAttemptIsStoredAndCannotBeChanged() {
        TransactionRecord t = unknown();
        failAttempt(t.id());
        service.reconcile(t.id());
        service.reconcile(t.id()); // not eligible any more: nothing attempted, nothing stored

        assertThat(service.reconciliationAttempts(t.id()))
                .extracting(ReconciliationAttempt::attemptNo, ReconciliationAttempt::action,
                        ReconciliationAttempt::initiatedBy, ReconciliationAttempt::error)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, "STILL_UNKNOWN", "API", "InjectedFault"),
                        org.assertj.core.groups.Tuple.tuple(2, "RESOLVED", "API", null));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM reconciliation_attempt WHERE transaction_id = ?", t.id()))
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> service.reconciliationAttempts(UUID.randomUUID()))
                .isInstanceOf(TransactionNotFoundException.class);
    }

    @Test
    void concurrentAttemptsStoreOneResolution() throws Exception {
        TransactionRecord t = unknown();
        concurrently(8, () -> service.reconcile(t.id()));
        assertThat(service.reconciliationAttempts(t.id())).hasSize(1);
    }

    @Test
    void failedAttemptsWaitForTheirBackoffAndStopAtTheLimit() {
        TransactionRecord t = unknown();
        Duration hour = Duration.ofHours(1);
        assertThat(candidates(3, hour, hour)).contains(t.id());

        failAttempt(t.id());
        assertThat(candidates(3, hour, hour)).as("backoff not elapsed").doesNotContain(t.id());
        assertThat(candidates(3, Duration.ZERO, Duration.ZERO)).as("no backoff").contains(t.id());

        failAttempt(t.id());
        failAttempt(t.id());
        assertThat(candidates(3, Duration.ZERO, Duration.ZERO)).as("limit reached").doesNotContain(t.id());
        assertThat(repository.findNeedingAttention(3, 10_000)).extracting(TransactionRecord::id).contains(t.id());

        // The automatic limit does not block an operator.
        assertThat(service.reconcile(t.id()).transaction().status()).isEqualTo(SETTLED);
        assertThat(repository.findNeedingAttention(3, 10_000)).extracting(TransactionRecord::id).doesNotContain(t.id());
    }

    @Test
    void sweepGivesUpAfterTheConfiguredLimitAndListsTheTransaction() {
        TransactionRecord t = unknown();
        for (int i = 0; i < 8; i++) {
            failAttempt(t.id());
        }
        service.reconcilePending();
        assertThat(service.get(t.id()).status()).isEqualTo(RECONCILIATION_REQUIRED);
        assertThat(service.needingAttention(10_000)).extracting(TransactionRecord::id).contains(t.id());
        service.reconcile(t.id());
    }

    @Test
    void sqlBackoffEqualsTheJavaFormula() {
        ExponentialBackoff java = new ExponentialBackoff(Duration.ofSeconds(15), Duration.ofMinutes(15));
        for (int failures : new int[] {1, 2, 3, 6, 7, 8, 39, 40, 41, 500}) {
            Double sql = jdbc.queryForObject("SELECT least(? * power(2, least(?, 40) - 1), ?)::float8", Double.class,
                    15.0, failures, 900.0);
            assertThat(sql).as("after %d failures", failures).isEqualTo((double) java.after(failures).toSeconds());
        }
    }

    // --- Late response -----------------------------------------------------------------------

    @Test
    void slowResponseArrivingAfterReconciliationChangesNothing() throws Exception {
        CountDownLatch called = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // The request is on its way for so long that reconciliation voids it first.
        DeterministicSettlementSimulator slow = new DeterministicSettlementSimulator(jdbc) {
            @Override
            public SimulatorOutcome settle(SettlementInstruction instruction) {
                called.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return super.settle(instruction);
            }
        };
        SettlementService slowService = new SettlementService(repository, events, attempts, slow, faults,
                new ReconciliationProperties(Duration.ZERO, 100, false, Duration.ofSeconds(15), 8, Duration.ZERO,
                        Duration.ZERO), transactionManager);
        String key = newKey();
        CompletableFuture<SubmissionResult> submission =
                CompletableFuture.supplyAsync(() -> slowService.submit(key, command(5_000)));
        assertThat(called.await(30, TimeUnit.SECONDS)).isTrue();
        UUID id = repository.findByIdempotencyKey(key).orElseThrow().id();

        assertThat(service.reconcile(id).action()).isEqualTo(ReconciliationAction.MARKED_RECONCILIATION_REQUIRED);
        assertThat(service.reconcile(id).transaction().status()).isEqualTo(FAILED);
        release.countDown();

        assertThat(submission.get(30, TimeUnit.SECONDS).transaction().status()).isEqualTo(FAILED);
        assertThat(simulatorOutcome(id)).isEqualTo("VOIDED");
        assertHistoryConsistent(id);
    }

    // --- Runs --------------------------------------------------------------------------------

    private Finding findingFor(ReconciliationRun run, UUID transactionId) {
        return runs.findings(run.id(), 100_000).stream()
                .filter(f -> f.transactionId().equals(transactionId)).findFirst().orElse(null);
    }

    private void insertSimulatorRecord(UUID simulationId, UUID transactionId, String outcome, long amount, String currency) {
        jdbc.update("""
                INSERT INTO simulator_settlement (simulation_id, transaction_id, outcome, amount_minor, currency)
                VALUES (?, ?, ?, ?, ?)""", simulationId, transactionId, outcome, amount, currency);
    }

    @Test
    void consistentRecordsProduceNoFinding() {
        UUID settled = service.submit(newKey(), command(1_000)).transaction().id();
        UUID declined = service.submit(newKey(), command(1_013)).transaction().id();
        UUID rejected = service.submit(newKey(),
                new SubmitTransactionCommand("acct_a", "acct_b", 500, "JPY", null)).transaction().id();
        UUID voided = service.submit(newKey(), command(1_078)).transaction().id();
        service.reconcile(voided);

        ReconciliationRun run = runs.run();
        for (UUID id : List.of(settled, declined, rejected, voided)) {
            assertThat(findingFor(run, id)).isNull();
        }
        assertThat(run.comparedCount())
                .isEqualTo(run.matchedCount() + run.unresolvedCount() + run.discrepancyCount());
    }

    @Test
    void amountDifferenceIsFoundReportedInTotalsAndNeverCorrected() {
        ReconciliationRun before = runs.run();
        TransactionRecord t = service.submit(newKey(), command(1_079)).transaction();
        assertThat(t.status()).isEqualTo(SETTLED);

        ReconciliationRun run = runs.run();
        assertThat(findingFor(run, t.id())).isEqualTo(new Finding(t.id(), "AMOUNT_MISMATCH", "SETTLED", "SETTLED",
                1_079L, 1_080L, "BRL", "BRL"));
        assertThat(run.discrepancyCount()).isEqualTo(before.discrepancyCount() + 1);
        assertThat(difference(run)).isEqualTo(difference(before) + 1);
        assertThat(run.totals().stream().filter(x -> x.currency().equals("BRL")).findFirst().orElseThrow().isBalanced())
                .isFalse();
        assertThat(service.get(t.id())).isEqualTo(t);

        // A repeated run finds the same again, and the earlier result is unchanged.
        ReconciliationRun again = runs.run();
        assertThat(findingFor(again, t.id())).isEqualTo(findingFor(run, t.id()));
        assertThat(runs.get(run.id())).isEqualTo(run);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM reconciliation_finding WHERE run_id = ?", run.id()))
                .hasMessageContaining("permission denied");
    }

    private static long difference(ReconciliationRun run) {
        return run.totals().stream().filter(t -> t.currency().equals("BRL"))
                .mapToLong(t -> t.simulatorAmountMinor().subtract(t.engineAmountMinor()).longValueExact()).sum();
    }

    @Test
    void recordsMissingOnEitherSideAreFound() {
        UUID orphan = UUID.randomUUID();
        insertSimulatorRecord(UUID.randomUUID(), orphan, "SETTLED", 700, "USD");
        UUID notExecuted = settledWithRecord(null, null, 0, null);

        ReconciliationRun run = runs.run();
        assertThat(findingFor(run, orphan))
                .isEqualTo(new Finding(orphan, "MISSING_IN_ENGINE", null, "SETTLED", null, 700L, null, "USD"));
        assertThat(findingFor(run, notExecuted).finding()).isEqualTo("MISSING_IN_SIMULATOR");
    }

    @Test
    void statusIdentifierAndCurrencyDifferencesAreFound() {
        UUID status = settledWithRecord(null, "DECLINED", 5_000, "BRL");
        UUID identifier = settledWithRecord(UUID.randomUUID(), "SETTLED", 5_000, "BRL");
        UUID currency = settledWithRecord(null, "SETTLED", 5_000, "USD");
        UUID rejected = service.submit(newKey(),
                new SubmitTransactionCommand("acct_a", "acct_b", 500, "JPY", null)).transaction().id();
        insertSimulatorRecord(UUID.randomUUID(), rejected, "SETTLED", 500, "JPY");

        ReconciliationRun run = runs.run();
        assertThat(findingFor(run, status).finding()).isEqualTo("STATUS_MISMATCH");
        assertThat(findingFor(run, identifier).finding()).isEqualTo("IDENTIFIER_MISMATCH");
        assertThat(findingFor(run, currency).finding()).isEqualTo("CURRENCY_MISMATCH");
        assertThat(findingFor(run, rejected).finding()).isEqualTo("STATUS_MISMATCH");
    }

    /**
     * A transaction the engine believes is settled, with whatever the simulator is made to have on
     * record (nothing if {@code outcome} is null).
     */
    private UUID settledWithRecord(UUID otherSimulationId, String outcome, long amount, String currency) {
        SettlementService trusting = new SettlementService(repository, events, attempts,
                new DeterministicSettlementSimulator(jdbc) {
                    @Override
                    public SimulatorOutcome settle(SettlementInstruction i) {
                        if (outcome != null) {
                            insertSimulatorRecord(otherSimulationId != null ? otherSimulationId : i.simulationId(),
                                    i.transactionId(), outcome, amount, currency);
                        }
                        return SimulatorOutcome.SETTLED;
                    }
                }, faults, new ReconciliationProperties(Duration.ZERO, 100, false, Duration.ofSeconds(15), 8,
                        Duration.ZERO, Duration.ZERO), transactionManager);
        return trusting.submit(newKey(), command(5_000)).transaction().id();
    }

    @Test
    void unknownOutcomesAreReportedAsUnresolvedNotAsErrors() {
        TransactionRecord t = unknown();
        ReconciliationRun run = runs.run();
        assertThat(findingFor(run, t.id()).finding()).isEqualTo("UNRESOLVED");
        assertThat(run.unresolvedCount()).isPositive();
        service.reconcile(t.id());
        assertThat(findingFor(runs.run(), t.id())).isNull();
    }

    @Test
    void parallelRunsAreIndependent() throws Exception {
        List<ReconciliationRun> results = concurrently(4, runs::run);
        assertThat(results).extracting(ReconciliationRun::id).doesNotHaveDuplicates();
        assertThat(results).extracting(ReconciliationRun::discrepancyCount).containsOnly(results.getFirst().discrepancyCount());
        assertThatThrownBy(() -> runs.get(UUID.randomUUID())).isInstanceOf(ResourceNotFoundException.class);
    }
}
