package tech.kayys.numou.syirkah.application.calculation;

import java.time.Instant;
import java.util.Objects;
import java.util.Locale;
import java.time.temporal.ChronoUnit;

/**
 * Durable projection of a governance decision required by the Syirkah
 * materialization transaction. Governance remains the approval authority;
 * this evidence is a versioned, immutable decision reference.
 */
public interface CalculationApprovalEvidenceStore {
    void record(ApprovalEvidence evidence);
    void revoke(String tenantId, String companyId, String approvalId, String revocationId,
                String revokedBy, Instant revokedAt, String reason);

    record ApprovalEvidence(
            String tenantId, String companyId, String approvalId, String calculationId,
            String calculationHash, String agreementId, int agreementRevision,
            String policyId, String policyVersion, String approvedBy, Instant approvedAt) {
        public ApprovalEvidence {
            tenantId = required(tenantId, "tenantId");
            companyId = required(companyId, "companyId");
            approvalId = required(approvalId, "approvalId");
            calculationId = required(calculationId, "calculationId");
            calculationHash = required(calculationHash, "calculationHash").toLowerCase(Locale.ROOT);
            if (!calculationHash.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("calculationHash must be SHA-256 hex");
            agreementId = required(agreementId, "agreementId");
            if (agreementRevision < 1) throw new IllegalArgumentException("agreementRevision must be positive");
            policyId = required(policyId, "policyId");
            policyVersion = required(policyVersion, "policyVersion");
            approvedBy = required(approvedBy, "approvedBy");
            approvedAt = Objects.requireNonNull(approvedAt, "approvedAt").truncatedTo(ChronoUnit.MICROS);
        }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}
