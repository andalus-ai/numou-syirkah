package tech.kayys.numou.syirkah.application.governance;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable local projection of one Governance decision against one Syirkah calculation. */
public record CalculationApprovalEvidence(
        UUID eventId, UUID decisionId, String tenantId, String companyId,
        String calculationId, String calculationHash, String agreementId, int agreementRevision,
        String shariaPolicyId, String shariaPolicyVersion, State state,
        String decidedBy, Instant decidedAt, int decisionRevision,
        UUID supersedesDecisionId, String sourceEventHash, Instant recordedAt) {
    public CalculationApprovalEvidence {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(decisionId, "decisionId");
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        calculationId = required(calculationId, "calculationId");
        calculationHash = hash(calculationHash, "calculationHash");
        agreementId = required(agreementId, "agreementId");
        if (agreementRevision < 1 || decisionRevision < 1)
            throw new IllegalArgumentException("agreementRevision and decisionRevision must be positive");
        shariaPolicyId = required(shariaPolicyId, "shariaPolicyId");
        shariaPolicyVersion = required(shariaPolicyVersion, "shariaPolicyVersion");
        Objects.requireNonNull(state, "state");
        decidedBy = required(decidedBy, "decidedBy");
        Objects.requireNonNull(decidedAt, "decidedAt");
        sourceEventHash = hash(sourceEventHash, "sourceEventHash");
        Objects.requireNonNull(recordedAt, "recordedAt");
    }
    public enum State { APPROVED, REJECTED, NON_AUTHORIZING }
    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
    private static String hash(String value, String name) {
        value = required(value, name);
        if (!value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException(name + " must be lowercase SHA-256");
        return value;
    }
}
