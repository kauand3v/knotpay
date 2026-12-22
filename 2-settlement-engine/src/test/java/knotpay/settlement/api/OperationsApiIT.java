package knotpay.settlement.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import knotpay.settlement.application.EventDispatcher;
import knotpay.settlement.application.FaultPoint;
import knotpay.settlement.application.SettlementService;
import knotpay.settlement.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Events, dead letters, reconciliation runs, the summary and health over HTTP. */
@AutoConfigureMockMvc
class OperationsApiIT extends PostgresIntegrationTest {

    private static final String BASE = "/api/v1/simulated-transactions";

    @Autowired
    MockMvc mvc;

    @Autowired
    SettlementService service;

    @Autowired
    EventDispatcher dispatcher;

    @Test
    void deadLetterIsListedReplayedAndThenRefused() throws Exception {
        String payee = newPayee();
        UUID id = service.submit(newKey(), commandFor(payee, 1_024)).transaction().id();
        while (dispatcher.dispatchDue() > 0) {
            // until every attempt is used
        }
        mvc.perform(get(BASE + "/" + id + "/events"))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[4].status", is("DEAD"))).andExpect(jsonPath("$[4].toState", is("SETTLED")));
        mvc.perform(get("/api/v1/events/dead-letters"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].transactionId", hasItem(id.toString())));
        mvc.perform(get("/api/v1/consumer/transactions/" + id)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/consumer/payees/" + payee + "/totals"))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));

        UUID eventId = jdbc.queryForObject(
                "SELECT event_id FROM transaction_event WHERE transaction_id = ? AND sequence_no = 5", UUID.class, id);
        mvc.perform(post("/api/v1/events/" + eventId + "/replay"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status", is("PENDING")))
                .andExpect(jsonPath("$.replayCount", is(1)));
        mvc.perform(post("/api/v1/events/" + eventId + "/replay"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.title", is("Not a dead letter")));
        dispatcher.dispatchDue();
        mvc.perform(get("/api/v1/consumer/payees/" + payee + "/totals"))
                .andExpect(jsonPath("$[0].settledCount", is(1))).andExpect(jsonPath("$[0].settledAmountMinor", is(1024)));
    }

    @Test
    void reconciliationRunIsStoredAndReadable() throws Exception {
        UUID id = service.submit(newKey(), command(1_079)).transaction().id();
        String location = mvc.perform(post("/api/v1/reconciliation-runs"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.run.discrepancyCount", greaterThanOrEqualTo(1)))
                .andReturn().getResponse().getHeader("Location");
        mvc.perform(get(location)).andExpect(status().isOk())
                .andExpect(jsonPath("$.findings[?(@.transactionId == '" + id + "')].finding", hasItem("AMOUNT_MISMATCH")));
        mvc.perform(get("/api/v1/reconciliation-runs")).andExpect(status().isOk());
    }

    @Test
    void summaryListsTransactionsThatNeedAPerson() throws Exception {
        UUID id = service.submit(newKey(), command(1_077)).transaction().id();
        for (int i = 0; i < 8; i++) {
            faults.failOnceAt(FaultPoint.BEFORE_RECONCILIATION_LOOKUP);
            mvc.perform(post(BASE + "/" + id + "/reconcile")).andExpect(jsonPath("$.action", is("STILL_UNKNOWN")));
        }
        mvc.perform(get("/api/v1/operations/summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.transactions.RECONCILIATION_REQUIRED", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.transactions.RECEIVED", is(0)))
                .andExpect(jsonPath("$.eventDeliveries.PENDING", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.needsAttention[*].id", hasItem(id.toString())));
        mvc.perform(get(BASE + "/" + id + "/reconciliation-attempts"))
                .andExpect(jsonPath("$", hasSize(8))).andExpect(jsonPath("$[7].attemptNo", is(8)));
        service.reconcile(id);
    }

    @Test
    void unknownIdsAre404Everywhere() throws Exception {
        String id = UUID.randomUUID().toString();
        for (String path : new String[] {BASE + "/" + id + "/events", BASE + "/" + id + "/reconciliation-attempts",
                "/api/v1/consumer/transactions/" + id, "/api/v1/reconciliation-runs/" + id}) {
            mvc.perform(get(path)).andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        }
        mvc.perform(post(BASE + "/" + id + "/reconcile")).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/events/" + id + "/replay")).andExpect(status().isNotFound());
    }

    /** Before version 1.0 the payment was created first and the client then received 406. */
    @Test
    void unacceptableResponseFormatIsRefusedBeforeAnythingIsWritten() throws Exception {
        String key = newKey();
        mvc.perform(post(BASE).header("Idempotency-Key", key).accept(MediaType.APPLICATION_XML)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"payerRef\":\"a\",\"payeeRef\":\"b\",\"amountMinor\":100,\"currency\":\"BRL\"}"))
                .andExpect(status().isNotAcceptable());
        assertThat(countTransactionsWithKey(key)).isZero();
    }

    @Test
    void onlyHealthIsExposedAndItHidesDetails() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}", org.springframework.test.json.JsonCompareMode.STRICT));
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        for (String endpoint : new String[] {"env", "configprops", "beans", "heapdump", "metrics", "loggers"}) {
            mvc.perform(get("/actuator/" + endpoint)).andExpect(status().isNotFound());
        }
    }
}
