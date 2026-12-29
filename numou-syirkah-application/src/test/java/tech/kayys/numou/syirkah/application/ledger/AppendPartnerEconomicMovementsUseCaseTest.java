package tech.kayys.numou.syirkah.application.ledger;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AppendPartnerEconomicMovementsUseCaseTest {
    private static final AppendPartnerEconomicMovementsUseCase.ExecutionContext CONTEXT =
            new AppendPartnerEconomicMovementsUseCase.ExecutionContext("tenant-1", "company-1", "actor-1");
    private static final AppendPartnerEconomicMovementsUseCase.LedgerAppendAuthorizationPort ALLOW =
            (actor, agreement, movements) -> { };

    @Test
    void delegatesOnlyAfterScopeAndAuthorizationPass() {
        var receipt = new PartnerEconomicLedgerStore.AppendReceipt(
                "event-1", 1, 1, PartnerEconomicLedgerStore.AppendStatus.APPENDED);
        AtomicBoolean invoked = new AtomicBoolean();
        PartnerEconomicLedgerStore store = command -> {
            invoked.set(true);
            return receipt;
        };
        var useCase = new AppendPartnerEconomicMovementsUseCase(() -> CONTEXT, ALLOW, store);

        var result = useCase.execute(command("tenant-1", "company-1"));

        assertSame(receipt, result);
        assertTrue(invoked.get());
    }

    @Test
    void rejectsCrossTenantAppendBeforeAuthorizationOrPersistence() {
        AtomicBoolean authorized = new AtomicBoolean();
        AtomicBoolean persisted = new AtomicBoolean();
        var useCase = new AppendPartnerEconomicMovementsUseCase(() -> CONTEXT,
                (actor, agreement, movements) -> authorized.set(true),
                command -> { persisted.set(true); throw new AssertionError("must not persist"); });

        assertThrows(AppendPartnerEconomicMovementsUseCase.ScopeMismatchException.class,
                () -> useCase.execute(command("tenant-2", "company-1")));
        assertFalse(authorized.get());
        assertFalse(persisted.get());
    }

    @Test
    void rejectsCrossCompanyAppendBeforeAuthorizationOrPersistence() {
        AtomicBoolean authorized = new AtomicBoolean();
        AtomicBoolean persisted = new AtomicBoolean();
        var useCase = new AppendPartnerEconomicMovementsUseCase(() -> CONTEXT,
                (actor, agreement, movements) -> authorized.set(true),
                command -> { persisted.set(true); throw new AssertionError("must not persist"); });

        assertThrows(AppendPartnerEconomicMovementsUseCase.ScopeMismatchException.class,
                () -> useCase.execute(command("tenant-1", "company-2")));
        assertFalse(authorized.get());
        assertFalse(persisted.get());
    }

    @Test
    void rejectsUnauthorizedActorBeforePersistence() {
        AtomicBoolean persisted = new AtomicBoolean();
        var useCase = new AppendPartnerEconomicMovementsUseCase(() -> CONTEXT,
                (actor, agreement, movements) -> {
                    assertEquals("actor-1", actor);
                    assertEquals("agreement-1", agreement);
                    throw new SecurityException("actor cannot append to agreement");
                },
                command -> { persisted.set(true); throw new AssertionError("must not persist"); });

        assertThrows(SecurityException.class,
                () -> useCase.execute(command("tenant-1", "company-1")));
        assertFalse(persisted.get());
    }

    @Test
    void requiresTrustedExecutionContext() {
        var useCase = new AppendPartnerEconomicMovementsUseCase(() -> null, ALLOW,
                command -> { throw new AssertionError("must not persist"); });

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
