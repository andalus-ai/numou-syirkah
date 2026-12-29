package tech.kayys.numou.syirkah.application.calculation;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.application.ledger.AppendPartnerEconomicMovementsUseCase;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MaterializeCalculationSnapshotUseCaseTest {
    private static final Instant APPROVED_AT = Instant.parse("2026-02-02T00:00:00Z");
    private static final Instant REQUESTED_AT = Instant.parse("2026-02-03T00:00:00Z");

    @Test
    void mapsProfitAllocationsToDeterministicEntitlementMovements() {
        Fixture fixture = new Fixture();
        var application = fixture.application(snapshot(CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE, new BigDecimal("100"),
                List.of(line("party-b", "60"), line("party-a", "40"))));

        var result = fixture.useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(application, 7));

        assertInstanceOf(MaterializeCalculationSnapshotUseCase.Materialized.class, result);
        assertEquals(List.of("party-a", "party-b"),
                fixture.movements.stream().map(PartnerEconomicMovement::partyId).toList());
        assertEquals(List.of(8L, 9L),
                fixture.movements.stream().map(PartnerEconomicMovement::aggregateSequence).toList());
        assertTrue(fixture.movements.stream().allMatch(m ->
                m.type() == PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT));
        assertEquals(new BigDecimal("40.00"), fixture.movements.get(0).amount());
        assertEquals(new BigDecimal("60.00"), fixture.movements.get(1).amount());
        assertTrue(fixture.movements.stream().allMatch(m -> m.sourceContentHash().equals(application.calculation().contentHash())));
        assertTrue(fixture.movements.stream().allMatch(m ->
                m.sourceReference().equals("calculation:calc-1:approval:approval-1")));
    }

    @Test
    void mapsEligibleLossToLossAllocationWithoutCreatingPartnerDebtOrLiability() {
        Fixture fixture = new Fixture();
        var application = fixture.application(snapshot(CalculationSnapshot.ResultType.LOSS,
                CalculationSnapshot.LossClassification.ORDINARY_BUSINESS, new BigDecimal("-90"),
                List.of(line("party-a", "30"), line("party-b", "60"))));

        fixture.useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(application, 0));

        assertTrue(fixture.movements.stream().allMatch(m ->
                m.type() == PartnerEconomicMovement.MovementType.LOSS_ALLOCATION));
        assertTrue(fixture.movements.stream().noneMatch(m ->
                m.type() == PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION
                        || m.type() == PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_SETTLEMENT));
    }

    @Test
    void retriesProduceIdenticalMovementAndEventIdentities() {
        Fixture first = new Fixture();
        Fixture second = new Fixture();
        var snapshot = snapshot(CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE, new BigDecimal("100"),
                List.of(line("party-a", "100")));
        var firstApplication = first.application(snapshot);
        var secondApplication = second.application(snapshot);

        first.useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(firstApplication, 2));
        second.useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(secondApplication, 2));

        assertEquals(first.movements.get(0).movementId(), second.movements.get(0).movementId());
        assertEquals(first.storeCommand.eventId(), second.storeCommand.eventId());
        assertEquals(first.storeCommand.requestFingerprint(), second.storeCommand.requestFingerprint());
        assertEquals(first.storeCommand.idempotencyKey(), second.storeCommand.idempotencyKey());
    }

    @Test
    void breakEvenReturnsNoOpWithoutAppendingEmptyLedgerCommand() {
        Fixture fixture = new Fixture();
        var application = fixture.application(snapshot(CalculationSnapshot.ResultType.BREAK_EVEN,
                CalculationSnapshot.LossClassification.NONE, BigDecimal.ZERO, List.of()));

        var result = fixture.useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(application, 99));

        assertInstanceOf(MaterializeCalculationSnapshotUseCase.NoEconomicMovements.class, result);
        assertNull(fixture.storeCommand);
        assertTrue(fixture.movements.isEmpty());
        assertEquals(1, fixture.approvalChecks.get());
    }

    @Test
    void rejectsTenantMismatchBeforeApprovalOrAppend() {
        Fixture fixture = new Fixture();
        fixture.tenant = "another-tenant";
        var application = fixture.application(snapshot(CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE, new BigDecimal("100"),
                List.of(line("party-a", "100"))));

        assertThrows(MaterializeCalculationSnapshotUseCase.MaterializationRejectedException.class,
                () -> fixture.useCase.execute(new MaterializeCalculationSnapshotUseCase.Command(application, 0)));
        assertEquals(0, fixture.approvalChecks.get());
        assertNull(fixture.storeCommand);
    }

    private static CalculationSnapshot snapshot(CalculationSnapshot.ResultType type,
            CalculationSnapshot.LossClassification classification, BigDecimal net,
            List<CalculationSnapshot.AllocationLine> allocations) {
        return CalculationSnapshot.create("tenant-1", "company-1", "calc-1", "agreement-1", 3, "close-1",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "syirkah-allocation", "1.0",
                "policy", "v2", "IDR", 2, net, type, classification, allocations, List.of("close-evidence"));
    }

    private static CalculationSnapshot.AllocationLine line(String party, String amount) {
        return new CalculationSnapshot.AllocationLine(party, new BigDecimal(amount), "nisbah", "0.5");
    }

    private static final class Fixture {
        String tenant = "tenant-1";
        final List<PartnerEconomicMovement> movements = new ArrayList<>();
        final AtomicInteger approvalChecks = new AtomicInteger();
        PartnerEconomicLedgerStore.AppendCommand storeCommand;
        final MaterializeCalculationSnapshotUseCase useCase;

        Fixture() {
            var append = new AppendPartnerEconomicMovementsUseCase(
                    () -> new AppendPartnerEconomicMovementsUseCase.ExecutionContext(
                            "tenant-1", "company-1", "actor-1"),
                    (actor, agreement, proposed) -> {
                        assertEquals("actor-1", actor);
                        assertEquals("agreement-1", agreement);
                    },
                    command -> {
                        storeCommand = command;
                        movements.addAll(command.movements());
                        return new PartnerEconomicLedgerStore.AppendReceipt(command.eventId(),
                                command.expectedLastSequence() + 1, command.resultingLastSequence(),
                                PartnerEconomicLedgerStore.AppendStatus.APPENDED);
                    });
            useCase = new MaterializeCalculationSnapshotUseCase(
                    () -> new MaterializeCalculationSnapshotUseCase.ExecutionContext(
                            tenant, "company-1", "actor-1"),
                    (snapshot, approval, actor, at) -> {
                        approvalChecks.incrementAndGet();
                        assertEquals(snapshot.contentHash(), approval.calculationHash());
                        assertEquals("actor-1", actor);
                        assertEquals(REQUESTED_AT, at);
                    },
                    append);
        }

        ApplyCalculationSnapshot application(CalculationSnapshot snapshot) {
            var approval = new ApplyCalculationSnapshot.Approval(
                    "approval-1", ApplyCalculationSnapshot.ApprovalState.APPROVED,
                    "reviewer-1", APPROVED_AT, snapshot.contentHash(),
                    snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
            return new ApplyCalculationSnapshot("tenant-1", "company-1", "actor-1",
                    snapshot, approval, "apply:" + snapshot.calculationId() + ":" + snapshot.contentHash(),
                    REQUESTED_AT, "correlation-1", "causation-1");
        }
    }
}
