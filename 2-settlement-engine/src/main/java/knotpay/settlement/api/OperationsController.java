package knotpay.settlement.api;

import java.util.List;
import java.util.Map;
import knotpay.settlement.application.SettlementService;
import knotpay.settlement.persistence.OperationsRepository;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** What an operator needs to see first. */
@RestController
@RequestMapping(path = "/api/v1/operations", produces = MediaType.APPLICATION_JSON_VALUE)
public class OperationsController {

    static final int ATTENTION_LIMIT = 100;

    /**
     * @param needsAttention unknown outcomes that automatic reconciliation has given up on, oldest first,
     *     at most {@value #ATTENTION_LIMIT}
     */
    public record Summary(Map<String, Long> transactions, Map<String, Long> eventDeliveries,
                          List<TransactionResponse> needsAttention) {
    }

    private final OperationsRepository repository;
    private final SettlementService service;

    public OperationsController(OperationsRepository repository, SettlementService service) {
        this.repository = repository;
        this.service = service;
    }

    @GetMapping("/summary")
    public Summary summary() {
        return new Summary(repository.transactionsByStatus(), repository.deliveriesByStatus(),
                service.needingAttention(ATTENTION_LIMIT).stream().map(t -> TransactionResponse.of(t, null)).toList());
    }
}
