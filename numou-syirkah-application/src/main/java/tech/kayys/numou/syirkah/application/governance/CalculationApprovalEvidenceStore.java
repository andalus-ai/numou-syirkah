package tech.kayys.numou.syirkah.application.governance;

import java.util.Optional;

/**
 * Atomic, tenant-scoped append/projection port. Implementations must deduplicate
 * event IDs and advance the current decision only when supersession is explicit.
 */
public interface CalculationApprovalEvidenceStore {
    ApplyResult apply(CalculationApprovalEvidence evidence);
    Optional<CalculationApprovalEvidence> findCurrent(String tenantId, String companyId, String calculationId);
    enum ApplyResult { APPLIED, DUPLICATE }
}
