package tech.kayys.numou.syirkah.application.governance;

import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/** Validates a Governance decision against Syirkah-owned immutable calculation facts. */
public final class GovernanceDecisionProjectionUseCase {
    public static final String SUBJECT_TYPE = "SYIRKAH_CALCULATION";
    public static final String DECISION_TYPE = "SYIRKAH_CALCULATION_APPROVAL";

    private final CalculationSnapshotLookupPort snapshots;
    private final CalculationApprovalEvidenceStore evidenceStore;

    public GovernanceDecisionProjectionUseCase(CalculationSnapshotLookupPort snapshots,
                                               CalculationApprovalEvidenceStore evidenceStore) {
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.evidenceStore = Objects.requireNonNull(evidenceStore, "evidenceStore");
    }

    public ProjectionResult project(GovernanceDecisionEvent event) {
        Objects.requireNonNull(event, "event");
        if (!SUBJECT_TYPE.equals(event.subjectType()))
            throw new ProjectionRejectedException("Governance subject type is not SYIRKAH_CALCULATION");
        if (!DECISION_TYPE.equals(event.decisionType()))
            throw new ProjectionRejectedException("Governance decision type is not SYIRKAH_CALCULATION_APPROVAL");

        CalculationSnapshot snapshot = snapshots.find(event.tenantId(), event.subjectValue())
                .orElseThrow(() -> new ProjectionRejectedException("authoritative calculation snapshot was not found"));
        if (!event.tenantId().equals(snapshot.tenantId()))
            throw new ProjectionRejectedException("event tenant does not own the calculation snapshot");
        if (!snapshot.calculationId().equals(event.subjectValue()))
            throw new ProjectionRejectedException("event subject does not match the resolved calculation");
        if (!snapshot.hasValidContentHash())
            throw new ProjectionRejectedException("authoritative calculation snapshot hash is invalid");

        CalculationApprovalEvidence.State state = state(event.nature(), event.result());
        String eventHash = digest(event.eventId().toString(), event.tenantId(), event.subjectType(),
                event.subjectValue(), event.decisionType(), event.decisionId().toString(),
                event.nature(), event.result(), event.outcomeCode(), event.rationale(),
                event.decidedAt().toString(), Integer.toString(event.decisionRevision()),
                Objects.toString(event.supersedesDecisionId(), ""),
                Objects.toString(event.supersessionReason(), ""), event.recordedBy(),
                event.occurredAt().toString(), event.correlationId(), snapshot.contentHash(),\n                snapshot.agreementId(), Integer.toString(snapshot.agreementRevision()),\n                snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
        CalculationApprovalEvidence evidence = new CalculationApprovalEvidence(
                event.eventId(), event.decisionId(), snapshot.tenantId(), snapshot.companyId(),
                snapshot.calculationId(), snapshot.contentHash(), snapshot.agreementId(),
                snapshot.agreementRevision(), snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion(),
                state, event.recordedBy(), event.decidedAt(), event.decisionRevision(),
                event.supersedesDecisionId(), eventHash, event.occurredAt());
        CalculationApprovalEvidenceStore.ApplyResult result = evidenceStore.apply(evidence);
        return result == CalculationApprovalEvidenceStore.ApplyResult.DUPLICATE
                ? new Duplicate(event.decisionId(), snapshot.calculationId(), snapshot.contentHash())
                : new Applied(event.decisionId(), snapshot.calculationId(), snapshot.contentHash(), state);
    }

    private static CalculationApprovalEvidence.State state(String nature, String result) {
        if ("APPROVAL".equals(nature) && "APPROVED".equals(result))
            return CalculationApprovalEvidence.State.APPROVED;
        if ("REJECTION".equals(nature) && "REJECTED".equals(result))
            return CalculationApprovalEvidence.State.REJECTED;
        if (("APPROVAL".equals(nature) && !"APPROVED".equals(result))
                || ("REJECTION".equals(nature) && !"REJECTED".equals(result)))
            throw new ProjectionRejectedException("Governance decision nature/result combination is inconsistent");
        return CalculationApprovalEvidence.State.NON_AUTHORIZING;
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

    public sealed interface ProjectionResult permits Applied, Duplicate {
        UUID decisionId();
        String calculationId();
        String calculationHash();
    }
    public record Applied(UUID decisionId, String calculationId, String calculationHash,
                          CalculationApprovalEvidence.State state) implements ProjectionResult { }
    public record Duplicate(UUID decisionId, String calculationId, String calculationHash)
            implements ProjectionResult { }

    public static final class ProjectionRejectedException extends RuntimeException {
        public ProjectionRejectedException(String message) { super(message); }
    }
}
