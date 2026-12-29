package tech.kayys.numou.syirkah.application.calculation;

import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Coordinates application of an immutable approved calculation.
 * Agreement and approval reads are performed through Work so adapters can
 * lock and validate them on the same connection as all resulting writes.
 */
public final class ApplyCalculationSnapshotService implements CalculationApplicationPort {
    private final ExecutionContextPort executionContext;
    private final TransactionPort transactions;
    private final ApplicationIdPort applicationIds;

    public ApplyCalculationSnapshotService(
            ExecutionContextPort executionContext,
            TransactionPort transactions,
            ApplicationIdPort applicationIds) {
        this.executionContext = Objects.requireNonNull(executionContext, "executionContext");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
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
            work.setTenantScope(context.tenantId(), context.companyId());
            work.lockIdempotencyKey(context.tenantId(), context.companyId(), command.idempotencyKey());
            IdempotencyRecord existing = work.findIdempotency(
                    context.tenantId(), context.companyId(), command.idempotencyKey());
            if (existing != null) {
                if (!existing.requestFingerprint().equals(fingerprint))
                    return new Conflict(existing.applicationId(), ConflictReason.IDEMPOTENCY_KEY_REUSED);
                return new AlreadyApplied(existing.applicationId(), existing.aggregateSequence());
            }

            AgreementState agreement = Objects.requireNonNull(
                    work.findAgreementForUpdate(snapshot.agreementId()), "agreement lookup result");
            if (!agreement.active()) throw new ApplicationRejectedException("agreement is not active");
            if (agreement.revision() != snapshot.agreementRevision())
                throw new ApplicationRejectedException("calculation references a stale agreement revision");
            requireEqual(agreement.shariaPolicyId(), snapshot.shariaPolicyId(), "agreement policy mismatch");
            requireEqual(agreement.shariaPolicyVersion(), snapshot.shariaPolicyVersion(), "agreement policy version mismatch");
            for (CalculationSnapshot.AllocationLine line : snapshot.allocations()) {
                if (!agreement.partyIds().contains(line.partyId()))
                    throw new ApplicationRejectedException("allocation references a party outside the agreement revision");
            }

            ApprovalEvidence evidence = Objects.requireNonNull(
                    work.findApprovalForUpdate(command.approval().approvalId()), "approval evidence lookup result");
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

    public record AgreementState(boolean active, int revision, String shariaPolicyId,
                                 String shariaPolicyVersion, Set<String> partyIds) {
        public AgreementState {
            if (revision < 1) throw new IllegalArgumentException("revision must be positive");
            required(shariaPolicyId, "shariaPolicyId"); required(shariaPolicyVersion, "shariaPolicyVersion");
            partyIds = Set.copyOf(Objects.requireNonNull(partyIds, "partyIds"));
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
    @FunctionalInterface public interface ApplicationIdPort { String nextId(); }

    @FunctionalInterface public interface TransactionPort {
        <T> T inTransaction(Function<Work, T> callback);
    }

    /** Every method executes on the transaction-bound connection and tenant scope. */
    public interface Work {
        void setTenantScope(String tenantId, String companyId);
        /** Serialize a tenant/company/idempotency key until this transaction completes. */
        void lockIdempotencyKey(String tenantId, String companyId, String key);
        IdempotencyRecord findIdempotency(String tenantId, String companyId, String key);
        AgreementState findAgreementForUpdate(String agreementId);
        ApprovalEvidence findApprovalForUpdate(String approvalId);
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
