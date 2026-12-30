package tech.kayys.numou.syirkah.application.governance;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Wire-neutral projection of Numou Governance's immutable decision event. */
public record GovernanceDecisionEvent(
        UUID eventId, String tenantId, String subjectType, String subjectValue,
        String decisionType, UUID decisionId, String nature, String result,
        String outcomeCode, String rationale, Instant decidedAt, int decisionRevision,
        UUID supersedesDecisionId, String supersessionReason, String recordedBy,
        Instant occurredAt, String correlationId) {
    public GovernanceDecisionEvent {
        Objects.requireNonNull(eventId, "eventId");
        tenantId = required(tenantId, "tenantId");
        subjectType = required(subjectType, "subjectType");
        subjectValue = required(subjectValue, "subjectValue");
        decisionType = required(decisionType, "decisionType");
        Objects.requireNonNull(decisionId, "decisionId");
        nature = required(nature, "nature");
        result = required(result, "result");
        if (!java.util.Set.of("OPINION", "RECOMMENDATION", "APPROVAL", "REJECTION", "BINDING_RESOLUTION").contains(nature))
            throw new IllegalArgumentException("unsupported Governance decision nature: " + nature);
        if (!java.util.Set.of("APPROVED", "REJECTED", "NO_QUORUM", "TIED").contains(result))
            throw new IllegalArgumentException("unsupported Governance decision result: " + result);
        if ("APPROVAL".equals(nature) && !"APPROVED".equals(result))
            throw new IllegalArgumentException("APPROVAL decisions must have APPROVED result");
        if ("REJECTION".equals(nature) && !"REJECTED".equals(result))
            throw new IllegalArgumentException("REJECTION decisions must have REJECTED result");
        if ("BINDING_RESOLUTION".equals(nature) && !"APPROVED".equals(result))
            throw new IllegalArgumentException("BINDING_RESOLUTION decisions must have APPROVED result");
        outcomeCode = required(outcomeCode, "outcomeCode");
        rationale = required(rationale, "rationale");
        Objects.requireNonNull(decidedAt, "decidedAt");
        if (decisionRevision < 1) throw new IllegalArgumentException("decisionRevision must be positive");
        if ((supersedesDecisionId == null) != (supersessionReason == null))
            throw new IllegalArgumentException("superseded decision and reason must be supplied together");
        if (supersessionReason != null && supersessionReason.isBlank())
            throw new IllegalArgumentException("supersessionReason must not be blank");
        if (decisionId.equals(supersedesDecisionId))
            throw new IllegalArgumentException("decision cannot supersede itself");
        recordedBy = required(recordedBy, "recordedBy");
        Objects.requireNonNull(occurredAt, "occurredAt");
        correlationId = required(correlationId, "correlationId");
        UUID expected = UUID.nameUUIDFromBytes(
                ("numou-governance:decision-recorded:" + decisionId).getBytes(StandardCharsets.UTF_8));
        if (!eventId.equals(expected))
            throw new IllegalArgumentException("eventId does not match Governance's stable decision event identity");
        if (!occurredAt.equals(decidedAt))
            throw new IllegalArgumentException("occurredAt must equal decidedAt");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}
