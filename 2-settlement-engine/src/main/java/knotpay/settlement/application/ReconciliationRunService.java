package knotpay.settlement.application;

import java.util.List;
import java.util.UUID;
import knotpay.settlement.persistence.ReconciliationRun;
import knotpay.settlement.persistence.ReconciliationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Compares everything the engine recorded with everything the simulator recorded and stores the
 * result. It reports and never corrects: changing a payment to make two sides agree would destroy the
 * evidence. Every run covers all records and stores its own result, so runs can be repeated freely.
 */
@Service
public class ReconciliationRunService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationRunService.class);

    private final ReconciliationRunRepository repository;
    private final TransactionTemplate snapshot;

    public ReconciliationRunService(ReconciliationRunRepository repository,
                                    PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public ReconciliationRun run() {
        UUID id = UUID.randomUUID();
        ReconciliationRun run = snapshot.execute(status -> {
            repository.execute(id);
            return repository.find(id).orElseThrow();
        });
        log.info("reconciliation run {} compared {} records: {} discrepancies, {} unresolved",
                id, run.comparedCount(), run.discrepancyCount(), run.unresolvedCount());
        return run;
    }

    public ReconciliationRun get(UUID id) {
        return repository.find(id).orElseThrow(() -> new ResourceNotFoundException("Reconciliation run"));
    }

    public List<ReconciliationRun.Finding> findings(UUID runId, int limit) {
        return repository.findings(runId, limit);
    }

    public List<ReconciliationRun> latest(int limit) {
        return repository.latest(limit);
    }
}
