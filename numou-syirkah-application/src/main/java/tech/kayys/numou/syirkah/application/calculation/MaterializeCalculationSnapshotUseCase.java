package tech.kayys.numou.syirkah.application.calculation;

import tech.kayys.numou.syirkah.application.ledger.AppendPartnerEconomicMovementsUseCase;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Converts an approved immutable calculation into partner economic facts.
 *
 * This use case records profit entitlements or loss allocations only. It does
 * not recognize distribution liabilities, retain/distribute cash, post Finance
 * journals, or execute payments. Approval and agreement eligibility are
 * checked through a trusted policy port; the append use case independently
 * enforces the caller's tenant/company scope and agreement-level authority.
 */
public final class MaterializeCalculationSnapshotUseCase {
    private final ExecutionContextPort executionContext;
    private final CalculationApprovalPort approvalPolicy;
    private final AppendPartnerEconomicMovementsUseCase appendMovements;
    private final CalculationMaterializationStore transactionalStore;
    private final AppendPartnerEconomicMovementsUseCase.LedgerAppendAuthorizationPort transactionalAuthorization;

    public MaterializeCalculationSnapshotUseCase(
            ExecutionContextPort executionContext,
            CalculationApprovalPort approvalPolicy,
            AppendPartnerEconomicMovementsUseCase appendMovements) {
        this.executionContext = Objects.requireNonNull(executionContext, "executionContext");
        this.approvalPolicy = Objects.requireNonNull(approvalPolicy, "approvalPolicy");
        this.appendMovements = Objects.requireNonNull(appendMovements, "appendMovements");
        this.transactionalStore = null;
        this.transactionalAuthorization = null;
    }

    /**
     * Production constructor: approval evidence and ledger append are validated
     * and committed by one transactional persistence adapter.
     */
    public MaterializeCalculationSnapshotUseCase(
            ExecutionContextPort executionContext,
            AppendPartnerEconomicMovementsUseCase.LedgerAppendAuthorizationPort authorization,
            CalculationMaterializationStore transactionalStore) {
        this.executionContext = Objects.requireNonNull(executionContext, "executionContext");
        this.approvalPolicy = null;
        this.appendMovements = null;
        this.transactionalAuthorization = Objects.requireNonNull(authorization, "authorization");
        this.transactionalStore = Objects.requireNonNull(transactionalStore, "transactionalStore");
    }

    public MaterializationResult execute(Command command) {
        Objects.requireNonNull(command, "command");
        ApplyCalculationSnapshot application = command.application();
        CalculationSnapshot snapshot = application.calculation();
        ExecutionContext context = Objects.requireNonNull(
                executionContext.current(), "trusted execution context");

        requireEqual(context.tenantId(), application.tenantId(), "application tenant mismatch");
        requireEqual(context.companyId(), application.companyId(), "application company mismatch");
        requireEqual(context.actorRef(), application.actorRef(), "application actor mismatch");
        if (!snapshot.hasValidContentHash())
            throw new MaterializationRejectedException("calculation content hash is invalid");

        if (transactionalStore == null) {
            approvalPolicy.assertApprovedAndEligible(
                    snapshot, application.approval(), context.actorRef(), application.requestedAt());
        }

        if (snapshot.resultType() == CalculationSnapshot.ResultType.BREAK_EVEN) {
            return new NoEconomicMovements(snapshot.calculationId(), snapshot.contentHash());
        }

        List<PartnerEconomicMovement> movements = movements(snapshot, application.approval().approvalId(),
                command.expectedLastSequence(), application.requestedAt());
        String fingerprint = requestFingerprint(snapshot, application.approval().approvalId(), command.expectedLastSequence());
        String eventId = "syirkah-ledger-event-" + digest("event", snapshot.contentHash(), application.approval().approvalId());
        PartnerEconomicLedgerStore.AppendCommand appendCommand = new PartnerEconomicLedgerStore.AppendCommand(
                snapshot.tenantId(), snapshot.companyId(), snapshot.agreementId(),
                snapshot.currencyCode(), snapshot.currencyScale(), command.expectedLastSequence(),
                application.idempotencyKey(), fingerprint, eventId, application.requestedAt(),
                application.correlationId(), application.causationId(), movements);

        if (transactionalStore != null) {
            transactionalAuthorization.assertCanAppend(
                    context.actorRef(), snapshot.agreementId(), movements);
        }
        PartnerEconomicLedgerStore.AppendReceipt receipt = transactionalStore != null
                ? transactionalStore.materialize(application, appendCommand)
                : appendMovements.execute(appendCommand);
        if (receipt.status() == PartnerEconomicLedgerStore.AppendStatus.ALREADY_APPENDED) {
            return new AlreadyMaterialized(snapshot.calculationId(), snapshot.contentHash(),
                    receipt.eventId(), receipt.firstSequence(), receipt.lastSequence());
        }
        return new Materialized(snapshot.calculationId(), snapshot.contentHash(),
                receipt.eventId(), receipt.firstSequence(), receipt.lastSequence());
    }

