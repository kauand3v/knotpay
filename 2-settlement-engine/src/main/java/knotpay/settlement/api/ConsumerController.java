package knotpay.settlement.api;

import java.util.List;
import java.util.UUID;
import knotpay.settlement.application.ResourceNotFoundException;
import knotpay.settlement.consumer.PayeeTotalsConsumer;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only view of what the simulated receiving system knows. It lags behind the engine by design. */
@RestController
@RequestMapping(path = "/api/v1/consumer", produces = MediaType.APPLICATION_JSON_VALUE)
public class ConsumerController {

    private final PayeeTotalsConsumer consumer;

    public ConsumerController(PayeeTotalsConsumer consumer) {
        this.consumer = consumer;
    }

    @GetMapping("/transactions/{id}")
    public PayeeTotalsConsumer.TransactionView transaction(@PathVariable UUID id) {
        return consumer.view(id).orElseThrow(() -> new ResourceNotFoundException("Transaction view"));
    }

    /** Empty if nothing has settled for this payee. */
    @GetMapping("/payees/{payeeRef}/totals")
    public List<PayeeTotalsConsumer.PayeeTotal> totals(@PathVariable String payeeRef) {
        return consumer.totals(payeeRef);
    }
}
