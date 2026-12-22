package knotpay.settlement.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import knotpay.settlement.application.EventDispatcher;
import knotpay.settlement.support.PostgresIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Keeps the published {@code openapi.yaml} equal to what the application really does. */
@AutoConfigureMockMvc
class OpenApiContractIT extends PostgresIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Autowired
    EventDispatcher dispatcher;

    private Map<String, Object> spec;

    @BeforeEach
    void loadPublishedDocument() throws Exception {
        String yaml = mvc.perform(get("/openapi.yaml")).andReturn().getResponse().getContentAsString();
        spec = new Yaml().load(yaml);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> child(Map<String, Object> node, String key) {
        assertThat(node).containsKey(key);
        return (Map<String, Object>) node.get(key);
    }

    @Test
    void documentedOperationsAreExactlyTheImplementedOnes() {
        Set<String> documented = new TreeSet<>();
        child(spec, "paths").forEach((path, operations) -> ((Map<?, ?>) operations).keySet()
                .forEach(method -> documented.add(method.toString().toUpperCase(java.util.Locale.ROOT) + " " + path)));
        Set<String> implemented = new TreeSet<>();
        requestMappingHandlerMapping.getHandlerMethods().forEach((info, handler) -> {
            if (handler.getBeanType().getPackageName().startsWith("knotpay")) {
                info.getPathPatternsCondition().getPatternValues().forEach(path -> info.getMethodsCondition()
                        .getMethods().forEach(method -> implemented.add(method + " " + path)));
            }
        });
        assertThat(documented).isEqualTo(implemented).hasSize(13);
    }

    @Test
    void responsesContainExactlyTheDocumentedFields() throws Exception {
        String base = "/api/v1/simulated-transactions";
        String body = """
                {"payerRef":"acct_a","payeeRef":"acct_contract","amountMinor":%d,"currency":"BRL"}""";
        JsonNode mismatch = json(post(base).header("Idempotency-Key", newKey())
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted(1079)));
        JsonNode unknown = json(post(base).header("Idempotency-Key", newKey())
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted(1077)));
        String id = unknown.get("id").asString();
        JsonNode reconciled = json(post(base + "/" + id + "/reconcile"));
        while (dispatcher.dispatchDue() > 0) {
            // deliver everything
        }
        JsonNode run = json(post("/api/v1/reconciliation-runs"));

        assertFields("TransactionResponse", mismatch);
        assertFields("ReconciliationResponse", reconciled);
        assertFields("HistoryItem", json(get(base + "/" + id)).get("history").get(0));
        assertFields("ReconciliationAttempt", json(get(base + "/" + id + "/reconciliation-attempts")).get(0));
        assertFields("EventDeliveryRecord", json(get(base + "/" + id + "/events")).get(0));
        assertFields("TransactionView", json(get("/api/v1/consumer/transactions/" + id)));
        assertFields("PayeeTotal", json(get("/api/v1/consumer/payees/acct_contract/totals")).get(0));
        assertFields("ReconciliationRunResponse", run);
        assertFields("ReconciliationRun", json(get("/api/v1/reconciliation-runs")).get(0));
        assertFields("Total", run.get("run").get("totals").get(0));
        assertFields("Finding", run.get("findings").get(0));
        assertFields("Summary", json(get("/api/v1/operations/summary")));
        assertThat(json(get("/api/v1/events/dead-letters")).isArray()).isTrue();
        assertThat(json(get("/api/v1/reconciliation-runs/" + run.get("run").get("id").asString()))).isEqualTo(run);
        JsonNode problem = json(post("/api/v1/events/" + UUID.randomUUID() + "/replay"));
        assertThat(child(child(child(child(spec, "components"), "schemas"), "Problem"), "properties").keySet())
                .containsAll(problem.propertyNames());
    }

    private JsonNode json(RequestBuilder request) throws Exception {
        return JsonMapper.shared().readTree(mvc.perform(request).andReturn().getResponse().getContentAsString());
    }

    private void assertFields(String schema, JsonNode actual) {
        Set<String> documented = child(child(child(child(spec, "components"), "schemas"), schema), "properties").keySet();
        assertThat(actual.propertyNames()).as(schema).containsExactlyInAnyOrderElementsOf(documented);
    }
}
