package knotpay.settlement.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.domain.TransactionStateMachine;
import knotpay.settlement.persistence.StateHistoryEntry;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.persistence.TransactionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base class for tests that run against real PostgreSQL. Tagged {@code postgres}. */
@Tag("postgres")
@SpringBootTest(properties = {
        "knotpay.reconciliation.sweep-enabled=false",
        "knotpay.reconciliation.processing-stale-after=0s",
        "knotpay.reconciliation.retry-backoff=0s",
        "knotpay.events.dispatch-enabled=false",
        "knotpay.events.base-backoff=0s"})
@Import(PostgresIntegrationTest.FaultConfig.class)
public abstract class PostgresIntegrationTest {

    @Autowired
    protected ScriptedFaultInjector faults;

    @Autowired
    protected TransactionRepository repository;

    /** Connected as the runtime role {@code knotpay_app}, like the application. */
    @Autowired
    protected JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase db = TestDatabase.get();
        registry.add("spring.datasource.url", db::url);
        registry.add("spring.datasource.username", () -> TestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> TestDatabase.APP_PASSWORD);
        registry.add("spring.flyway.url", db::url);
        registry.add("spring.flyway.user", () -> TestDatabase.MIGRATOR_USER);
        registry.add("spring.flyway.password", () -> TestDatabase.MIGRATOR_PASSWORD);
    }

    @AfterEach
    void disarmFaults() {
        faults.reset();
    }

    protected static String newKey() {
        return "test-" + UUID.randomUUID();
    }

    protected static SubmitTransactionCommand command(long amountMinor) {
        return new SubmitTransactionCommand("acct_payer_001", "acct_payee_002", amountMinor, "BRL", "synthetic fixture");
    }

    /** A payee no other test uses, so that totals can be compared exactly. */
    protected static String newPayee() {
        return "acct_" + UUID.randomUUID();
    }

    protected static SubmitTransactionCommand commandFor(String payee, long amountMinor) {
        return new SubmitTransactionCommand("acct_payer_001", payee, amountMinor, "BRL", null);
    }

    /** Runs the task on all threads at the same moment and returns every result. */
    protected static <T> List<T> concurrently(int threads, Callable<T> task) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    protected int countTransactionsWithKey(String key) {
        return jdbc.queryForObject("SELECT count(*) FROM simulated_transaction WHERE idempotency_key = ?",
                Integer.class, key);
    }

    protected int countSimulatorRecords(UUID transactionId) {
        return jdbc.queryForObject("SELECT count(*) FROM simulator_settlement WHERE transaction_id = ?",
                Integer.class, transactionId);
    }

    protected String simulatorOutcome(UUID transactionId) {
        List<String> outcomes = jdbc.queryForList(
                "SELECT outcome FROM simulator_settlement WHERE transaction_id = ?", String.class, transactionId);
        return outcomes.isEmpty() ? null : outcomes.getFirst();
    }

    /**
     * Asserts that the history is a gap-free chain of allowed transitions starting at creation and
     * ending at the transaction's current state, with one entry per version.
     */
    protected void assertHistoryConsistent(UUID id) {
        TransactionRecord t = repository.findById(id).orElseThrow();
        List<StateHistoryEntry> history = repository.history(id);
        assertThat(history).hasSize(t.version());
        assertThat(history.getFirst().fromState()).isNull();
        assertThat(history.getFirst().toState()).isEqualTo(TransactionStateMachine.initialState());
        for (int i = 0; i < history.size(); i++) {
            StateHistoryEntry e = history.get(i);
            assertThat(e.sequenceNo()).isEqualTo(i + 1);
            if (i > 0) {
                assertThat(e.fromState()).isEqualTo(history.get(i - 1).toState());
                assertThat(TransactionStateMachine.canTransition(e.fromState(), e.toState())).isTrue();
            }
        }
        assertThat(history.getLast().toState()).isEqualTo(t.status());
    }

    @TestConfiguration
    static class FaultConfig {
        @Bean
        @Primary
        ScriptedFaultInjector scriptedFaultInjector() {
            return new ScriptedFaultInjector();
        }
    }
}
