package tech.kayys.numou.syirkah.application.calculation;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class TransactionalMaterializationUseCaseTest {
    @Test
    void productionConstructorDelegatesApprovalAndAppendToAtomicStore() {
        CalculationSnapshot calculation = CalculationSnapshot.create(
                "tenant-1", "company-1", "calculation-1", "agreement-1", 2, "close-1",
                LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-29"),
                Instant.parse("2026-12-29T00:00:00Z"), "allocation", "1",
                "policy", "v1", "IDR", 2, new BigDecimal("50.00"),
                CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("partner-1",
                        new BigDecimal("50.00"), "nisbah", "1.0")), List.of("close-evidence"));
        Instant approvedAt = Instant.parse("2026-12-29T01:00:00Z");
        Instant requestedAt = Instant.parse("2026-12-29T02:00:00Z");
        var approval = new ApplyCalculationSnapshot.Approval("approval-1",
                ApplyCalculationSnapshot.ApprovalState.APPROVED, "reviewer-1", approvedAt,
                calculation.contentHash(), "policy", "v1");
        var application = new ApplyCalculationSnapshot("tenant-1", "company-1", "actor-1",
                calculation, approval, "apply-key", requestedAt, "correlation", "causation");
        AtomicBoolean invoked = new AtomicBoolean();
        CalculationMaterializationStore store = (actualApplication, command) -> {
            invoked.set(true);
            assertSame(application, actualApplication);
            assertEquals("agreement-1", command.agreementId());
            assertEquals(1, command.movements().size());
            assertEquals(calculation.contentHash(), command.movements().get(0).sourceContentHash());
            return new PartnerEconomicLedgerStore.AppendReceipt(
                    command.eventId(), 1, command.resultingLastSequence(),
                    PartnerEconomicLedgerStore.AppendStatus.APPENDED);
        };
        var useCase = new MaterializeCalculationSnapshotUseCase(
                () -> new MaterializeCalculationSnapshotUseCase.ExecutionContext(
                        "tenant-1", "company-1", "actor-1"),
                (actor, agreement, movements) -> {
                    assertEquals("actor-1", actor);
                    assertEquals("agreement-1", agreement);
                    assertEquals(1, movements.size());
                },
                store);

        var result = useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(application, 0));

        assertTrue(invoked.get());
        assertInstanceOf(MaterializeCalculationSnapshotUseCase.Materialized.class, result);
    }
}
