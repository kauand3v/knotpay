package knotpay.settlement.api;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import knotpay.settlement.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class SimulatedTransactionApiIT extends PostgresIntegrationTest {

    private static final String BASE = "/api/v1/simulated-transactions";

    @Autowired
    MockMvc mvc;

    private static String body(String amount) {
        return """
                {"payerRef":"acct_payer_001","payeeRef":"acct_payee_002","amountMinor":%s,"currency":"BRL","reference":"api test"}"""
                .formatted(amount);
    }

    @Test
    void createReplayConflictAndRead() throws Exception {
        String key = newKey();
        String location = mvc.perform(post(BASE).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body("2500")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.simulated", is(true)))
                .andExpect(jsonPath("$.status", is("SETTLED")))
                .andExpect(jsonPath("$.amountMinor", is(2500)))
                .andExpect(jsonPath("$.currency", is("BRL")))
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(post(BASE).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body("2500")))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"));

        mvc.perform(post(BASE).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body("2501")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title", is("Idempotency key reused with a different payload")));

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history", hasSize(5)))
                .andExpect(jsonPath("$.history[0].toState", is("RECEIVED")))
                .andExpect(jsonPath("$.history[4].toState", is("SETTLED")));
    }

    @Test
    void unknownOutcomeIsReportedAsReconciliationRequiredAndCanBeReconciled() throws Exception {
        String response = mvc.perform(post(BASE).header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON).content(body("4077")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("RECONCILIATION_REQUIRED")))
                .andExpect(jsonPath("$.terminal", is(false)))
                .andReturn().getResponse().getContentAsString();
        String id = response.replaceAll("(?s).*\"id\":\"([0-9a-f-]{36})\".*", "$1");

        mvc.perform(post(BASE + "/" + id + "/reconcile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action", is("RESOLVED")))
                .andExpect(jsonPath("$.transaction.status", is("SETTLED")));
    }

    @Test
    void malformedRequestsAreRejectedWithoutPersisting() throws Exception {
        String key = newKey();
        // Fractional minor units are never truncated into an amount.
        mvc.perform(post(BASE).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body("10.5")))
                .andExpect(status().isBadRequest());
        // Quoted numbers are not coerced into an amount.
        mvc.perform(post(BASE).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body("\"2500\"")))
                .andExpect(status().isBadRequest());
        // Unknown fields are refused.
        mvc.perform(post(BASE).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"payerRef\":\"a\",\"payeeRef\":\"b\",\"amountMinor\":1,\"currency\":\"BRL\",\"cardNumber\":\"x\"}"))
                .andExpect(status().isBadRequest());
        // Missing key.
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body("100")))
                .andExpect(status().isBadRequest());
        // Validation errors are listed.
        mvc.perform(post(BASE).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body("-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.violations", hasSize(1)));

        org.assertj.core.api.Assertions.assertThat(countTransactionsWithKey(key)).isZero();
    }

    @Test
    void unknownTransactionIs404() throws Exception {
        mvc.perform(get(BASE + "/" + UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/not-a-uuid")).andExpect(status().isBadRequest());
    }
}
