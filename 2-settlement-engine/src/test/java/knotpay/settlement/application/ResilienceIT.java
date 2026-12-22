package knotpay.settlement.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import knotpay.settlement.consumer.PayeeTotalsConsumer;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.support.PostgresIntegrationTest;
import knotpay.settlement.support.ScriptedFaultInjector.InjectedFault;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Random mixtures of every failure scenario, duplicated and shuffled requests, injected crashes and
 * parallel workers. Whatever happens on the way, the end state must satisfy the invariants. The seed
 * fixes the requests and faults; the interleaving of threads still varies between runs.
 */
class ResilienceIT extends PostgresIntegrationTest {

    private static final int[] ENDINGS = {0, 13, 21, 22, 23, 24, 25, 77, 78, 79};
    private static final int WORKERS = 6;

    @Autowired
    SettlementService service;

    @Autowired
    EventDispatcher dispatcher;

    @Autowired
    ReconciliationRunService runs;

    @Autowired
    PayeeTotalsConsumer consumer;

    private record Request(String key, long amount) {
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 20261222, 987654321})
    void invariantsHoldAfterChaos(long seed) throws Exception {
        Random random = new Random(seed);
        String payee = newPayee();
        List<Request> distinct = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            distinct.add(new Request(newKey(), (1 + random.nextInt(500)) * 100L + ENDINGS[random.nextInt(ENDINGS.length)]));
        }
        List<Request> requests = new ArrayList<>();
        for (Request r : distinct) {
            requests.addAll(Collections.nCopies(1 + random.nextInt(3), r));
        }
        Collections.shuffle(requests, random);
        List<FaultPoint> crashes = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            crashes.add(FaultPoint.values()[random.nextInt(FaultPoint.values().length)]);
        }

        Map<String, UUID> ids = new ConcurrentHashMap<>();
        AtomicInteger next = new AtomicInteger();
        concurrently(WORKERS, () -> {
            for (int i = next.getAndIncrement(); i < requests.size(); i = next.getAndIncrement()) {
                if (i < crashes.size()) {
                    faults.failOnceAt(crashes.get(i));
                }
                Request r = requests.get(i);
                ignoringCrashes(() -> {
                    UUID id = service.submit(r.key(), commandFor(payee, r.amount())).transaction().id();
                    assertThat(ids.merge(r.key(), id, (a, b) -> a)).as("one id per key").isEqualTo(id);
                });
                ignoringCrashes(dispatcher::dispatchDue);
                if (i % 5 == 0) {
                    ignoringCrashes(service::reconcilePending);
                }
            }
            return null;
        });

        // The faults stop. Clients repeat their requests and the background work catches up.
        faults.reset();
        List<TransactionRecord> finals = new ArrayList<>();
        for (Request r : distinct) {
            UUID id = service.submit(r.key(), commandFor(payee, r.amount())).transaction().id();
            assertThat(ids.getOrDefault(r.key(), id)).isEqualTo(id);
            for (int i = 0; i < 2 && !service.get(id).status().isTerminal(); i++) {
                service.reconcile(id);
            }
            finals.add(service.get(id));
        }
        settleDeliveries();
        for (int i = 0; i < 2; i++) { // a crash can leave dead letters of its own, so replay more than once
            jdbc.queryForList("SELECT event_id FROM event_delivery WHERE status = 'DEAD'", UUID.class)
                    .forEach(dispatcher::replay);
            settleDeliveries();
        }

        long settledCount = 0;
        long settledAmount = 0;
        for (TransactionRecord t : finals) {
            assertThat(t.status().isTerminal()).isTrue();
            assertHistoryConsistent(t.id());
            assertThat(countSimulatorRecords(t.id())).isEqualTo(1);
            boolean executed = "SETTLED".equals(simulatorOutcome(t.id()));
            assertThat(t.status().name()).isEqualTo(executed ? "SETTLED" : "FAILED");
            assertThat(consumer.view(t.id()).orElseThrow().status()).isEqualTo(t.status());
            assertThat(consumer.view(t.id()).orElseThrow().eventsProcessed()).isEqualTo(t.version());
            if (executed) {
                settledCount++;
                settledAmount += t.amountMinor();
            }
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM simulated_transaction WHERE payee_ref = ?", Integer.class, payee))
                .isEqualTo(distinct.size());
        assertThat(consumer.totals(payee)).containsExactly(
                new PayeeTotalsConsumer.PayeeTotal("BRL", settledCount, BigInteger.valueOf(settledAmount)));

        // The only differences between the two sides are the ones the scenario ..79 plants.
        List<UUID> mine = finals.stream().map(TransactionRecord::id).toList();
        assertThat(runs.findings(runs.run().id(), 100_000)).filteredOn(f -> mine.contains(f.transactionId()))
                .allMatch(f -> f.finding().equals("AMOUNT_MISMATCH") && f.engineAmountMinor() % 100 == 79);
    }

    private void settleDeliveries() {
        jdbc.update("UPDATE event_delivery SET lease_until = clock_timestamp() WHERE lease_token IS NOT NULL");
        while (dispatcher.dispatchDue() > 0) {
            // next round
        }
    }

    private static void ignoringCrashes(Runnable action) {
        try {
            action.run();
        } catch (InjectedFault e) {
            // the simulated process died here; the next caller carries on
        }
    }
}
