package knotpay.settlement.application;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodically reconciles stale and unknown-outcome transactions. Off unless {@code knotpay.reconciliation.sweep-enabled=true}. */
@Component
@ConditionalOnBooleanProperty("knotpay.reconciliation.sweep-enabled")
public class ReconciliationSweeper {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationSweeper.class);

    private final SettlementService service;

    public ReconciliationSweeper(SettlementService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${knotpay.reconciliation.sweep-interval:15s}")
    public void sweep() {
        List<ReconciliationResult> results;
        try {
            results = service.reconcilePending();
        } catch (RuntimeException e) {
            log.error("reconciliation sweep failed ({})", e.getClass().getSimpleName());
            return;
        }
        if (!results.isEmpty()) {
            log.info("reconciliation sweep processed {} transaction(s)", results.size());
        }
    }
}
