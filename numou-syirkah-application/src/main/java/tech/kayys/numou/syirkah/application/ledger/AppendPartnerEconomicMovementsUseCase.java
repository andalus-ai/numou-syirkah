package tech.kayys.numou.syirkah.application.ledger;

import java.util.Objects;

/**
 * Authenticated application boundary for appending partner economic facts.
 *
 * The tenant/company scope comes from the trusted execution context, never
 * from a request payload alone. Durable idempotency, sequence checks, domain
 * replay and atomic outbox persistence remain the store adapter's responsibility.
 */
public final class AppendPartnerEconomicMovementsUseCase {
    private final ExecutionContextPort executionContext;
    private final PartnerEconomicLedgerStore ledgerStore;

    public AppendPartnerEconomicMovementsUseCase(
            ExecutionContextPort executionContext,
            PartnerEconomicLedgerStore ledgerStore) {
        this.executionContext = Objects.requireNonNull(executionContext, "executionContext");
        this.ledgerStore = Objects.requireNonNull(ledgerStore, "ledgerStore");
    }

    public PartnerEconomicLedgerStore.AppendReceipt execute(
            PartnerEconomicLedgerStore.AppendCommand command) {
        Objects.requireNonNull(command, "command");
        ExecutionContext context = Objects.requireNonNull(
                executionContext.current(), "trusted execution context");
        if (!context.tenantId().equals(command.tenantId())
                || !context.companyId().equals(command.companyId())) {
            throw new ScopeMismatchException(
                    "ledger append scope does not match the authenticated tenant/company context");
        }
        return Objects.requireNonNull(ledgerStore.append(command), "ledger append receipt");
    }

    public record ExecutionContext(String tenantId, String companyId, String actorRef) {
        public ExecutionContext {
            tenantId = required(tenantId, "tenantId");
            companyId = required(companyId, "companyId");
            actorRef = required(actorRef, "actorRef");
        }
    }

    @FunctionalInterface
    public interface ExecutionContextPort {
        ExecutionContext current();
    }

    public static final class ScopeMismatchException extends RuntimeException {
        public ScopeMismatchException(String message) {
            super(message);
        }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}
