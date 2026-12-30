package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.application.governance.GovernanceDecisionEvent;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JacksonGovernanceDecisionEventDecoderTest {
    private final JacksonGovernanceDecisionEventDecoder decoder = new JacksonGovernanceDecisionEventDecoder();

    @Test
    void decodesTheExactFlattenedGovernanceOutboxV1Payload() {
        GovernanceDecisionEvent event = decoder.decodeV1(payload().getBytes(StandardCharsets.UTF_8));
        assertEquals(decisionEventId(), event.eventId());
        assertEquals("tenant-1", event.tenantId());
        assertEquals("SYIRKAH_CALCULATION", event.subjectType());
        assertEquals("calculation-1", event.subjectValue());
        assertEquals("SYIRKAH_CALCULATION_APPROVAL", event.decisionType());
        assertEquals(decisionId(), event.decisionId());
        assertEquals("APPROVAL", event.nature());
        assertEquals("APPROVED", event.result());
        assertEquals("review-approved", event.outcomeCode());
        assertEquals("Approved after review", event.rationale());
        assertEquals(Instant.parse("2026-12-30T04:00:00Z"), event.decidedAt());
        assertEquals(2, event.decisionRevision());
        assertNull(event.supersedesDecisionId());
        assertNull(event.supersessionReason());
        assertEquals("reviewer-1", event.recordedBy());
        assertEquals(event.decidedAt(), event.occurredAt());
        assertEquals("corr-1", event.correlationId());
    }

    @Test
    void decodesSupersessionReferencesWhenPresent() {
        String json = payload().replace("\"supersedesDecisionId\":null",
                "\"supersedesDecisionId\":\"" + previousDecisionId() + "\"")
                .replace("\"supersessionReason\":null",
                        "\"supersessionReason\":\"formal reconsideration\"");
        GovernanceDecisionEvent event = decoder.decodeV1(json.getBytes(StandardCharsets.UTF_8));
        assertEquals(previousDecisionId(), event.supersedesDecisionId());
        assertEquals("formal reconsideration", event.supersessionReason());
    }

    @Test
    void rejectsUnknownOrMissingFields() {
        String unknown = payload().replace("\"correlationId\":\"corr-1\"",
                "\"correlationId\":\"corr-1\",\"unexpected\":true");
        assertThrows(JacksonGovernanceDecisionEventDecoder.InvalidGovernancePayloadException.class,
                () -> decoder.decodeV1(unknown.getBytes(StandardCharsets.UTF_8)));
        String missing = payload().replace(",\"caseId\":\"" + caseId() + "\"", "");
        assertThrows(JacksonGovernanceDecisionEventDecoder.InvalidGovernancePayloadException.class,
                () -> decoder.decodeV1(missing.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsDuplicateKeysAndTrailingJsonValues() {
        String duplicate = payload().replace("\"tenantId\":\"tenant-1\"",
                "\"tenantId\":\"tenant-1\",\"tenantId\":\"tenant-2\"");
        assertThrows(JacksonGovernanceDecisionEventDecoder.InvalidGovernancePayloadException.class,
                () -> decoder.decodeV1(duplicate.getBytes(StandardCharsets.UTF_8)));
        assertThrows(JacksonGovernanceDecisionEventDecoder.InvalidGovernancePayloadException.class,
                () -> decoder.decodeV1((payload() + " {}").getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsWrongTypesMalformedInstantsAndOversizedPayloads() {
        String wrongType = payload().replace("\"decisionRevision\":2", "\"decisionRevision\":\"2\"");
        assertThrows(JacksonGovernanceDecisionEventDecoder.InvalidGovernancePayloadException.class,
                () -> decoder.decodeV1(wrongType.getBytes(StandardCharsets.UTF_8)));
        String malformedInstant = payload().replace("2026-12-30T04:00:00Z", "yesterday");
        assertThrows(JacksonGovernanceDecisionEventDecoder.InvalidGovernancePayloadException.class,
                () -> decoder.decodeV1(malformedInstant.getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class,
                () -> decoder.decodeV1(new byte[65_537]));
    }

    @Test
    void rejectsInconsistentDecisionAndStableEventIdentity() {
        String inconsistent = payload().replace("\"result\":\"APPROVED\"", "\"result\":\"REJECTED\"");
        assertThrows(IllegalArgumentException.class,
                () -> decoder.decodeV1(inconsistent.getBytes(StandardCharsets.UTF_8)));
        String wrongId = payload().replace(decisionEventId().toString(), UUID.randomUUID().toString());
        assertThrows(IllegalArgumentException.class,
                () -> decoder.decodeV1(wrongId.getBytes(StandardCharsets.UTF_8)));
    }

    private static String payload() {
        return """
                {
                  "eventId":"%s",
                  "tenantId":"tenant-1",
                  "subjectType":"SYIRKAH_CALCULATION",
                  "subjectValue":"calculation-1",
                  "decisionType":"SYIRKAH_CALCULATION_APPROVAL",
                  "decisionId":"%s",
                  "caseId":"%s",
                  "frameworkId":"%s",
                  "mandateId":"%s",
                  "nature":"APPROVAL",
                  "result":"APPROVED",
                  "outcomeCode":"review-approved",
                  "rationale":"Approved after review",
                  "decidedAt":"2026-12-30T04:00:00Z",
                  "decisionRevision":2,
                  "supersedesDecisionId":null,
                  "supersessionReason":null,
                  "recordedBy":"reviewer-1",
                  "occurredAt":"2026-12-30T04:00:00Z",
                  "correlationId":"corr-1"
                }
                """.formatted(decisionEventId(), decisionId(), caseId(), frameworkId(), mandateId());
    }

    private static UUID decisionId() { return UUID.fromString("f2a3e4f0-6c11-4e0f-a52d-05b1f44e2c11"); }
    private static UUID caseId() { return UUID.fromString("f2a3e4f0-6c11-4e0f-a52d-05b1f44e2c12"); }
    private static UUID frameworkId() { return UUID.fromString("f2a3e4f0-6c11-4e0f-a52d-05b1f44e2c13"); }
    private static UUID mandateId() { return UUID.fromString("f2a3e4f0-6c11-4e0f-a52d-05b1f44e2c14"); }
    private static UUID previousDecisionId() { return UUID.fromString("f2a3e4f0-6c11-4e0f-a52d-05b1f44e2c15"); }
    private static UUID decisionEventId() {
        return UUID.nameUUIDFromBytes(("numou-governance:decision-recorded:" + decisionId())
                .getBytes(StandardCharsets.UTF_8));
    }
}
