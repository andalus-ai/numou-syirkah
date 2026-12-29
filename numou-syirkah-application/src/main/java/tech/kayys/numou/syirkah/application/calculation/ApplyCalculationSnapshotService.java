package tech.kayys.numou.syirkah.application.calculation;

import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.time.Instant;
import java.util.Objects;
import java.util.function.Function;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Coordinates the atomic application of an already-calculated and approved
 * snapshot. Implementations of TransactionPort must execute every Work
 * operation in one durable transaction.
 */
public final class ApplyCalculationSnapshotService implements CalculationApplicationPort {
    private final ExecutionContextPort executionContext;
    private final TransactionPort transactions;
    private final AgreementPort agreements;
    private final ApprovalEvidencePort approvals;
    private final ApplicationIdPort applicationIds;

    public ApplyCalculationSnapshotService(
            ExecutionContextPort executionContext,
            TransactionPort transactions,
            AgreementPort agreements,
            ApprovalEvidencePort approvals,
            ApplicationIdPort applicationIds) {
        this.executionContext = Objects.requireNonNull(executionContext, "executionContext");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.agreements = Objects.requireNonNull(agreements, "agreements");
        this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.applicationIds = Objects.requireNonNull(applicationIds, "applicationIds");
    }

    @Override
    public ApplyCalculationResult apply(ApplyCalculationSnapshot command) {
        Objects.requireNonNull(command, "command");
        ExecutionContext context = Objects.requireNonNull(executionContext.current(), "execution context");
        requireEqual(context.tenantId(), command.tenantId(), "tenant context mismatch");
        requireEqual(context.companyId(), command.companyId(), "company context mismatch");
        requireEqual(context.actorRef(), command.actorRef(), "actor context mismatch");

        CalculationSnapshot snapshot = command.calculation();
        requireEqual(context.tenantId(), snapshot.tenantId(), "calculation tenant mismatch");
        requireEqual(context.companyId(), snapshot.companyId(), "calculation company mismatch");
        if (!snapshot.hasValidContentHash()) throw new ApplicationRejectedException("calculation hash is invalid");

        String fingerprint = requestFingerprint(command);
        return transactions.inTransaction(work -> {
            IdempotencyRecord existing = work.findIdempotency(
                    context.tenantId(), context.companyId(), command.idempotencyKey());
            if (existing != null) {
                if (!existing.requestFingerprint().equals(fingerprint))
                    return new Conflict(existing.applicationId(), CalculationApplicationPort.ConflictReason.IDEMPOTENCY_KEY_REUSED);
                return new AlreadyApplied(existing.applicationId(), existing.aggregateSequence());
            }

            AgreementState agreement = Objects.requireNonNull(
                            agreements.find(snapshot.tenantId(), snapshot.companyId(), snapshot.agreementId()),
                            "agreement lookup result");
                    if (!agreement.active()) throw new ApplicationRejectedException("agreement is not active");
                    if (agreement.revision() != snapshot.agreementRevision())
                        throw new ApplicationRejectedException("calculation references a stale agreement revision");
                    requireEqual(agreement.shariaPolicyId(), snapshot.shariaPolicyId(), "agreement policy mismatch");
                    requireEqual(agreement.shariaPolicyVersion(), snapshot.shariaPolicyVersion(), "agreement policy version mismatch");
            
                    ApprovalEvidence evidence = Objects.requireNonNull(
                            approvals.find(command.tenantId(), command.companyId(), command.approval().approvalId()),
                            "approval evidence lookup result");
                    if (!evidence.authorizedReviewer())
                        throw new ApplicationRejectedException("approval reviewer is not authorized");
                    requireEqual(evidence.approvedBy(), command.approval().approvedBy(), "approval reviewer mismatch");
                    requireEqual(evidence.calculationHash(), snapshot.contentHash(), "approval calculation hash mismatch");
                    requireEqual(evidence.policyId(), snapshot.shariaPolicyId(), "approval policy mismatch");
                    requireEqual(evidence.policyVersion(), snapshot.shariaPolicyVersion(), "approval policy version mismatch");
                    requireEqual(evidence.state(), ApplyCalculationSnapshot.ApprovalState.APPROVED, "approval is not approved");
                    if (evidence.approvedAt().isAfter(command.requestedAt()))
                        throw new ApplicationRejectedException("approval is later than application request");
                    if (evidence.withdrawnOrExpiredAt() != null
                            && !evidence.withdrawnOrExpiredAt().isAfter(command.requestedAt()))
                        throw new ApplicationRejectedException("approval was withdrawn or expired before application");

            String applicationId = applicationIds.nextId();
            long sequence = work.appendPartnerMovements(
                    applicationId, snapshot, context.actorRef(), command.requestedAt());
            if (sequence < 1) throw new IllegalStateException("partner movement sequence must be positive");

            work.recordApplication(new ApplicationRecord(
                    applicationId, context.tenantId(), context.companyId(), snapshot.calculationId(),
                    snapshot.agreementId(), snapshot.agreementRevision(), snapshot.contentHash(),
                    snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion(), command.approval().approvalId(),
                    context.actorRef(), command.requestedAt(), sequence));
            work.storeIdempotency(new IdempotencyRecord(
                    context.tenantId(), context.companyId(), command.idempotencyKey(), fingerprint,
                    applicationId, sequence));
            work.enqueue(new CalculationAppliedEvent(
                    applicationId, context.tenantId(), context.companyId(), snapshot.calculationId(),
                    snapshot.agreementId(), snapshot.agreementRevision(), snapshot.contentHash(),
                    snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion(), sequence,
                    command.correlationId(), command.causationId(), command.requestedAt()));
            return new Applied(applicationId, sequence);
        });
    }

