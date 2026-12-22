package knotpay.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import knotpay.settlement.support.TestDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts the real application, with its scheduled jobs and HTTP server, on a database of its own. */
@Tag("postgres")
class ApplicationLifecycleIT {

    private final HttpClient http = HttpClient.newHttpClient();

    /** Later settings replace earlier ones; repeating a command-line option would join both values instead. */
    private static ConfigurableApplicationContext start(TestDatabase db, String... overrides) {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("server.port", "0");
        settings.put("spring.datasource.url", db.url());
        settings.put("spring.datasource.password", TestDatabase.APP_PASSWORD);
        settings.put("spring.flyway.url", db.url());
        settings.put("spring.flyway.password", TestDatabase.MIGRATOR_PASSWORD);
        settings.put("knotpay.events.poll-interval", "50ms");
        settings.put("spring.datasource.hikari.connection-timeout", "1000");
        for (String override : overrides) {
            String[] parts = override.split("=", 2);
            settings.put(parts[0], parts[1]);
        }
        return new SpringApplicationBuilder(KnotPaySettlementApplication.class).run(settings.entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }

    private HttpResponse<String> send(ConfigurableApplicationContext app, String method, String path, String body)
            throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                        + app.getEnvironment().getProperty("local.server.port") + path))
                .header("Content-Type", "application/json").header("Idempotency-Key", "lifecycle-key-1")
                .timeout(Duration.ofSeconds(20))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void dataSurvivesARestartAndScheduledDeliveryContinues() throws Exception {
        TestDatabase db = TestDatabase.fresh();
        String body = "{\"payerRef\":\"a\",\"payeeRef\":\"lifecycle\",\"amountMinor\":1000,\"currency\":\"BRL\"}";
        String created;
        try (ConfigurableApplicationContext app = start(db, "knotpay.events.dispatch-enabled=false")) {
            HttpResponse<String> r = send(app, "POST", "/api/v1/simulated-transactions", body);
            assertThat(r.statusCode()).isEqualTo(201);
            created = r.headers().firstValue("Location").orElseThrow();
        } // stopped before any event was delivered
        try (ConfigurableApplicationContext app = start(db)) {
            assertThat(send(app, "POST", "/api/v1/simulated-transactions", body).statusCode()).isEqualTo(200);
            assertThat(send(app, "GET", created, null).body()).contains("\"status\":\"SETTLED\"");
            Instant deadline = Instant.now().plusSeconds(20);
            String totals;
            do {
                Thread.sleep(50);
                totals = send(app, "GET", "/api/v1/consumer/payees/lifecycle/totals", null).body();
            } while (totals.equals("[]") && Instant.now().isBefore(deadline));
            assertThat(totals).isEqualTo("[{\"currency\":\"BRL\",\"settledCount\":1,\"settledAmountMinor\":1000}]");
        }
    }

    @Test
    void databaseOutageIsReportedAndTheApplicationRecovers() throws Exception {
        TestDatabase db = TestDatabase.fresh();
        String body = "{\"payerRef\":\"a\",\"payeeRef\":\"b\",\"amountMinor\":1000,\"currency\":\"BRL\"}";
        try (ConfigurableApplicationContext app = start(db)) {
            assertThat(send(app, "GET", "/actuator/health/readiness", null).statusCode()).isEqualTo(200);
            db.setConnectionsAllowed(false);
            assertThat(send(app, "GET", "/actuator/health/readiness", null).statusCode()).isEqualTo(503);
            assertThat(send(app, "GET", "/actuator/health/liveness", null).statusCode()).isEqualTo(200);
            HttpResponse<String> refused = send(app, "POST", "/api/v1/simulated-transactions", body);
            assertThat(refused.statusCode()).isEqualTo(503);
            assertThat(refused.body()).contains("Database unavailable").doesNotContain("jdbc", "Exception", "knotpay_app");

            db.setConnectionsAllowed(true);
            // The connection pool reconnects by itself, with a short pause between its attempts.
            Instant deadline = Instant.now().plusSeconds(20);
            while (send(app, "GET", "/actuator/health/readiness", null).statusCode() != 200) {
                assertThat(Instant.now()).as("recovery deadline").isBefore(deadline);
                Thread.sleep(50);
            }
            assertThat(send(app, "POST", "/api/v1/simulated-transactions", body).statusCode()).isEqualTo(201);
        }
    }

    @Test
    void wrongPasswordAndInvalidSettingsStopStartup() {
        TestDatabase db = TestDatabase.fresh();
        assertThatThrownBy(() -> start(db, "spring.flyway.password=wrong").close()).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> start(db, "knotpay.events.max-attempts=0").close()).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> start(db, "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
                "spring.flyway.url=jdbc:postgresql://127.0.0.1:1/none").close()).isInstanceOf(Exception.class);
    }

    @Test
    void migrationsNeverRunWithTheRuntimeRole() throws Exception {
        TestDatabase db = TestDatabase.fresh();
        start(db).close();
        try (Connection app = db.connectAsApp(); Statement st = app.createStatement()) {
            assertThatThrownBy(() -> st.execute("CREATE TABLE knotpay.t (i int)")).hasMessageContaining("permission denied");
        }
    }
}
