package knotpay.settlement.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import knotpay.settlement.application.ReconciliationRunService;
import knotpay.settlement.persistence.ReconciliationRun;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Comparison of engine records with simulator records. */
@RestController
@RequestMapping(path = "/api/v1/reconciliation-runs", produces = MediaType.APPLICATION_JSON_VALUE)
public class ReconciliationRunController {

    static final int FINDING_LIMIT = 1000;
    static final int LIST_LIMIT = 20;

    /** @param findings at most {@value #FINDING_LIMIT}, discrepancies first; the counts are always complete */
    public record Response(ReconciliationRun run, List<ReconciliationRun.Finding> findings) {
    }

    private final ReconciliationRunService service;

    public ReconciliationRunController(ReconciliationRunService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<Response> run() {
        ReconciliationRun run = service.run();
        return ResponseEntity.created(URI.create("/api/v1/reconciliation-runs/" + run.id())).body(response(run));
    }

    @GetMapping
    public List<ReconciliationRun> latest() {
        return service.latest(LIST_LIMIT);
    }

    @GetMapping("/{id}")
    public Response get(@PathVariable UUID id) {
        return response(service.get(id));
    }

    private Response response(ReconciliationRun run) {
        return new Response(run, service.findings(run.id(), FINDING_LIMIT));
    }
}
