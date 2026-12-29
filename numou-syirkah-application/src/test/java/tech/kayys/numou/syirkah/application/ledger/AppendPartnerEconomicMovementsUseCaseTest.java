package tech.kayys.numou.syirkah.application.ledger;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AppendPartnerEconomicMovementsUseCaseTest {

    @Test
    void delegatesOnlyAfterTrustedTenantAndCompanyScopeMatches() {
        var receipt = new PartnerEconomicLedgerStore.AppendReceipt(
                "event-1", 1, 1, PartnerEconomicLedgerStore.AppendStatus.APPENDED);
        AtomicBoolean invoked = new AtomicBoolean();
        PartnerEconomicLedgerStore store = command -> {
            invoked.set(true);
            return receipt;
        };
        var useCase = new AppendPartnerEconomicMovementsUseCase(
                () -> new AppendPartnerEconomicMovementsUseCase.ExecutionContext(
                        "tenant-1", "company-1", "actor-1"), store);

        var result = useCase.execute(command("tenant-1", "company-1"));

        assertSame(receipt, result);
        assertTrue(invoked.get());
    }

    @Test
    void rejectsCrossTenantAppendBeforeCallingPersistence() {
        AtomicBoolean invoked = new AtomicBoolean();
        PartnerEconomicLedgerStore store = command -> {
            invoked.set(true);
            throw new AssertionError("persistence must not be called");
        };
        var useCase = new AppendPartnerEconomicMovementsUseCase(
                () -> new AppendPartnerEconomicMovementsUseCase.ExecutionContext(
                        "tenant-1", "company-1", "actor-1"), store);

        assertThrows(AppendPartnerEconomicMovementsUseCase.ScopeMismatchException.class,
                () -> useCase.execute(command("tenant-2", "company-1")));
        assertFalse(invoked.get());
    }

    @Test
    void rejectsCrossCompanyAppendBeforeCallingPersistence() {
        AtomicBoolean invoked = new AtomicBoolean();
        PartnerEconomicLedgerStore store = command -> {
            invoked.set(true);
            throw new AssertionError("persistence must not be called");
        };
        var useCase = new AppendPartnerEconomicMovementsUseCase(
                () -> new AppendPartnerEconomicMovementsUseCase.ExecutionContext(
                        "tenant-1", "company-1", "actor-1"), store);

        assertThrows(AppendPartnerEconomicMovementsUseCase.ScopeMismatchException.class,
                () -> useCase.execute(command("tenant-1", "company-2")));
        assertFalse(invoked.get());
    }

    @Test
    void requiresTrustedExecutionContext() {
        var useCase = new AppendPartnerEconomicMovementsUseCase(
                () -> null, command -> { throw new AssertionError("must not persist"); });

        assertThrows(NullPointerException.class,
                () -> useCase.execute(command("tenant-1", "company-1")));
    }

    private static PartnerEconomicLedgerStore.AppendCommand command(String tenant, String company) {
        var movement = new PartnerEconomicMovement(
                "movement-1", tenant, company, "agreement-1", 1, "party-1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null,
                new BigDecimal("100.00"), "IDR", 2,
                "contribution-1", "a".repeat(64), "evidence://contribution-1",
                1, Instant.parse("2026-12-30T00:00:00Z"));
        return new PartnerEconomicLedgerStore.AppendCommand(
                tenant, company, "agreement-1", "IDR", 2, 0,
                "append-1", "b".repeat(64), "event-1",
                Instant.parse("2026-12-30T00:00:00Z"), "correlation-1", "causation-1",
                List.of(movement));
    }
}