    private static List<PartnerEconomicMovement> movements(
            CalculationSnapshot snapshot, String approvalId, long expectedLastSequence, Instant occurredAt) {
        PartnerEconomicMovement.MovementType type = switch (snapshot.resultType()) {
            case PROFIT -> PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT;
            case LOSS -> PartnerEconomicMovement.MovementType.LOSS_ALLOCATION;
            case BREAK_EVEN -> throw new IllegalStateException("break-even has no movements");
            case RESPONSIBILITY_REVIEW_REQUIRED, POLICY_REVIEW_REQUIRED ->
                    throw new MaterializationRejectedException("review-required calculation cannot be materialized");
        };
        String sourceReference = "calculation:" + snapshot.calculationId() + ":approval:" + approvalId;
        String evidenceReference = "syirkah-calculation://" + snapshot.calculationId() + "/" + snapshot.contentHash();
        List<PartnerEconomicMovement> result = new ArrayList<>(snapshot.allocations().size());
        long sequence = expectedLastSequence;
        for (CalculationSnapshot.AllocationLine allocation : snapshot.allocations()) {
            sequence = Math.addExact(sequence, 1);
            String movementId = "syirkah-movement-" + digest(
                    "movement", snapshot.contentHash(), approvalId, type.name(), allocation.partyId());
            result.add(new PartnerEconomicMovement(
                    movementId, snapshot.tenantId(), snapshot.companyId(), snapshot.agreementId(),
                    snapshot.agreementRevision(), allocation.partyId(), type, null, allocation.amount(),
                    snapshot.currencyCode(), snapshot.currencyScale(), sourceReference,
                    snapshot.contentHash(), evidenceReference, sequence, occurredAt));
        }
        if (result.isEmpty())
            throw new MaterializationRejectedException("profit/loss calculation must contain allocations");
        return List.copyOf(result);
    }

    private static String requestFingerprint(CalculationSnapshot snapshot, String approvalId, long expectedLastSequence) {
        return digest("append-calculation:v1", snapshot.tenantId(), snapshot.companyId(),
                snapshot.calculationId(), snapshot.contentHash(), approvalId, Long.toString(expectedLastSequence));
    }

    private static String digest(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void requireEqual(Object actual, Object expected, String message) {
        if (!Objects.equals(actual, expected)) throw new MaterializationRejectedException(message);
    }

    public record Command(ApplyCalculationSnapshot application, long expectedLastSequence) {
        public Command {
            Objects.requireNonNull(application, "application");
            if (expectedLastSequence < 0)
                throw new IllegalArgumentException("expectedLastSequence must not be negative");
        }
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

    /**
     * Adapter must verify the persisted approval is still approved, belongs
     * to this exact calculation hash and policy version, and that the
     * agreement revision/parties are eligible for application at requestedAt.
     */
    @FunctionalInterface
    public interface CalculationApprovalPort {
        void assertApprovedAndEligible(
                CalculationSnapshot snapshot,
                ApplyCalculationSnapshot.Approval approval,
                String actorRef,
                Instant requestedAt);
    }

    public sealed interface MaterializationResult
            permits Materialized, AlreadyMaterialized, NoEconomicMovements {
        String calculationId();
        String calculationHash();
    }

    public record Materialized(
            String calculationId, String calculationHash, String eventId,
            long firstSequence, long lastSequence) implements MaterializationResult { }

    public record AlreadyMaterialized(
            String calculationId, String calculationHash, String eventId,
            long firstSequence, long lastSequence) implements MaterializationResult { }

    public record NoEconomicMovements(
            String calculationId, String calculationHash) implements MaterializationResult { }

    public static final class MaterializationRejectedException extends RuntimeException {
        public MaterializationRejectedException(String message) { super(message); }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}
