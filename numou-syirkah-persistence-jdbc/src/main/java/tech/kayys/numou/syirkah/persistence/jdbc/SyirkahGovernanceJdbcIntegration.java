package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.calculation.MaterializeCalculationSnapshotUseCase;
import tech.kayys.numou.syirkah.application.ledger.AppendPartnerEconomicMovementsUseCase;
import tech.kayys.numou.syirkah.application.governance.CalculationSnapshotStore;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionConsumer;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionDeliveryAdapter;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionProjectionUseCase;
import tech.kayys.numou.syirkah.application.governance.PersistedCalculationApprovalPolicy;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import javax.sql.DataSource;
import java.util.Objects;

/** PostgreSQL composition root for Governance evidence and Syirkah materialization. */
public final class SyirkahGovernanceJdbcIntegration {
    private final DataSource dataSource;
    private final JdbcCalculationSnapshotStore calculationSnapshots;
    private final JdbcCalculationApprovalEvidenceStore approvalEvidence;
    private final PersistedCalculationApprovalPolicy approvalPolicy;
    private final GovernanceDecisionConsumer decisionConsumer;
    private final GovernanceDecisionDeliveryAdapter deliveryAdapter;

    public SyirkahGovernanceJdbcIntegration(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.calculationSnapshots = new JdbcCalculationSnapshotStore(dataSource);
        this.approvalEvidence = new JdbcCalculationApprovalEvidenceStore(dataSource);
        this.approvalPolicy = new PersistedCalculationApprovalPolicy(approvalEvidence);
        GovernanceDecisionProjectionUseCase projection = new GovernanceDecisionProjectionUseCase(
                calculationSnapshots, approvalEvidence);
        this.decisionConsumer = new GovernanceDecisionConsumer(
                new JacksonGovernanceDecisionEventDecoder(), projection);
        this.deliveryAdapter = new GovernanceDecisionDeliveryAdapter(decisionConsumer);
    }

    /** Persist the immutable calculation before creating its Governance case. */
    public CalculationSnapshotStore.StoreResult storeFinalizedCalculation(CalculationSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.hasValidContentHash())
            throw new IllegalArgumentException("calculation snapshot content hash is invalid");
        return calculationSnapshots.store(snapshot);
    }

    public CalculationSnapshotStore calculationSnapshots() { return calculationSnapshots; }

    /** Read-oriented approval policy for non-transactional application compositions. */
    public MaterializeCalculationSnapshotUseCase.CalculationApprovalPort approvalPolicy() {
        return approvalPolicy;
    }

    /**
     * Production materialization composition. Agreement eligibility must query
     * authoritative agreement/partner records on the same transaction connection.
     * Actor permission remains an independent trusted application check.
     */
    public MaterializeCalculationSnapshotUseCase materializationUseCase(
            MaterializeCalculationSnapshotUseCase.ExecutionContextPort executionContext,
            AppendPartnerEconomicMovementsUseCase.LedgerAppendAuthorizationPort actorAuthorization,
            JdbcCalculationMaterializationStore.AgreementEligibilityPort agreementEligibility) {
        var store = new JdbcCalculationMaterializationStore(dataSource, agreementEligibility);
        return new MaterializeCalculationSnapshotUseCase(executionContext, actorAuthorization, store);
    }

    /** Broker-neutral inbound boundary; acknowledge callback runs after projection commit. */
    public GovernanceDecisionDeliveryAdapter deliveryAdapter() { return deliveryAdapter; }
}
