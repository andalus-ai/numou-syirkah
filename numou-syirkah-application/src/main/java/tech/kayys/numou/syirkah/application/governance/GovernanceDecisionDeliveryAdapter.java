package tech.kayys.numou.syirkah.application.governance;

import java.util.Objects;

/**
 * Broker-neutral inbound delivery boundary for Governance decision events.
 *
 * <p>The adapter acknowledges only after the consumer returns, which means the
 * projection store has completed its transaction. Any decode, validation or
 * persistence failure is propagated and leaves the delivery unacknowledged.
 * If acknowledgement itself fails, the broker may redeliver; the evidence
 * store's event-ID/content-hash idempotency makes that safe.</p>
 */
public final class GovernanceDecisionDeliveryAdapter {
    private final GovernanceDecisionConsumer consumer;

    public GovernanceDecisionDeliveryAdapter(GovernanceDecisionConsumer consumer) {
        this.consumer = Objects.requireNonNull(consumer, "consumer");
    }

    public GovernanceDecisionProjectionUseCase.ProjectionResult deliver(
            Delivery delivery, Acknowledgement acknowledgement) throws Exception {
        Objects.requireNonNull(delivery, "delivery");
        Objects.requireNonNull(acknowledgement, "acknowledgement");

        GovernanceDecisionProjectionUseCase.ProjectionResult result = consumer.onMessage(
                delivery.eventType(),
                delivery.schemaVersion(),
                delivery.eventId(),
                delivery.tenantId(),
                delivery.payload());

        // Deliberately after onMessage: the projection transaction must commit first.
        acknowledgement.acknowledge();
        return result;
    }

    public record Delivery(String eventType, int schemaVersion, String eventId,
                           String tenantId, byte[] payload) {
        public Delivery {
            Objects.requireNonNull(eventType, "eventType");
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(tenantId, "tenantId");
            payload = Objects.requireNonNull(payload, "payload").clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    @FunctionalInterface
    public interface Acknowledgement {
        void acknowledge() throws Exception;
    }
}
