package knotpay.settlement.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import knotpay.settlement.application.ReconciliationResult;
import knotpay.settlement.application.SettlementService;
import knotpay.settlement.application.SubmissionResult;
import knotpay.settlement.application.TransactionWithHistory;
import knotpay.settlement.domain.InvalidRequestException;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.persistence.ReconciliationAttempt;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP API for simulated transactions.
 *
 * <ul>
 *   <li>{@code POST /api/v1/simulated-transactions} with header {@code Idempotency-Key}: 201 for a
 *       new transaction, 200 plus {@code Idempotent-Replayed: true} for a repeat, 409 if the key
 *       was used with a different payload, 400 for malformed input.</li>
 *   <li>{@code GET /api/v1/simulated-transactions/{id}}: transaction with its full state history.</li>
 *   <li>{@code POST /api/v1/simulated-transactions/{id}/reconcile}: one reconciliation attempt.</li>
 *   <li>{@code GET /api/v1/simulated-transactions/{id}/reconciliation-attempts}: all attempts so far.</li>
 * </ul>
 */
@RestController
// "produces" makes an unacceptable Accept header fail with 406 before anything is written.
@RequestMapping(path = "/api/v1/simulated-transactions", produces = MediaType.APPLICATION_JSON_VALUE)
public class SimulatedTransactionController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String REPLAYED = "Idempotent-Replayed";

    private final SettlementService service;

    public SimulatedTransactionController(SettlementService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<TransactionResponse> submit(@RequestHeader(IDEMPOTENCY_KEY) String idempotencyKey,
                                                      @RequestBody SubmitTransactionRequest body) {
        SubmissionResult result = service.submit(idempotencyKey, toCommand(body));
        TransactionResponse response = TransactionResponse.of(result.transaction(), null);
        if (result.replayed()) {
            return ResponseEntity.ok().header(REPLAYED, "true").body(response);
        }
        return ResponseEntity.created(URI.create("/api/v1/simulated-transactions/" + response.id()))
                .header(REPLAYED, "false").body(response);
    }

    @GetMapping("/{id}")
    public TransactionResponse get(@PathVariable UUID id) {
        TransactionWithHistory view = service.getWithHistory(id);
        return TransactionResponse.of(view.transaction(), view.history());
    }

    @PostMapping("/{id}/reconcile")
    public ReconciliationResponse reconcile(@PathVariable UUID id) {
        ReconciliationResult result = service.reconcile(id);
        // Re-read state and history together so they come from one snapshot.
        TransactionWithHistory view = service.getWithHistory(id);
        return new ReconciliationResponse(result.action().name(),
                TransactionResponse.of(view.transaction(), view.history()));
    }

    @GetMapping("/{id}/reconciliation-attempts")
    public List<ReconciliationAttempt> reconciliationAttempts(@PathVariable UUID id) {
        return service.reconciliationAttempts(id);
    }

    private static SubmitTransactionCommand toCommand(SubmitTransactionRequest body) {
        if (body == null) {
            throw new InvalidRequestException(List.of("request body is required"));
        }
        if (body.amountMinor() == null) {
            throw new InvalidRequestException(List.of("amountMinor is required"));
        }
        return new SubmitTransactionCommand(body.payerRef(), body.payeeRef(), body.amountMinor(),
                body.currency(), body.reference());
    }
}