    private static String requestFingerprint(ApplyCalculationSnapshot command) {
        // The immutable snapshot hash plus approval identity and request scope
        // define the semantic request. Correlation metadata is intentionally excluded.
        String[] fields = {"apply-calculation:v1", command.tenantId(), command.companyId(),
                command.actorRef(), command.calculation().contentHash(), command.approval().approvalId(),
                command.approval().calculationHash(), command.approval().policyId(),
                command.approval().policyVersion()};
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
        if (!Objects.equals(actual, expected)) throw new ApplicationRejectedException(message);
    }

    public record ExecutionContext(String tenantId, String companyId, String actorRef) {
        public ExecutionContext {
            required(tenantId, "tenantId"); required(companyId, "companyId"); required(actorRef, "actorRef");
        }
    }

    public record AgreementState(boolean active, int revision, String shariaPolicyId, String shariaPolicyVersion) {
        public AgreementState {
            if (revision < 1) throw new IllegalArgumentException("revision must be positive");
            required(shariaPolicyId, "shariaPolicyId"); required(shariaPolicyVersion, "shariaPolicyVersion");
        }
    }

    public record ApprovalEvidence(
            ApplyCalculationSnapshot.ApprovalState state, String approvedBy, Instant approvedAt,
            String calculationHash, String policyId, String policyVersion,
            boolean authorizedReviewer, Instant withdrawnOrExpiredAt) {
        public ApprovalEvidence {
            Objects.requireNonNull(state, "state"); required(approvedBy, "approvedBy");
            Objects.requireNonNull(approvedAt, "approvedAt"); required(calculationHash, "calculationHash");
            required(policyId, "policyId"); required(policyVersion, "policyVersion");
        }
    }

    public record ApplicationRecord(
            String applicationId, String tenantId, String companyId, String calculationId,
            String agreementId, int agreementRevision, String calculationHash,
            String policyId, String policyVersion, String approvalId, String appliedBy,
            Instant appliedAt, long aggregateSequence) {}

    public record IdempotencyRecord(
            String tenantId, String companyId, String key, String requestFingerprint,
            String applicationId, long aggregateSequence) {}

    public record CalculationAppliedEvent(
            String applicationId, String tenantId, String companyId, String calculationId,
            String agreementId, int agreementRevision, String calculationHash,
            String policyId, String policyVersion, long aggregateSequence,
            String correlationId, String causationId, Instant occurredAt) {}

    public static final class ApplicationRejectedException extends RuntimeException {
        public ApplicationRejectedException(String message) { super(message); }
    }

    @FunctionalInterface public interface ExecutionContextPort { ExecutionContext current(); }
    @FunctionalInterface public interface AgreementPort {
        AgreementState find(String tenantId, String companyId, String agreementId);
    }
    @FunctionalInterface public interface ApprovalEvidencePort {
        ApprovalEvidence find(String tenantId, String companyId, String approvalId);
    }
    @FunctionalInterface public interface ApplicationIdPort { String nextId(); }

    /** A transaction callback; all methods must share the same commit/rollback boundary. */
    @FunctionalInterface public interface TransactionPort {
        <T> T inTransaction(Function<Work, T> callback);
    }

    public interface Work {
        IdempotencyRecord findIdempotency(String tenantId, String companyId, String key);
        long appendPartnerMovements(String applicationId, CalculationSnapshot snapshot,
                                    String actorRef, Instant occurredAt);
        void recordApplication(ApplicationRecord record);
        void storeIdempotency(IdempotencyRecord record);
        void enqueue(CalculationAppliedEvent event);
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
