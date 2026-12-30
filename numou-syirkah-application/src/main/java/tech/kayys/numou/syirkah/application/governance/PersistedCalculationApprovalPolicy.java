package tech.kayys.numou.syirkah.application.governance;

import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshot;
import tech.kayys.numou.syirkah.application.calculation.MaterializeCalculationSnapshotUseCase;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.time.Instant;
import java.util.Objects;

/** Bridges the authoritative approval projection into calculation materialization. */
public final class PersistedCalculationApprovalPolicy
        implements MaterializeCalculationSnapshotUseCase.CalculationApprovalPort {
    private final CalculationApprovalEvidenceStore evidenceStore;

    public PersistedCalculationApprovalPolicy(CalculationApprovalEvidenceStore evidenceStore) {
        this.evidenceStore = Objects.requireNonNull(evidenceStore, "evidenceStore");
    }

    @Override
    public void assertApprovedAndEligible(CalculationSnapshot snapshot,
                                          ApplyCalculationSnapshot.Approval approval,
                                          String actorRef, Instant requestedAt) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(approval, "approval");
        Objects.requireNonNull(actorRef, "actorRef");
        Objects.requireNonNull(requestedAt, "requestedAt");
        CalculationApprovalEvidence evidence = evidenceStore.findCurrent(
                        snapshot.tenantId(), snapshot.companyId(), snapshot.calculationId())
                .orElseThrow(() -> new MaterializationNotApprovedException("no current Governance decision exists"));
        if (evidence.state() != CalculationApprovalEvidence.State.APPROVED)
            throw new MaterializationNotApprovedException("current Governance decision does not authorize materialization");
        if (!evidence.decisionId().toString().equals(approval.approvalId())
                || !evidence.decidedBy().equals(approval.approvedBy())
                || !evidence.decidedAt().equals(approval.approvedAt()))
            throw new MaterializationNotApprovedException("approval envelope does not match current Governance evidence");
        if (!evidence.calculationHash().equals(snapshot.contentHash())
                || !evidence.agreementId().equals(snapshot.agreementId())
                || evidence.agreementRevision() != snapshot.agreementRevision()
                || !evidence.shariaPolicyId().equals(snapshot.shariaPolicyId())
                || !evidence.shariaPolicyVersion().equals(snapshot.shariaPolicyVersion()))
            throw new MaterializationNotApprovedException("Governance evidence is not bound to the current calculation terms");
        if (!approval.calculationHash().equals(evidence.calculationHash())
                || !approval.policyId().equals(evidence.shariaPolicyId())
                || !approval.policyVersion().equals(evidence.shariaPolicyVersion()))
            throw new MaterializationNotApprovedException("approval payload does not match persisted evidence");
        if (requestedAt.isBefore(evidence.decidedAt()))
            throw new MaterializationNotApprovedException("materialization request predates approval");
    }

    public static final class MaterializationNotApprovedException extends RuntimeException {
        public MaterializationNotApprovedException(String message) { super(message); }
    }
}
