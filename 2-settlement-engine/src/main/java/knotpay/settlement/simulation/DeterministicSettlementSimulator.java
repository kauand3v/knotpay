package knotpay.settlement.simulation;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Settlement simulator backed by the {@code simulator_settlement} table.
 *
 * <p>Writes happen in their own auto-committed statements, outside any engine transaction, which
 * models a separate external system. Idempotency per simulation id comes from the primary key and
 * {@code INSERT ... ON CONFLICT DO NOTHING}; the unique {@code transaction_id} column guarantees at
 * most one simulated settlement record per transaction.
 */
@Component
public class DeterministicSettlementSimulator implements SettlementSimulator {

    private static final Logger log = LoggerFactory.getLogger(DeterministicSettlementSimulator.class);

    private final JdbcTemplate jdbc;

    public DeterministicSettlementSimulator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SimulatorOutcome settle(SettlementInstruction instruction) {
        SimulationScenario scenario = SimulationScenario.forAmount(instruction.amountMinor());
        if (scenario == SimulationScenario.TIMEOUT_BEFORE_EXECUTION) {
            log.info("simulator: timeout before execution for simulation {}", instruction.simulationId());
            throw new SimulatorOutcomeUnknownException("simulated timeout before execution");
        }
        SimulatorOutcome wanted = scenario == SimulationScenario.DECLINE
                ? SimulatorOutcome.DECLINED : SimulatorOutcome.SETTLED;
        SettlementInstruction booked = scenario == SimulationScenario.MISREPORTED_AMOUNT
                ? new SettlementInstruction(instruction.simulationId(), instruction.transactionId(),
                        instruction.amountMinor() + 1, instruction.currency())
                : instruction;
        SimulatorOutcome recorded = recordIfAbsent(booked, wanted,
                scenario == SimulationScenario.DECLINE ? "simulated decline" : "simulated settlement");
        if (scenario == SimulationScenario.LOST_RESPONSE) {
            log.info("simulator: response lost for simulation {}", instruction.simulationId());
            throw new SimulatorOutcomeUnknownException("simulated lost response");
        }
        return recorded;
    }

    @Override
    public Optional<SimulatorOutcome> lookup(UUID simulationId) {
        return jdbc.query("SELECT outcome FROM simulator_settlement WHERE simulation_id = ?",
                (rs, n) -> SimulatorOutcome.valueOf(rs.getString(1)), simulationId).stream().findFirst();
    }

    @Override
    public SimulatorOutcome resolveOrVoid(SettlementInstruction instruction) {
        return recordIfAbsent(instruction, SimulatorOutcome.VOIDED, "voided during reconciliation");
    }

    private SimulatorOutcome recordIfAbsent(SettlementInstruction i, SimulatorOutcome outcome, String detail) {
        jdbc.update("""
                        INSERT INTO simulator_settlement
                            (simulation_id, transaction_id, outcome, amount_minor, currency, detail)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING""",
                i.simulationId(), i.transactionId(), outcome.name(), i.amountMinor(), i.currency(), detail);
        return lookup(i.simulationId()).orElseThrow(() -> new IllegalStateException(
                "simulator: transaction " + i.transactionId()
                        + " already has a settlement record under a different simulation id"));
    }
}
