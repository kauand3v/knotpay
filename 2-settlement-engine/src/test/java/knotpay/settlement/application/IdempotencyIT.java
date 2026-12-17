package knotpay.settlement.application;

import static knotpay.settlement.domain.TransactionState.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import knotpay.settlement.domain.InvalidRequestException;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.support.PostgresIntegrationTest;
import knotpay.settlement.support.ScriptedFaultInjector.InjectedFault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;

class IdempotencyIT extends PostgresIntegrationTest {

    @Autowired
    SettlementService service;

    @Test
    void identicalRequestReturnsTheOriginalResultAndCreatesNothing() {
        String key = newKey();
        SubmissionResult first = service.submit(key, command(1_500));
        SubmissionResult second = service.submit(key, command(1_500));
        SubmissionResult third = service.submit(key, command(1_500));

        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(third.replayed()).isTrue();
        assertThat(second.transaction().id()).isEqualTo(first.transaction().id());
        assertThat(second.transaction().status()).isEqualTo(first.transaction().status()).isEqualTo(SETTLED);
        assertThat(second.transaction().simulationId()).isEqualTo(first.transaction().simulationId());
        assertThat(second.transaction().version()).isEqualTo(first.transaction().version());

        assertThat(countTransactionsWithKey(key)).isEqualTo(1);
        assertThat(countSimulatorRecords(first.transaction().id())).isEqualTo(1);
        assertThat(repository.history(first.transaction().id())).hasSize(5);
    }

    @Test
    void sameKeyWithDifferentPayloadIsAConflictAndChangesNothing() {
        String key = newKey();
        TransactionRecord original = service.submit(key, command(2_000)).transaction();

        assertThatThrownBy(() -> service.submit(key, command(2_001)))
                .isInstanceOf(IdempotencyConflictException.class);
        assertThatThrownBy(() -> service.submit(key,
                new SubmitTransactionCommand("acct_payer_001", "acct_payee_002", 2_000, "USD", "synthetic fixture")))
                .isInstanceOf(IdempotencyConflictException.class);

        TransactionRecord after = repository.findById(original.id()).orElseThrow();
        assertThat(after).isEqualTo(original);
        assertThat(countTransactionsWithKey(key)).isEqualTo(1);
    }

    @Test
    void malformedInputFailsBeforePersistenceAndDoesNotConsumeTheKey() {
        String key = newKey();
        assertThatThrownBy(() -> service.submit(key, new SubmitTransactionCommand("a", "b", -5, "BRL", null)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.submit("bad key", command(100)))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(countTransactionsWithKey(key)).isZero();

        assertThat(service.submit(key, command(100)).replayed()).isFalse();
    }

    @Test
    void injectedFailureBeforePersistenceWritesNothing() {
        String key = newKey();
        faults.failOnceAt(FaultPoint.BEFORE_PERSIST);
        assertThatThrownBy(() -> service.submit(key, command(300))).isInstanceOf(InjectedFault.class);
        assertThat(countTransactionsWithKey(key)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = FaultPoint.class, names = {"AFTER_RECEIVED", "AFTER_VALIDATED", "BEFORE_INTAKE_COMMIT"})
    void failureDuringIntakeRollsBackEverythingAndFreesTheKey(FaultPoint point) {
        String key = newKey();
        long historyBefore = totalHistoryRows();
        faults.failOnceAt(point);

        assertThatThrownBy(() -> service.submit(key, command(400))).isInstanceOf(InjectedFault.class);

        // No transaction, no history, no simulator record: the rollback was complete.
        assertThat(countTransactionsWithKey(key)).isZero();
        assertThat(totalHistoryRows()).isEqualTo(historyBefore);

        // The key was never consumed, so a retry is processed as a first request.
        SubmissionResult retry = service.submit(key, command(400));
        assertThat(retry.replayed()).isFalse();
        assertThat(retry.transaction().status()).isEqualTo(SETTLED);
        assertHistoryConsistent(retry.transaction().id());
    }

    @Test
    void concurrentIdenticalRequestsCreateExactlyOneTransactionAndOneSettlement() throws Exception {
        String key = newKey();
        int threads = 24;

        List<SubmissionResult> results = submitConcurrently(threads, i -> command(5_500), key)
                .stream().map(o -> (SubmissionResult) o).toList();

        Set<UUID> ids = results.stream().map(r -> r.transaction().id()).collect(Collectors.toSet());
        assertThat(ids).hasSize(1);
        assertThat(results).filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(countTransactionsWithKey(key)).isEqualTo(1);

        UUID id = ids.iterator().next();
        assertThat(countSimulatorRecords(id)).isEqualTo(1);
        assertThat(repository.findById(id).orElseThrow().status()).isEqualTo(SETTLED);
        assertThat(repository.history(id)).hasSize(5);
        assertHistoryConsistent(id);
    }

    @Test
    void concurrentConflictingRequestsLetExactlyOnePayloadWin() throws Exception {
        String key = newKey();
        int threads = 16;

        List<Object> outcomes = submitConcurrently(threads, i -> command(6_000 + (i % 2)), key);

        List<SubmissionResult> successes = new ArrayList<>();
        int conflicts = 0;
        for (Object o : outcomes) {
            if (o instanceof SubmissionResult r) {
                successes.add(r);
            } else if (o instanceof IdempotencyConflictException) {
                conflicts++;
            } else {
                throw new AssertionError("unexpected outcome " + o);
            }
        }
        assertThat(countTransactionsWithKey(key)).isEqualTo(1);
        TransactionRecord winner = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(successes).allMatch(r -> r.transaction().id().equals(winner.id()));
        assertThat(successes).allMatch(r -> r.transaction().amountMinor() == winner.amountMinor());
        assertThat(successes).filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(conflicts).isEqualTo(threads / 2);
        assertThat(countSimulatorRecords(winner.id())).isEqualTo(1);
    }

    private long totalHistoryRows() {
        return jdbc.queryForObject("SELECT count(*) FROM transaction_state_history", Long.class);
    }

    /** Returns a SubmissionResult or the thrown exception for each thread. */
    private List<Object> submitConcurrently(int threads, java.util.function.IntFunction<SubmitTransactionCommand> cmd,
                                            String key) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<SubmissionResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return service.submit(key, cmd.apply(n));
                }));
            }
            start.countDown();
            List<Object> out = new ArrayList<>();
            for (Future<SubmissionResult> f : futures) {
                try {
                    out.add(f.get());
                } catch (ExecutionException e) {
                    out.add(e.getCause());
                }
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
