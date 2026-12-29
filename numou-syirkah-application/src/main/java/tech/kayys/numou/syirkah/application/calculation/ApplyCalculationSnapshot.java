package tech.kayys.numou.syirkah.application.calculation;

import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.time.Instant;
import java.util.Objects;

/** Trusted application envelope around an immutable calculation artifact. */
public record ApplyCalculationSnapshot(
        String tenantId,
        String companyId,
        String actorRef,
        CalculationSnapshot calculation,
        Approval approval,
        String idempotencyKey,
        Instant requestedAt,
        String correlationId,
        String causationId) {

    public enum ApprovalState { APPROVED, REVIEW_REQUIRED, REJECTED, WITHDRAWN, EXPIRED }

    public record Approval(String approvalId, ApprovalState state, String approvedBy,
                           Instant approvedAt, String calculationHash, String policyId, String policyVersion) {
        public Approval {
            approvalId = required(approvalId, "approvalId");
            Objects.requireNonNull(state, "state");
            approvedBy = required(approvedBy, "approvedBy");
            Objects.requireNonNull(approvedAt, "approvedAt");
            calculationHash = required(calculationHash, "calculationHash");
            policyId = required(policyId, "policyId");
            policyVersion = required(policyVersion, "policyVersion");
        }
    }

    public ApplyCalculationSnapshot {
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        actorRef = required(actorRef, "actorRef");
        Objects.requireNonNull(calculation, "calculation");
        Objects.requireNonNull(approval, "approval");
        idempotencyKey = required(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(requestedAt, "requestedAt");
        correlationId = required(correlationId, "correlationId");
        causationId = required(causationId, "causationId");
        if (!tenantId.equals(calculation.tenantId()) || !companyId.equals(calculation.companyId()))
            throw new IllegalArgumentException("application scope does not match calculation scope");
        if (!calculation.hasValidContentHash()) throw new IllegalArgumentException("calculation content hash mismatch");
        if (approval.state() != ApprovalState.APPROVED) throw new IllegalArgumentException("calculation is not approved");
        if (approval.approvedAt().isAfter(requestedAt))
            throw new IllegalArgumentException("approval cannot occur after the application request");
        if (!approval.calculationHash().equals(calculation.contentHash()))
            throw new IllegalArgumentException("approval is not bound to this calculation hash");
        if (!approval.policyId().equals(calculation.shariaPolicyId())
                || !approval.policyVersion().equals(calculation.shariaPolicyVersion()))
            throw new IllegalArgumentException("approval policy does not match calculation policy");
        if (calculation.resultType() == CalculationSnapshot.ResultType.RESPONSIBILITY_REVIEW_REQUIRED
                || calculation.resultType() == CalculationSnapshot.ResultType.POLICY_REVIEW_REQUIRED)
            throw new IllegalArgumentException("review-required calculations cannot be automatically applied");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
