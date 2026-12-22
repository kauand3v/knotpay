package knotpay.settlement.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import knotpay.settlement.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Error responses a developer sees while trying the API. Regression tests for the problem details
 * returned by {@link ApiExceptionHandler}: the API-specific messages must actually reach the client,
 * standard HTTP errors must keep their status (never a generic 500), and no response may echo
 * request data back.
 */
@AutoConfigureMockMvc
class ApiErrorReportingIT extends PostgresIntegrationTest {

    private static final String BASE = "/api/v1/simulated-transactions";

    @Autowired
    MockMvc mvc;

    private static String body(String amount) {
        return """
                {"payerRef":"acct_payer_001","payeeRef":"acct_payee_002","amountMinor":%s,"currency":"BRL"}"""
                .formatted(amount);
    }

    @Test
    void quotedOrFractionalAmountExplainsTheIntegerRule() throws Exception {
        for (String amount : new String[] {"\"2500\"", "10.5", "1e3", "99999999999999999999999"}) {
            String key = newKey();
            mvc.perform(post(BASE).header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content(body(amount)))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.title", is("Malformed request")))
                    .andExpect(jsonPath("$.detail", containsString("amountMinor must be an integer")));
            org.assertj.core.api.Assertions.assertThat(countTransactionsWithKey(key)).isZero();
        }
    }

    @Test
    void unknownFieldIsReportedAsMalformed() throws Exception {
        mvc.perform(post(BASE).header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"payerRef\":\"a\",\"payeeRef\":\"b\",\"amountMinor\":1,\"currency\":\"BRL\","
                                + "\"cardNumber\":\"4111111111111111\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title", is("Malformed request")))
                .andExpect(content().string(not(containsString("4111111111111111"))));
    }

    @Test
    void missingIdempotencyKeyNamesTheHeader() throws Exception {
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body("100")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title", is("Missing header")))
                .andExpect(jsonPath("$.detail", is("Required header is missing: Idempotency-Key")));
    }

    @Test
    void malformedIdDoesNotEchoTheInput() throws Exception {
        mvc.perform(get(BASE + "/not-a-uuid-<script>")
                        .accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title", is("Malformed request")))
                .andExpect(content().string(not(containsString("<script>"))))
                .andExpect(content().string(not(containsString("not-a-uuid"))));
    }

    @Test
    void standardHttpErrorsKeepTheirStatus() throws Exception {
        mvc.perform(post(BASE).header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("amountMinor=100"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(delete(BASE + "/00000000-0000-0000-0000-000000000000"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/v1/no-such-endpoint"))
                .andExpect(status().isNotFound());
    }
}
