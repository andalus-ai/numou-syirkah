package tech.kayys.numou.syirkah.application.governance;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GovernanceDecisionDeliveryAdapterTest {
    private static final Instant DECIDED = Instant.parse("2026-02-03T00:00:00Z");

    @Test
    void acknowledgesOnlyAfterProjectionHasCommitted() throws Exception {
        var snapshot = snapshot();
        var store = new RecordingStore();
        var event = event(UUID.randomUUID(), UUID.randomUUID());
        var projection = new GovernanceDecisionProjectionUseCase(
                (tenant, calculation) -> Optional.of(snapshot), store);
        var consumer = new GovernanceDecisionConsumer(payload -> event, projection);
        var adapter = new GovernanceDecisionDeliveryAdapter(consumer);
        AtomicBoolean acknowledged = new AtomicBoolean();

        var result = adapter.deliver(new GovernanceDecisionDeliveryAdapter.Delivery(
                        GovernanceDecisionConsumer.EVENT_TYPE, GovernanceDecisionConsumer.SCHEMA_VERSION,
                        event.eventId().toString(), event.tenantId(), new byte[] {1, 2}),
                () -> {
                    assertNotNull(store.current, "projection must be durable before acknowledgement");
                    acknowledged.set(true);
                });

        assertInstanceOf(GovernanceDecisionProjectionUseCase.Applied.class, result);
        assertTrue(acknowledged.get());
    }

    @Test
    void doesNotAcknowledgeWhenDecodingOrProjectionFails() {
        var consumer = new GovernanceDecisionConsumer(payload -> {
            throw new IllegalArgumentException("invalid payload");
        }, new GovernanceDecisionProjectionUseCase(
                (tenant, calculation) -> Optional.empty(), new RecordingStore()));
        var adapter = new GovernanceDecisionDeliveryAdapter(consumer);
        AtomicInteger acknowledgements = new AtomicInteger();

        assertThrows(IllegalArgumentException.class, () -> adapter.deliver(
                new GovernanceDecisionDeliveryAdapter.Delivery(
                        GovernanceDecisionConsumer.EVENT_TYPE, GovernanceDecisionConsumer.SCHEMA_VERSION,
                        UUID.randomUUID().toString(), "tenant-a", new byte[] {1}),
                acknowledgements::incrementAndGet));

        assertEquals(0, acknowledgements.get());
    }

    @Test
    void doesNotAcknowledgeUnsupportedEventSchema() {
        var consumer = new GovernanceDecisionConsumer(payload -> {
            throw new AssertionError("decoder must not be called");
        }, new GovernanceDecisionProjectionUseCase(
                (tenant, calculation) -> Optional.empty(), new RecordingStore()));
        var adapter = new GovernanceDecisionDeliveryAdapter(consumer);
        AtomicInteger acknowledgements = new AtomicInteger();

        assertThrows(GovernanceDecisionConsumer.UnsupportedGovernanceEventException.class,
                () -> adapter.deliver(new GovernanceDecisionDeliveryAdapter.Delivery(
                                GovernanceDecisionConsumer.EVENT_TYPE, 2,
                                UUID.randomUUID().toString(), "tenant-a", new byte[] {1}),
                        acknowledgements::incrementAndGet));

        assertEquals(0, acknowledgements.get());
    }

    @Test
    void acknowledgementFailurePropagatesAfterCommittedProjectionForSafeRedelivery() {
        var snapshot = snapshot();
        var store = new RecordingStore();
        var event = event(UUID.randomUUID(), UUID.randomUUID());
        var consumer = new GovernanceDecisionConsumer(payload -> event,
                new GovernanceDecisionProjectionUseCase(
                        (tenant, calculation) -> Optional.of(snapshot), store));
        var adapter = new GovernanceDecisionDeliveryAdapter(consumer);
        var delivery = new GovernanceDecisionDeliveryAdapter.Delivery(
                GovernanceDecisionConsumer.EVENT_TYPE, GovernanceDecisionConsumer.SCHEMA_VERSION,
                event.eventId().toString(), event.tenantId(), new byte[] {1});

        assertThrows(Exception.class, () -> adapter.deliver(delivery,
                () -> { throw new Exception("broker acknowledgement failed"); }));
        assertNotNull(store.current, "projection remains committed when broker ack fails");
        assertInstanceOf(GovernanceDecisionProjectionUseCase.Duplicate.class,
                assertDoesNotThrow(() -> adapter.deliver(delivery, () -> { })));
    }

    @Test
    void deliveryDefensivelyCopiesPayload() {
        byte[] payload = {1, 2, 3};
        var delivery = new GovernanceDecisionDeliveryAdapter.Delivery(
                GovernanceDecisionConsumer.EVENT_TYPE, 1, UUID.randomUUID().toString(),
                "tenant-a", payload);
        payload[0] = 9;
        byte[] returned = delivery.payload();
        returned[1] = 9;

        assertArrayEquals(new byte[] {1, 2, 3}, delivery.payload());
    }

    private static CalculationSnapshot snapshot() {
        return CalculationSnapshot.create(
                "tenant-a", "company-a", "calc-a", "agreement-a", 4, "close-a",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "allocation", "1",
                "sharia-policy", "v3", "IDR", 2, new BigDecimal("100.00"),
                CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine(
                        "partner-a", new BigDecimal("100.00"), "nisbah", "1.0")),
                List.of("close-evidence"));
    }

    private static GovernanceDecisionEvent event(UUID ignored, UUID decisionId) {
        UUID eventId = UUID.nameUUIDFromBytes(
                ("numou-governance:decision-recorded:" + decisionId)
                        .getBytes(StandardCharsets.UTF_8));
        return new GovernanceDecisionEvent(eventId, "tenant-a", "SYIRKAH_CALCULATION",
                "calc-a", "SYIRKAH_CALCULATION_APPROVAL", decisionId,
                "APPROVAL", "APPROVED", "OUTCOME", "Reviewed under mandate",
                DECIDED, 1, null, null, "governance-reviewer", DECIDED, "correlation-a");
    }

    private static final class RecordingStore implements CalculationApprovalEvidenceStore {
        private final Map<UUID, CalculationApprovalEvidence> events = new HashMap<>();
        private CalculationApprovalEvidence current;

        @Override
        public ApplyResult apply(CalculationApprovalEvidence evidence) {
            CalculationApprovalEvidence previous = events.get(evidence.eventId());
            if (previous != null) {
                if (!previous.sourceEventHash().equals(evidence.sourceEventHash()))
                    throw new IllegalStateException("event identity conflict");
                return ApplyResult.DUPLICATE;
            }
            UUID currentDecision = current == null ? null : current.decisionId();
            if (!java.util.Objects.equals(currentDecision, evidence.supersedesDecisionId()))
                throw new IllegalStateException("supersession conflict");
            events.put(evidence.eventId(), evidence);
            current = evidence;
            return ApplyResult.APPLIED;
        }

        @Override
        public Optional<CalculationApprovalEvidence> findCurrent(
                String tenantId, String companyId, String calculationId) {
            return Optional.ofNullable(current);
        }
    }
}
