package tech.kayys.numou.syirkah.application.outbox.transport;

import java.time.Instant;
import java.util.Objects;

import tech.kayys.numou.syirkah.application.outbox.OutboxDispatchPort;

/**
 * Stable transport metadata for an outbox event. The payload remains an
 * opaque, schema-versioned document; Java class names are never wire types.
 */
public record EventEnvelope(
        String eventId,
        String tenantId,
        String companyId,
        String aggregateType,
        String aggregateId,
        long aggregateSequence,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        int deliveryAttempt,
        String payload) {

    public EventEnvelope {
        eventId = required(eventId, "eventId");
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        aggregateType = required(aggregateType, "aggregateType");
        aggregateId = required(aggregateId, "aggregateId");
        eventType = required(eventType, "eventType");
        Objects.requireNonNull(occurredAt, "occurredAt");
        payload = Objects.requireNonNull(payload, "payload");
        if (aggregateSequence < 1 || schemaVersion < 1 || deliveryAttempt < 1) {
            throw new IllegalArgumentException("sequence, schema version and delivery attempt must be positive");
        }
    }

    public static EventEnvelope from(OutboxDispatchPort.ClaimedEvent event) {
        Objects.requireNonNull(event, "event");
        return new EventEnvelope(event.eventId(), event.tenantId(), event.companyId(),
                event.aggregateType(), event.aggregateId(), event.aggregateSequence(),
                event.eventType(), event.schemaVersion(), event.occurredAt(),
                event.attempt(), event.payload());
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
