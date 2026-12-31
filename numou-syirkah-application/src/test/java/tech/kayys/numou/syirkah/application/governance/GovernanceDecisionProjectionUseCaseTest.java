package tech.kayys.numou.syirkah.application.governance;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshot;
import tech.kayys.numou.syirkah.application.calculation.MaterializeCalculationSnapshotUseCase;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GovernanceDecisionProjectionUseCaseTest {
    private static final Instant DECIDED = Instant.parse("2026-02-03T00:00:00Z");
    private final CalculationSnapshot snapshot = CalculationSnapshot.create(
            "tenant-a", "company-a", "calc-a", "agreement-a", 4, "close-a",
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
            Instant.parse("2026-02-01T00:00:00Z"), "allocation", "1",
            "sharia-policy", "v3", "IDR", 2, new BigDecimal("100.00"),
            CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
            java.util.List.of(new CalculationSnapshot.AllocationLine(
                    "partner-a", new BigDecimal("100.00"), "nisbah", "1.0")),
            java.util.List.of("close-evidence"));

    @Test
    void projectsApprovalOnlyForExactGovernanceSubjectAndDecisionType() {
        MemoryStore store = new MemoryStore();
        var useCase = useCase(store);

        var result = useCase.project(event(UUID.randomUUID(), UUID.randomUUID(),
                "SYIRKAH_CALCULATION", "calc-a", "SYIRKAH_CALCULATION_APPROVAL",
                "APPROVAL", "APPROVED", null));

        assertInstanceOf(GovernanceDecisionProjectionUseCase.Applied.class, result);
        assertEquals(CalculationApprovalEvidence.State.APPROVED, store.current.state());
        assertEquals(snapshot.contentHash(), store.current.calculationHash());
        assertEquals("agreement-a", store.current.agreementId());
        assertEquals(4, store.current.agreementRevision());
        assertEquals("sharia-policy", store.current.shariaPolicyId());
        assertEquals("v3", store.current.shariaPolicyVersion());
    }

    @Test
    void persistedApprovalEvidenceAuthorizesExactSnapshotAndDecision() {
        MemoryStore store = new MemoryStore();
        var useCase = useCase(store);
        UUID decisionId = UUID.randomUUID();
        useCase.project(event(UUID.randomUUID(), decisionId, "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "APPROVAL", "APPROVED", null));
        var approval = new ApplyCalculationSnapshot.Approval(decisionId.toString(),
                ApplyCalculationSnapshot.ApprovalState.APPROVED, "governance-reviewer", DECIDED,
                snapshot.contentHash(), snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());

        assertDoesNotThrow(() -> new PersistedCalculationApprovalPolicy(store)
                .assertApprovedAndEligible(snapshot, approval, "operator", DECIDED.plusSeconds(60)));
    }

    @Test
    void duplicateEventIsIdempotent() {
        MemoryStore store = new MemoryStore();
        var useCase = useCase(store);
        var event = event(UUID.randomUUID(), UUID.randomUUID(), "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "APPROVAL", "APPROVED", null);

        useCase.project(event);
        var result = useCase.project(event);

        assertInstanceOf(GovernanceDecisionProjectionUseCase.Duplicate.class, result);
        assertEquals(1, store.applyCount);
    }

    @Test
    void rejectionSupersedesApprovalAndInvalidatesMaterialization() {
        MemoryStore store = new MemoryStore();
        var useCase = useCase(store);
        UUID approvalId = UUID.randomUUID();
        useCase.project(event(UUID.randomUUID(), approvalId, "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "APPROVAL", "APPROVED", null));
        useCase.project(event(UUID.randomUUID(), UUID.randomUUID(), "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "REJECTION", "REJECTED", approvalId));

        assertEquals(CalculationApprovalEvidence.State.REJECTED, store.current.state());
        var approval = new ApplyCalculationSnapshot.Approval(approvalId.toString(),
                ApplyCalculationSnapshot.ApprovalState.APPROVED, "governance-reviewer", DECIDED,
                snapshot.contentHash(), snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
        var policy = new PersistedCalculationApprovalPolicy(store);
        assertThrows(PersistedCalculationApprovalPolicy.MaterializationNotApprovedException.class,
                () -> policy.assertApprovedAndEligible(snapshot, approval, "operator",
                        DECIDED.plusSeconds(60)));
    }

    @Test
    void replacementMustExplicitlySupersedeCurrentDecision() {
        MemoryStore store = new MemoryStore();
        var useCase = useCase(store);
        useCase.project(event(UUID.randomUUID(), UUID.randomUUID(), "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "APPROVAL", "APPROVED", null));

        assertThrows(IllegalStateException.class, () -> useCase.project(event(
                UUID.randomUUID(), UUID.randomUUID(), "SYIRKAH_CALCULATION", "calc-a",
                "SYIRKAH_CALCULATION_APPROVAL", "REJECTION", "REJECTED", null)));
    }

    @Test
    void rejectsWrongSubjectAndWrongDecisionType() {
        var useCase = useCase(new MemoryStore());
        assertThrows(GovernanceDecisionProjectionUseCase.ProjectionRejectedException.class,
                () -> useCase.project(event(UUID.randomUUID(), UUID.randomUUID(), "GOVERNANCE_CASE",
                        "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "APPROVAL", "APPROVED", null)));
        assertThrows(GovernanceDecisionProjectionUseCase.ProjectionRejectedException.class,
                () -> useCase.project(event(UUID.randomUUID(), UUID.randomUUID(), "SYIRKAH_CALCULATION",
                        "calc-a", "OTHER_DECISION", "APPROVAL", "APPROVED", null)));
    }

    @Test
    void consumerChecksTransportIdentityBeforeProjection() throws Exception {
        MemoryStore store = new MemoryStore();
        var event = event(UUID.randomUUID(), UUID.randomUUID(), "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", "APPROVAL", "APPROVED", null);
        var consumer = new GovernanceDecisionConsumer(payload -> event, useCase(store));

        var result = consumer.onMessage(GovernanceDecisionConsumer.EVENT_TYPE,
                GovernanceDecisionConsumer.SCHEMA_VERSION, event.eventId().toString(),
                event.tenantId(), new byte[] {1});

        assertInstanceOf(GovernanceDecisionProjectionUseCase.Applied.class, result);
        assertThrows(GovernanceDecisionConsumer.GovernanceEventEnvelopeMismatchException.class,
                () -> consumer.onMessage(GovernanceDecisionConsumer.EVENT_TYPE,
                        GovernanceDecisionConsumer.SCHEMA_VERSION, event.eventId().toString(),
                        "another-tenant", new byte[] {1}));
    }

    private GovernanceDecisionProjectionUseCase useCase(MemoryStore store) {
        return new GovernanceDecisionProjectionUseCase(
                (tenant, calculation) -> "tenant-a".equals(tenant) && "calc-a".equals(calculation)
                        ? Optional.of(snapshot) : Optional.empty(), store);
    }

    private static GovernanceDecisionEvent event(UUID ignored, UUID decisionId,
            String subjectType, String subjectValue, String decisionType,
            String nature, String result, UUID supersedes) {
        UUID eventId = UUID.nameUUIDFromBytes(
                ("numou-governance:decision-recorded:" + decisionId).getBytes(StandardCharsets.UTF_8));
        return new GovernanceDecisionEvent(eventId, "tenant-a", subjectType, subjectValue,
                decisionType, decisionId, nature, result, "OUTCOME", "Reviewed under mandate",
                DECIDED, 1, supersedes, supersedes == null ? null : "Formal reconsideration",
                "governance-reviewer", DECIDED, "correlation-a");
    }

    private static final class MemoryStore implements CalculationApprovalEvidenceStore {
        private final Map<UUID, CalculationApprovalEvidence> events = new HashMap<>();
        private CalculationApprovalEvidence current;
        private int applyCount;

        @Override public ApplyResult apply(CalculationApprovalEvidence evidence) {
            var previous = events.get(evidence.eventId());
            if (previous != null) {
                if (!previous.sourceEventHash().equals(evidence.sourceEventHash()))
                    throw new IllegalStateException("event identity conflict");
                return ApplyResult.DUPLICATE;
            }
            UUID currentId = current == null ? null : current.decisionId();
            if (!java.util.Objects.equals(currentId, evidence.supersedesDecisionId()))
                throw new IllegalStateException("supersession conflict");
            events.put(evidence.eventId(), evidence);
            current = evidence;
            applyCount++;
            return ApplyResult.APPLIED;
        }
        @Override public Optional<CalculationApprovalEvidence> findCurrent(
                String tenantId, String companyId, String calculationId) {
            if (current == null) return Optional.empty();
            return Optional.of(current);
        }
    }
}
