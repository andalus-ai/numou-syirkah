package tech.kayys.numou.syirkah.persistence.jdbc;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionEvent;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionEventDecoder;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Strict decoder for the flattened GovernanceDecisionRecorded v1 JSONB payload
 * emitted by numou-governance's Postgres outbox adapter.
 */
public final class JacksonGovernanceDecisionEventDecoder implements GovernanceDecisionEventDecoder {
    private static final int MAX_PAYLOAD_BYTES = 65_536;
    private static final Set<String> FIELDS = Set.of(
            "eventId", "tenantId", "subjectType", "subjectValue", "decisionType",
            "decisionId", "caseId", "frameworkId", "mandateId", "nature", "result",
            "outcomeCode", "rationale", "decidedAt", "decisionRevision",
            "supersedesDecisionId", "supersessionReason", "recordedBy", "occurredAt",
            "correlationId");

    private final ObjectMapper mapper;

    public JacksonGovernanceDecisionEventDecoder() {
        JsonFactory factory = JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .build();
        this.mapper = new ObjectMapper(factory)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public GovernanceDecisionEvent decodeV1(byte[] payload) {
        if (payload == null) throw new IllegalArgumentException("Governance payload must not be null");
        if (payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("Governance payload size is outside the accepted range");
        final JsonNode root;
        try {
            root = mapper.readTree(payload);
        } catch (IOException failure) {
            throw new InvalidGovernancePayloadException("Governance v1 payload is not valid JSON", failure);
        }
        if (root == null || !root.isObject())
            throw new InvalidGovernancePayloadException("Governance v1 payload must be a JSON object");

        Set<String> actual = new HashSet<>();
        root.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(FIELDS)) {
            Set<String> missing = new HashSet<>(FIELDS);
            missing.removeAll(actual);
            Set<String> unknown = new HashSet<>(actual);
            unknown.removeAll(FIELDS);
            throw new InvalidGovernancePayloadException(
                    "Governance v1 fields mismatch; missing=" + missing + ", unknown=" + unknown);
        }

        // These Governance-owned identifiers are required and type-checked even
        // though Syirkah deliberately stores only the decision projection fields.
        uuid(root, "caseId");
        uuid(root, "frameworkId");
        uuid(root, "mandateId");

        return new GovernanceDecisionEvent(
                uuid(root, "eventId"),
                text(root, "tenantId"),
                text(root, "subjectType"),
                text(root, "subjectValue"),
                text(root, "decisionType"),
                uuid(root, "decisionId"),
                text(root, "nature"),
                text(root, "result"),
                text(root, "outcomeCode"),
                text(root, "rationale"),
                instant(root, "decidedAt"),
                positiveInt(root, "decisionRevision"),
                nullableUuid(root, "supersedesDecisionId"),
                nullableText(root, "supersessionReason"),
                text(root, "recordedBy"),
                instant(root, "occurredAt"),
                text(root, "correlationId"));
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank())
            throw invalid(field + " must be a non-blank JSON string");
        return value.textValue();
    }

    private static String nullableText(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || value.textValue().isBlank())
            throw invalid(field + " must be null or a non-blank JSON string");
        return value.textValue();
    }

    private static UUID uuid(JsonNode root, String field) {
        String value = text(root, field);
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException failure) { throw invalid(field + " must be a UUID"); }
    }

    private static UUID nullableUuid(JsonNode root, String field) {
        String value = nullableText(root, field);
        if (value == null) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException failure) { throw invalid(field + " must be null or a UUID"); }
    }

    private static Instant instant(JsonNode root, String field) {
        String value = text(root, field);
        try { return Instant.parse(value); }
        catch (RuntimeException failure) { throw invalid(field + " must be an ISO-8601 UTC instant"); }
    }

    private static int positiveInt(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1)
            throw invalid(field + " must be a positive 32-bit integer");
        return value.intValue();
    }

    private static InvalidGovernancePayloadException invalid(String message) {
        return new InvalidGovernancePayloadException(message);
    }

    public static final class InvalidGovernancePayloadException extends RuntimeException {
        public InvalidGovernancePayloadException(String message) { super(message); }
        public InvalidGovernancePayloadException(String message, Throwable cause) { super(message, cause); }
    }
}
