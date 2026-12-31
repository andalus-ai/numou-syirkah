package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.calculation.MaterializeCalculationSnapshotUseCase;
import tech.kayys.numou.syirkah.application.governance.CalculationSnapshotStore;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionConsumer;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionDeliveryAdapter;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionProjectionUseCase;
import tech.kayys.numou.syirkah.application.governance.PersistedCalculationApprovalPolicy;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * Composition root for the PostgreSQL-backed Governance/Syirkah integration.
 *
 * <p>Use the exposed snapshot store to persist a finalized calculation before
 * creating its Governance case. The same store instance is then used as the
 * authoritative lookup port when Governance decisions are projected.</p>
 *
 * <p>This class deliberately accepts a DataSource rather than a framework
 * container, keeping the integration usable from Quarkus, Spring, plain Java
 * and test compositions without introducing a runtime dependency.</p>
 */
public final class SyirkahGovernanceJdbcIntegration {
    private final JdbcCalculationSnapshotStore calculationSnapshots;
    private final JdbcCalculationApprovalEvidenceStore approvalEvidence;
    private final PersistedCalculationApprovalPolicy approvalPolicy;
    private final GovernanceDecisionConsumer decisionConsumer;
    private final GovernanceDecisionDeliveryAdapter deliveryAdapter;

    public SyirkahGovernanceJdbcIntegration(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        this.calculationSnapshots = new JdbcCalculationSnapshotStore(dataSource);
        this.approvalEvidence = new JdbcCalculationApprovalEvidenceStore(dataSource);
        this.approvalPolicy = new PersistedCalculationApprovalPolicy(approvalEvidence);

        GovernanceDecisionProjectionUseCase projection = new GovernanceDecisionProjectionUseCase(
                calculationSnapshots, approvalEvidence);
        this.decisionConsumer = new GovernanceDecisionConsumer(
                new JacksonGovernanceDecisionEventDecoder(), projection);
        this.deliveryAdapter = new GovernanceDecisionDeliveryAdapter(decisionConsumer);
    }

    /**
     * Persists the immutable calculation facts that Governance will reference.
     * Call this before opening a Governance case for the calculation.
     */
    public CalculationSnapshotStore.StoreResult storeFinalizedCalculation(CalculationSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.hasValidContentHash())
            throw new IllegalArgumentException("calculation snapshot content hash is invalid");
        return calculationSnapshots.store(snapshot);
    }

    /** Authoritative immutable snapshot store shared by write and projection paths. */
    public CalculationSnapshotStore calculationSnapshots() {
        return calculationSnapshots;
    }

    /** Persisted Governance approval gate for MaterializeCalculationSnapshotUseCase. */
    public MaterializeCalculationSnapshotUseCase.CalculationApprovalPort approvalPolicy() {
        return approvalPolicy;
    }

    /** Broker-neutral delivery boundary; the transport supplies the acknowledgement callback. */
    public GovernanceDecisionDeliveryAdapter deliveryAdapter() {
        return deliveryAdapter;
    }
}
